#!/usr/bin/env python3
"""在二进制 AXML 里就地替换字符串池中的包名。

为什么需要它：
  升级 Flutter 混合包时必须保留原版 APK 的全部资源（lib/*.so、assets、res），
  只换 classes.dex。但清单是二进制 AXML，不能直接 sed 改。
  这里只动 String Pool 里的 UTF-16 字符串，不重排索引、不改其他块，
  所以长度一致时可以直接覆盖；长度不一致时改写该字符串的长度字段并重新拼接。

用法：
  axml_rename.py <清单.xml> <旧串> <新串> [<旧串2> <新串2> ...]
"""
import sys
import struct


def find_string_pool(data):
    """返回 (chunk_start, chunk_size, strings_start, strings_count, offsets)"""
    pos = 8  # 跳过文件头 type+headerSize+size
    total = struct.unpack_from('<I', data, 4)[0]
    while pos < total:
        t, hsz, sz = struct.unpack_from('<HHI', data, pos)
        if t == 0x0001:  # RES_STRING_POOL
            count, _styles, flags, sstart, _stystart = struct.unpack_from('<IIIII', data, pos + 8)
            offsets = list(struct.unpack_from('<%dI' % count, data, pos + hsz))
            return pos, sz, pos + sstart, count, offsets, flags
        pos += sz
    raise ValueError('no string pool')


def read_string(data, base, off, utf8):
    p = base + off
    if utf8:
        # u8 utf16len, u8 utf8len, bytes, 0
        n = data[p]; p += 1
        n2 = data[p]; p += 1
        return data[p:p + n2].decode('utf-8', 'replace'), p + n2 + 1
    else:
        n = struct.unpack_from('<H', data, p)[0]
        p += 2
        return data[p:p + n * 2].decode('utf-16-le', 'replace'), p + n * 2 + 2


def write_string(raw_bytes, utf8):
    if utf8:
        n = len(raw_bytes)
        return bytes([n, n]) + raw_bytes + b'\x00'
    n = len(raw_bytes) // 2
    return struct.pack('<H', n) + raw_bytes + b'\x00\x00'


def main():
    if len(sys.argv) < 4:
        print(__doc__)
        return 1
    path = sys.argv[1]
    pairs = []
    for i in range(2, len(sys.argv) - 1, 2):
        pairs.append((sys.argv[i], sys.argv[i + 1]))

    data = bytearray(open(path, 'rb').read())
    start, size, sbase, count, offsets, flags = find_string_pool(bytes(data))
    utf8 = bool(flags & 0x100)
    print('StringPool: start=%d size=%d count=%d utf8=%s' % (start, size, count, utf8))

    # 读出所有字符串，找出要改的
    changed = False
    for idx in range(count):
        s, _ = read_string(bytes(data), sbase, offsets[idx], utf8)
        for old, new in pairs:
            if s == old:
                print('  替换 #%d: %r -> %r' % (idx, old, new))
                changed = True
            elif s.startswith(old + '.') or s.startswith(old + ':'):
                # 形如 com.battstat.battstat.MainActivity 不动（那是类名）
                pass

    if not changed:
        print('没有需要替换的字符串（包名可能已经是目标值）')
        return 0

    # 做法：整块重写 string pool
    # 1) 读全部字符串
    strings = []
    for idx in range(count):
        s, _ = read_string(bytes(data), sbase, offsets[idx], utf8)
        strings.append(s)

    # 2) 应用替换
    for i, s in enumerate(strings):
        for old, new in pairs:
            if s == old:
                strings[i] = new

    # 3) 重新计算数据区
    body = bytearray()
    new_offsets = []
    for s in strings:
        new_offsets.append(len(body))
        raw = s.encode('utf-8' if utf8 else 'utf-16-le')
        body += write_string(raw, utf8)

    while len(body) % 4:
        body += b'\x00'

    # 4) 组装新 pool
    hsz = 28
    new_size = hsz + 4 * count + len(body)
    pool = bytearray()
    pool += struct.pack('<HHI', 0x0001, hsz, new_size)
    pool += struct.pack('<IIIII', count, 0, flags, hsz + 4 * count, 0)
    for o in new_offsets:
        pool += struct.pack('<I', o)
    pool += body

    # 5) 替换原文
    new_data = bytearray()
    new_data += data[:start]
    new_data += pool
    new_data += data[start + size:]

    # 6) 更新文件总长
    struct.pack_into('<I', new_data, 4, len(new_data))

    open(path, 'wb').write(bytes(new_data))
    print('已写回，新大小 %d 字节' % len(new_data))
    return 0


if __name__ == '__main__':
    sys.exit(main())