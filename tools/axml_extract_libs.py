#!/usr/bin/env python3
"""把二进制 AXML 清单里的 android:extractNativeLibs 改成 true。

为什么要这么做：本机能跑通的 apksigner 是 0.9，它在签名时会重写 zip 的
extra field，把 zipalign 做的页对齐破坏掉（实测 local extra 1586 -> 1598，
dataOff mod 4096 变成 12）。而 extractNativeLibs="false" 时系统会按页 mmap
未压缩的 .so，一旦不对齐就报
    INSTALL_FAILED_INVALID_APK: Failed to extract native libraries, res=-2

改成 "true" 之后，系统自己去解压 .so，不再要求页对齐；此时 .so 也可以
用 DEFLATED 压缩（包更小），对齐问题彻底绕开。

只改这一个属性的 data 值（布尔在 AXML 里是 TYPE_INT_BOOLEAN 0x12）：
  0xffffffff = true，0 = false
属性值长度不变，因此不需要重写 StringPool，改动是原位 4 字节。

用法：
  axml_extract_libs.py <AndroidManifest.xml> [true|false]
"""
import struct
import sys

RES_STRING_POOL = 0x0001
RES_XML = 0x0003
RES_XML_START_ELEMENT = 0x0102
RES_XML_RESOURCE_MAP = 0x0180

TYPE_INT_BOOLEAN = 0x12

# android:extractNativeLibs 的框架资源 ID
ATTR_EXTRACT_NATIVE_LIBS = 0x010104ea


def read_string(data, pool_pos, pool_hsz, idx):
    count, _styles, flags, sstart, _ = struct.unpack_from('<IIIII', data, pool_pos + 8)
    offs = struct.unpack_from('<%dI' % count, data, pool_pos + pool_hsz)
    utf8 = bool(flags & 0x100)
    p = pool_pos + sstart + offs[idx]
    if utf8:
        n = data[p]
        p += 1
        n2 = data[p]
        p += 1
        if n & 0x80:
            n2 = ((n & 0x7f) << 8) | n2
        return data[p:p + n2].decode('utf-8', 'replace')
    n = struct.unpack_from('<H', data, p)[0]
    p += 2
    return data[p:p + n * 2].decode('utf-16-le', 'replace')


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 1
    path = sys.argv[1]
    want = True
    if len(sys.argv) >= 3:
        want = sys.argv[2].lower() in ('true', '1', 'yes')

    data = bytearray(open(path, 'rb').read())
    if data[:4] != b'\x03\x00\x08\x00':
        print('ERR: 不是 AXML')
        return 2
    total = struct.unpack_from('<I', data, 4)[0]

    pool = None
    resmap = None
    pos = 8
    chunk_offs = []
    while pos < total:
        t, hsz, sz = struct.unpack_from('<HHI', data, pos)
        chunk_offs.append((t, pos, sz, hsz))
        if t == RES_STRING_POOL:
            pool = (pos, sz, hsz)
        elif t == RES_XML_RESOURCE_MAP:
            resmap = (pos, sz, hsz)
        if sz == 0:
            break
        pos += sz

    if not pool:
        print('ERR: 没找到 StringPool')
        return 2
    pool_pos, pool_sz, pool_hsz = pool

    # 属性名 -> 资源 ID 的映射表：resmap 的第 i 项对应 StringPool 的第 i 个字符串
    ids = []
    if resmap:
        rpos, rsz, _ = resmap
        n = (rsz - 8) // 4
        ids = list(struct.unpack_from('<%dI' % n, data, rpos + 8))

    def attr_res_id(name_idx):
        return ids[name_idx] if name_idx < len(ids) else 0

    target_name = 'extractNativeLibs'
    hits = 0
    changed = 0
    for t, cpos, sz, hsz in chunk_offs:
        if t != RES_XML_START_ELEMENT:
            continue
        ns, name_idx = struct.unpack_from('<II', data, cpos + 16)
        attr_start, attr_size, attr_count = struct.unpack_from('<HHH', data, cpos + 24)
        tag = read_string(bytes(data), pool_pos, pool_hsz, name_idx) \
            if name_idx != 0xFFFFFFFF else ''
        if tag != 'application':
            continue
        abase = cpos + 16 + attr_start
        for i in range(attr_count):
            ap = abase + i * attr_size
            a_ns, a_name, a_raw = struct.unpack_from('<III', data, ap)
            vtype = data[ap + 15]
            vdata = struct.unpack_from('<I', data, ap + 16)[0]
            nm = read_string(bytes(data), pool_pos, pool_hsz, a_name) \
                if a_name != 0xFFFFFFFF else ''
            if nm != target_name and attr_res_id(a_name) != ATTR_EXTRACT_NATIVE_LIBS:
                continue
            hits += 1
            cur = (vdata == 0xFFFFFFFF)
            print('  <application> %s: type=0x%02x data=0x%x (当前=%s) -> %s'
                  % (target_name, vtype, vdata, cur, want))
            struct.pack_into('<I', data, ap + 16, 0xFFFFFFFF if want else 0)
            # 布尔类型必须是 0x12；原值若是其它类型一并纠正
            data[ap + 15] = TYPE_INT_BOOLEAN
            changed += 1

    if hits == 0:
        print('ERR: 没找到 extractNativeLibs 属性')
        return 3
    open(path, 'wb').write(bytes(data))
    print('已修改 %d 处，写回 %d 字节' % (changed, len(data)))
    return 0


if __name__ == '__main__':
    sys.exit(main())
