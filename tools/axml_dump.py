#!/usr/bin/env python3
"""AXML 结构检查器：把二进制清单逐块打印出来，用于和真实 APK 对照。

用法: axml_dump.py <file.axml>
"""
import struct
import sys

TYPES = {
    0x0001: 'STRING_POOL',
    0x0003: 'XML',
    0x0100: 'START_NAMESPACE',
    0x0101: 'END_NAMESPACE',
    0x0102: 'START_ELEMENT',
    0x0103: 'END_ELEMENT',
    0x0104: 'CDATA',
    0x0180: 'RESOURCE_MAP',
}


def dump(path):
    d = open(path, 'rb').read()
    print(f'file={path} size={len(d)}')
    if len(d) < 8:
        print('  too short')
        return
    t, hsz, sz = struct.unpack_from('<HHI', d, 0)
    print(f'  root: type=0x{t:04x}({TYPES.get(t,"?")}) headerSize={hsz} size={sz}')
    if sz != len(d):
        print(f'  !! size mismatch: header says {sz}, file is {len(d)}')

    # string pool 在偏移 8
    p_t, p_h, p_sz = struct.unpack_from('<HHI', d, 8)
    cnt, style_cnt, flags, str_start, style_start = struct.unpack_from('<IIIII', d, 8 + 8)
    print(f'  pool: type=0x{p_t:04x} headerSize={p_h} size={p_sz} count={cnt} flags=0x{flags:x}')
    utf8 = bool(flags & 0x100)
    print(f'        encoding={"UTF-8" if utf8 else "UTF-16"} stringsStart={str_start}')

    offs = []
    for i in range(cnt):
        offs.append(struct.unpack_from('<I', d, 8 + p_h + 4 * i)[0])

    def read_str(i):
        base = 8 + str_start + offs[i]
        if utf8:
            # uleb128 字符数 + uleb128 字节数 + bytes + 0
            def uleb(p):
                r = 0; s = 0
                while True:
                    b = d[p]; p += 1
                    r |= (b & 0x7f) << s
                    if not b & 0x80:
                        return r, p
                    s += 7
            _, q = uleb(base)
            n, q = uleb(q)
            return d[q:q + n].decode('utf-8', 'replace')
        else:
            n = struct.unpack_from('<H', d, base)[0]
            return d[base + 2:base + 2 + n * 2].decode('utf-16-le', 'replace')

    print('  strings:')
    for i in range(cnt):
        print(f'    [{i}] {read_str(i)!r}')

    # 遍历后续 chunk
    off = 8 + p_sz
    while off < len(d) - 8:
        t, h, s = struct.unpack_from('<HHI', d, off)
        name = TYPES.get(t, f'0x{t:04x}')
        if t == 0x0180:
            n = (s - h) // 4
            ids = [struct.unpack_from('<I', d, off + h + 4 * i)[0] for i in range(n)]
            print(f'  @{off}: RESOURCE_MAP n={n} ids={[hex(x) for x in ids]}')
        elif t == 0x0102:
            line, comment = struct.unpack_from('<II', d, off + 8)
            p = off + h
            ns, nm = struct.unpack_from('<II', d, p)
            a_start, a_size, a_cnt = struct.unpack_from('<HHH', d, p + 8)
            print(f'  @{off}: START_ELEMENT ns={ns} name=[{nm}]'
                  f'{read_str(nm)!r} attrs={a_cnt} aStart={a_start} aSize={a_size}')
            ap = p + a_start
            for i in range(a_cnt):
                a_ns, a_nm, a_raw = struct.unpack_from('<iii', d, ap)
                a_sz, a_r0, a_ty, a_data = struct.unpack_from('<HBBI', d, ap + 12)
                nm_s = read_str(a_nm) if a_nm >= 0 else '<none>'
                raw_s = read_str(a_raw) if a_raw >= 0 else '<none>'
                if a_ty == 0x03 and 0 <= a_data < cnt:
                    data_s = read_str(a_data)
                else:
                    data_s = hex(a_data)
                print(f'        attr{i} ns={a_ns} name={nm_s!r} raw={raw_s!r}'
                      f' type=0x{a_ty:02x} data={data_s}')
                ap += a_size
        elif t == 0x0103:
            line, comment = struct.unpack_from('<II', d, off + 8)
            p = off + h
            ns, nm = struct.unpack_from('<II', d, p)
            print(f'  @{off}: END_ELEMENT ns={ns} name={read_str(nm)!r}')
        elif t == 0x0100:
            p = off + h
            pre, uri = struct.unpack_from('<II', d, p)
            print(f'  @{off}: START_NAMESPACE prefix={read_str(pre)!r} uri={read_str(uri)!r}')
        elif t == 0x0101:
            p = off + h
            pre, uri = struct.unpack_from('<II', d, p)
            print(f'  @{off}: END_NAMESPACE prefix={read_str(pre)!r}')
        else:
            print(f'  @{off}: {name} headerSize={h} size={s}')
        if s == 0:
            print('  !! zero-size chunk, abort')
            break
        off += s


if __name__ == '__main__':
    dump(sys.argv[1])