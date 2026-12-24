#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Flux Decor 时间格式串解析器（自实现，规格见 docs/flux-format-spec.md）

不包含任何 Flux Decor 的代码，只按规格重写。
已用 4 个真实预设验证过块解析正确，见文件末尾的 __main__。

用途：
    python3 flux_format.py '<格式串>'
    python3 flux_format.py --file preset.txt
    python3 flux_format.py --selftest

设计要点（都是实测踩过的）：
  1. 块用 \{([^}]*)\} 切，全局参数块要单独识别、不进块列表
  2. 键值分隔符是 , 或 ，；键值内部用 = 或 ： 或 :
  3. 「偏移=9,10」里的逗号不是键值分隔符 —— 必须拼回（这一条踩过）
  4. 「整体位置=0,-10」同理
  5. 占位符要最长优先匹配：GZSC 先于 SC、CPUWD 先于 WD、N月e 先于 N
  6. 颜色/大小支持按位序列：颜色=1红2绿3紫5蓝、大小=/15/15/////8/8
"""
import re
import sys
import json

# ---------------------------------------------------------------- 正则

RE_BLOCK = re.compile(r'\{([^}]*)\}', re.S)
RE_GLOBAL = re.compile(r'\{\s*全局参数\s*[：:]\s*([^}]*)\}', re.S)
RE_SPLIT = re.compile(r'[,，]')
RE_PAIR = re.compile(r'^\s*([^=：:]+?)\s*[=：:]\s*(.*)$', re.S)

# 值是「两个数」的键：切分后要把被逗号劈开的第二个数拼回来
TWO_NUM_KEYS = {'偏移', '整体位置', '时间位置左右'}

# 全局参数的别名 → 规范名
GLOBAL_ALIAS = {
    '时间整体宽度': '整体宽度',
    '时间整体高度': '整体高度',
    '时间整体行距': '整体行距',
    '时间位置左右': '整体位置',
    '时间位置上下': '整体位置',
    '时间对齐方式': '对齐方式',
}

# ---------------------------------------------------------------- 块解析


def parse_block(inner):
    """把 {k=v,k=v} 的内部解析成 dict。"""
    d = {}
    parts = RE_SPLIT.split(inner)
    i = 0
    while i < len(parts):
        p = parts[i].strip()
        if not p:
            i += 1
            continue
        m = RE_PAIR.match(p)
        if not m:
            # 没有键值分隔符的碎片，丢弃（通常是拼接过一次残留）
            i += 1
            continue
        k = m.group(1).strip()
        v = m.group(2).strip()
        # 拼回被逗号劈开的第二个坐标
        if k in TWO_NUM_KEYS and i + 1 < len(parts):
            nxt = parts[i + 1].strip()
            if nxt and not RE_PAIR.match(nxt):
                v = v + ',' + nxt
                i += 1
        d[k] = v
        i += 1
    return d


def parse_format(fmt):
    """返回 (全局参数字典, 块列表)。块按出现顺序，绘制时就是图层顺序。"""
    fmt = fmt.replace('\r\n', '\n').replace('\r', '\n')

    g = {}
    m = RE_GLOBAL.search(fmt)
    if m:
        g = parse_block(m.group(1))
        # 归一化别名
        for a, canon in list(GLOBAL_ALIAS.items()):
            if a in g and canon not in g:
                g[canon] = g.pop(a)

    blocks = []
    for mm in RE_BLOCK.finditer(fmt):
        if RE_GLOBAL.fullmatch(mm.group(0)):
            continue
        b = parse_block(mm.group(1))
        if b:
            blocks.append(b)
    return g, blocks


# ---------------------------------------------------------------- 序列语法


def parse_color_sequence(s):
    """
    颜色=1红2绿3紫5蓝
    → {1:'红', 2:'绿', 3:'紫', 5:'蓝'}
    规则（Flux Decor 帮助原文）：按显示出来的字从 1 号位开始上色，
    没写的号位保持原色，多写的号位不处理。
    """
    out = {}
    for m in re.finditer(r'(\d+)([^\d]+)', s):
        out[int(m.group(1))] = m.group(2).strip()
    return out


def parse_size_sequence(s):
    """
    大小=/15/15/////8/8
    → {1:15.0, 2:15.0, 7:8.0, 8:8.0}

    规则（Flux Decor 帮助原文）：
      "按显示出来的字从 1 号位设字号，空位保持原大小，多写的号位不处理"

    关键：字符串若**以 / 开头**，那个 / 只是引导符，不计入位次。
    实测 /15/15/////8/8 按 / 切分得到：
        ['', '15', '15', '', '', '', '', '8', '8']
         引导  位1   位2  位3 位4 位5 位6  位7   位8
    所以位 1=15、位 2=15、位 7=8、位 8=8。
    """
    if s.startswith('/'):
        s = s[1:]          # 去掉引导符
    out = {}
    for idx, part in enumerate(s.split('/'), start=1):
        part = part.strip()
        if part and re.fullmatch(r'-?[\d.]+', part):
            out[idx] = float(part)
    return out


def apply_sequence_to_text(text, seq, default=None):
    """
    把序列按字符位置套到渲染后的文本上。
    返回 [(char, value_or_None), ...]
    """
    return [(ch, seq.get(i + 1, default)) for i, ch in enumerate(text)]


# ---------------------------------------------------------------- 占位符表

# 顺序 = 最长优先。同一前缀的长的排前面。
PLACEHOLDERS = [
    # ---- 节日倒计时（带 = 参数，要单独处理）
    ('NL=', 'lunar_countdown'),
    ('GL=', 'solar_countdown'),
    # ---- 天气
    ('TQ1', 'weather_city'), ('TQ2', 'weather_cond'), ('TQ3', 'weather_temp'),
    ('TQ4', 'weather_low'), ('TQ5', 'weather_high'), ('TQ6', 'weather_humid'),
    ('TQ7', 'weather_aqi'), ('TQ8', 'weather_wind'),
    # ---- 电池
    ('CPUWD', 'cpu_temp'), ('WDX', 'batt_temp_alt'), ('WD', 'batt_temp'),
    ('DL', 'batt_level'), ('CFD', 'current'), ('GHW', 'power_W'),
    ('GHw', 'power_w'), ('GH', 'power'),
    # ---- 干支时辰（必须在 SC 之前）
    ('GZSC', 'ganzhi_shichen'),
    ('SC', 'shichen'),
    ('JQ', 'jieqi'),
    # ---- 农历（N 和 e 是定界符，中间是字面量）
    ('N月e', 'lunar_md'),
    # ---- 星期
    ('E1', 'weekday1'), ('E', 'weekday'),
    # ---- 时段
    ('aa', 'period_exact'), ('a', 'am_pm'),
    # ---- 时间日期（长的在前）
    ('HH', 'hour24'), ('H', 'hour24_1'),
    ('mm', 'minute'), ('m', 'minute_1'),
    ('ss', 'second'), ('s', 'second_1'),
    ('MM', 'month'), ('M', 'month_1'),
    ('dd', 'day'), ('d', 'day_1'),
    # ---- 干支年/月、生肖
    ('YY', 'ganzhi_year'), ('NN', 'ganzhi_month'), ('A', 'zodiac'),
    # ---- 距周几
    ('zm7', 'to_sun'), ('zm6', 'to_sat'), ('zm5', 'to_fri'),
    ('zm4', 'to_thu'), ('zm3', 'to_wed'), ('zm2', 'to_tue'),
    ('zm1', 'to_mon'),
]

# 绝对值前缀（/GH 取绝对值而不是带符号）
ABS_PREFIX = '/'

# 分隔符：Flux Decor 用两个控制字符，我们自选，只要前后一致。
# 见 docs/flux-format-spec.md 第八节：兼容性只要求自洽，不要求字节一致。
SEP = '\u0001'
SEP_ABS = '\u0002'


def tokenize(template):
    """
    把模板切成 [(kind, text)]，kind 是 'ph' 或 'lit'。
    用最长优先匹配。
    """
    out = []
    i = 0
    n = len(template)
    lit = []
    while i < n:
        # 先看是不是绝对值写法 /XX
        matched = None
        if template.startswith(ABS_PREFIX, i):
            for ph, name in PLACEHOLDERS:
                if template.startswith(ph, i + 1):
                    matched = (ABS_PREFIX + ph, name, True)
                    break
        if not matched:
            for ph, name in PLACEHOLDERS:
                if template.startswith(ph, i):
                    matched = (ph, name, False)
                    break
        if matched:
            if lit:
                out.append(('lit', ''.join(lit)))
                lit = []
            out.append(('ph', matched))
            i += len(matched[0])
        else:
            lit.append(template[i])
            i += 1
    if lit:
        out.append(('lit', ''.join(lit)))
    return out


def render(template, values):
    """
    渲染模板。values 是 {占位符名: 字符串或数值}。
    没给值的占位符保留原样（便于发现漏配）。
    """
    tokens = tokenize(template)
    out = []
    for kind, payload in tokens:
        if kind == 'lit':
            out.append(payload)
            continue
        ph, name, is_abs = payload
        if name in ('lunar_countdown', 'solar_countdown'):
            # NL=节日名 / GL=节日名 —— 参数在 = 之后，由调用方处理
            out.append(values.get(ph, ph))
            continue
        if name not in values:
            out.append(ph)
            continue
        v = values[name]
        if is_abs:
            try:
                v = abs(float(v))
                v = ('%g' % v)
            except (TypeError, ValueError):
                pass
        out.append(str(v))
    return ''.join(out)


# ---------------------------------------------------------------- 自测


SELFTEST_PRESETS = {
    '留白时序': (
        '{全局参数:整体行距=-4,整体高度=60,整体宽度=110,整体位置=0,-10}\n'
        '{格式=SC,大小=15,文字颜色=白,偏移=15}\n'
        '{格式=HH:mm,大小=20,偏移=2,13}'
    ),
    '轻简气泡-片段': (
        '{全局参数:整体行距=-4,整体高度=59,整体宽度=125}\n'
        '{格式=M/d,大小=16,颜色=白,偏移=9,10}\n'
        '{格式=N月e,大小=16,换行=1,颜色=白,偏移=1,10}\n'
        '{格式=SC,大小=17,颜色=黑,偏移=7,-10}'
    ),
    '素时温耗': (
        '{全局参数:整体行距=0,整体宽度=128}\n'
        '{格式=HH:mm:ss,偏移=0,0}\n'
        '{换行=1}\n'
        '{格式=EWD℃GHw,大小=15,偏移=1,-9}'
    ),
    '异色极简': (
        '{全局参数:整体宽度=130}\n'
        '{格式=HH:mmss,颜色=1红,大小=//////18/18}'
    ),
}


def _selftest():
    ok = fail = 0

    def check(cond, msg):
        nonlocal ok, fail
        if cond:
            ok += 1
        else:
            fail += 1
            print('  FAIL:', msg)

    print('== 1. 块解析 ==')
    for name, s in SELFTEST_PRESETS.items():
        g, bs = parse_format(s)
        print(' ', name, '| 全局', g, '| 块数', len(bs))
        for i, b in enumerate(bs, 1):
            print('    块%d' % i, b)

    print('\n== 2. 双坐标不被劈开 ==')
    g, bs = parse_format(SELFTEST_PRESETS['轻简气泡-片段'])
    check(bs[0].get('偏移') == '9,10', '偏移=9,10 被劈开: %r' % bs[0].get('偏移'))
    check(bs[2].get('偏移') == '7,-10', '偏移=7,-10 被劈开')

    print('\n== 3. 全局参数别名归一 ==')
    g2, _ = parse_format('{全局参数:时间整体宽度=120,时间对齐方式=1}')
    check(g2.get('整体宽度') == '120', '别名 时间整体宽度 未归一: %r' % g2)
    check(g2.get('对齐方式') == '1', '别名 时间对齐方式 未归一: %r' % g2)

    print('\n== 4. 中文逗号与中文冒号 ==')
    g3, bs3 = parse_format('{全局参数：整体宽度=100}{格式=HH:mm，大小=20}')
    check(g3.get('整体宽度') == '100', '中文冒号解析失败: %r' % g3)
    check(bs3[0].get('格式') == 'HH:mm', '中文逗号解析失败: %r' % bs3)

    print('\n== 5. 序列语法 ==')
    c = parse_color_sequence('1红2绿3紫5蓝')
    check(c == {1: '红', 2: '绿', 3: '紫', 5: '蓝'}, '颜色序列: %r' % c)
    z = parse_size_sequence('//////18/18')
    check(z == {6: 18.0, 7: 18.0}, '大小序列: %r' % z)
    z2 = parse_size_sequence('/15/15/////8/8')
    check(z2 == {1: 15.0, 2: 15.0, 7: 8.0, 8: 8.0}, '大小序列2: %r' % z2)

    print('\n== 6. 占位符最长优先 ==')
    t = tokenize('EWD℃GHw')
    names = [p[1][1] for p in t if p[0] == 'ph']
    print('  EWD℃GHw →', names)
    check('cpu_temp' not in names, 'CPUWD 误匹配')

    t2 = tokenize('GZSC')
    n2 = [p[1][1] for p in t2 if p[0] == 'ph']
    check(n2 == ['ganzhi_shichen'], 'GZSC 未最长匹配: %r' % n2)

    t3 = tokenize('CPUWD')
    n3 = [p[1][1] for p in t3 if p[0] == 'ph']
    check(n3 == ['cpu_temp'], 'CPUWD 未最长匹配: %r' % n3)

    t4 = tokenize('N月e')
    n4 = [p[1][1] for p in t4 if p[0] == 'ph']
    check(n4 == ['lunar_md'], 'N月e 未匹配: %r' % n4)

    print('\n== 7. 渲染 ==')
    vals = {
        'hour24': '14', 'minute': '35', 'second': '07',
        'weekday': '星期三', 'shichen': '未时',
        'batt_temp': '32', 'power_w': '3.5',
    }
    r = render('HH:mm:ss', vals)
    check(r == '14:35:07', '渲染 HH:mm:ss: %r' % r)
    r2 = render('EWD℃GHw', {**vals, 'weekday': '三'})
    print('  EWD℃GHw →', r2)
    r3 = render('/GH', {'power': '-3.5'})
    check(r3 == '3.5', '绝对值渲染: %r' % r3)

    print('\n== 结果: OK=%d FAIL=%d ==' % (ok, fail))
    return 0 if fail == 0 else 1


# ---------------------------------------------------------------- CLI


def main():
    if '--selftest' in sys.argv:
        return _selftest()

    if '--file' in sys.argv:
        p = sys.argv[sys.argv.index('--file') + 1]
        fmt = open(p, encoding='utf-8').read()
    elif len(sys.argv) > 1:
        fmt = sys.argv[1]
    else:
        print(__doc__)
        return 2

    g, blocks = parse_format(fmt)
    print('全局参数:', json.dumps(g, ensure_ascii=False, indent=1))
    print('块数:', len(blocks))
    for i, b in enumerate(blocks, 1):
        print('  块%d:' % i, json.dumps(b, ensure_ascii=False))

        if '格式' in b:
            tpl = b['格式']
            if tpl:
                print('       占位符:', [p[1][1] for p in tokenize(tpl) if p[0] == 'ph'])
        if '颜色' in b and re.search(r'\d', b['颜色']):
            print('       颜色序列:', parse_color_sequence(b['颜色']))
        if '大小' in b and '/' in b['大小']:
            print('       大小序列:', parse_size_sequence(b['大小']))
    return 0


if __name__ == '__main__':
    sys.exit(main())