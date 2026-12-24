#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
AXML 清单结构化改写：删除指定组件、替换字符串、改 launcher。

为什么不手工拼字节：
  AXML 节点用「池索引」引用字符串，删除节点需要重算所有 chunk size。
  本工具按 chunk 逐个重建，size 全部重算，比手算偏移可靠。

用法：
    python3 axml_edit.py <in.xml> <out.xml> [指令...]

指令：
    --replace OLD NEW          字符串池里替换（可多次）
    --drop-component NAME      删除 android:name == NAME 的组件（activity/service/receiver/provider）
    --drop-meta KEY            删除 android:name == KEY 的 meta-data
    --rename-launcher NAME     把带 LAUNCHER 的 activity 的 android:name 改成 NAME

示例（把 Flutter 壳换成 SettingsActivity，并清掉缺失的 androidx 组件）：
    python3 axml_edit.py in.xml out.xml \\
        --replace com.battstat.battstat com.kaiyang.ui \\
        --drop-component com.battstat.battstat.MainActivity \\
        --drop-component androidx.startup.InitializationProvider \\
        --drop-component androidx.profileinstaller.ProfileInstallReceiver \\
        --rename-launcher com.battstat.SettingsActivity \\
        --drop-meta androidx.lifecycle.ProcessLifecycleInitializer \\
        --drop-meta androidx.profileinstaller.ProfileInstallerInitializer \\
        --drop-meta io.flutter.embedding.android.NormalTheme \\
        --drop-meta flutterEmbedding
