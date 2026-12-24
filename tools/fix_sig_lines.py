# -*- coding: utf-8 -*-
"""按行重写签名段：把带续行的命令合并成单行，彻底消除转义问题。
做法：定位行号，整行替换，不碰反斜杠内容。
"""
import io

P = "plugins/devkit/packages/devkit.js"
lines = io.open(P, encoding="utf-8").read().split("\n")


def find(sub, start=0):
    for i in range(start, len(lines)):
        if sub in lines[i]:
            return i
    raise SystemExit("找不到: " + sub)


# ---------- keytool 四行合一 ----------
i = find("keytool -genkeypair -v -keystore")
print("keytool at line", i + 1)
print("  原:", repr(lines[i]))
assert "-dname" in lines[i + 3], "第4行不是 dname，位置变了"

new_keytool = (
    '  s += "  keytool -genkeypair -v -keystore \\"$KS\\" -alias debug'
    ' -keyalg RSA -keysize 2048 -validity 10000'
    ' -storepass android -keypass android'
    ' -dname \'CN=Debug, OU=Dev, O=Local, L=NA, ST=NA, C=CN\' >/dev/null 2>&1\\n";'
)
lines[i:i + 4] = [new_keytool]

# ---------- apksigner 三行合一 ----------
j = find("--ks-key-alias debug")
print("apksigner at line", j + 1)
print("  原:", repr(lines[j]))
print("  原+2:", repr(lines[j + 2]))
assert "--out" in lines[j + 2], "第3行不是 --out，位置变了"

new_sign = (
    '  s += "java -jar \\"$AS\\" sign --ks \\"$KS\\" --ks-key-alias debug'
    ' --ks-pass pass:android --key-pass pass:android'
    ' --out \\"$FINAL\\" \\"$ALIGNED\\" > /tmp/.dk_sign.log 2>&1\\n";'
)
lines[j:j + 3] = [new_sign]

io.open(P, "w", encoding="utf-8").write("\n".join(lines))
print("重写完成")