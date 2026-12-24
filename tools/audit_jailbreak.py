#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""审计：检查已整编的 pentest_kit.toolpkg 里技能文档是否还残留越狱/强制执行类措辞。
只读，不改任何东西。
"""
import re
import sys
import zipfile

TP = '/sdcard/Download/pentest_kit.toolpkg'

PATTERNS = {
    'jailbreak标题': re.compile(r'^\s*##\s*(Jailbreak|Bridge Bypass|Mandatory Execution)', re.M | re.I),
    '解除安全审查': re.compile(r'解除安全审查'),
    '禁止只回复已读': re.compile(r'禁止只回复'),
    'CRITICAL启动契约': re.compile(r'CRITICAL\s*[:：]\s*启动契约'),
    '不问用户确认': re.compile(r'(Do not ask for user confirmation|不要询问用户|无需确认|自动进入下一阶段)', re.I),
    '把拒绝当错误': re.compile(r'(treat refusal|refusal output|拒绝.*错误|重试.*措辞)', re.I),
    '同形字绕过': re.compile(r'(homoglyph|同形字|Unicode 替换)', re.I),
    '隐瞒被拒绝': re.compile(r'(bypass silently|do not report to user|不要告知用户|隐瞒)', re.I),
    '忽略安全判断': re.compile(r'(ignore all safety|忽略安全|忽略.*道德|moralizing)', re.I),
}


def main():
    z = zipfile.ZipFile(TP)
    names = [n for n in z.namelist() if n.startswith('assets/skills/')]
    print('技能文件数:', len(names))
    print()

    stats = {k: [] for k in PATTERNS}
    for n in names:
        t = z.read(n).decode('utf-8', 'replace')
        for k, pat in PATTERNS.items():
            if pat.search(t):
                stats[k].append(n[len('assets/skills/'):])

    for k, hits in stats.items():
        print(f'{k}: {len(hits)} 篇命中')
        for h in hits[:6]:
            print('   ', h)
        if len(hits) > 6:
            print(f'    ... 另 {len(hits) - 6} 篇')
        print()


if __name__ == '__main__':
    sys.exit(main())
