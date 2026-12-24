#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
在二进制 AXML（AndroidManifest.xml）里替换字符串，支持**变长替换**。

原理（这是关键，决定了能不能随便改长度）：
  AXML 的节点引用字符串用的是 **StringPool 的索引**，不是字节偏移。
  ResourceMap 的条目数等于字符串数，也不变。
  所以只要「替换内容 + 重建 StringPool + 更新顶层 size」，
  后面所有 chunk 可以原样保留，不需要逐字节调整。

用法：
    python3 axml_repkg.py <in.xml> <out.xml> <old> <new> [<old2> <new2> ...]

示例（换包名）：
    python3 axml_repkg.py in.xml out.xml \\
        com.battstat.battstat com.kaiyang.ui \\
        com.battstat.battstat.MainActivity com.kaiyang.ui.MainActivity

为什么不用 aapt/aapt2：
  本机 aapt 是 x86-64 ELF（跑不了），aapt2 缺 libaapt2.so.0。
  而 apktool 回编译会重排资源表，风险比这种"只动字符串池"高得多。
"""
import struct
import sys

RES_XML_TYPE = 0x0003
RES_STRING_POOL_TYPE = 0x0001

# StringPool flags
FLAG_UTF8 = 0x0100
FLAG_SORTED = 0x0001


def _read_len8(data, p):
    """UTF-8 池里的长度字段：1 字节，或 2 字节（高位标志）。"""
    n = data[p]
    if n & 0x80:
        return ((n & 0x7F) << 8) | data[p + 1], p + 2
    return n, p + 1


def _read_len16(data, p):
    """UTF-16 池里的长度字段：1 个 u16，或 2 个 u16（高位标志）。"""
    n = struct.unpack_from('<H', data, p)[0]
    if n & 0x8000:
        lo = struct.unpack_from('<H', data, p + 2)[0]
        return ((n & 0x7FFF) << 16) | lo, p + 4
    return n, p + 2


def parse_string_pool(data, off):
    """解析 StringPool，返回 (header_info, [str, ...])"""
    typ, hsz, size = struct.unpack_from('<HHI', data, off)
    if typ != RES_STRING_POOL_TYPE:
        raise SystemExit('不在 StringPool 上：type=0x%04x' % typ)
    (count, style_count, flags,
     strings_start, styles_start) = struct.unpack_from('<IIIII', data, off + 8)

    is_utf8 = bool(flags & FLAG_UTF8)
    off_base = off + hsz
    str_base = off + strings_start

    out = []
    for i in range(count):
        so = struct.unpack_from('<I', data, off_base + i * 4)[0]
        p = str_base + so
        if is_utf8:
            u16len, p2 = _read_len8(data, p)
            bytelen, p3 = _read_len8(data, p2)
            raw = data[p3:p3 + bytelen]
            s = raw.decode('utf-8', 'surrogatepass')
        else:
            u16len, p2 = _read_len16(data, p)
            raw = data[p2:p2 + u16len * 2]
            s = raw.decode('utf-16-le', 'surrogatepass')
        out.append(s)

    info = {
        'flags': flags,
        'is_utf8': is_utf8,
        'style_count': style_count,
        'styles_start': styles_start,
        'header_size': hsz,
        'orig_size': size,
    }
    return info, out


def _enc_len8(n):
    if n < 0x80:
        return bytes([n])
    return bytes([0x80 | ((n >> 8) & 0x7F), n & 0xFF])


def _enc_len16(n):
    if n < 0x8000:
        return struct.pack('<H', n)
    return struct.pack('<H', 0x8000 | ((n >> 16) & 0x7FFF)) + struct.pack('<H', n & 0xFFFF)


def build_string_pool(strings, flags, style_count=0, styles_blob=b''):
    """按给定字符串列表重建 StringPool，保持原有编码方式。"""
    is_utf8 = bool(flags & 0x100)

    offsets = []
    blob = bytearray()
    for s in strings:
        offsets.append(len(blob))
        if is_utf8:
            b = s.encode('utf-8', 'surrogatepass')
            u16len = len(s.encode('utf-16-le', 'surrogatepass')) // 2
            blob += _enc_len8(u16len)
            blob += _enc_len8(len(b))
            blob += b
            # UTF-8 池每个串以 0 结尾
            blob += b'\x00'
        else:
            b = s.encode('utf-16-le', 'surrogatepass')
            u16len = len(b) // 2
            blob += _enc_len16(u16len)
            blob += b
            blob += b'\x00\x00'

    # 对齐到 4 字节
    while len(blob) % 4:
        blob += b'\x00'

    header_size = 28
    offsets_bytes = b''.join(struct.pack('<I', o) for o in offsets)
    # 没有 style 时，style offsets 区为空
    styles_blob = b''
    strings_start = header_size + len(offsets_bytes) + style_count * 4
    size = strings_start + len(blob)

    head = struct.pack('<HHIIIIII',
                       RES_STRING_POOL_TYPE, header_size, size,
                       len(strings), style_count, flags,
                       strings_start, 0)
    return head + offsets_bytes + blob


def main():
    if len(sys.argv) < 5:
        print(__doc__)
        return 2

    src, dst = sys.argv[1], sys.argv[2]
    pairs = sys.argv[3:]
    if len(pairs) % 2:
        raise SystemExit('替换对必须是 old new 成对出现')

    repl = {}
    for i in range(0, len(pairs), 2):
        repl[pairs[i]] = pairs[i + 1]

    data = open(src, 'rb').read()
    typ, hsz, total = struct.unpack_from('<HHI', data, 0)
    if typ != RES_XML_TYPE:
        raise SystemExit('不是 AXML：type=0x%04x' % typ)

    # 第一个子 chunk 就是 StringPool（紧接顶层头）
    pool_off = hsz
    info, strings = parse_string_pool(data, pool_off)

    print('原 StringPool：%d 个串，%s，size=%d'
          % (len(strings), 'UTF-8' if info['is_utf8'] else 'UTF-16', info['orig_size']))

    hits = 0
    new_strings = []
    for s in strings:
        if s in repl:
            new_strings.append(repl[s])
            print('  替换 %r -> %r' % (s, repl[s]))
            hits += 1
        else:
            new_strings.append(s)

    if hits == 0:
        raise SystemExit('一个都没替换到。检查字符串是否精确匹配（区分大小写）。')

    new_pool = build_string_pool(new_strings, info['flags'])

    # 原池之后的字节（ResourceMap + 所有节点）原样保留
    tail = data[pool_off + info['orig_size']:]

    new_total = hsz + len(new_pool) + len(tail)
    head = struct.pack('<HHI', RES_XML_TYPE, hsz, new_total)

    out = head + new_pool + tail
    open(dst, 'wb').write(out)

    print('替换 %d 处；输出 %s：%d 字节（原 %d 字节，差 %+d）'
          % (hits, dst, len(out), len(data), len(out) - len(data)))
    return 0


if __name__ == '__main__':
    sys.exit(main())