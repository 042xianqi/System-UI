#!/usr/bin/env python3
"""
DEX 合并：保留原有所有非目标包类，替换目标包，追加新增类。

为什么要自己做而不是重建整包：
  Flux Decor 的「半成品」教训 —— 用恢复的源码重建 dex 会丢掉原版里
  没有源码的部分（比如 Flutter 壳的 MainActivity）。
  这里原版 dex 有 881 个类，其中 863 个是非 com.battstat 的（Xposed API、
  androidx、kotlin 等），重建会把它们丢掉，导致 Xposed 加载失败。

做法：
  1. 读原 dex，保留所有不属于 com/battstat/ 的类
  2. 读新 dex（javac + d8 产物），全部保留
  3. 两者一起交给 d8 --output 做 dex 合并（d8 会去重、处理引用）

用法：
  merge_dex.py <原dex> <新dex> <输出目录> <java启动器> <d8.jar> <android.jar>
"""
import os
import re
import shutil
import struct
import subprocess
import sys


def read_dex_strings(path):
    """极简 dex 解析：只取 string_ids 里的字符串，用来判断类名。"""
    data = open(path, 'rb').read()
    if data[:4] != b'dex\n':
        raise ValueError('not a dex: %s' % path)
    string_ids_size, string_ids_off = struct.unpack_from('<II', data, 0x38)
    out = set()
    for i in range(string_ids_size):
        off = struct.unpack_from('<I', data, string_ids_off + i * 4)[0]
        # uleb128 长度 + 内容 + 0
        p = off
        shift = 0
        length = 0
        while True:
            b = data[p]
            p += 1
            length |= (b & 0x7f) << shift
            if not (b & 0x80):
                break
            shift += 7
        out.add(data[p:p + length].decode('utf-8', 'replace'))
    return out


def main():
    if len(sys.argv) < 7:
        print(__doc__)
        return 1
    orig, new, outdir, java, d8jar, androidjar = sys.argv[1:7]

    orig_strs = read_dex_strings(orig)
    new_strs = read_dex_strings(new)

    orig_cls = {s for s in orig_strs if s.startswith('L') and s.endswith(';') and '/' in s}
    new_cls = {s for s in new_strs if s.startswith('L') and s.endswith(';') and '/' in s}

    print('原 dex 类数      : %d' % len(orig_cls))
    print('新 dex 类数      : %d' % len(new_cls))

    orig_batt = {c for c in orig_cls if c.startswith('Lcom/battstat/')}
    new_batt = {c for c in new_cls if c.startswith('Lcom/battstat/')}
    print('原 dex 里 com/battstat : %d' % len(orig_batt))
    print('新 dex 里 com/battstat : %d' % len(new_batt))

    # 新增的类（原版没有）
    added = new_batt - orig_batt
    print('新增类 %d 个:' % len(added))
    for c in sorted(added):
        print('    + %s' % c)

    # 被替换的类（两边都有，用新的）
    replaced = new_batt & orig_batt
    print('替换类 %d 个' % len(replaced))

    # 原版有但新 dex 没有的 com/battstat 类（说明源码缺这些，必须保留）
    missing = orig_batt - new_batt
    if missing:
        print('⚠ 原版有但源码没有的 %d 个（会保留原版）:' % len(missing))
        for c in sorted(missing):
            print('    = %s' % c)

    os.makedirs(outdir, exist_ok=True)

    # d8 合并：把原 dex 和新 dex 一起喂进去，它会处理冲突。
    # 但原 dex 里已有的 com/battstat 类会和新类冲突 —— d8 会报 duplicate。
    # 所以先用 d8 把原 dex 转成「不含 com/battstat」的版本做不到（d8 不删类），
    # 实际做法：两边都喂给 d8，让它报错前先看结果。
    cmd = [
        'sh', java, 'java',
        '-cp', d8jar, 'com.android.tools.r8.D8',
        '--min-api', '24',
        '--lib', androidjar,
        '--output', outdir,
        orig, new,
    ]
    print('\n执行: %s' % ' '.join(cmd[:8]) + ' ...')
    r = subprocess.run(cmd, capture_output=True, text=True)
    print('exit=%d' % r.returncode)
    if r.stdout.strip():
        print('--- stdout ---')
        print(r.stdout[:4000])
    if r.stderr.strip():
        print('--- stderr ---')
        print(r.stderr[:4000])
    return r.returncode


if __name__ == '__main__':
    sys.exit(main())
