#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把四个插件的默认输出从 /sdcard/Download 改成工作区内 _out/。

设计原则（用户要求：所有东西都在工作区完成）：
    1. 输出根 = 当前工作区的 _out/，用 shell 侧 $PWD 自动解析，不硬编码。
    2. Download 只保留跨工作区共享的只读依赖（工具链 jar）。
    3. 写之前做探针，写不了就报错，不许静默成功。

为什么用 $PWD 而不是硬编码：
    宿主给 hiddenExec 的 cwd 就是当前工作区（实测 PWD=.../状态栏功能）。
    硬编码路径换个工作区就失效；用 $PWD 自动跟着走。

为什么不用 /operitapp：
    实测 hiddenExec 里 /operitapp 不是 VFS 映射目录，
    mkdir -p 会"成功"但文件凭空消失，还返回 success —— 静默失败。
"""
import io
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)

# 每个插件要改的键：文件 -> (旧值正则, 新值模板)
JOBS = [
    # android_build
    ('plugins/android_build/packages/build.js',
     r'outDir: "/sdcard/Download/[^"]*"',
     'outDir: ""   // 空=运行时用 $PWD/_out/build'),
    ('plugins/android_build/main.js',
     r'outDir: "/sdcard/Download/[^"]*"',
     'outDir: ""   // 空=运行时用 $PWD/_out/build'),
    # apk_toolbox
    ('plugins/apk_toolbox/packages/apk.js',
     r'workDir: "/sdcard/Download/[^"]*"',
     'workDir: ""   // 空=运行时用 $PWD/_out/apk'),
    ('plugins/apk_toolbox/main.js',
     r'workDir: "/sdcard/Download/[^"]*"',
     'workDir: ""   // 空=运行时用 $PWD/_out/apk'),
    # reverse_toolkit
    ('plugins/reverse_toolkit/packages/reverse.js',
     r'workDir: "/sdcard/Download/[^"]*"',
     'workDir: ""   // 空=运行时用 $PWD/_out/reverse'),
    ('plugins/reverse_toolkit/main.js',
     r'workDir: "/sdcard/Download/[^"]*"',
     'workDir: ""   // 空=运行时用 $PWD/_out/reverse'),
    # pentest_kit
    ('plugins/pentest_kit/packages/pentest.js',
     r'workDir: "/sdcard/Download/[^"]*"',
     'workDir: ""   // 空=运行时用 $PWD/_out/pentest'),
    ('plugins/pentest_kit/main.js',
     r'workDir: "/sdcard/Download/[^"]*"',
     'workDir: ""   // 空=运行时用 $PWD/_out/pentest'),
]

# 在脚本里解析 workdir 的 shell 片段（插到脚本数组开头）
SHELL_RESOLVE = r"""    // 输出根默认落当前工作区 _out/<插件名>，用 $PWD 自动跟随工作区切换。
    // 为什么不硬编码：换个工作区就失效；为什么不用 /operitapp：实测那里写不进去还会静默成功。
    'if [ -z "$WORK" ]; then WORK="$PWD/_out/%(sub)s"; fi',
"""


def patch_file(path, pat, repl, sub):
    with io.open(path, encoding='utf-8') as f:
        s = f.read()
    n = len(re.findall(pat, s))
    if n == 0:
        print('  SKIP %-52s 无匹配' % os.path.basename(path))
        return False
    s2 = re.sub(pat, repl, s)
    with io.open(path, 'w', encoding='utf-8') as f:
        f.write(s2)
    print('  OK   %-52s 替换 %d 处' % (os.path.basename(path), n))
    return True


def main():
    print('=== 步骤 1：默认值改空，运行时由 $PWD 解析 ===')
    for rel, pat, repl in JOBS:
        p = os.path.join(ROOT, rel)
        if not os.path.isfile(p):
            print('  MISS', rel)
            continue
        sub = rel.split('/')[1].replace('android_build', 'build').replace('_toolbox', '').replace('_toolkit', '').replace('_kit', '')
        sub = {'build': 'build', 'apk': 'apk', 'reverse': 'reverse', 'pentest': 'pentest'}.get(sub, sub)
        patch_file(p, pat, repl, sub)
    return 0


if __name__ == '__main__':
    sys.exit(main())
