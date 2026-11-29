#!/usr/bin/env python3
"""严格比对：APK 里的 (类, 方法名+描述符) 是否都存在于重编译产物中。

用法:
    compare.py apk_methods.txt javap.txt

apk_methods.txt 由 dex_methods.py 产生（格式 "    name(desc)ret" 在 "=== cls" 下）
javap.txt       由 javap_to_list.py 产生（格式 "cls\tname(desc)ret"）
"""
import re
import sys


def load_apk(path):
    res = {}
    cur = None
    for line in open(path, encoding='utf-8', errors='replace'):
        line = line.rstrip('\r\n')
        m = re.match(r'^=== (\S+) \((\d+) methods\)', line)
        if m:
            cur = m.group(1)
            res[cur] = []
            continue
        m = re.match(r'^    (\S.*)$', line)
        if m and cur:
            res[cur].append(m.group(1).strip())
    return res


def load_javap(path):
    res = {}
    for line in open(path, encoding='utf-8', errors='replace'):
        line = line.rstrip('\r\n')
        if '\t' not in line:
            continue
        cls, sig = line.split('\t', 1)
        if not cls.startswith('com.battstat'):
            continue
        res.setdefault(cls, set()).add(sig.strip())
    return res


def main(apk_path, javap_path):
    apk = load_apk(apk_path)
    src = load_javap(javap_path)

    total = 0
    missing = []
    for cls in sorted(apk):
        sigs = apk[cls]
        total += len(sigs)
        have = src.get(cls, set())
        for s in sigs:
            if s not in have:
                missing.append((cls, s))

    print(f'APK classes: {len(apk)}')
    print(f'APK methods: {total}')
    print(f'source classes: {len(src)}')
    print(f'source methods: {sum(len(v) for v in src.values())}')
    print(f'MISSING: {len(missing)}')
    for cls, s in missing:
        print(f'  {cls}\t{s}')

    extra = set()
    for cls, sigs in src.items():
        if cls in apk:
            for s in sigs - set(apk[cls]):
                extra.add((cls, s))
    print(f'EXTRA (in source, not in APK): {len(extra)}')
    for cls, s in sorted(extra):
        print(f'  {cls}\t{s}')


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2])