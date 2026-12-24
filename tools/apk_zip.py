#!/usr/bin/env python3
"""打一个能被 Android 30+ 正常安装的 APK（自带对齐，不需要 zipalign）。

Android 的硬要求：
  1. lib/*.so 必须 STORED（不压缩），且数据起始偏移是 4 字节倍数
  2. resources.arsc 必须 STORED，且数据起始偏移是 4 字节倍数
  3. classes.dex 保持 DEFLATED（实测能跑通的 1.6.2/1.6.6 都是这个状态）

对齐的实现方式：
  zip 的每个条目结构是
    [local file header: 30 字节][文件名][extra field][数据]
  要让「数据」落在 4 字节边界，就在 header 之后插一段 extra field 填充。
  extra 必须是合法结构：[2B id][2B length][length 字节数据]，单段最小 4 字节。
  这里统一用 0xD935（zipalign 的约定）+ 长度 0，正好 4 字节。
  extra 总长取 4 的倍数，保证不会破坏对齐本身。

先前的 bug：用 writestr() 时无法预知 Python 会不会自己追加 extra，
导致 offset 计算与实际写盘位置错位。这里改成「自己算完整字节流、
自己写 local header、自己写 central directory」，完全可控。

用法：
  apk_zip.py <源目录> <输出.apk>
"""
import os
import struct
import sys
import zlib

# 需要 STORED + 对齐的条目
ALIGN_EXT = ('.so',)
ALIGN_NAME = ('resources.arsc',)

# .so 必须页对齐（4096），不是 4 字节。
#
# 依据：zipalign 的 -p 就是 page-align，把未压缩的 .so 数据起点推到 4096 边界。
# 只按 4 字节对齐时 pm install 直接报
#   INSTALL_FAILED_INVALID_APK: Failed to extract native libraries, res=-2
# —— 系统要按页 mmap .so，起点不在页边界就无法提取。
# resources.arsc 仍按 4 字节（zipalign 对它的要求）。
PAGE = 4096


def align_of(arc):
    """该条目要求的对齐粒度。"""
    if arc.endswith('.so'):
        return PAGE      # 4096：extractNativeLibs=false 时系统按页 mmap
    if os.path.basename(arc) in ALIGN_NAME:
        return 4         # resource.arsc 的 R+ 要求
    return 1


def needs_align(arc):
    """哪些条目需要对齐。

    .so 与 resources.arsc 都未压缩，都必须对齐：
      · .so 需要 4096 页对齐（extractNativeLibs=false 时系统按页 mmap）
      · arsc 需要 4 字节对齐（R+ 安装校验）
    具体粒度由 align_of 决定。
    """
    return arc.endswith('.so') or os.path.basename(arc) in ALIGN_NAME


def needs_store(arc):
    """哪些条目必须 STORED（不压缩）。

    这里**必须**保持 「.so + resources.arsc 都 STORED」，不能为了省体积
    把它们压成 DEFLATED：实测那样做会让 LSPosed 加载不到模块——
    SystemUI 里 Hook 完全不生效，battstat_log.txt 都不生成。
    原版 APK 就是 STORED + extractNativeLibs="false"，这是能工作的组合。

    代价是必须满足「.so 页对齐 + arsc 4 字节对齐」，
    由 build_inject.sh 里的签名/对齐收敛循环负责。
    """
    return arc.endswith('.so') \
        or os.path.basename(arc) in ALIGN_NAME \
        or arc.startswith('assets/dexopt/')


def check(path):
    """--check <apk>：只校验真正需要约束的条目。"""
    import zipfile
    bad = []
    with zipfile.ZipFile(path) as z:
        for info in z.infolist():
            name = info.filename
            # 未压缩的 .so 必须页对齐（extractNativeLibs=false 时的硬要求）
            if name.endswith('.so') and info.compress_type == 0:
                dstart = info.header_offset + 30 + len(name.encode()) + len(info.extra)
                ok = dstart % 4096 == 0
                print('  %-42s STORED off=%d mod4096=%d %s'
                      % (name, dstart, dstart % 4096, 'OK' if ok else 'BAD'))
                if not ok:
                    bad.append(name)
            # 未压缩的 resources.arsc 必须 4 字节对齐
            elif name == 'resources.arsc' and info.compress_type == 0:
                dstart = info.header_offset + 30 + len(name.encode()) + len(info.extra)
                ok = dstart % 4 == 0
                print('  %-42s STORED off=%d mod4=%d %s'
                      % (name, dstart, dstart % 4, 'OK' if ok else 'BAD'))
                if not ok:
                    bad.append(name)
    if bad:
        print('校验失败: %s' % bad)
        return 2
    print('校验通过（压缩条目不受对齐约束）')
    return 0


