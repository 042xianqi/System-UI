# -*- coding: utf-8 -*-
"""修 apk_decode 两个真 bug：
1) `[ "$OUT" = *PLACEHOLDER* ]` 在 sh 里不是通配匹配，条件恒假 → 目录名真的变成 PLACEHOLDER。
   改成 case 语句。
2) APKTOOL_HOME 不是 apktool 认的变量，框架缓存照样写 /root/.local/share/apktool。
   apktool 认 `-p/--frame-path`，显式传。
3) java_decompile 同样有 PLACEHOLDER 问题。
"""
import io

P = "plugins/devkit/packages/devkit.js"
s = io.open(P, encoding="utf-8").read()

# ---------- 1) 目录名推导：= *X* 改成 case ----------
old_case = (
    '  s += "if [ \\"$OUT\\" = *PLACEHOLDER* ] || [ -z \\"$OUT\\" ]; then\\n";\n'
    '  s += "  BASE=$(basename \\"$APK\\" | sed \'s/\\\\.apk.*$//\')\\n";\n'
    '  s += "  OUT=\\"${OUT%PLACEHOLDER}$BASE\\"\\n";\n'
    '  s += "fi\\n";\n'
)
new_case = (
    '  // [ "$X" = *pat* ] 在 sh 里是精确比较、永远为假，必须用 case\n'
    '  s += "case \\"$OUT\\" in\\n";\n'
    '  s += "  *PLACEHOLDER*|\\"\\")\\n";\n'
    '  s += "    BASE=$(basename \\"$APK\\" | sed \'s/\\\\.apk.*$//\')\\n";\n'
    '  s += "    OUT=\\"${OUT%PLACEHOLDER}$BASE\\"\\n";\n'
    '  s += "    ;;\\n";\n'
    '  s += "esac\\n";\n'
)
c = s.count(old_case)
print("case 块命中:", c)
if c:
    s = s.replace(old_case, new_case)

# ---------- 2) apktool 框架目录 ----------
old_fr = '  s += "export APKTOOL_HOME=\\"$(dirname \\"$OUT\\")/.apktool-home\\"\\n";\n'
new_fr = (
    '  // APKTOOL_HOME 不是 apktool 认的变量，实测仍写 /root/.local/share/apktool，\n'
    '  // 会在工作区外长目录。apktool 认 -p/--frame-path，显式传。\n'
    '  s += "FRAME=\\"$(dirname \\"$OUT\\")/.apktool-frame\\"\\n";\n'
)
c2 = s.count(old_fr)
print("APKTOOL_HOME 命中:", c2)
if c2:
    s = s.replace(old_fr, new_fr)

s = s.replace('  s += "mkdir -p \\"$APKTOOL_HOME\\"\\n";\n',
              '  s += "mkdir -p \\"$FRAME\\"\\n";\n')

old_cmd = '  s += "apktool d \\"$APK\\" -o \\"$OUT\\" $EXTRA > /tmp/.dk_apktool.log 2>&1\\n";\n'
new_cmd = '  s += "apktool d \\"$APK\\" -o \\"$OUT\\" -p \\"$FRAME\\" $EXTRA > /tmp/.dk_apktool.log 2>&1\\n";\n'
c3 = s.count(old_cmd)
print("apktool 命令命中:", c3)
s = s.replace(old_cmd, new_cmd)

io.open(P, "w", encoding="utf-8").write(s)
print("残留 APKTOOL_HOME:", s.count("APKTOOL_HOME"))
print("残留 = *PLACEHOLDER*:", s.count('= *PLACEHOLDER*'))