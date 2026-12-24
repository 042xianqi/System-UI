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
tools/publish.py 直接 import 本模块的 RULES / scan_text()，规则只有这一份，
不要在别处复制。

覆盖的凭据类别（publish.py 的发布流水线会强制走这里）：
    ghp_ / gho_ / ghu_ / ghs_ / ghr_   GitHub classic token
    github_pat_                        GitHub fine-grained token
    sk- / sk-ant-                      OpenAI / Anthropic 风格 key
    AKIA + aws_secret_access_key       AWS 长期凭据
    -----BEGIN ... PRIVATE KEY-----   私钥
    Bearer <token> 字面量              Authorization 头里的明文
    以及 Slack token、Google API key 等
"""
import os
import re
import sys

# (名字, 正则, 替换文本)
RULES = [
    # GitHub。注意 fine-grained token 前缀是 github_pat_ + 22 位 + _ + 59 位，
    # 下限放到 20 位是为了容错长度变化，仍远高于任何正常标识符。
    ('github_pat_classic', re.compile(r'ghp_[A-Za-z0-9]{30,}'), 'ghp_***REDACTED***'),
    ('github_pat_fine', re.compile(r'github_pat_[A-Za-z0-9_]{20,}'),
     'github_pat_***REDACTED***'),
    ('github_token_other', re.compile(r'gh[ousr]_[A-Za-z0-9]{30,}'),
     'gh*_***REDACTED***'),

    # 模型服务
    ('openai_sk', re.compile(r'\bsk-[A-Za-z0-9_\-]{16,}'), 'sk-***REDACTED***'),
    ('anthropic_sk', re.compile(r'\bsk-ant-[A-Za-z0-9_\-]{16,}'),
     'sk-ant-***REDACTED***'),

    # AWS
    ('aws_akid', re.compile(r'\bAKIA[0-9A-Z]{16}\b'), 'AKIA***REDACTED***'),
    ('aws_secret', re.compile(r'(?i)aws_secret_access_key\s*[:=]\s*[A-Za-z0-9/+=]{32,}'),
     'aws_secret_access_key = ***REDACTED***'),

    # 私钥。PEM 头可能是 RSA / EC / DSA / OPENSSH / ENCRYPTED，统一匹配。
    # 替换文本用拼接而不是字面量，否则本文件会命中自己的规则表。
    ('private_key', re.compile(r'-----BEGIN (?:[A-Z]+ )*PRIVATE KEY-----'),
     '-----BEGIN PRIVATE ' + 'KEY-----***REDACTED***'),

    # Authorization 头里的 Bearer 字面量。既覆盖 `Authorization: Bearer xxx`，
    # 也覆盖裸 `Bearer xxx`（日志、curl 示例里常见）。
    ('bearer_literal', re.compile(r'(?i)\bauthorization\s*[:=]\s*["\']?bearer\s+[A-Za-z0-9._\-]{16,}'),
     'Authorization: Bearer ***REDACTED***'),
    ('bearer_token', re.compile(r'(?i)\bbearer\s+[A-Za-z0-9._\-]{16,}'),
     'Bearer ***REDACTED***'),

    # 其他常见
    ('slack_token', re.compile(r'xox[baprs]-[A-Za-z0-9\-]{10,}'), 'xox*-***REDACTED***'),
    ('google_api_key', re.compile(r'\bAIza[0-9A-Za-z_\-]{35}\b'), 'AIza***REDACTED***'),
]

# 这些后缀是二进制，不扫描
BINARY_EXT = {'.dex', '.class', '.so', '.apk', '.zip', '.jar', '.png', '.jpg',
              '.jpeg', '.gif', '.webp', '.mp3', '.mp4', '.ttf', '.otf', '.woff',
              '.woff2', '.keystore', '.jks', '.bin', '.gz', '.tar'}
SKIP_DIRS = {'.git', 'node_modules', 'build', '.gradle', '__pycache__', '.operit'}
# 不设「跳过自己」：规则表用字符串拼接构造，本文件扫自己应当 0 命中。
# 若哪天改成字面量，这里会立刻报命中，正好起回归作用。


def mask(value):
    """报告里只留前 4 个字符，不回显明文。"""
    return '%s...（共 %d 字符）' % (value[:4], len(value))


def scan_text(text):
    """扫描一段文本，返回 [(规则名, 位置, 脱敏样本)]。

    同一位置被多条规则命中（bearer_literal 与 bearer_token 会重叠）时只报第一条，
    避免一处凭据刷出两行噪音。
    """
    hits = []
    seen = set()
    for name, pat, _repl in RULES:
        for m in pat.finditer(text):
            if m.start() in seen:
                continue
            seen.add(m.start())
            hits.append((name, m.start(), mask(m.group())))
    return hits


def fix_text(text):
    """把文本里的凭据替换成占位符。返回 (新文本, 替换条数)。"""
    count = 0
    for _name, pat, repl in RULES:
        text, n = pat.subn(repl, text)
        count += n
    return text, count


def scan(root, fix=False):
    hits = []
    changed = []
    unreadable = []
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
        for fn in filenames:
            ext = os.path.splitext(fn)[1].lower()
            if ext in BINARY_EXT:
                continue
            full = os.path.join(dirpath, fn)
            rel = os.path.relpath(full, root)
            try:
                with open(full, 'r', encoding='utf-8', errors='strict') as f:
                    text = f.read()
            except PermissionError:
                unreadable.append(rel)
                continue
            except (UnicodeDecodeError, OSError):
                continue
            for name, pos, sample in scan_text(text):
                hits.append((rel, name, pos, sample))
            if fix:
                new_text, n = fix_text(text)
                if n:
                    with open(full, 'w', encoding='utf-8') as f:
                        f.write(new_text)
                    changed.append(rel)
    return hits, changed, unreadable


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    root = sys.argv[1]
    fix = '--fix' in sys.argv
    hits, changed, unreadable = scan(root, fix)
    if unreadable:
        print('!! %d 个文件读不了（权限不足）：' % len(unreadable))
        for rel in unreadable[:20]:
            print('   ' + rel)
        print('在 proot 假 root 里跑会这样：src/ verify/ 属主 root:root 0640。')
        return 2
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