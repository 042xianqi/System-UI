#!/usr/bin/env python3
"""
把 smali 文件里的 (资源 ID, 解密后字符串) 配对输出为 TSV，带行号证据。

用法：
  python3 map_presets.py <chunks.smali> <file1.smali> [file2.smali ...]

输出列：
  file  line  resId  resName  value
每条记录 = 一个 `sget vX, Ls4/w1;->某字段` 之后、距它最近的 getString(key) 解密结果。
"""
import re
import sys
import os

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import lsparanoid_deobf as L


def parse_public_xml(path):
    """name -> id"""
    out = {}
    src = open(path, encoding='utf-8', errors='replace').read()
    for m in re.finditer(r'<public type="string" name="([^"]+)" id="(0x[0-9a-fA-F]+)"', src):
        out[int(m.group(2), 16)] = m.group(1)
    return out


def parse_w1(path):
    """s4/w1 字段名 -> 资源 id"""
    out = {}
    src = open(path, encoding='utf-8', errors='replace').read()
    for m in re.finditer(r'\.field public static (\w+):I = (0x[0-9a-fA-F]+)', src):
        out[m.group(1)] = int(m.group(2), 16)
    return out


def scan(chunks_path, target, w1, pub):
    chunks = L.load_chunks(chunks_path)
    lines = open(target, encoding='utf-8', errors='surrogatepass').read().split('\n')

    re_sget = re.compile(r'sget\s+v\d+,\s*Ls4/w1;->(\w+):I')
    # 注意：smali 常量的行尾可能有 `# -1.56E-122` 这类注释，不能加 $ 锚定行尾
    re_key = re.compile(r'const-wide\s+v\d+,\s*(-?(?:0x)?[0-9a-fA-F]+)L?(?:\s*#.*)?$')
    re_use = re.compile(r'getString\(J\)')

    rows = []
    pending_res = None
    depth_since_res = 0
    for i, ln in enumerate(lines, 1):
        m = re_sget.search(ln)
        if m:
            pending_res = (m.group(1), w1.get(m.group(1)))
            depth_since_res = 0
            continue
        if pending_res is not None:
            depth_since_res += 1
            # 同一个 getString 调用内：key 之后紧跟 getString，
            # 中间不能冒出别的 const-wide；否则说明命中的是 Kotlin 参数名断言。
            m = re_key.search(ln)
            if m:
                nxt = '\n'.join(lines[i:i + 4])
                if re_use.search(nxt):
                    key = L.parse_literal(m.group(1))
                    try:
                        val = L.deobfuscate(key, chunks)
                    except Exception as e:
                        val = f'<fail {e}>'
                    rid = pending_res[1]
                    rows.append((target, i, rid, pub.get(rid, '?'), val))
                pending_res = None
                continue
            # 距离过远则放弃配对，宁可漏也不猜
            if depth_since_res > 8 or re.match(r'^\s*(new-instance|invoke-direct)', ln):
                pending_res = None
    return rows


def sanitize(s):
    """
    把孤立代理项修成合法 UTF-8。

    出现原因：DSL 里有 emoji（例如「表情气泡」预设），解密按 16 位 char 逐个取出，
    代理对会被拆成两个孤立的 \\ud83e / \\udd23。这里重新拼成真实码点，
    拼不上时用 U+FFFD 占位而不是丢弃——丢字符会让参数错位。
    """
    out = []
    i = 0
    n = len(s)
    while i < n:
        c = s[i]
        o = ord(c)
        if 0xD800 <= o <= 0xDBFF and i + 1 < n and 0xDC00 <= ord(s[i + 1]) <= 0xDFFF:
            hi, lo = o, ord(s[i + 1])
            out.append(chr(0x10000 + ((hi - 0xD800) << 10) + (lo - 0xDC00)))
            i += 2
            continue
        if 0xD800 <= o <= 0xDFFF:
            out.append('\ufffd')
            i += 1
            continue
        out.append(c)
        i += 1
    return ''.join(out)


def main():
    chunks_path = sys.argv[1]
    pub = parse_public_xml('/sdcard/Download/_flux/decoded/res/values/public.xml')
    w1 = parse_w1('/sdcard/Download/_flux/decoded/smali/s4/w1.smali')

    print('file\tline\tresId\tresName\tvalue')
    for t in sys.argv[2:]:
        for f, ln, rid, name, val in scan(chunks_path, t, w1, pub):
            val = sanitize(val).replace('\t', '\\t').replace('\n', '\\n')
            print(f'{f}\t{ln}\t0x{rid:08x}\t{name}\t{val}')


if __name__ == '__main__':
    main()