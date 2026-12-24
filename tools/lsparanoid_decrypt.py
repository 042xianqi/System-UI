#!/usr/bin/env python3
"""lsparanoid 字符串解密器（已验证版）。

算法来源：org.lsposed.lsparanoid 的公开实现，按 smali 字节码逐条翻译。
  smali_classes2/org/lsposed/lsparanoid/DeobfuscatorHelper.smali
  smali_classes2/org/lsposed/lsparanoid/RandomHelper.smali

用法：
    python3 lsparanoid_decrypt.py <Deobfuscator.smali> <目标.smali>...

关键数值（都已核对补码，写错一个就全解不出来）：
    -0x34db2f5a3773ca4d 的无符号 64 位 = 0xCB24D0A5C88C35B3
    -0x595b5796873cc26f 的无符号 64 位 = 0xA6A4A86978C33D91

曾经踩过的坑（留档）：
1. smali 字符串里的 \\uXXXX 必须先解成真实码点，否则 charAt 取到的是字面字符。
2. seed() 返回值只有 32 位有效（字节码末尾 >>>32），不能当 64 位用。
3. next() 输出由三个 16 位字段拼成：a<<32 | z<<16 | y。
4. 乘法常量写成 0xC4B4... 之类会解出越界索引，必须用上面的正确值。
"""
import re
import sys

M64 = (1 << 64) - 1
M32 = (1 << 32) - 1
M16 = 0xFFFF
CHUNK = 0x1FFF


def t16(x):
    x &= M16
    return x - 0x10000 if x & 0x8000 else x


def rotl(v, n):
    u = v & M32
    return t16(((u << n) | (u >> (32 - n))) & M32)


def rnd_next(state):
    low = t16(state & M16)
    high = t16((state >> 16) & M16)

    a = t16(rotl(t16(low + high), 9) + low)

    x = t16(high ^ low)
    y = t16(rotl(low, 13) ^ x)
    y = t16(y ^ ((x << 5) & M16))
    z = t16(rotl(x, 10))

    return ((a & M16) << 32) | ((z & M16) << 16) | (y & M16)


def rnd_seed(v):
    v &= M64
    v ^= v >> 0x21
    v = (v * 0x62A9D9ED799705F5) & M64
    v ^= v >> 0x1C
    v = (v * 0xCB24D0A5C88C35B3) & M64
    return v >> 0x20


def get_char_at(idx, chunks, state):
    state = rnd_next(state)
    ch = chunks[idx // CHUNK][idx % CHUNK]
    return ((ord(ch) << 32) & M64) ^ state


def deobfuscate(key, chunks):
    key &= M64
    state = rnd_next(rnd_seed(key & M32))

    chunk_base = (state >> 32) & M16
    state = rnd_next(state)
    high_bits = (state >> 16) & 0xFFFF0000

    start = ((key >> 32) ^ chunk_base ^ high_bits) & M32

    v = get_char_at(start, chunks, state)
    length = (v >> 32) & M16
    out = []
    for i in range(length):
        v = get_char_at(start + i + 1, chunks, v)
        out.append(chr((v >> 32) & M16))
    return ''.join(out)


def unescape(s):
    out, i, n = [], 0, len(s)
    while i < n:
        c = s[i]
        if c == '\\' and i + 1 < n:
            e = s[i + 1]
            if e == 'u' and i + 6 <= n:
                try:
                    out.append(chr(int(s[i + 2:i + 6], 16)))
                    i += 6
                    continue
                except ValueError:
                    pass
            m = {'n': '\n', 't': '\t', 'r': '\r', 'b': '\b',
                 'f': '\f', '"': '"', "'": "'", '\\': '\\'}
            if e in m:
                out.append(m[e])
                i += 2
                continue
        out.append(c)
        i += 1
    return ''.join(out)


def load_chunks(path):
    src = open(path, encoding='utf-8', errors='replace').read()
    lits = re.findall(r'const-string[^,]*,\s*"((?:[^"\\]|\\.)*)"', src)
    return [unescape(x) for x in lits]


def collect_keys(paths):
    keys = []
    for p in paths:
        src = open(p, encoding='utf-8', errors='replace').read()
        for m in re.finditer(
                r'const-wide v\d+,\s*(-?)0x([0-9a-fA-F]+)L', src):
            val = int(m.group(2), 16)
            if m.group(1):
                val = (-val) & M64
            keys.append((p, val))
    return keys


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    chunks = load_chunks(sys.argv[1])
    print(f'# chunks: {len(chunks)}', file=sys.stderr)
    if not chunks:
        print('!! 读不到 chunks', file=sys.stderr)
        return 1

    ok = bad = 0
    for path, key in collect_keys(sys.argv[2:]):
        try:
            s = deobfuscate(key, chunks)
        except Exception:
            bad += 1
            continue
        if s and all(ord(c) >= 0x20 or c in '\t\n' for c in s):
            print(f'0x{key:016x}\t{s!r}')
            ok += 1
        else:
            bad += 1
    print(f'# 解出 {ok} 条，丢弃 {bad} 条', file=sys.stderr)
    return 0


if __name__ == '__main__':
    sys.exit(main())