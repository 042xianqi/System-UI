#!/usr/bin/env python3
"""改二进制 AXML 清单里的 versionCode / versionName。

做法：
  1. 遍历所有 START_ELEMENT，找 tag == "manifest"
  2. 在它的属性表里定位 versionCode / versionName 的 Attribute
  3. versionCode 是 TYPE_INT_DEC，直接改 4 字节 data
  4. versionName 是 TYPE_STRING，改 StringPool 里对应那条字符串（长度相同时原地改，
     不同时整体重写 StringPool）

用法：
  axml_version.py <AndroidManifest.xml> <versionCode> <versionName>
"""
import sys
import struct

RES_STRING_POOL = 0x0001
RES_XML = 0x0003
RES_XML_START_ELEMENT = 0x0102
RES_XML_END_ELEMENT = 0x0103
RES_XML_RESOURCE_MAP = 0x0180

TYPE_STRING = 0x03
TYPE_INT_DEC = 0x10
TYPE_INT_HEX = 0x11

ATTR_VERSION_CODE = 0x0101021b
ATTR_VERSION_NAME = 0x0101021c


def find_chunks(data):
    """返回 (string_pool_pos, string_pool_size, resmap_pos, elements...)"""
    pos = 8
    total = struct.unpack_from('<I', data, 4)[0]
    pool = None
    resmap = None
    elems = []
    while pos < total:
        t, hsz, sz = struct.unpack_from('<HHI', data, pos)
        if t == RES_STRING_POOL:
            pool = (pos, sz, hsz)
        elif t == RES_XML_RESOURCE_MAP:
            resmap = (pos, sz, hsz)
        elif t == RES_XML_START_ELEMENT:
            elems.append(pos)
        pos += sz
    return pool, resmap, elems


def read_string(data, pool_pos, pool_hsz, idx):
    count, _styles, flags, sstart, _ = struct.unpack_from('<IIIII', data, pool_pos + 8)
    offs = struct.unpack_from('<%dI' % count, data, pool_pos + pool_hsz)
    utf8 = bool(flags & 0x100)
    p = pool_pos + sstart + offs[idx]
    if utf8:
        n = data[p]; p += 1
        n2 = data[p]; p += 1
        return data[p:p + n2].decode('utf-8', 'replace')
    n = struct.unpack_from('<H', data, p)[0]
    p += 2
    return data[p:p + n * 2].decode('utf-16-le', 'replace')


def main():
    if len(sys.argv) < 4:
        print(__doc__)
        return 1
    path = sys.argv[1]
    new_code = int(sys.argv[2])
    new_name = sys.argv[3]

    data = bytearray(open(path, 'rb').read())
    pool, resmap, elems = find_chunks(data)
    if not pool:
        print('ERR: 没找到 StringPool')
        return 2

    pool_pos, pool_sz, pool_hsz = pool
    print('StringPool @%d size=%d' % (pool_pos, pool_sz))

    changed_code = False
    changed_name_idx = None

    for epos in elems:
        # ResXMLTree_node: header(u16 type, u16 hsz, u32 size) + u32 line + u32 comment
        # 之后是 ResXMLTree_attrExt: ns(u32) name(u32) attributeStart(u16) attributeSize(u16)
        #   attributeCount(u16) idIndex(u16) classIndex(u16) styleIndex(u16)
        t, hsz, sz = struct.unpack_from('<HHI', data, epos)
        ns, name_idx = struct.unpack_from('<II', data, epos + 16)
        attr_start, attr_size, attr_count = struct.unpack_from('<HHH', data, epos + 24)
        tag = read_string(bytes(data), pool_pos, pool_hsz, name_idx) if name_idx != 0xFFFFFFFF else ''
        if tag != 'manifest':
            continue
        print('找到 <manifest> @%d, 属性 %d 个' % (epos, attr_count))
        abase = epos + 16 + attr_start
        for i in range(attr_count):
            ap = abase + i * attr_size
            a_ns, a_name, a_raw = struct.unpack_from('<III', data, ap)
            a_type = data[ap + 15]
            a_data = struct.unpack_from('<I', data, ap + 16)[0]
            if a_name == index_of_string(bytes(data), pool_pos, pool_hsz, 'versionCode'):
                print('  versionCode: type=0x%x data=%d -> %d' % (a_type, a_data, new_code))
                struct.pack_into('<I', data, ap + 16, new_code)
                changed_code = True
            elif a_name == index_of_string(bytes(data), pool_pos, pool_hsz, 'versionName'):
                print('  versionName: raw=#%d data=#%d' % (a_raw, a_data))
                changed_name_idx = a_data

    if changed_name_idx is None:
        print('WARN: 没找到 versionName 属性')

    if changed_code and changed_name_idx is not None:
        # 改 StringPool 里那条 versionName
        data = rewrite_pool_string(data, pool_pos, pool_sz, pool_hsz, changed_name_idx, new_name)

    open(path, 'wb').write(bytes(data))
    print('已写回 %d 字节' % len(data))
    return 0


def index_of_string(data, pool_pos, pool_hsz, target):
    count = struct.unpack_from('<I', data, pool_pos + 8)[0]
    for i in range(count):
        if read_string(data, pool_pos, pool_hsz, i) == target:
            return i
    return 0xFFFFFFFF


def rewrite_pool_string(data, pool_pos, pool_sz, pool_hsz, idx, new_val):
    count, styles, flags, sstart, stystart = struct.unpack_from('<IIIII', data, pool_pos + 8)
    offs = list(struct.unpack_from('<%dI' % count, data, pool_pos + pool_hsz))
    utf8 = bool(flags & 0x100)

    strs = []
    for i in range(count):
        strs.append(read_string(bytes(data), pool_pos, pool_hsz, i))
    strs[idx] = new_val

    body = bytearray()
    new_offs = []
    for s in strs:
        new_offs.append(len(body))
        raw = s.encode('utf-8' if utf8 else 'utf-16-le')
        if utf8:
            body += bytes([len(raw), len(raw)]) + raw + b'\x00'
        else:
            body += struct.pack('<H', len(raw) // 2) + raw + b'\x00\x00'
    while len(body) % 4:
        body += b'\x00'

    new_size = pool_hsz + 4 * count + len(body)
    pool = bytearray()
    pool += struct.pack('<HHI', RES_STRING_POOL, pool_hsz, new_size)
    pool += struct.pack('<IIIII', count, 0, flags, pool_hsz + 4 * count, 0)
    for o in new_offs:
        pool += struct.pack('<I', o)
    pool += body

    out = bytearray()
    out += data[:pool_pos]
    out += pool
    out += data[pool_pos + pool_sz:]
    struct.pack_into('<I', out, 4, len(out))
    return out


if __name__ == '__main__':
    sys.exit(main())