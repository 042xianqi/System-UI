#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""核对：源 渗透技能.zip 与已整编 pentest_kit.toolpkg 的覆盖差集。只读。

输出四张表：
  A 源 zip 各顶层目录的文件数 / 字节
  B 源 zip 里 .py 与 .md 的分布，哪些已被整编、哪些没有
  C 漏洞技能skill 子树的完整清单分类（scripts/modules/references/payloads/field-journal）
  D 被 SKILL.md 正文引用但整编包里不存在的相对路径
"""
import io
import os
import re
import sys
import zipfile
from collections import Counter, defaultdict

SRC = '/sdcard/Download/压缩包/渗透.zip'
INNER = '渗透/渗透技能.zip'
TP = '/sdcard/Download/pentest_kit.toolpkg'


def load():
    z = zipfile.ZipFile(SRC)
    inner = zipfile.ZipFile(io.BytesIO(z.read(INNER)))
    return inner


def main():
    z = load()
    info = {i.filename: i for i in z.infolist()}
    files = {k: v for k, v in info.items() if not k.endswith('/')}

    print('=' * 70)
    print('A. 源 zip 顶层')
    print('=' * 70)
    top_cnt = Counter()
    top_bytes = Counter()
    for k, v in files.items():
        t = k.split('/')[0]
        top_cnt[t] += 1
        top_bytes[t] += v.file_size
    for t in sorted(top_cnt, key=lambda x: -top_bytes[x]):
        print(f'  {top_cnt[t]:5d} 个 {top_bytes[t]:>10d} B  {t}')

    print()
    print('=' * 70)
    print('B. 整编包覆盖了源里的哪些')
    print('=' * 70)
    tp = zipfile.ZipFile(TP)
    tp_names = set(tp.namelist())
    # 整编包的命名规则（见 PROVENANCE）：领域__子路径__文件名
    tp_flat = {n.split('/')[-1] for n in tp_names}
    src_py = {k for k in files if k.endswith('.py')}
    src_md = {k for k in files if k.endswith('.md')}
    print(f'  源 .py        {len(src_py)}')
    print(f'  整编 scripts  {len([n for n in tp_names if n.startswith("assets/scripts/")])}')
    print(f'  源 .md        {len(src_md)}')
    print(f'  整编 skills   {len([n for n in tp_names if n.startswith("assets/skills/")])}')
    print()

    # 源 md 里哪些在整编包里找不到
    md_not_packed = []
    for k in sorted(src_md):
        base = os.path.basename(k)
        if base == 'SKILL.md':
            # 顶层领域自己的 SKILL.md → 领域__SKILL.md
            domain = k.split('/')[0]
            candidate = domain + '__SKILL.md'
            if candidate not in tp_flat:
                md_not_packed.append(k)
        else:
            # 子目录里的 SKILL.md / references / playbooks 等
            if base not in tp_flat:
                md_not_packed.append(k)
    print(f'  源 .md 未被整编: {len(md_not_packed)} / {len(src_md)}')
    by_top = Counter(k.split('/')[0] for k in md_not_packed)
    for t, c in by_top.most_common():
        print(f'      {c:4d}  {t}')

    print()
    print('=' * 70)
    print('C. 漏洞技能skill 子树分类')
    print('=' * 70)
    sub = [k for k in files if k.startswith('漏洞技能skill/')]
    grp = defaultdict(list)
    for k in sub:
        parts = k.split('/')
        g = parts[1] if len(parts) > 1 else '(root)'
        grp[g].append(k)
    for g in sorted(grp, key=lambda x: -len(grp[x])):
        b = sum(files[k].file_size for k in grp[g])
        print(f'  {len(grp[g]):5d} 个 {b:>9d} B  {g}')
    print()
    print('  references 细分:')
    ref = [k for k in sub if k.startswith('漏洞技能skill/references/')]
    rc = Counter(k.split('/')[2] if len(k.split('/')) > 2 else '(root)' for k in ref)
    for g, c in rc.most_common():
        print(f'      {c:5d}  {g}')

    print()
    print('=' * 70)
    print('D. 整编包里被引用的路径是否存在（SKILL.md 里的反引号路径）')
    print('=' * 70)
    path_re = re.compile(r'`([A-Za-z0-9_./\-\u4e00-\u9fff]+\.(?:md|py|json|yaml|yml|txt))`')
    refs = Counter()
    for n in tp_names:
        if not n.startswith('assets/skills/'):
            continue
        t = tp.read(n).decode('utf-8', 'replace')
        for m in path_re.finditer(t):
            refs[m.group(1)] += 1
    print(f'  SKILL.md 里出现的文件路径引用: {len(refs)} 种')
    for p, c in refs.most_common(25):
        print(f'      x{c:3d}  {p}')
    return 0


if __name__ == '__main__':
    sys.exit(main())