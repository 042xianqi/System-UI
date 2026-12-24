#!/usr/bin/env python3
"""ToolPkg 结构校验与打包。

校验三件事：
1. manifest.json 是合法 JSON，且有 toolpkg_id / main / subpackages
2. 每个 subpackage 的 entry 文件存在
3. entry 文件开头的 METADATA 注释块是合法 JSON，且 tools 里每个 tool
   有 name / description / parameters，参数有 name/type

打包格式：zip（.toolpkg 是 zip，内含 manifest.json / main.js / packages/）

用法:
    python3 pkgtool.py check <插件目录>
    python3 pkgtool.py pack  <插件目录> <输出.toolpkg>
"""
import json
import os
import re
import sys
import zipfile

META_RE = re.compile(r'^/\*\s*METADATA\s*\n(.*?)\n\*/\s*$', re.S | re.M)


def load_manifest(root):
    p = os.path.join(root, 'manifest.json')
    if not os.path.isfile(p):
        raise SystemExit(f'缺 manifest.json: {p}')
    with open(p, encoding='utf-8') as f:
        return json.load(f)


def extract_metadata(path):
    with open(path, encoding='utf-8') as f:
        src = f.read()
    m = META_RE.match(src.lstrip())
    if not m:
        raise SystemExit(f'METADATA 块不匹配: {path}')
    return json.loads(m.group(1))


def check(root):
    man = load_manifest(root)
    errs = []
    warns = []

    for k in ('toolpkg_id', 'main', 'subpackages'):
        if k not in man:
            errs.append(f'manifest 缺字段 {k}')
    if errs:
        return errs, warns, None

    main_path = os.path.join(root, man['main'])
    if not os.path.isfile(main_path):
        errs.append(f'main 不存在: {man["main"]}')

    total_tools = 0
    sub_info = []
    for sp in man['subpackages']:
        entry = os.path.join(root, sp['entry'])
        if not os.path.isfile(entry):
            errs.append(f'subpackage {sp.get("id")} 的 entry 不存在: {sp["entry"]}')
            continue
        try:
            meta = extract_metadata(entry)
        except SystemExit as e:
            errs.append(str(e))
            continue
        except json.JSONDecodeError as e:
            errs.append(f'{sp["entry"]} 的 METADATA 不是合法 JSON: {e}')
            continue

        tools = meta.get('tools', [])
        total_tools += len(tools)
        names = []
        for t in tools:
            n = t.get('name')
            if not n:
                errs.append(f'{sp["entry"]} 有 tool 缺 name')
                continue
            names.append(n)
            d = t.get('description')
            if not isinstance(d, dict) or 'zh' not in d:
                warns.append(f'{sp["id"]}.{n} 的 description 缺 zh')
            for prm in t.get('parameters', []):
                if 'name' not in prm or 'type' not in prm:
                    errs.append(f'{sp["id"]}.{n} 的参数缺 name/type')

        # 检查 export 里是否都实现了
        with open(entry, encoding='utf-8') as f:
            body = f.read()
        exported = set(re.findall(r'exports\.(\w+)\s*=', body))
        missing = [n for n in names if n not in exported]
        if missing:
            errs.append(f'{sp["entry"]} 声明了但没 export: {missing}')

        sub_info.append((sp.get('id'), sp['entry'], len(tools), sorted(exported)))

    return errs, warns, (man, sub_info, total_tools)


def pack(root, out):
    # .toolpkg 是 zip。按现有包的布局：manifest.json / main.js / packages/*
    with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
        for dirpath, _, files in os.walk(root):
            for fn in files:
                full = os.path.join(dirpath, fn)
                rel = os.path.relpath(full, root).replace(os.sep, '/')
                z.write(full, rel)
    return out


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    cmd = sys.argv[1]
    root = sys.argv[2].rstrip('/')

    if cmd == 'check':
        errs, warns, info = check(root)
        if info:
            man, subs, total = info
            print(f'包 : {man["toolpkg_id"]}  v{man.get("version","?")}')
            print(f'名 : {man["display_name"]["zh"]}')
            for sid, entry, n, ex in subs:
                print(f'  子包 {sid:12} {entry:28} tools={n:2} export={len(ex)}')
            print(f'  合计工具 {total}')
        for w in warns:
            print(f'  WARN {w}')
        for e in errs:
            print(f'  ERR  {e}')
        print('RESULT:', 'OK' if not errs else f'{len(errs)} 个错误')
        return 0 if not errs else 1

    if cmd == 'pack':
        if len(sys.argv) < 4:
            print('需要输出路径')
            return 2
        errs, _, _ = check(root)
        if errs:
            print('先修错误再打包：')
            for e in errs:
                print('  ', e)
            return 1
        out = pack(root, sys.argv[3])
        print(f'已打包 {out}  ({os.path.getsize(out)} 字节)')
        return 0

    print(__doc__)
    return 2


if __name__ == '__main__':
    sys.exit(main())