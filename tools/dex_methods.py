#!/usr/bin/env python3
"""最小 DEX 解析器：列出 com/battstat/ 下每个类的方法名 + 描述符。

关键点（上一轮踩过的坑，这里按规范实现）：
- method_idx_diff 在 direct_methods 和 virtual_methods 两组内各自从 0 累加，
  两组之间必须重置计数器，否则会读到别的类的方法。
- class_data_item 的 uleb128 字段顺序：
    static_fields_size, instance_fields_size,
    direct_methods_size, virtual_methods_size,
    [static fields...], [instance fields...],
    [direct methods...], [virtual methods...]
"""
import struct
import sys


def read_uleb(buf, off):
    result = 0
    shift = 0
    while True:
        b = buf[off]
        off += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80):
            return result, off
        shift += 7


def skip_uleb(buf, off, n):
    for _ in range(n):
        _, off = read_uleb(buf, off)
    return off


def parse(path):
    data = open(path, 'rb').read()
    assert data[:4] == b'dex\n', 'not a dex file'
    (string_ids_size, string_ids_off,
     type_ids_size, type_ids_off,
     proto_ids_size, proto_ids_off,
     field_ids_size, field_ids_off,
     method_ids_size, method_ids_off,
     class_defs_size, class_defs_off) = struct.unpack_from('<12I', data, 0x38)

    def u4(off):
        return struct.unpack_from('<I', data, off)[0]

    def u2(off):
        return struct.unpack_from('<H', data, off)[0]

    # string table
    strings = []
    for i in range(string_ids_size):
        s_off = u4(string_ids_off + 4 * i)
        # UTF-8 length as uleb128, then MUTF-8 bytes terminated by 0
        _, p = read_uleb(data, s_off)
        end = data.index(b'\x00', p)
        strings.append(data[p:end].decode('utf-8', 'replace'))

    # type table
    types = [strings[u4(type_ids_off + 4 * i)] for i in range(type_ids_size)]

    # proto table
    protos = []
    for i in range(proto_ids_size):
        base = proto_ids_off + 12 * i
        shorty_idx = u4(base)
        return_type_idx = u4(base + 4)
        params_off = u4(base + 8)
        params = []
        if params_off:
            n = u4(params_off)
            for k in range(n):
                params.append(types[u2(params_off + 4 + 2 * k)])
        protos.append((types[return_type_idx], tuple(params)))

    # method table
    # method_id_item: class_idx(u2) proto_idx(u2) name_idx(u4)
    # 注意偏移：proto_idx 在 +2，name_idx 在 +4。写成 +6 会读到 name_idx 的高半字。
    methods = []
    for i in range(method_ids_size):
        base = method_ids_off + 8 * i
        methods.append((types[u2(base)], strings[u4(base + 4)], u2(base + 2)))

    out = {}
    for i in range(class_defs_size):
        base = class_defs_off + 32 * i
        cls_idx = u4(base)
        class_data_off = u4(base + 24)
        cls = types[cls_idx]
        if not cls.startswith('Lcom/battstat/'):
            continue
        cls_name = cls[1:-1].replace('/', '.')
        entries = []
        if class_data_off:
            p = class_data_off
            sf, p = read_uleb(data, p)
            inf, p = read_uleb(data, p)
            dm, p = read_uleb(data, p)
            vm, p = read_uleb(data, p)
            for _ in range(sf + inf):
                _, p = read_uleb(data, p)   # field_idx_diff
                _, p = read_uleb(data, p)   # access_flags
            for group in (dm, vm):
                idx = 0
                for _ in range(group):
                    diff, p = read_uleb(data, p)
                    access, p = read_uleb(data, p)
                    code_off, p = read_uleb(data, p)
                    idx += diff           # 组内累加
                    clsv, name, proto_idx = methods[idx]
                    ret, params = protos[proto_idx]
                    # params 里已经是完整描述符（Lj/...; 或 I），不要再补 ';'
                    desc = '(' + ''.join(params) + ')' + ret
                    entries.append((name, desc, access))
                # 组间 idx 不继承，下一组重新从 0 累加
        out[cls_name] = entries
    return out


if __name__ == '__main__':
    res = parse(sys.argv[1])
    total = 0
    for cls in sorted(res):
        print(f'=== {cls} ({len(res[cls])} methods)')
        for name, desc, acc in res[cls]:
            print(f'    {name}{desc}')
            total += 1
    print(f'--- classes={len(res)} methods={total}')