"""
import struct
import sys

RES_XML_TYPE = 0x0003
RES_STRING_POOL_TYPE = 0x0001
RES_XML_RESOURCE_MAP_TYPE = 0x0180

RES_XML_START_NAMESPACE_TYPE = 0x0100
RES_XML_END_NAMESPACE_TYPE = 0x0101
RES_XML_START_ELEMENT_TYPE = 0x0102
RES_XML_END_ELEMENT_TYPE = 0x0103
RES_XML_CDATA_TYPE = 0x0104

ATTR_NAME_INDEX = 0xFFFFFFFF


# ---------------------------------------------------------------- 基础解析


def read_len8(d, p):
    n = d[p]
    if n & 0x80:
        return ((n & 0x7F) << 8) | d[p + 1], p + 2
    return n, p + 1


def read_len16(d, p):
    n = struct.unpack_from('<H', d, p)[0]
    if n & 0x8000:
        lo = struct.unpack_from('<H', d, p + 2)[0]
        return ((n & 0x7FFF) << 16) | lo, p + 4
    return n, p + 2


def parse_pool(d, off):
    typ, hsz, size = struct.unpack_from('<HHI', d, off)
    (count, style_count, flags,
     strings_start, styles_start) = struct.unpack_from('<IIIII', d, off + 8)
    is_utf8 = bool(flags & FLAG_UTF8)
    ob = off + hsz
    sb = off + strings_start
    out = []
    for i in range(count):
        so = struct.unpack_from('<I', d, ob + i * 4)[0]
        p = sb + so
        if is_utf8:
            _, p = read_len8(d, p)
            bl, p = read_len8(d, p)
            out.append(d[p:p + bl].decode('utf-8', 'surrogatepass'))
        else:
            n, p = read_len16(d, p)
            out.append(d[p:p + n * 2].decode('utf-16-le', 'surrogatepass'))
    return {'flags': flags, 'size': size, 'count': count,
            'is_utf8': is_utf8, 'hsz': hsz}, out


FLAG_UTF8 = 0x0100


def enc_len8(n):
    if n < 0x80:
        return bytes([n])
    return bytes([0x80 | ((n >> 8) & 0x7F), n & 0xFF])


def enc_len16(n):
    if n < 0x8000:
        return struct.pack('<H', n)
    return struct.pack('<H', (0x8000 | ((n >> 16) & 0x7FFF))) + struct.pack('<H', n & 0xFFFF)


def build_pool(strings, flags):
    is_utf8 = bool(flags & FLAG_UTF8)
    offsets = []
    blob = bytearray()
    for s in strings:
        offsets.append(len(blob))
        if is_utf8:
            b = s.encode('utf-8', 'surrogatepass')
            u16 = len(s.encode('utf-16-le', 'surrogatepass')) // 2
            blob += enc_len8(u16) + enc_len8(len(b)) + b + b'\x00'
        else:
            b = s.encode('utf-16-le', 'surrogatepass')
            blob += enc_len16(len(b) // 2) + b + b'\x00\x00'
    while len(blob) % 4:
        blob += b'\x00'
    hsz = 28
    off_bytes = b''.join(struct.pack('<I', o) for o in offsets)
    strings_start = hsz + len(off_bytes)
    size = strings_start + len(blob)
    return struct.pack('<HHIIIIII', RES_STRING_POOL_TYPE, hsz, size,
                       len(strings), 0, flags, strings_start, 0) + off_bytes + blob


# ---------------------------------------------------------------- 节点解析


class Node:
    __slots__ = ('off', 'size', 'data', 'kind', 'name_idx', 'attrs', 'raw')

    def __init__(self, off, size, kind, raw):
        self.off = off
        self.size = size
        self.kind = kind
        self.raw = raw
        self.name_idx = None
        self.attrs = []   # list of (ns, name_idx, raw_idx, type, data)


def parse_body(d, base, end):
    """遍历 StringPool 之后的 chunk，产出 Node 列表。"""
    nodes = []
    p = base
    while p + 8 <= end:
        typ, hsz, size = struct.unpack_from('<HHI', d, p)
        if hsz < 8 or size < 8 or p + size > end:
            break
        raw = d[p:p + size]
        if typ == RES_XML_START_ELEMENT_TYPE:
            n = Node(p, size, typ, raw)
            # START_ELEMENT 实测布局（用 hexdump 核对过）：
            #   0   type(2) headerSize(2) size(4)
            #   8   lineNumber(4) comment(4)
            #   16  ns(4)
            #   20  name(4)
            #   24  attributeStart(2) attributeSize(2) attributeCount(2)
            #       idIndex(2) classIndex(2) styleIndex(2)   → 到 36
            #   36  ...
            #
            # 属性区绝对位置 = p + 24 + attributeStart。
            # 实测 attributeStart=20 → p+44，该处正好是 ns=0xFFFFFFFF。
            # （踩坑记录：写成 p+attr_start 会落在 attributeStart 字段本身；
            #   写成 p+16+attr_start 会落在 name 索引上，两者都会错位。）
            n.name_idx = struct.unpack_from('<I', d, p + 20)[0]
            attr_start, attr_size, attr_count = struct.unpack_from('<HHH', d, p + 24)
            if attr_size == 0:
                attr_size = 20
            attrs_base = p + 16 + attr_start
            for i in range(attr_count):
                a = attrs_base + i * attr_size
                if a + 20 > p + size:
                    break
                ns = struct.unpack_from('<I', d, a)[0]
                nm = struct.unpack_from('<I', d, a + 4)[0]
                rawv = struct.unpack_from('<I', d, a + 8)[0]
                vsize, res0, tsz = struct.unpack_from('<HBB', d, a + 12)
                data = struct.unpack_from('<I', d, a + 16)[0]
                n.attrs.append([ns, nm, rawv, tsz, data])
            nodes.append(n)
        elif typ == RES_XML_END_ELEMENT_TYPE:
            n = Node(p, size, typ, raw)
            n.name_idx = struct.unpack_from('<I', d, p + 20)[0]
            nodes.append(n)
        else:
            nodes.append(Node(p, size, typ, raw))
        p += size
    return nodes


# ---------------------------------------------------------------- 改写


def attr_str(pool, a):
    """取属性对应的字符串（raw 优先，否则 data 当索引）。"""
    _, nm, rawv, tsz, data = a
    if rawv != ATTR_NAME_INDEX and rawv < len(pool):
        return pool[rawv]
    if tsz == 0x03 and data < len(pool):
        return pool[data]
    return None


def attr_name(pool, a):
    nm = a[1]
    return pool[nm] if nm < len(pool) else ''


def main():
    if len(sys.argv) < 4:
        print(__doc__)
        return 2

    src, dst = sys.argv[1], sys.argv[2]
    args = sys.argv[3:]

    replacements = {}
    drop_components = set()
    drop_metas = set()
    repoint = {}          # old activity name -> new activity name（保留节点，只改名）

    i = 0
    while i < len(args):
        a = args[i]
        if a == '--replace':
            replacements[args[i + 1]] = args[i + 2]
            i += 3
        elif a == '--drop-component':
            drop_components.add(args[i + 1])
            i += 2
        elif a == '--drop-meta':
            drop_metas.add(args[i + 1])
            i += 2
        elif a == '--repoint-activity':
            repoint[args[i + 1]] = args[i + 2]
            i += 3
        else:
            raise SystemExit('未知参数 ' + a)

    d = open(src, 'rb').read()
    typ, hsz, total = struct.unpack_from('<HHI', d, 0)
    if typ != RES_XML_TYPE:
        raise SystemExit('不是 AXML')

    pool_off = hsz
    pinfo, pool = parse_pool(d, pool_off)
    pool_end = pool_off + pinfo['size']

    # ResourceMap 紧跟 pool
    p = pool_end
    head_extra = b''
    while p + 8 <= total:
        t, _, s = struct.unpack_from('<HHI', d, p)
        if t == RES_XML_RESOURCE_MAP_TYPE:
            head_extra += d[p:p + s]
            p += s
        else:
            break
    body_start = p
    nodes = parse_body(d, body_start, total)

    print('原：池 %d 串，节点 %d 个' % (len(pool), len(nodes)))

    # ---- 1. 字符串替换（含新增）
    new_pool = list(pool)
    for old, new in replacements.items():
        if old in new_pool:
            idx = new_pool.index(old)
            new_pool[idx] = new
            print('  替换 %r -> %r' % (old, new))
        else:
            print('  [跳过] 池里没有 %r' % old)

    # ---- 2. 找出要删除的 START..END 区段
    # 先算每个 START_ELEMENT 对应的 END 下标
    def find_block(nodes, start_i):
        depth = 0
        for j in range(start_i, len(nodes)):
            if nodes[j].kind == RES_XML_START_ELEMENT_TYPE:
                depth += 1
            elif nodes[j].kind == RES_XML_END_ELEMENT_TYPE:
                depth -= 1
                if depth == 0:
                    return j
        return None

    drop_ranges = []
    for idx, n in enumerate(nodes):
        if n.kind != RES_XML_START_ELEMENT_TYPE:
            continue
        tag = pool[n.name_idx]
        comp = None
        for a in n.attrs:
            if attr_name(pool, a) == 'name':
                comp = attr_str(pool, a)
                break
        if tag in ('activity', 'service', 'receiver', 'provider') and comp in drop_components:
            end = find_block(nodes, idx)
            if end:
                drop_ranges.append((idx, end))
                print('  删除组件 <%s name=%s> [%d..%d]' % (tag, comp, idx, end))
        elif tag == 'meta-data' and comp in drop_metas:
            end = find_block(nodes, idx)
            if end:
                drop_ranges.append((idx, end))
                print('  删除 meta-data %s [%d..%d]' % (comp, idx, end))

    dropped = set()
    for s, e in drop_ranges:
        for k in range(s, e + 1):
            dropped.add(k)

    # ---- 3. repoint activity（保留节点，只改 android:name）
    #
    # 为什么不先删再改名：
    #   MainActivity 的节点下面挂着 intent-filter（含 LAUNCHER 分类）。
    #   把它整块删掉，launcher 就没了，图标点不开。
    #   而「保留节点、把 name 改成 dex 里真实存在的类」既保住 launch 入口，
    #   也不用再造一个新的 intent-filter。
    if repoint:
        for idx, n in enumerate(nodes):
            if n.kind != RES_XML_START_ELEMENT_TYPE:
                continue
            if pool[n.name_idx] != 'activity':
                continue
            if idx in dropped:
                continue
            cur = None
            for a in n.attrs:
                if attr_name(pool, a) == 'name':
                    cur = attr_str(pool, a)
                    break
            if cur in repoint:
                newname = repoint[cur]
                if newname not in new_pool:
                    new_pool.append(newname)
                ni = new_pool.index(newname)
                for a in n.attrs:
                    if attr_name(pool, a) == 'name':
                        print('  改 activity name: %r -> %r' % (cur, newname))
                        a[2] = ni
                        a[4] = ni
                        a[3] = 0x03   # 字符串类型

    # ---- 4. 重建
    pool_bytes = build_pool(new_pool, pinfo['flags'])

    body = bytearray()
    for idx, n in enumerate(nodes):
        if idx in dropped:
            continue
        if n.kind == RES_XML_START_ELEMENT_TYPE:
            raw = bytearray(n.raw)
            # 重写属性（launcher/repoint 可能改了索引）
            # base 必须和解析时一致：24 是 attributeStart 字段的位置，
            # 属性区起点 = 该位置 + attr_start。raw 是从节点起点拷贝的，
            # 所以 raw 内偏移也是 24 + attr_start。
            attr_start, attr_size, attr_count = struct.unpack_from('<HHH', n.raw, 24)
            if attr_size == 0:
                attr_size = 20
            base0 = 16 + attr_start
            for ai, a in enumerate(n.attrs):
                base = base0 + ai * attr_size
                struct.pack_into('<I', raw, base + 8, a[2])    # rawValue 索引
                struct.pack_into('<I', raw, base + 16, a[4])   # data
                raw[base + 15] = a[3]                          # type
            body += raw
        else:
            body += n.raw

    new_total = hsz + len(pool_bytes) + len(head_extra) + len(body)
    out = struct.pack('<HHI', RES_XML_TYPE, hsz, new_total) + pool_bytes + head_extra + bytes(body)

    open(dst, 'wb').write(out)
    print('输出 %s：%d 字节（原 %d），删节点 %d 个'
          % (dst, len(out), len(d), len(dropped)))
    return 0


if __name__ == '__main__':
    sys.exit(main())