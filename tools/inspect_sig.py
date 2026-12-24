# -*- coding: utf-8 -*-
"""修签名段：JS 字符串里的换行续行反斜杠写多了，生成 sh 时变成字面 \ 被当成参数。
改法：把所有带续行的命令合并成单行，彻底不依赖续行。
"""
import io

P = "plugins/devkit/packages/devkit.js"
s = io.open(P, encoding="utf-8").read()

# 打印实际字节，确认反斜杠数量
start = s.find("-alias debug")
print("RAW:", repr(s[start - 120:start + 400]))

io.open("/tmp/dk_sig_raw.txt", "w", encoding="utf-8").write(s[start - 200:start + 900])
print("saved /tmp/dk_sig_raw.txt")