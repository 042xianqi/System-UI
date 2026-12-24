#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""给 devkit 加 Xposed API classpath 支持。

问题：apk_build 的 javac 只带 android.jar，编译 Xposed 模块时
      de.robv.android.xposed.* 全部报 "package does not exist"。
修法：
  1. main.js / getCfg fallback 加 xposedApi 配置项
  2. apk_build 的 javac classpath 改成 $AJ:$XP
"""
import io
import os
import sys

W = "/data/user/0/app.operit.yang/files/workspaces/identities/identity-1795840495501-62eac769/状态栏功能/plugins/devkit"
XP = "/data/user/0/app.operit.yang/files/workspaces/identities/identity-1795840495501-62eac769/状态栏功能/归档/上游资源/_xposed_lib/api-82.jar"


def patch_main():
    p = os.path.join(W, "main.js")
    s = io.open(p, encoding="utf-8").read()
    if "xposedApi" in s:
        print("  main.js 已有 xposedApi")
        return
    anchor = "  // 逆向工具"
    assert anchor in s, "main.js 锚点找不到"
    add = ("  // Xposed API：构建 Xposed 模块时进 javac classpath\n"
           "  xposedApi: \"" + XP + "\",\n\n")
    s = s.replace(anchor, add + anchor, 1)
    io.open(p, "w", encoding="utf-8").write(s)
    print("  main.js +xposedApi")


def patch_devkit():
    p = os.path.join(W, "packages", "devkit.js")
    s = io.open(p, encoding="utf-8").read()

    # 1) getCfg fallback
    if 'xposedApi: "' not in s:
        anchor = '    jadx: "/opt/taixu/bin/jadx",'
        assert anchor in s, "getCfg 锚点找不到"
        s = s.replace(anchor, '    xposedApi: "' + XP + '",\n' + anchor, 1)
        print("  devkit.js getCfg +xposedApi")
    else:
        print("  devkit.js 已有 xposedApi")

    # 2) apk_build 里加 XP + CP
    marker = 's += "AJ=" + q(cfg.androidJar) + "\\n";'
    if 's += "XP="' not in s:
        assert marker in s, "apk_build AJ 锚点找不到"
        add = (
            marker + "\n"
            '  s += "XP=" + q(cfg.xposedApi) + "\\n";\n'
            '  s += "CP=\\"$AJ\\"; [ -f \\"$XP\\" ] && CP=\\"$CP:$XP\\"\\n";'
        )
        s = s.replace(marker, add, 1)
        print("  apk_build +XP/CP")

    # 3) javac 用 CP
    old_cp = '-cp \\"$AJ\\" -d \\"$CLASSES\\"'
    if old_cp in s:
        s = s.replace(old_cp, '-cp "$CP" -d "$CLASSES"')
        print("  javac 改用 $CP")

    # 4) doctor 加一项 xposed api
    if '"xposed api"' not in s:
        anchor = '["adb",      "adb version 2>&1 | head -1", "android"],'
        assert anchor in s, "doctor adb 锚点找不到"
        add = anchor + '\n    ["xposed api","ls ' + XP + ' 2>/dev/null", "android"],'
        s = s.replace(anchor, add, 1)
        print("  doctor +xposed api")

    io.open(p, "w", encoding="utf-8").write(s)


def main():
    patch_main()
    patch_devkit()
    return 0


if __name__ == "__main__":
    sys.exit(main())