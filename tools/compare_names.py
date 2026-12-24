#!/usr/bin/env python3
"""按方法名比对：APK 里的方法名是否都出现在源码中。

为什么只比名字不比描述符：
目标 APK 是 R8 混淆过的，私有方法被重命名成 a()/b()/c()，
描述符也随之改变（例如 StackedMobileDrawable.<init>(IILyh;) 的 Lyh 是混淆后的类型）。
描述符比对在这种 APK 上必然全红，不能作为源码缺失的证据。
字段名同样被混淆，public 方法名通常保留，这是唯一可靠的锚点。

统计口径：
- APK 侧遍历所有 com/battstat 类的方法
- 源码侧统计每个类的所有方法名集合（含 private）
- 判据：APK 的 public/protected 方法名必须能在同类源码中找到
- 单字母名（a/b/c/...）视为混淆产物，单独统计，不计入缺失
"""
import re
import sys

MONO = re.compile(r'^[a-z]$')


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


def split_name(sig):
    return sig.split('(')[0]


def load_src(path):
    res = {}
    for line in open(path, encoding='utf-8', errors='replace'):
        line = line.rstrip('\r\n')
        if '\t' not in line:
            continue
        cls, sig = line.split('\t', 1)
        if not cls.startswith('com.battstat'):
            continue
        res.setdefault(cls, set()).add(split_name(sig.strip()))
    return res


def main(apk_path, src_path):
    apk = load_apk(apk_path)
    src = load_src(src_path)

    total = 0
    obf = 0
    missing = []
    for cls in sorted(apk):
        names = [split_name(s) for s in apk[cls]]
        total += len(names)
        have = src.get(cls, set())
        for n in names:
            if MONO.match(n) or len(n) <= 2:
                obf += 1
                continue
            if n not in have:
                missing.append((cls, n))

    print(f'APK   : {len(apk)} classes, {total} methods')
    print(f'源码  : {len(src)} classes, {sum(len(v) for v in src.values())} method names')
    print(f'混淆名(单/双字母): {obf}，不参与判定')
    print(f'缺失  : {len(missing)}')
    for cls, n in missing:
        print(f'  {cls}\t{n}')
    return 0 if not missing else 1


if __name__ == '__main__':
    sys.exit(main(sys.argv[1], sys.argv[2]))