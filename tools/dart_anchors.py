#!/usr/bin/env python3
"""从 Operit 对话数据库导出中恢复 .dart 源码。

与 Java 恢复（extract_sources.py）的区别：
- Dart 侧没有 crate_file 的完整回显，主要是 shell 的 `cat` / `sed -n` 输出
- 输出被 JSON 包在 {"success":true,"output":"..."} 里，且常有转义
- 多个文件可能出现在同一段 shell 输出里，用 ===== 或 === 分隔

策略：
1. 扫所有消息，找含 lib/*.dart 的 shell / read_file 结果
2. 按文件锚点切分，逐段累计行
3. 输出每个文件的行数与括号平衡检查
"""
import json
import os
import re
import sys

DART_PATH = re.compile(r'lib/[A-Za-z0-9_/]+\.dart')


def unwrap(obj):
    """把 tool 结果里各种包裹层剥掉，返回纯文本。"""
    if isinstance(obj, str):
        s = obj
        # {"success":true,...,"output":"..."}
        st = s.strip()
        if st.startswith('{') and '"output"' in st:
            try:
                return json.loads(s).get('output', s)
            except Exception:
                pass
        return s
    if isinstance(obj, dict):
        for k in ('output', 'content', 'text', 'data'):
            if k in obj:
                return unwrap(obj[k])
    return ''


def main(jsonl, outdir):
    os.makedirs(outdir, exist_ok=True)
    # 文件 -> {行号: 文本}
    collected = {}
    anchors_seen = {}

    with open(jsonl, encoding='utf-8', errors='replace') as f:
        for lineno, line in enumerate(f, 1):
            line = line.strip()
            if not line:
                continue
            try:
                rec = json.loads(line)
            except Exception:
                continue
            text = unwrap(rec)
            if not text or '.dart' not in text:
                continue
            # 找形如 "== lib/main.dart ==" 或 "--- lib/main.dart" 的锚点
            for m in re.finditer(r'^(?:[=\-#/]{2,}\s*)?(lib/[A-Za-z0-9_/]+\.dart)\s*(?:[=\-]{2,})?',
                                 text, re.M):
                p = m.group(1)
                anchors_seen.setdefault(p, 0)
                anchors_seen[p] += 1
            # read_file 风格: Content of /path/lib/x.dart:  后跟 NNN| code
            for m in re.finditer(r'Content of (\S*l?ib/[A-Za-z0-9_/]+\.dart):', text):
                p = m.group(1)
                p = p[p.index('lib/'):]
                anchors_seen.setdefault(p, 0)
                anchors_seen[p] += 1

    print('=== 出现过的 dart 文件锚点 ===')
    for p in sorted(anchors_seen):
        print(f'  {p}  x{anchors_seen[p]}')
    print(f'共 {len(anchors_seen)} 个')

    # 只产出报告，不猜内容。真正的逐行提取需要按文件确认来源格式。
    report = os.path.join(outdir, 'dart_anchors.txt')
    with open(report, 'w', encoding='utf-8') as f:
        for p in sorted(anchors_seen):
            f.write(f'{p}\t{anchors_seen[p]}\n')
    print(f'报告写入 {report}')


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else '/tmp/dart_out')