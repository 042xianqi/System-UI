#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把 axml_lib.js 内联进 build.js，并把文本清单替换为二进制 AXML。

为什么必须内联而不是 require：
    ToolPkg 子包在 QuickJS 沙箱里跑，require 对子包的可见性没有官方保证。
    实测已知：autopilot2 的 main.js 能 require("./ui/xxx.js")，
    但那是 main 上下文；子包（dist/tools.js）不保证同样有 require。
    把编码器直接拼进 build.js，脚本自身携带能力，不依赖任何加载机制。

为什么清单必须二进制：
    Android PackageManager 只认 AXML 二进制 XML。纯文本 AndroidManifest.xml
    装包时的报错是 "Failed to parse APK"，换成二进制后才推进到签名校验。
    这一点在 axml_lib.js 头部注释里有真机记录。

用法:
    python3 tools/inline_axml.py plugins/android_build/packages/build.js
"""
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)

MARK_BEGIN = "// ==== BEGIN: axml_lib.js 内联（由 tools/inline_axml.py 生成，勿手改）===="
MARK_END = "// ==== END: axml_lib.js 内联 ===="

MANIFEST_WRITE_SKEL = """    'printf "%s" "' + manB64 + '" | base64 -d > "$OUT/AndroidManifest.xml"',"""

MANIFEST_WRITE_BUILD = """    'printf "%s" "' + manB64 + '" | base64 -d > "$SKEL/AndroidManifest.xml"',"""


def build_inline_block():
    src_path = os.path.join(ROOT, 'plugins/android_build/packages/axml_lib.js')
    with open(src_path, encoding='utf-8') as f:
        src = f.read()
    # 去掉 Node 的 module.exports 尾巴，沙箱里没有 module
    src = re.sub(
        r"\n// Node 环境可直接 require.*?module\.exports = AXML;\n\}\n?$",
        "\n", src, flags=re.S)
    assert 'module.exports' not in src, 'module.exports 未剥净'
    return MARK_BEGIN + "\n" + src.rstrip() + "\n" + MARK_END + "\n\n"


def patch(path):
    with open(path, encoding='utf-8') as f:
        s = f.read()

    if MARK_BEGIN in s:
        print('  已内联过，跳过内联步骤')
    else:
        block = build_inline_block()
        anchor = 'var DEFAULTS = {'
        assert anchor in s, '找不到 var DEFAULTS 锚点'
        s = s.replace(anchor, block + anchor, 1)
        print(f'  已插入 axml 内联块（{len(block)} 字符）')

    # ---- 1. 加 b64raw ----
    if 'function b64raw(' not in s:
        anchor = 'async function sh(script, timeoutMs) {'
        assert anchor in s
        helper = (
            "// 直接把原始字节数组编码成 base64（字符串 b64() 会按 UTF-8 重编码，会毁掉二进制）\n"
            "function b64raw(bytes) {\n"
            "  var TBL = \"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/\";\n"
            "  var out = \"\", i, n;\n"
            "  for (i = 0; i + 2 < bytes.length; i += 3) {\n"
            "    n = (bytes[i] << 16) | (bytes[i + 1] << 8) | bytes[i + 2];\n"
            "    out += TBL[(n >> 18) & 63] + TBL[(n >> 12) & 63] +\n"
            "      TBL[(n >> 6) & 63] + TBL[n & 63];\n"
            "  }\n"
            "  var rem = bytes.length - i;\n"
            "  if (rem === 1) {\n"
            "    n = bytes[i] << 16;\n"
            "    out += TBL[(n >> 18) & 63] + TBL[(n >> 12) & 63] + \"==\";\n"
            "  } else if (rem === 2) {\n"
            "    n = (bytes[i] << 16) | (bytes[i + 1] << 8);\n"
            "    out += TBL[(n >> 18) & 63] + TBL[(n >> 12) & 63] +\n"
            "      TBL[(n >> 6) & 63] + \"=\";\n"
            "  }\n"
            "  return out;\n"
            "}\n\n"
            "// 把 AXML 字节流编码成 base64，供 shell 侧 base64 -d 落盘\n"
            "function manB64Of(opt) {\n"
            "  var bytes = AXML.encode(AXML.buildManifestTree(opt));\n"
            "  return b64raw(bytes);\n"
            "}\n\n"
        )
        s = s.replace(anchor, helper + anchor, 1)
        print('  已加 b64raw / manB64Of')

    # ---- 1b. 在 makeSkeleton / build 里算出 manB64 ----
    if 'var manB64 = manB64Of({' not in s:
        # makeSkeleton：锚点是 var tgtSdk 那行
        a = '  var tgtSdk = Number((params && params.target_sdk) || 34) || 34;\n'
        assert a in s, 'makeSkeleton 锚点变了'
        s = s.replace(a, a +
            '  // 清单必须是二进制 AXML：PackageManager 不认文本 XML，会报 Failed to parse APK\n'
            '  var manB64 = manB64Of({\n'
            '    package: pkg, versionCode: verCode, versionName: verName,\n'
            '    minSdk: minSdk, targetSdk: tgtSdk, appName: appName,\n'
            '    xposedEntry: entry, xposedScope: scope\n'
            '  });\n', 1)

        # build：锚点是 var excl 那行
        b = '  var excl = (params && params.exclude) || "";\n'
        assert b in s, 'build 锚点变了'
        s = s.replace(b, b +
            '  var manB64 = manB64Of({\n'
            '    package: pkg, versionCode: verCode, versionName: verName,\n'
            '    minSdk: Number((params && params.min_sdk) || 33) || 33,\n'
            '    targetSdk: Number((params && params.target_sdk) || 34) || 34,\n'
            '    appName: appName, xposedEntry: entry, xposedScope: scope\n'
            '  });\n', 1)
        print('  已注入 manB64 计算')

    # ---- 2. makeSkeleton：文本 heredoc -> 二进制 ----
    old_skel = re.compile(
        r"    'mkdir -p \"\$OUT/META-INF/xposed\"',\n"
        r"    'cat > \"\$OUT/AndroidManifest\.xml\" <<EOF',\n"
        r".*?"
        r"    'EOF',\n",
        re.S)
    if old_skel.search(s):
        s = old_skel.sub(
            "    'mkdir -p \"$OUT/META-INF/xposed\"',\n"
            + MANIFEST_WRITE_SKEL + "\n",
            s, count=1)
        print('  已替换 make_skeleton 的文本清单')
    else:
        print('  WARN make_skeleton 未见文本 heredoc（可能已替换）')

    # ---- 3. build：文本 heredoc -> 二进制 ----
    old_bld = re.compile(
        r"    'cat > \"\$SKEL/AndroidManifest\.xml\" <<EOF',\n"
        r".*?"
        r"    'EOF',\n",
        re.S)
    if old_bld.search(s):
        s = old_bld.sub(MANIFEST_WRITE_BUILD + "\n", s, count=1)
        print('  已替换 build 的文本清单')
    else:
        print('  WARN build 未见文本 heredoc（可能已替换）')

    with open(path, 'w', encoding='utf-8') as f:
        f.write(s)
    print(f'  写入 {path} ({os.path.getsize(path)} B)')
    return True


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    for p in sys.argv[1:]:
        patch(p)
    return 0


if __name__ == '__main__':
    sys.exit(main())