#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""给 apk.js / reverse.js 注入 workspace 参数解析。"""
import io
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

HELPER = """
// 工作区名解析：接受 "/operitapp/workspaces/状态栏功能"、"状态栏功能" 等写法，一律取最后一段。
// AI 每次对话都知道自己在哪（对话开头的 workspace_attachment），传给插件即可，插件不探测。
function wsName(ws) {
  if (!ws) return "";
  var s = String(ws).replace(/\\\\/g, "/").replace(/\\/+$/, "");
  var parts = s.split("/");
  return parts[parts.length - 1] || "";
}
"""

JOBS = [
    ('plugins/apk_toolbox/packages/apk.js', 'apk'),
    ('plugins/reverse_toolkit/packages/reverse.js', 'reverse'),
]

OLD_RE = re.compile(r"    '\[ -z \"\$WORK\" \] && WORK=\"[^\n]*\n")


def build_new(sub):
    lines = [
        "    // 落点由调用方传 workspace 决定（AI 知道自己在哪个工作区）",
        "    'if [ -z \"$WORK\" ]; then',",
        "    '  WN=' + q(wsName(params && params.workspace)),",
        "    '  [ -n \"$WN\" ] || { echo \"ERR:未指定 workspace，传 workspace=\\\\\"/operitapp/workspaces/<工作区名>\\\\\"\"; exit 9; }',",
        "    '  WORK=\"${OPERIT_ANDROID_WORKSPACE_ROOT:-/data/user/0/app.operit.yang/files/workspaces/identities/identity-1795840495501-62eac769}/$WN/_out/" + sub + "\"',",
        "    '  mkdir -p \"$WORK\" || { echo \"ERR:无法创建 $WORK\"; exit 9; }',",
        "    'fi',",
        "",
    ]
    return "\n".join(lines)


def main():
    for rel, sub in JOBS:
        p = os.path.join(ROOT, rel)
        with io.open(p, encoding='utf-8') as f:
            s = f.read()

        if 'function wsName(' not in s:
            m = re.search(r'\nfunction q\(s\) \{.*?\n\}\n', s, re.S)
            if not m:
                print('  ! q() 锚点找不到', rel)
                continue
            s = s[:m.end()] + HELPER + s[m.end():]
            print('  + wsName', rel)

        n = len(OLD_RE.findall(s))
        if n:
            s = OLD_RE.sub(build_new(sub), s)
            print('  + 落点替换 %d 处' % n, rel)
        else:
            print('  = 无旧写法', rel)

        with io.open(p, 'w', encoding='utf-8') as f:
            f.write(s)
    return 0


if __name__ == '__main__':
    sys.exit(main())
