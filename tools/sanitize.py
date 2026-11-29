#!/usr/bin/env python3
"""推送前脱敏：扫描并拦截凭据，替换成占位符。

用法:
    python3 tools/sanitize.py <目录>          # 只扫描，报告命中
    python3 tools/sanitize.py <目录> --fix    # 原地替换为占位符

为什么要有这一步：
本对话里用户贴出过明文 GitHub token（ghp_ 开头）。一旦被写进 README、
脚本注释、commit message 或日志，就等于公开泄露，且 GitHub 的 secret
scanning 会永久标记该仓库。所以推送前必须挡一道。

命中规则都是保守的高置信模式，不做模糊匹配，避免误伤正常代码。
"""
import os
import re
import sys

# (名字, 正则, 替换文本)
RULES = [
    ('github_pat', re.compile(r'ghp_[A-Za-z0-9]{30,}'), 'ghp_***REDACTED***'),
    ('github_finegrained', re.compile(r'github_pat_[A-Za-z0-9_]{50,}'), 'github_pat_***REDACTED***'),
    ('github_oauth', re.compile(r'gh[ousr]_[A-Za-z0-9]{30,}'), 'gh*_***REDACTED***'),
    ('openai_key', re.compile(r'sk-[A-Za-z0-9]{32,}'), 'sk-***REDACTED***'),
    ('aws_akid', re.compile(r'AKIA[0-9A-Z]{16}'), 'AKIA***REDACTED***'),
    ('slack_token', re.compile(r'xox[baprs]-[A-Za-z0-9-]{10,}'), 'xox*-***REDACTED***'),
    ('private_key', re.compile(r'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----'),
     '-----BEGIN PRIVATE KEY-----***REDACTED***'),
    ('bearer_literal', re.compile(r'(?i)authorization\s*[:=]\s*["\']?bearer\s+[A-Za-z0-9._\-]{20,}'),
     'Authorization: Bearer ***REDACTED***'),
]

# 这些后缀是二进制，不扫描
BINARY_EXT = {'.dex', '.class', '.so', '.apk', '.zip', '.jar', '.png', '.jpg',
              '.jpeg', '.gif', '.webp', '.mp3', '.mp4', '.ttf', '.otf', '.woff',
              '.woff2', '.keystore', '.jks', '.bin'}
SKIP_DIRS = {'.git', 'node_modules', 'build', '.gradle'}
# 自己会包含规则字面量，扫自己必然自匹配，跳过
SKIP_NAMES = {'sanitize.py'}


def scan(root, fix=False):
    hits = []
    changed = []
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
        for fn in filenames:
            ext = os.path.splitext(fn)[1].lower()
            if ext in BINARY_EXT or fn in SKIP_NAMES:
                continue
            full = os.path.join(dirpath, fn)
            rel = os.path.relpath(full, root)
            try:
                with open(full, 'r', encoding='utf-8', errors='strict') as f:
                    text = f.read()
            except (UnicodeDecodeError, OSError):
                continue
            original = text
            for name, pat, repl in RULES:
                for m in pat.finditer(text):
                    hits.append((rel, name, m.start(), m.group()[:12] + '...'))
                if fix:
                    text = pat.sub(repl, text)
            if fix and text != original:
                with open(full, 'w', encoding='utf-8') as f:
                    f.write(text)
                changed.append(rel)
    return hits, changed


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    root = sys.argv[1]
    fix = '--fix' in sys.argv
    hits, changed = scan(root, fix)
    if hits:
        print(f'!! 检出 {len(hits)} 处疑似凭据：')
        for rel, name, pos, sample in hits:
            print(f'   {rel}:{pos}  [{name}]  {sample}')
        if fix:
            print(f'已就地脱敏 {len(changed)} 个文件')
            return 0
        print('未做修改。加 --fix 自动替换，或人工处理后再推。')
        return 1
    print('OK：未发现凭据')
    return 0


if __name__ == '__main__':
    sys.exit(main())