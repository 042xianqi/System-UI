#!/usr/bin/env python3
"""
精确复刻 LSParanoid 解密（逐条对应 smali 指令的 JVM 整数语义）。

对应的源：
  smali_classes2/org/lsposed/lsparanoid/DeobfuscatorHelper.smali
  smali_classes2/org/lsposed/lsparanoid/RandomHelper.smali
  smali_classes2/org/lsposed/lsparanoid/Deobfuscator$Flux_Decor$app.smali

设计原则：每个 Java 类型转换都显式建模，不留"差不多"的近似。
  int_to_short / int_to_long / long_to_int / shl_int / ushr_int ...

用法：
  python3 lsparanoid_deobf.py <chunks.smali> --keys 0x..,0x..   # 指定 key
  python3 lsparanoid_deobf.py <chunks.smali> --scan <file.smali> # 扫文件内全部 key
"""
import re
import sys
import argparse
import json

M32 = 0xFFFFFFFF
M64 = 0xFFFFFFFFFFFFFFFF
CHUNK = 0x1FFF


# ---------- JVM 整数语义 ----------

def i32(x):
    """截为 32 位有符号 int。"""
    x &= M32
    return x - 0x100000000 if x & 0x80000000 else x


def i16(x):
    """int-to-short：取低 16 位并符号扩展。"""
    x &= 0xFFFF
    return x - 0x10000 if x & 0x8000 else x


def i64(x):
    """截为 64 位有符号 long。"""
    x &= M64
    return x - 0x10000000000000000 if x & 0x8000000000000000 else x


def u64(x):
    return x & M64


def int_to_long(v):
    return i64(v)          # Java int -> long 是符号扩展


def long_to_int(v):
    return i32(v)          # 取低 32 位并符号化


def shl_int(v, n):
    return i32(i32(v) << (n & 31))


def ushr_int(v, n):
    return i32((v & M32) >> (n & 31))


def shl_long(v, n):
    return i64(u64(v) << (n & 63))


def ushr_long(v, n):
    return i64(u64(v) >> (n & 63))


# ---------- RandomHelper ----------

def rotl(v, n):
    """RandomHelper.rotl(S,I)S —— shl-int | ushr-int，再 int-to-short。"""
    a = i32(v)
    return i16(shl_int(a, n) | ushr_int(a, 0x20 - n))


def rnd_next(state):
    """RandomHelper.next(J)J"""
    s = u64(state)

    low = i16(s)                      # const-wide/32 0xffff; and-long; long-to-int; int-to-short
    high = i16(ushr_long(s, 0x10))    # ushr-long 16; and-long 0xffff; long-to-int; int-to-short

    a = i16(i16(rotl(i16(low + high), 9) + low))

    x = i16(high ^ low)               # xor-int; int-to-short

    y = i16(rotl(low, 13) ^ x)        # xor-int; int-to-short
    y = i16(y ^ shl_int(x, 5))        # shl-int/lit8 5; xor-int; int-to-short

    z = i16(rotl(x, 10))

    # int-to-long(符号扩展) -> shl-long 16 -> or -> shl-long 16 -> or
    v = int_to_long(z)
    v = v | shl_long(int_to_long(a), 0x10)
    v = shl_long(v, 0x10)
    v = v | int_to_long(y)
    return u64(v)


def rnd_seed(v):
    """RandomHelper.seed(J)J"""
    s = u64(v)
    s = s ^ ushr_long(s, 0x21)
    s = u64(s * 0x62A9D9ED799705F5)
    s = s ^ ushr_long(s, 0x1C)
    s = u64(s * 0xCB24D0A5C88C35B3)   # = -0x34db2f5a3773ca4d 的补码
    return ushr_long(s, 0x20)


# ---------- DeobfuscatorHelper ----------

def get_char_at(idx, chunks, state):
    """
    DeobfuscatorHelper.getCharAt(I[Ljava/lang/String;J)J

    返回 ((charCode << 32) ^ next(state))。
    坑：charCode 必须先 shl-long 32 位再 xor；漏掉移位会让长度字段全错。
    """
    state = rnd_next(state)
    q, r = divmod(idx, CHUNK) if idx >= 0 else divmod_neg(idx, CHUNK)
    if not (0 <= q < len(chunks)):
        raise IndexError(f"chunk 下标越界: {q}")
    if not (0 <= r < len(chunks[q])):
        raise IndexError(f"字符下标越界: {r}")
    ch = ord(chunks[q][r])
    return u64(shl_long(int_to_long(ch), 0x20) ^ state)


