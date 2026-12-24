# -*- coding: utf-8 -*-
"""修 devkit.js 两处 bug：
1) JS 字符串里写了 "${OPERIT_ANDROID_WORKSPACE_ROOT:-...}"，不会插值，变成字面量。
   改成真正的物理路径常量 DEFAULT_ROOT + 工作区名。
2) javac 阶段误写成 `java -source 17 ...`，java 不认识 -source，直接 JVM 报错。
   改成 `javac`。
"""
import io

P = "plugins/devkit/packages/devkit.js"
IDENT = "identity-1795840495501-62eac769"
PHYS = "/data/user/0/app.operit.yang/files/workspaces/identities/" + IDENT

s = io.open(P, encoding="utf-8").read()
orig = s

# ---------- 1) 插入 DEFAULT_ROOT 与 wsRoot ----------
anchor = 'var DEFAULT_TC = "'
if "function wsRoot(" not in s:
    idx = s.find(anchor)
    assert idx != -1, "找不到 DEFAULT_TC 锚点"
    helper = (
        'var DEFAULT_ROOT = "' + PHYS + '";\n'
        '\n'
        '// 工作区物理根。为什么不用 ${VAR}：那是 bash 语法，写进 JS 字符串只会得到字面量，\n'
        '// 实测产物被塞到 /root/${OPERIT_ANDROID_WORKSPACE_ROOT:-...}/... 这种鬼路径里。\n'
        'function wsRoot(ws) {\n'
        '  var wn = wsName(ws);\n'
        '  if (!wn) return "";\n'
        '  return DEFAULT_ROOT + "/" + wn;\n'
        '}\n'
        '\n'
    )
    s = s[:idx] + helper + s[idx:]

# ---------- 2) 替换所有字面量拼接 ----------
lit = '\\"${OPERIT_ANDROID_WORKSPACE_ROOT:-' + PHYS + '}/\\" + wn + \\"/_out/devkit\\"'
lit2 = '\\"${OPERIT_ANDROID_WORKSPACE_ROOT:-' + PHYS + '}/\\" + ws + \\"/_out/devkit\\"'

n1 = s.count(lit)
n2 = s.count(lit2)

# 源码里是普通 JS（不是 shell），所以实际形态没有反斜杠转义
raw1 = '"${OPERIT_ANDROID_WORKSPACE_ROOT:-' + PHYS + '}/" + wn + "/_out/devkit"'
raw2 = '"${OPERIT_ANDROID_WORKSPACE_ROOT:-' + PHYS + '}/" + ws + "/_out/devkit"'

c1 = s.count(raw1)
c2 = s.count(raw2)

s = s.replace(raw1, 'wsRoot(wn) + "/_out/devkit"')
s = s.replace(raw2, 'wsRoot(ws) + "/_out/devkit"')

# ---------- 3) javac 误写成 java ----------
bad_java = 'xargs -0 -r java -source 17 -target 17'
good_javac = 'xargs -0 -r javac -source 17 -target 17'
c3 = s.count(bad_java)
s = s.replace(bad_java, good_javac)

io.open(P, "w", encoding="utf-8").write(s)

print("DEFAULT_ROOT 注入:", "OK" if "function wsRoot(" in s else "FAIL")
print("raw1 替换:", c1, " raw2 替换:", c2)
print("javac 修正:", c3)
print("残留字面量:", s.count("OPERIT_ANDROID_WORKSPACE_ROOT:-"))
