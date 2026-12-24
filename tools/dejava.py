#!/usr/bin/env python3
"""把 java 文件里的 Deobfuscator.getString(key) 调用替换成明文，输出可读版本。

用法：python3 dejava.py <java文件> [输出文件]
"""
import sys
import os
import re

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import lsparanoid_deobf as L

BASE = os.path.dirname(os.path.abspath(__file__))
DEC = os.path.normpath(os.path.join(BASE, '..', 'research', 'flux_dec', 'dec'))
CH = DEC + '/smali_classes2/org/lsposed/lsparanoid/Deobfuscator$Flux_Decor$app.smali'

CALL = re.compile(r'Deobfuscator\$Flux_Decor\$app\.getString\(\s*(-?\d+)L?\s*\)')


def main():
    src_path = sys.argv[1]
    out_path = sys.argv[2] if len(sys.argv) > 2 else src_path.replace('.java', '.plain.java')
    chunks = L.load_chunks(CH)
    cache = {}

    src = open(src_path, encoding='utf-8', errors='surrogatepass').read()

    def repl(m):
        key = int(m.group(1))
        if key not in cache:
            try:
                cache[key] = L.deobfuscate(key, chunks)
            except Exception:
                cache[key] = None
        v = cache[key]
        if v is None:
            return m.group(0)
        # 转成 Java 字符串字面量
        esc = (v.replace('\\', '\\\\').replace('"', '\\"')
                .replace('\n', '\\n').replace('\r', '\\r').replace('\t', '\\t'))
        return '"%s"' % esc

    out = CALL.sub(repl, src)
    n = len(CALL.findall(src))
    open(out_path, 'w', encoding='utf-8', errors='surrogatepass').write(out)
    print('替换 %d 处 -> %s' % (n, out_path))


if __name__ == '__main__':
    main()