def divmod_neg(a, b):
    """div-int / rem-int 的向零截断语义。"""
    q = -((-a) // b)
    return q, a - q * b


def deobfuscate(key, chunks):
    key = u64(key)
    state = rnd_next(rnd_seed(long_to_int(key) & M32))

    # ushr-long 32 / and-long 0xffff —— 结果是无符号 0..0xffff，不能 int-to-short
    v3 = ushr_long(state, 0x20) & 0xFFFF
    state = rnd_next(state)
    # ushr-long 16 / and-long 0xffff0000 —— 同样保持无符号
    v7 = ushr_long(state, 0x10) & 0xFFFF0000

    p = ushr_long(key, 0x20) ^ v3 ^ v7
    start = long_to_int(p)

    v = get_char_at(start, chunks, state)
    length = ushr_long(v, 0x20) & 0xFFFF

    if length < 0 or length > CHUNK * len(chunks):
        raise ValueError(f"长度异常 {length}")

    out = []
    for k in range(length):
        v = get_char_at(i32(start + k + 1), chunks, v)
        out.append(chr(ushr_long(v, 0x20) & 0xFFFF))
    return "".join(out)


# ---------- smali 解析 ----------

_ESC = {'n': '\n', 't': '\t', 'r': '\r', 'b': '\b', 'f': '\f',
        '"': '"', "'": "'", '\\': '\\', '0': '\0'}


def unescape(s):
    out, i, n = [], 0, len(s)
    while i < n:
        c = s[i]
        if c == '\\' and i + 1 < n:
            e = s[i + 1]
            if e == 'u' and i + 6 <= n:
                out.append(chr(int(s[i + 2:i + 6], 16)))
                i += 6
                continue
            if e in _ESC:
                out.append(_ESC[e])
                i += 2
                continue
        out.append(c)
        i += 1
    return ''.join(out)


def load_chunks(path):
    """
    解析 clinit 的 chunks 数组。

    两个坑：
      1) aput-object 的第 3 个操作数是寄存器 v1，不是数组下标；
         真实下标来自前面的 const/4 或 const/16 指令。
      2) 下标 0..7 用 const/4，8 及以上用 const/16；只认 const/4 会丢段。
    """
    lines = open(path, encoding='utf-8', errors='surrogatepass').read().split('\n')
    re_idx = re.compile(r'^\s*const/(?:4|16|high16)\s+v(\d+),\s*(0x[0-9a-fA-F]+|-?\d+)\s*$')
    re_str = re.compile(r'^\s*const-string\s+v(\d+),\s*"(.*)"\s*$')
    re_put = re.compile(r'^\s*aput-object\s+v(\d+),\s*v(\d+),\s*v(\d+)\s*$')

    chunks, idx_pending, str_pending = {}, None, None
    for ln in lines:
        m = re_idx.match(ln)
        if m:
            idx_pending = (m.group(1), int(m.group(2), 0))
            continue
        m = re_str.match(ln)
        if m:
            str_pending = (m.group(1), m.group(2))
            continue
        m = re_put.match(ln)
        if m:
            sreg, _, ireg = m.groups()
            if idx_pending and str_pending and str_pending[0] == sreg and idx_pending[0] == ireg:
                chunks[idx_pending[1]] = unescape(str_pending[1])
            idx_pending = str_pending = None
            continue

    if not chunks:
        raise SystemExit('解析不出 chunks，规则需修正')
    miss = [i for i in range(max(chunks) + 1) if i not in chunks]
    if miss:
        raise SystemExit(f'chunks 缺下标: {miss}')
    return [chunks[k] for k in sorted(chunks)]


def parse_literal(s):
    s = s.strip().rstrip('Ll')
    neg = s.startswith('-')
    if neg:
        s = s[1:]
    v = int(s, 16) if s.lower().startswith('0x') else int(s)
    return u64(-v) if neg else u64(v)


def find_keys(path):
    """收集文件里所有 const-wide 的 64 位常量（候选加密 key）。"""
    src = open(path, encoding='utf-8', errors='surrogatepass').read()
    return [parse_literal(m.group(1))
            for m in re.finditer(r'const-wide(?:/32|/high16)?\s+v\d+,\s*(-?(?:0x)?[0-9a-fA-F]+)L?\b', src)]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('chunks_smali')
    ap.add_argument('--keys', help='逗号分隔的 64 位常量')
    ap.add_argument('--scan', action='store_true', help='把 chunks_smali 换成目标文件')
    ap.add_argument('--target', help='--scan 时的目标 smali')
    ap.add_argument('--json', action='store_true')
    a = ap.parse_args()

    chunks = load_chunks(a.chunks_smali)
    print(f'# chunks={len(chunks)} 总字符={sum(len(c) for c in chunks)}',
          file=sys.stderr, flush=True)

    keys = []
    if a.keys:
        keys = [parse_literal(k) for k in a.keys.split(',') if k.strip()]
    elif a.target:
        keys = find_keys(a.target)

    res = []
    for k in keys:
        try:
            s = deobfuscate(k, chunks)
        except Exception as e:
            res.append((k, f'<失败: {e}>'))
            continue
        res.append((k, s))

    if a.json:
        print(json.dumps([{ 'key': f'0x{k:016x}', 'text': v} for k, v in res],
                         ensure_ascii=False, indent=1))
    else:
        for k, v in res:
            print(f'0x{k:016x}\t{v!r}')


if __name__ == '__main__':
    main()