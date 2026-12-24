#!/usr/bin/env python3
"""Android 二进制 XML（AXML）编码器。

为什么需要这个：
  本机没有 aapt/aapt2（它们是 x86_64 qemu wrapper，报
  "qemu-x86_64-static: inaccessible or not found"）。
  而 apksigner 与 Android 包管理器都要求 AndroidManifest.xml 是
  二进制 AXML，纯文本 XML 会报：
      malformed binary resource: AndroidManifest.xml
      Caused by: No XML chunk in file

  所以只能自己把文本 XML 编码成 AXML。

AXML 结构（自底向上）：
  ResChunk_header { type:u16, headerSize:u16, size:u32 }
    ├─ RES_XML_TYPE (0x0003)
    ├─ StringPool   (0x0001)
    ├─ ResourceMap  (0x0180)  属性名 → 资源 ID 的映射，顺序必须与属性名字符串一致
    └─ 一系列 XML 节点：
         START_NAMESPACE (0x0100)
         START_ELEMENT   (0x0102)
         END_ELEMENT     (0x0103)
         END_NAMESPACE   (0x0101)

坑（都实测过）：
1. StringPool 是 UTF-8 格式时，长度前缀是「字符数」和「字节数」两个
   uleb128 变体，不是简单的 u32。写错整个包都解析不了。
2. ResourceMap 的条目顺序必须和属性名字符串在 StringPool 里的顺序一致，
   否则属性会被错误解析。
3. android 命名空间前缀必须申请："http://schemas.android.com/apk/res/android"
4. 属性值类型：字符串用 TYPE_STRING，整数用 TYPE_INT_DEC，布尔用
   TYPE_INT_BOOLEAN，引用用 TYPE_REFERENCE。
5. 每个属性还要带 data 字段（16 字节），字符串属性的 data 是索引，
   整数属性直接放数值。
"""
import struct
import sys

# chunk types
RES_NULL_TYPE = 0x0000
RES_STRING_POOL_TYPE = 0x0001
RES_XML_TYPE = 0x0003
RES_XML_START_NAMESPACE_TYPE = 0x0100
RES_XML_END_NAMESPACE_TYPE = 0x0101
RES_XML_START_ELEMENT_TYPE = 0x0102
RES_XML_END_ELEMENT_TYPE = 0x0103
RES_XML_RESOURCE_MAP_TYPE = 0x0180

# string pool flags
UTF8_FLAG = 0x00000100

# Res_value data types
TYPE_NULL = 0x00
TYPE_REFERENCE = 0x01
TYPE_ATTRIBUTE = 0x02
TYPE_STRING = 0x03
TYPE_FLOAT = 0x04
TYPE_INT_DEC = 0x10
TYPE_INT_HEX = 0x11
TYPE_INT_BOOLEAN = 0x12


def _uleb128(v):
    out = bytearray()
    while True:
        b = v & 0x7F
        v >>= 7
        if v:
            out.append(b | 0x80)
        else:
            out.append(b)
            break
    return bytes(out)


