#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把插件里的 sh() 从 printf '%s' 拼接改成 base64 管道。

背景（已在 pentest_kit 上实测）：
    宿主 Tools.System.terminal.hiddenExec 在 eval 前会对命令文本做一层
    printf '%b' 转义。`printf '%s' '<整段脚本>' | sh` 在脚本里单引号一多时
    就会被这层转义打散，输出里混进命令回显、脚本少跑半截。
    把脚本 base64 编码后，命令行只剩 [A-Za-z0-9+/=] 与 `|`，
    宿主那层转义无从下手。

用法:
    python3 tools/patch_b64_sh.py <packages/xxx.js> [<packages/yyy.js> ...]
"""
import os
import re
import sys

B64_HELPER = """// ---- base64：让命令里不出现任何引号 ----
// 宿主 hiddenExec 会先对命令文本做一层 printf %b 转义再 eval。
// 脚本里单引号一多，这层转义就会被打散，输出里混进命令回显、脚本少跑半截。
// 把脚本 base64 编码后，命令只剩 [A-Za-z0-9+/=] 与管道符，宿主无从下手。
// 实测：pentest_kit 换 base64 前 list_refs 头部混入命令回显，换后干净。
function utf8Bytes(s) {
  var out = [], i, c, c2;
  for (i = 0; i < s.length; i++) {
    c = s.charCodeAt(i);
    if (c < 0x80) {
      out.push(c);
    } else if (c < 0x800) {
      out.push(0xC0 | (c >> 6), 0x80 | (c & 0x3F));
    } else if (c >= 0xD800 && c <= 0xDBFF && i + 1 < s.length) {
      c2 = s.charCodeAt(i + 1);
      if (c2 >= 0xDC00 && c2 <= 0xDFFF) {
        c = 0x10000 + ((c - 0xD800) << 10) + (c2 - 0xDC00);
        i++;
        out.push(0xF0 | (c >> 18), 0x80 | ((c >> 12) & 0x3F),
          0x80 | ((c >> 6) & 0x3F), 0x80 | (c & 0x3F));
      } else {
        out.push(0xE0 | (c >> 12), 0x80 | ((c >> 6) & 0x3F), 0x80 | (c & 0x3F));
      }
    } else {
      out.push(0xE0 | (c >> 12), 0x80 | ((c >> 6) & 0x3F), 0x80 | (c & 0x3F));
    }
  }
  return out;
}

function b64(str) {
  var TBL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  var b = utf8Bytes(String(str));
  var out = "", i, n;
  for (i = 0; i + 2 < b.length; i += 3) {
    n = (b[i] << 16) | (b[i + 1] << 8) | b[i + 2];
    out += TBL[(n >> 18) & 63] + TBL[(n >> 12) & 63] +
      TBL[(n >> 6) & 63] + TBL[n & 63];
  }
  var rem = b.length - i;
  if (rem === 1) {
    n = b[i] << 16;
    out += TBL[(n >> 18) & 63] + TBL[(n >> 12) & 63] + "==";
  } else if (rem === 2) {
    n = (b[i] << 16) | (b[i + 1] << 8);
    out += TBL[(n >> 18) & 63] + TBL[(n >> 12) & 63] +
      TBL[(n >> 6) & 63] + "=";
  }
  return out;
}

"""

# 三种可能的旧写法
OLD_PATTERNS = [
    'var wrapped = "printf \'%s\' " + q(script) + " | sh";',
    'var wrapped =\n    "printf \'%s\' " + q(script) + " | sh";',
]
NEW_LINE = 'var wrapped = "echo " + b64(script) + " | base64 -d | sh";'


def patch(path):
    with open(path, encoding='utf-8') as f:
        src = f.read()

    if 'function b64(str)' in src:
        # 已有 helper，只确认 wrapper
        pass
    else:
        anchor = 'async function sh(script, timeoutMs) {'
        if anchor not in src:
            print(f'  SKIP {path}: 找不到 async function sh')
            return False
        idx = src.index(anchor)
        src = src[:idx] + B64_HELPER + src[idx:]

    changed = False
    for old in OLD_PATTERNS:
        if old in src:
            src = src.replace(old, NEW_LINE)
            changed = True
    # 兜底：正则匹配任意缩进的 printf 写法
    src2, n = re.subn(
        r'var wrapped\s*=\s*\n?\s*"printf \'%s\' " \+ q\(script\) \+ " \| sh";',
        NEW_LINE, src)
    if n:
        src = src2
        changed = True

    if not changed and NEW_LINE not in src:
        print(f'  FAIL {path}: 未能替换 wrapper')
        return False

    with open(path, 'w', encoding='utf-8') as f:
        f.write(src)
    size = os.path.getsize(path)
    print(f'  OK   {path}  ({size} B, b64={NEW_LINE in src})')
    return True


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    ok = True
    for p in sys.argv[1:]:
        if not patch(p):
            ok = False
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())
