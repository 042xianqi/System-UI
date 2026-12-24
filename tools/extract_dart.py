#!/usr/bin/env python3
"""从 Operit 对话导出中恢复 Dart 源码（ui/lib/**）。

格式实测（不同于 Java 侧）：
- 正文在 tool 结果的 `Content of /...ui/lib/x.dart:` 之后
- 换行在 JSON 内被多层转义：`\\\\n` 出现于原文，解析 JSON 一遍后成 `\\n`，
  需要再解一层才是真换行
- 行前缀形如 `  1| import ...`（两位右对齐行号 + `|`）

规则：
1. 行号不跨消息合并，同一消息内的多段才算同一快照
2. 每文件取覆盖最多的一条消息作骨架
3. 用花括号/圆括号平衡判断完整性，不通过标 PARTIAL
"""
import json
import os
import re
import sys

HDR_RE = re.compile(r'Content of (\S+?ui/lib/[A-Za-z0-9_/]+\.dart):')
LINE_RE = re.compile(r'^\s*(\d+)\|\s?(.*)$')
# 出现这些就说明正文结束，是下一个工具调用的元信息
STOP_RE = re.compile(r'\[工具:|\[结果:|\[android\]|</content>|<content>')


def deep_unescape(s, rounds=3):
    """尽量把多层转义的 \n 还原成真换行。"""
    for _ in range(rounds):
        if '\\n' not in s:
            break
        # 只替换转义序列，不动其它内容
        cand = s.replace('\\\\n', '\n').replace('\\n', '\n')
        cand = cand.replace('\\\\t', '\t').replace('\\t', '\t')
        cand = cand.replace('\\\\"', '"')
        if cand == s:
            break
        s = cand
    return s


def unwrap(obj):
    if isinstance(obj, str):
        st = obj.strip()
        if st.startswith('{') and ('"output"' in st or '"content"' in st):
            try:
                d = json.loads(obj)
                for k in ('output', 'content', 'text', 'data', 'result'):
                    if k in d and isinstance(d[k], str):
                        return d[k]
            except Exception:
                return obj
        return obj
    if isinstance(obj, dict):
        for k in ('output', 'content', 'text', 'data', 'result'):
            if k in obj:
                return unwrap(obj[k])
    return ''


def parse_message(text):
    """返回 [(path, {lineno: code})]"""
    text = deep_unescape(text)
    out = []
    # 用文件头切段
    parts = HDR_RE.split(text)
    # split 结果: [前置, path1, body1, path2, body2, ...]
    for i in range(1, len(parts) - 1, 2):
        path = parts[i]
        body = parts[i + 1]
        path = path[path.index('ui/lib/'):]
        codes = {}
        for ln in body.split('\n'):
            if STOP_RE.search(ln):
                break
            m = LINE_RE.match(ln)
            if m:
                codes[int(m.group(1))] = m.group(2)
        if codes:
            out.append((path, codes))
    return out


def main(jsonl, outdir):
    os.makedirs(outdir, exist_ok=True)
    snaps = {}
    with open(jsonl, encoding='utf-8', errors='replace') as f:
        for idx, line in enumerate(f):
            if 'ui/lib/' not in line:
                continue
            try:
                rec = json.loads(line)
            except Exception:
                continue
            text = unwrap(rec)
            if not text:
                # 整行就是文本（无 JSON 包裹）时直接试
                text = line
            if 'Content of' not in text and 'ui/lib/' not in text:
                continue
            for path, codes in parse_message(text):
                snaps.setdefault(path, []).append((idx, codes))

    print(f'files touched: {len(snaps)}')
    rows = []
    for path in sorted(snaps):
        cands = sorted(snaps[path], key=lambda x: len(x[1]), reverse=True)
        best_idx, best = cands[0]
        last = max(best)
        missing = [n for n in range(1, last + 1) if n not in best]
        body = '\n'.join(best.get(n, '') for n in range(1, last + 1))
        br = body.count('{') - body.count('}')
        pr = body.count('(') - body.count(')')
        status = 'OK' if (not missing and br == 0 and pr == 0) else 'PARTIAL'
        rows.append((path, last, len(missing), br, status, len(cands)))

        rel = path.replace('ui/lib/', 'lib/')
        dst = os.path.join(outdir, rel)
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        with open(dst, 'w', encoding='utf-8') as fh:
            fh.write(body if body.endswith('\n') else body + '\n')

    print(f'{"file":42} {"lines":>6} {"miss":>5} {"brace":>6} {"status":>8} {"snaps":>6}')
    for r in rows:
        print(f'{r[0]:42} {r[1]:6} {r[2]:5} {r[3]:6} {r[4]:>8} {r[5]:6}')


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else '/tmp/dart_out')