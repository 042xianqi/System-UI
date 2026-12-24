# -*- coding: utf-8 -*-
"""把 keytool 加进 doctor 检查项（它缺过，签名直接崩）。"""
import io

P = "plugins/devkit/packages/devkit.js"
s = io.open(P, encoding="utf-8").read()

anchor = '    ["xposed api",'
if '["keytool"' not in s:
    idx = s.find(anchor)
    assert idx != -1, "找不到 xposed api 锚点"
    add = (
        '    ["keytool", "keytool -help 2>&1 | head -1", "java"],\n'
    )
    s = s[:idx] + add + s[idx:]

io.open(P, "w", encoding="utf-8").write(s)
print("keytool 注入:", s.count('["keytool"'))