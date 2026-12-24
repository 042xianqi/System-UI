#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把 shell 侧那句带尖括号的报错改成不含 < > 的纯文本。

原因：`echo "...<工作区名>..."` 里的 < > 被 sh 当成重定向，
实测报 `sh: can't open 工作区名: no such file`，把真正的错误盖掉了。
"""
import io
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

BAD = re.compile(r"'  \[ -n \"\$(\w+)\" \] \|\| \{ echo \"ERR:未指定 workspace[^\n]*\n")

GOOD = (
    "'  [ -n \"$\\1\" ] || { echo 'ERR:missing workspace param. "
    "Pass workspace as the workspace folder name, e.g. workspace=状态栏功能'; exit 9; }',\n"
)


def main():
    for rel in ['plugins/apk_toolbox/packages/apk.js',
                'plugins/reverse_toolkit/packages/reverse.js',
                'plugins/android_build/packages/build.js']:
        p = os.path.join(ROOT, rel)
        with io.open(p, encoding='utf-8') as f:
            s = f.read()
        n = len(BAD.findall(s))
        if n:
            s = BAD.sub(GOOD, s)
            with io.open(p, 'w', encoding='utf-8') as f:
                f.write(s)
            print('  fixed %d 处 %s' % (n, rel))
        else:
            print('  skip', rel)
    return 0


if __name__ == '__main__':
    sys.exit(main())