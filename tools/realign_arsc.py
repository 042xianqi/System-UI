#!/usr/bin/env python3
"""让已签名 APK 满足 Android R+ 的两条硬性对齐要求。

── 两条要求 ────────────────────────────────────────────────────
1. resources.arsc 必须「未压缩 + 数据起点 4 字节对齐」，否则安装报
   Failure [-124: ... requires the resources.arsc of installed APKs
   to be stored uncompressed and aligned on a 4-byte boundary]

2. .so 在 extractNativeLibs="false" 时必须「未压缩 + 数据起点 4096
   页对齐」，否则报
   INSTALL_FAILED_INVALID_APK: Failed to extract native libraries, res=-2

── 为什么单独做一步 ────────────────────────────────────────────
本机能用的 apksigner 是 0.9，它签名时会重写这些条目的 extra，
把打包阶段算好的对齐抹掉（实测 .so 的 dataOff mod 4096 统一定成 12）。
且顺序无法反过来：先签名再改字节会让 v2 签名失效。

于是 build_inject.sh 用「签名 → 检查 → 不对就 realign → 再签名」
的收敛循环，realign 用「前置哑条目」把目标条目顶到对齐位置，
所有 extra 留空，这样 apksigner 没有可改的东西，结果稳定收敛。

用法：
  realign_arsc.py --check-only <apk>   检查，返回 0 表示全部达标
  realign_arsc.py <in.apk> <out.apk>   重打包并修正对齐
"""
import os
import struct
import sys
import zipfile
import zlib

ARSC = 'resources.arsc'
PAD = 'assets/_pad'
PAGE = 4096


def data_off(info):
    return info.header_offset + 30 + len(info.filename.encode()) + len(info.extra)


def need_align(name):
    if name.endswith('.so'):
        return PAGE
    if os.path.basename(name) == ARSC:
        return 4
    return 0


def check_zip(path, verbose=True):
    bad = []
    with zipfile.ZipFile(path) as z:
        for info in z.infolist():
            g = need_align(info.filename)
            if not g:
                continue
            d = data_off(info)
            ok = (info.compress_type == 0) and (d % g == 0)
            if verbose:
                print('  %-40s STORED=%s off=%d mod%d=%d %s'
                      % (info.filename, info.compress_type == 0, d, g, d % g,
                         'OK' if ok else 'BAD'))
            if not ok:
                bad.append(info.filename)
    if bad and verbose:
        print('  需修正: %s' % bad)
    return 0 if not bad else 2


def pad_for(base, g, target_name_len, prefix):
    """构造 padding 条目，使紧随其后的目标条目数据起点落在 g 的倍数上。

    目标条目数据起点 = base + padding总长 + 30 + target_name_len。
    所以 padding 总长 L 必须满足：
        (base + L + 30 + target_name_len) % g == 0
        => L ≡ -(base + 30 + target_name_len)  (mod g)
    padding 条目自身长度 = 30 + len(pname) + len(data)。
    """
    fixed = base + 30 + target_name_len
    need = (g - fixed % g) % g
    pname = prefix
    if need < 30 + len(pname):
        need += g
    data_len = need - 30 - len(pname)
    if data_len < 0:
        raise SystemExit('ERR: padding 无法构造 (need=%d)' % need)
    return pname, b'\x00' * data_len


def build(in_path, out_path):
    with zipfile.ZipFile(in_path) as z:
        targets = {}
        items = []
        for info in z.infolist():
            if info.filename.startswith('assets/_pad'):
                continue        # 丢掉旧的 padding 条目，重新算
            data = z.read(info.filename)
            if need_align(info.filename):
                targets[info.filename] = data
            else:
                items.append((info.filename, info.compress_type, data))
    if not targets:
        raise SystemExit('ERR: 没有需要对立的条目')

    items.sort(key=lambda e: e[0])

    def write_one(buf, name, method, data):
        nbytes = name.encode('utf-8')
        crc = zlib.crc32(data) & 0xffffffff
        if method == 0:
            body = data
        else:
            co = zlib.compressobj(zlib.Z_DEFAULT_COMPRESSION, zlib.DEFLATED, -15)
            body = co.compress(data) + co.flush()
        off = len(buf)
        buf += struct.pack(
            '<IHHHHHIIIHH', 0x04034b50, 20, 0, method, 0, 0,
            crc, len(body), len(data), len(nbytes), 0,
        )
        buf += nbytes + body
        return (name, nbytes, method, crc, len(body), len(data), off)

    buf = bytearray()
    central = []
    for name, method, data in items:
        central.append(write_one(buf, name, method, data))

    pad_seq = 0
    for name in sorted(targets.keys()):
        g = need_align(name)
        nbytes = name.encode()
        # 反复加 padding 直到对齐（一般 1 次就够，留 4 次兜底）
        for _ in range(4):
            base = len(buf) + 30 + len(nbytes)
            if base % g == 0:
                break
            pad_seq += 1
            pname, pdata = pad_for(len(buf), g, len(nbytes),
                                   '%s%d_' % (PAD, pad_seq))
            central.append(write_one(buf, pname, 0, pdata))
        base = len(buf) + 30 + len(nbytes)
        if base % g != 0:
            raise SystemExit('ERR: padding 失败 %s (off=%d g=%d)' % (name, base, g))
        central.append(write_one(buf, name, 0, targets[name]))

    cd_start = len(buf)
    cd = bytearray()
    for name, nbytes, method, crc, csize, usize, lho in central:
        cd += struct.pack(
            '<IHHHHHHIIIHHHHHII',
            0x02014b50, 20, 20, 0, method, 0, 0,
            crc, csize, usize, len(nbytes), 0, 0, 0, 0, 0, lho,
        )
        cd += nbytes
    eocd = struct.pack(
        '<IHHHHIIH', 0x06054b50, 0, 0, len(central), len(central),
        len(cd), cd_start, 0,
    )
    buf += cd + eocd

    with open(out_path, 'wb') as f:
        f.write(bytes(buf))
    return check_zip(out_path)


def main():
    if len(sys.argv) >= 3 and sys.argv[1] == '--check-only':
        return check_zip(sys.argv[2])
    if len(sys.argv) < 3:
        print(__doc__)
        return 1
    return build(sys.argv[1], sys.argv[2])


if __name__ == '__main__':
    sys.exit(main())