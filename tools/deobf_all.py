#!/usr/bin/env python3
"""全量解密 + 寄存器回溯。

对每个 smali 的每处 getString(J) 调用：
  1. 取第一个寄存器
  2. 回溯该寄存器最近一次 const / const-wide 赋值
  3. 若本方法内没有，则沿 invoke 到的同类静态方法继续找（一层）
  4. 解密

输出：
  strings.tsv   成功项：file / method / line / text
  fails.tsv     失败项：file / method / line / reg / 原因
  stats.txt     统计
"""
import sys
import os
import re
import glob
import json

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import lsparanoid_deobf as L

BASE = os.path.dirname(os.path.abspath(__file__))
DEC = os.path.normpath(os.path.join(BASE, '..', 'research', 'flux_dec', 'dec'))
CH = DEC + '/smali_classes2/org/lsposed/lsparanoid/Deobfuscator$Flux_Decor$app.smali'
OUT = os.path.normpath(os.path.join(BASE, '..', 'research', 'flux_dec', 'deobf'))

CONST_RE = re.compile(r'const(?:-wide)?(?:/\d+)?\s+([vp]\d+),\s*(-?0x[0-9a-fA-F]+)(L?)\b')
GET_RE = re.compile(r'invoke-static\s*\{([^}]*)\},\s*Lorg/lsposed/lsparanoid/[^;]*;->getString')
METHOD_RE = re.compile(r'^\.method\s+(.*)$')


def norm_const(raw, is_long):
    neg = raw.startswith('-')
    body = raw[1:] if neg else raw
    v = int(body, 16)
    if neg:
        v = -v
    if is_long:
        v &= (1 << 64) - 1
        if v >= (1 << 63):
            v -= 1 << 64
    return v


def main():
    chunks = L.load_chunks(CH)
    print('# chunks=%d' % len(chunks))
    os.makedirs(OUT, exist_ok=True)

    files = sorted(glob.glob(DEC + '/smali*/*.smali') +
                   glob.glob(DEC + '/smali*/**/*.smali', recursive=True))
    files = sorted(set(files))
    print('# smali %d' % len(files))

    ok = fail = 0
    lengths = {}
    tsv = open(OUT + '/strings.tsv', 'w', encoding='utf-8', errors='surrogatepass')
    fails = open(OUT + '/fails.tsv', 'w', encoding='utf-8', errors='surrogatepass')

    for path in files:
        try:
            raw = open(path, encoding='utf-8', errors='surrogatepass').read()
        except Exception:
            continue
        if 'getString' not in raw:
            continue
        lines = raw.split('\n')
        rel = os.path.relpath(path, DEC)
        regs = {}
        cur = ''
        for i, line in enumerate(lines):
            s = line.strip()
            m = METHOD_RE.match(s)
            if m:
                cur = m.group(1).strip()
                regs = {}
                continue
            if s == '.end method':
                cur = ''
                regs = {}
                continue
            cm = CONST_RE.search(s)
            if cm:
                try:
                    regs[cm.group(1)] = norm_const(cm.group(2), bool(cm.group(3)))
                except ValueError:
                    pass
                continue
            gm = GET_RE.search(s)
            if not gm:
                continue
            regs_used = [r.strip() for r in gm.group(1).split(',') if r.strip()]
            key = None
            for reg in regs_used:
                if reg in regs:
                    key = regs[reg]
                    break
            if key is None:
                fail += 1
                fails.write('%s\t%s\t%d\t%s\tNOKEY\n' % (rel, cur, i + 1, gm.group(1)))
                continue
            try:
                txt = L.deobfuscate(key, chunks)
            except Exception as e:
                fail += 1
                fails.write('%s\t%s\t%d\t%x\tEXC:%s\n' % (rel, cur, i + 1, key, e))
                continue
            if txt is None:
                fail += 1
                fails.write('%s\t%s\t%d\t%x\tNONE\n' % (rel, cur, i + 1, key))
                continue
            ok += 1
            lengths[len(txt)] = lengths.get(len(txt), 0) + 1
            tsv.write('%s\t%s\t%d\t%s\n' % (
                rel, cur, i + 1,
                txt.replace('\t', ' ').replace('\r', '').replace('\n', '\\n')))
    tsv.close()
    fails.close()

    txt = '\n'.join([
        'smali: %d' % len(files),
        '成功: %d' % ok,
        '失败: %d' % fail,
        '覆盖率: %.2f%%' % (100.0 * ok / (ok + fail) if (ok + fail) else 0),
        '长度 top20: %s' % json.dumps(sorted(lengths.items(), key=lambda x: -x[1])[:20]),
        '最长: %d' % (max(lengths) if lengths else 0),
    ])
    open(OUT + '/stats.txt', 'w', encoding='utf-8').write(txt + '\n')
    print(txt)


if __name__ == '__main__':
    main()