class StringPool:
    """AXML 的字符串池。默认 UTF-8 编码。"""

    def __init__(self):
        self.strings = []
        self.index = {}

    def add(self, s):
        if s is None:
            return -1
        if s in self.index:
            return self.index[s]
        i = len(self.strings)
        self.index[s] = i
        self.strings.append(s)
        return i

    def build(self):
        # 用 UTF-16：与系统 APK 的 StringPool 一致（flags=0），
        # 且每串长度就是 u16 字符数，不像 UTF-8 要写两个 uleb128 长度
        # （字符数 + 字节数），少一个出错点。
        offsets = []
        data = bytearray()
        for s in self.strings:
            offsets.append(len(data))
            raw = s.encode('utf-16-le')
            data += struct.pack('<H', len(raw) // 2)   # 字符数
            data += raw
            data += b'\x00\x00'                        # 终止符
        while len(data) % 4:
            data += b'\x00'

        strings_start = 28 + 4 * len(self.strings)
        header_size = 28
        total = strings_start + len(data)

        buf = bytearray()
        buf += struct.pack('<HHII', RES_STRING_POOL_TYPE, header_size, total,
                           len(self.strings))
        buf += struct.pack('<I', 0)              # styleCount
        buf += struct.pack('<I', 0)              # flags: 0 = UTF-16
        buf += struct.pack('<I', strings_start)  # stringsStart
        buf += struct.pack('<I', 0)              # stylesStart
        for o in offsets:
            buf += struct.pack('<I', o)
        buf += data
        return bytes(buf)


# 常用 android 属性的资源 ID。
# ResourceMap 里如果缺了某个属性，系统仍能按字符串名匹配，但部分 ROM 的
# PackageParser 只认 ID。这里覆盖 manifest 里最关键的几个。
ATTR_IDS = {
    'theme': 0x01010000,
    'label': 0x01010001,
    'icon': 0x01010002,
    'name': 0x01010003,
    'permission': 0x01010006,
    'exported': 0x01010010,
    'enabled': 0x0101000e,
    'process': 0x01010011,
    'debuggable': 0x0101000f,
    'versionCode': 0x0101021b,
    'versionName': 0x0101021c,
    'minSdkVersion': 0x0101020c,
    'targetSdkVersion': 0x01010270,
    'maxSdkVersion': 0x01010271,
    'screenOrientation': 0x0101001e,
    'configChanges': 0x0101001f,
    'hasCode': 0x0101000c,
    'allowBackup': 0x01010280,
    'supportsRtl': 0x010103af,
    'value': 0x01010024,
    'resource': 0x01010025,
    'required': 0x0101028e,
}

ANDROID_NS = 'http://schemas.android.com/apk/res/android'
ANDROID_PREFIX = 'android'


class Node:
    def __init__(self, tag, attrs=None, children=None):
        self.tag = tag
        self.attrs = attrs or []     # [(ns, name, value, type)]
        self.children = children or []


def _start_namespace(prefix_idx, uri_idx):
    # 真实结构（实测系统 APK）：
    #   ResChunk_header(8) 里 headerSize=16, size=24
    #   body 只有 lineNumber(4)+comment(4)+prefix(4)+uri(4) = 16 字节
    #   但 size 是 24，不是 16+16=32。原因：headerSize 已含前 8 字节 header，
    #   所以 size = headerSize(16) + 剩余 body(8) = 24。
    # 也就是说 lineNumber/comment 已算在 headerSize 内，不能重复计。
    tail = struct.pack('<II', prefix_idx, uri_idx)      # prefix, uri
    head = struct.pack('<HHI', RES_XML_START_NAMESPACE_TYPE, 16, 24)
    head += struct.pack('<II', 1, 0xFFFFFFFF)           # lineNumber, comment
    return head + tail


def _end_namespace(prefix_idx, uri_idx):
    tail = struct.pack('<II', prefix_idx, uri_idx)
    head = struct.pack('<HHI', RES_XML_END_NAMESPACE_TYPE, 16, 24)
    head += struct.pack('<II', 1, 0xFFFFFFFF)
    return head + tail


def _start_element(node, pool, attr_order):
    # 关键：AXML 里"无命名空间"用 -1（0xFFFFFFFF），不是字符串池的空串索引。
    # 实测系统 APK：package 属性的 ns = -1。
    # 之前用 pool.add('') 得到 23，PackageParser 因此读不到 package 属性，
    # 报 parsePackageSplitNames 失败。
    NO_NS_U = 0xFFFFFFFF   # -1 的无符号表示；struct '<I' 只收非负

    attrs = []
    for ns, name, val, typ in node.attrs:
        attr_ns = pool.add(ANDROID_NS) if ns == 'android' else NO_NS_U
        attr_name = pool.add(name)
        if typ == TYPE_STRING:
            # 字符串属性：data 是值在池中的索引，raw 也是同一个索引
            data = pool.add(str(val))
            raw = data
        elif typ == TYPE_INT_BOOLEAN:
            data = 0xFFFFFFFF if val else 0
            raw = None
        else:
            data = int(val)
            raw = None
        # raw_i 只能是池索引或 None；None 打包时转 0xFFFFFFFF
        attrs.append((attr_ns, attr_name, raw, 8, 0, typ, data))

    ext = bytearray()
    ext += struct.pack('<II', NO_NS_U, pool.add(node.tag))  # ns, name
    ext += struct.pack('<HH', 20, 20)      # attributeStart, attributeSize
    ext += struct.pack('<H', len(attrs))   # attributeCount
    ext += struct.pack('<HHH', 0, 0, 0)    # idIndex, classIndex, styleIndex
    for a in attrs:
        ns_i, name_i, raw_i, _, _, typ, data = a
        # 三个字段都是 int32，但 -1 (0xFFFFFFFF) 表示"无"。
        # 用 '<iii' 打包需要先转成有符号，否则溢出。
        def to_i32(v):
            v = int(v) & 0xFFFFFFFF
            return v - 0x100000000 if v & 0x80000000 else v
        raw_pack = -1 if raw_i is None else to_i32(raw_i)
        ext += struct.pack('<iii', to_i32(ns_i), to_i32(name_i), raw_pack)
        ext += struct.pack('<HBBI', 8, 0, typ, data)

    header_size = 16
    size = header_size + len(ext)
    out = struct.pack('<HHI', RES_XML_START_ELEMENT_TYPE, header_size, size)
    out += struct.pack('<II', 1, 0xFFFFFFFF)   # lineNumber, comment
    out += bytes(ext)
    return out


def _end_element(node, pool):
    ext = struct.pack('<II', 0xFFFFFFFF, pool.add(node.tag))  # ns = -1 无命名空间
    header_size = 16
    size = header_size + len(ext)
    out = struct.pack('<HHI', RES_XML_END_ELEMENT_TYPE, header_size, size)
    out += struct.pack('<II', 1, 0xFFFFFFFF)
    out += ext
    return out


def build_manifest(root):
    """root: Node，返回 AXML bytes。"""
    pool = StringPool()
    # 必须先把所有字符串加进池，保证索引稳定
    pool.add('android')
    pool.add(ANDROID_NS)

    def walk_fill(n):
        pool.add(n.tag)
        for ns, name, val, typ in n.attrs:
            pool.add(name)
            if typ == TYPE_STRING:
                pool.add(str(val))
        for c in n.children:
            walk_fill(c)
    walk_fill(root)

    # 属性名按出现顺序建立 ResourceMap
    attr_names = []

    def collect_attrs(n):
        for ns, name, val, typ in n.attrs:
            if name not in attr_names:
                attr_names.append(name)
        for c in n.children:
            collect_attrs(c)
    collect_attrs(root)

    # ResourceMap 的条目必须与 StringPool 一一对应：
    # 第 i 项对应「字符串池第 i 个串」，不是「第 i 个属性名」。
    # 之前按去重属性名生成，导致索引错位，PackageParser 读不到 package 属性。
    resmap_ids = []
    for s in pool.strings:
        resmap_ids.append(ATTR_IDS.get(s, 0))

    # 节点流
    body = bytearray()
    body += _start_namespace(pool.add(ANDROID_PREFIX), pool.add(ANDROID_NS))

    def emit(n):
        body.extend(_start_element(n, pool, None))
        for c in n.children:
            emit(c)
        body.extend(_end_element(n, pool))
    emit(root)
    body += _end_namespace(pool.add(ANDROID_PREFIX), pool.add(ANDROID_NS))

    pool_bytes = pool.build()

    resmap = bytearray()
    resmap += struct.pack('<HHI', RES_XML_RESOURCE_MAP_TYPE, 8, 8 + 4 * len(resmap_ids))
    for rid in resmap_ids:
        resmap += struct.pack('<I', rid)

    total = 8 + len(pool_bytes) + len(resmap) + len(body)
    out = bytearray()
    out += struct.pack('<HHI', RES_XML_TYPE, 8, total)
    out += pool_bytes
    out += resmap
    out += body
    return bytes(out)


def make_manifest(package, version_code, version_name, app_label,
                  min_sdk=33, target_sdk=34, xposed=True):
    """构造一个 Xposed 模块的 manifest 节点树。"""
    app_attrs = [('android', 'label', app_label, TYPE_STRING),
                 ('android', 'hasCode', True, TYPE_INT_BOOLEAN)]
    if xposed:
        app_children = [
            Node('meta-data', [('android', 'name', 'xposedmodule', TYPE_STRING),
                               ('android', 'value', 'true', TYPE_STRING)]),
            Node('meta-data', [('android', 'name', 'xposeddescription', TYPE_STRING),
                               ('android', 'value', app_label, TYPE_STRING)]),
            Node('meta-data', [('android', 'name', 'xposedminversion', TYPE_STRING),
                               ('android', 'value', '82', TYPE_STRING)]),
        ]
    else:
        app_children = []

    uses_sdk = Node('uses-sdk', [
        ('android', 'minSdkVersion', min_sdk, TYPE_INT_DEC),
        ('android', 'targetSdkVersion', target_sdk, TYPE_INT_DEC),
    ])

    root = Node('manifest', [
        ('android', 'versionCode', version_code, TYPE_INT_DEC),
        ('android', 'versionName', version_name, TYPE_STRING),
    ], [
        uses_sdk,
        Node('application', app_attrs, app_children),
    ])
    # package 不是 android 命名空间属性
    root.attrs.append((None, 'package', package, TYPE_STRING))
    return build_manifest(root)


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        print('用法: axml.py <package> <out.xml> [versionName] [versionCode] [label] [minSdk] [targetSdk]')
        return 2
    pkg = sys.argv[1]
    out = sys.argv[2]
    ver = sys.argv[3] if len(sys.argv) > 3 else '1.0.0'
    code = int(sys.argv[4]) if len(sys.argv) > 4 else 100
    label = sys.argv[5] if len(sys.argv) > 5 else 'BattStat'
    mins = int(sys.argv[6]) if len(sys.argv) > 6 else 33
    tgts = int(sys.argv[7]) if len(sys.argv) > 7 else 34
    data = make_manifest(pkg, code, ver, label, mins, tgts)
    with open(out, 'wb') as f:
        f.write(data)
    print(f'wrote {out} ({len(data)} bytes)')
    return 0


if __name__ == '__main__':
    sys.exit(main())