def main():
    if len(sys.argv) >= 3 and sys.argv[1] == '--check':
        return check(sys.argv[2])
    if len(sys.argv) < 3:
        print(__doc__)
        return 1
    src, out = sys.argv[1], sys.argv[2]
    if os.path.exists(out):
        os.remove(out)

    entries = []
    for dp, _, fs in os.walk(src):
        for f in fs:
            if f.endswith('.bak') or f.endswith('.idsig'):
                continue
            p = os.path.join(dp, f)
            arc = os.path.relpath(p, src).replace(os.sep, '/')
            entries.append((arc, p))
    # 对齐条目放最后，方便让它们落在精确边界
    entries.sort(key=lambda x: (needs_align(x[0]), x[0]))

    out_f = open(out, 'wb')
    central = []
    offset = 0

    for arc, p in entries:
        raw = open(p, 'rb').read()
        name = arc.encode('utf-8')
        crc = zlib.crc32(raw) & 0xffffffff
        store = needs_store(arc)
        align = needs_align(arc)

        if store:
            method = 0
            body = raw
            csize = usize = len(raw)
        else:
            method = 8
            co = zlib.compressobj(zlib.Z_DEFAULT_COMPRESSION, zlib.DEFLATED, -15)
            body = co.compress(raw) + co.flush()
            csize = len(body)
            usize = len(raw)

        # 计算 extra：让 (offset + 30 + len(name) + len(extra)) % 4 == 0。
        #
        # 合法 extra 的结构是 [2B id][2B length][length 字节数据]，
        # 所以最小长度是 4（length=0）。只补 4 的倍数是不行的：
        # 4 是 4 的倍数，base + 4 与原 base 同余，永远修不齐——
        # 这就是之前 libapp.so mod4=2 / libflutter.so mod4=1 的根因。
        #
        # 正确写法：len(extra) = 4 + pad，pad ∈ 0..3，
        # 且 pad = (4 - base%4) % 4，于是 base + 4 + pad ≡ 0 (mod 4)。
        if align:
            base = offset + 30 + len(name)
            g = align_of(arc)
            # 要让「数据起点」= base + len(extra) 落在 g 的倍数上。
            # 合法 extra = [2B id][2B len][len 字节数据]，最小 4 字节。
            if base % g == 0:
                extra = b''                      # 已经对齐，不需要填充
            else:
                L = (g - base % g) % g           # 需要的总填充长度
                if L < 4:
                    L += g                       # 不足 4 无法构成合法 extra
                extra = struct.pack('<HH', 0xD935, L - 4) + b'\x00' * (L - 4)
        else:
            extra = b''

        header = struct.pack(
            '<IHHHHHIIIHH',
            0x04034b50,   # signature
            20,           # version needed
            0,            # flags
            method,       # compression
            0,            # mod time
            0,            # mod date
            crc,
            csize,
            usize,
            len(name),
            len(extra),
        )
        out_f.write(header)
        out_f.write(name)
        out_f.write(extra)
        out_f.write(body)

        central.append((arc, name, method, crc, csize, usize, offset, extra))
        offset += 30 + len(name) + len(extra) + len(body)

    # central directory
    cd_start = offset
    for arc, name, method, crc, csize, usize, lho, extra in central:
        # central directory file header：46 字节固定 + 文件名 + extra
        # extra 必须与 local header 里的一致：校验对齐时
        # zipfile 是从 central 读 info.extra 的，这里省掉会导致误判。
        cd = struct.pack(
            '<IHHHHHHIIIHHHHHII',
            0x02014b50,   # signature
            20,           # version made by
            20,           # version needed
            0,            # flags
            method,       # compression
            0,            # mod time
            0,            # mod date
            crc,
            csize,
            usize,
            len(name),    # file name length
            len(extra),   # extra field length
            0,            # comment length
            0,            # disk number start
            0,            # internal attrs
            0,            # external attrs
            lho,          # local header offset
        )
        out_f.write(cd)
        out_f.write(name)
        out_f.write(extra)
        offset += 46 + len(name) + len(extra)

    cd_size = offset - cd_start
    eocd = struct.pack(
        '<IHHHHIIH',
        0x06054b50, 0, 0, len(central), len(central), cd_size, cd_start, 0,
    )
    out_f.write(eocd)
    out_f.close()

    print('输出 %s (%d 字节)' % (out, os.path.getsize(out)))
    # 约束校验交给 check()，避免两处判定规则各写一套。
    return check(out)


if __name__ == '__main__':
    sys.exit(main())