#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把四个插件的输出落点改成「由调用方显式传工作区」。

设计（按用户 2026-11-29 的决定）：
    AI 每次对话都知道自己在哪个工作区（对话开头的 workspace_attachment 就是），
    所以不需要插件去探测。AI 把工作区路径/名字传进来，插件照着落盘。

参数名统一为 workspace，接受三种写法：
    /operitapp/workspaces/状态栏功能      ← VFS 绝对路径（推荐）
    operitapp/workspaces/状态栏功能
    状态栏功能                            ← 裸名字

插件一律解析成最后一段作为工作区名，再拼：
    ${OPERIT_ANDROID_WORKSPACE_ROOT}/<工作区名>/_out/<插件名>

实测依据：
    hiddenExec 里 OPERIT_ANDROID_WORKSPACE_ROOT 指向 identities 层，
    实测写入 .../identity-xxx/状态栏功能/_out/build 成功（8529 B APK）。

不传 workspace 时：明确报错，不猜、不落默认位置。
"""
import io
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)

# JS 侧：把 workspace 参数规范化成工作区名
JS_RESOLVE = '''

// ---------------------------------------------------------------- 工作区解析
//
// 为什么由调用方传：AI 每次对话都知道自己在哪个工作区（对话开头的
// workspace_attachment 就是），不需要插件去探测。插件里探测不到可靠信号：
//   PWD=/root（不是工作区）
//   HOME=/home/operit（固定家目录）
//   OPERIT_ANDROID_WORKSPACE_ROOT（identities 层，不是具体工作区）
// 所以让 AI 把路径传进来，插件只负责拼。
function wsName(ws) {
  if (!ws) return "";
  var s = String(ws).replace(/\\\\/g, "/").replace(/\\/+$/, "");
  var parts = s.split("/");
  return parts[parts.length - 1] || "";
}
'''

# shell 侧：解析 WORK 并做写权限探针
SH_RESOLVE = """    'if [ -z "$WORK" ]; then echo "ERR:未指定 workspace。调用时传 workspace=\\"/operitapp/workspaces/<工作区名>\\""; exit 9; fi',
    'mkdir -p "$WORK" || { echo "ERR:无法创建 $WORK"; exit 9; }',
    '_probe="$WORK/.wtest.$$"',
    ': > "$_probe" 2>/dev/null || { echo "ERR:$WORK 不可写"; exit 9; }',
    'rm -f "$_probe"',
"""


def patch(path, sub, key):
    with io.open(path, encoding='utf-8') as f:
        s = f.read()

    # 1) 插入 wsName helper（在 q() 函数之后）
    if 'function wsName(' not in s:
        m = re.search(r'\nfunction q\(s\) \{[^}]*\}\n', s)
        if not m:
            m = re.search(r'\nfunction q\(s\) \{.*?\n\}\n', s, re.S)
        if m:
            s = s[:m.end()] + JS_RESOLVE + s[m.end():]
            print('  + wsName helper')
        else:
            print('  ! 找不到 q() 锚点，跳过 helper')
    else:
        print('  = wsName 已存在')

    # 2) 默认值留空（已经是空的了，只确认）
    s = re.sub(r'(%s):\s*"[^"]*"' % key, '%s: ""' % key, s)

    # 3) 在把 cfg 写进脚本的地方，追加 workspace 解析
    #    找形如 'WORK=' + q(cfg.workDir) 或 'DEFAULT_OUT=' + q(cfg.outDir)
    var = 'WORK' if key == 'workDir' else 'DEFAULT_OUT'
    anchor = "'%s=' + q(cfg.%s)," % (var, key)
    if anchor in s:
        if 'ERR:未指定 workspace' in s:
            print('  = shell 解析已存在')
        else:
            repl = anchor + "\n    'WORKBASE=' + q(wsName(params && params.workspace)),\n"
            s = s.replace(anchor, repl, 1)
            print('  + 注入 WORKBASE')
    else:
        print('  ! 找不到 %s 锚点' % anchor)

    with io.open(path, 'w', encoding='utf-8') as f:
        f.write(s)


def main():
    jobs = [
        ('plugins/android_build/packages/build.js', 'build', 'outDir'),
        ('plugins/apk_toolbox/packages/apk.js', 'apk', 'workDir'),
        ('plugins/reverse_toolkit/packages/reverse.js', 'reverse', 'workDir'),
    ]
    for rel, sub, key in jobs:
        p = os.path.join(ROOT, rel)
        if not os.path.isfile(p):
            print('MISS', rel)
            continue
        print('===', rel)
        patch(p, sub, key)
    return 0


if __name__ == '__main__':
    sys.exit(main())