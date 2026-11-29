#!/usr/bin/env python3
"""把 javap -p -s 的输出转成 (类, 方法名+描述符) 清单，输出为 TSV。

只取 com.battstat 下的类。

映射规则：
- 构造器  javap 显示为 "public com.battstat.Foo();"  →  <init>
- 静态块  javap 显示为 "static {};"                 →  <clinit>
- 其余    取方法名（去掉泛型、包名、参数名）

注意：javap 输出是 CRLF，必须同时剥掉 \r。
"""
import re
import sys

cls_re = re.compile(r'^(?:public |final |abstract |private |protected |static )*'
                    r'(?:class|interface|enum) ([\w.$]+)')
desc_re = re.compile(r'^\s+descriptor: (\S+)\s*$')
member_re = re.compile(r'^\s+(?!descriptor:)(.*\S);\s*$')


def method_name(decl, cls):
    """从成员声明行推出方法名。不是方法（字段）时返回 None。"""
    if decl.strip() == 'static {}':
        return '<clinit>'
    if '(' not in decl:
        return None
    # 去掉返回类型/修饰符，只保留 "名字(参数)" 这段
    head = decl.split('(')[0].strip()
    if not head:
        return None
    token = head.split()[-1]          # 去掉修饰符和返回类型
    token = token.split('<')[0]       # 去掉泛型
    if token == cls or token.endswith('.' + cls.split('.')[-1]):
        return '<init>'
    return token.split('.')[-1]


def main(path):
    cur = None
    pending = None
    for raw in open(path, encoding='utf-8', errors='replace'):
        line = raw.rstrip('\r\n')
        m = cls_re.match(line)
        if m:
            cur = m.group(1)
            pending = None
            continue
        m = desc_re.match(line)
        if m:
            if cur and pending is not None:
                name = method_name(pending, cur)
                if name:
                    print(f'{cur}\t{name}{m.group(1)}')
            pending = None
            continue
        m = member_re.match(line)
        if m:
            pending = m.group(1).strip()
            continue
        if line.strip() == '':
            pending = None


if __name__ == '__main__':
    main(sys.argv[1])