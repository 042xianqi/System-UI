# Flux Decor 完整链路：从格式串到屏幕（2026-11-29 16:15 补充）

**本文件补上 `flux-engine-verified.md` 里缺的渲染层，并纠正其中两处判断错误。**

---

## 零、先纠正上一轮的两个错误

| # | 我上轮写的 | 实测 | 依据 |
|---|---|---|---|
| 1 | `w4/z.java` 是「渲染层」 | **错。`z.java` 是天气数据层**（读 SQLite Cursor / JSON 拿城市、温度、湿度、AQI、风力） | `z.java:1035` `i()` 做城市名清洗，`l(Cursor)` 读 weather 表 |
| 2 | 「给定 21 字段，用 `Paint` + `drawRoundRect` 就能画」 | **错。不是 Canvas 自绘，是 TextView + 多 Span** | `u.java:745` `C()` 返回 `List<e0>`，`d(TextView,v)` 调 `setTextAlignment` / `setLineSpacing` / `LayoutParams` |

这决定了实现路径完全不同：**要复刻就用 `SpannableString` + `ReplacementSpan`，
不是写 `onDraw`。**

---

## 一、完整的四层链路（✅ 逐层代码实测）

```
① 格式串（预设 / 用户自定义）
        │
        ▼  w4.e.e(str)  →  a5.l<List<w4.d>, w4.v>
② 解析：块列表 + 全局参数
        │        ├─ w4.d  每块的 21 个字段
        │        └─ w4.v  全局参数 6 个字段
        ▼  w4.j.p(str)  →  占位符替换成实际文本
③ 渲染数据：文本已替换
        │
        ▼  w4.u.C(context, view, calendar, raw)  →  List<w4.e0>
④ Span 列表：（颜色 int, 字号 float）每字符一项
        │
        ▼  TextView.setText(spannable) + w4.u.d(textView, v)
⑤ 屏幕
```

### 1.1 入口在哪

`w4.u.C(Context, View, Object calendar, String raw)` — `u.java:745`

```java
public final List<e0> C(Context context, View view, Object obj, String str) {
    if (!d1.f13777a.W()) return null;              // 总开关
    if (!contains(str,"颜色=") && !contains(str,"大小=")) return null;  // 没有颜色/大小序列就不走这条路
    List<w4.d> listA = w(str).a();                 // 解析（带缓存）
    if (listA.isEmpty()) return null;
    ...
    for (w4.d dVar : listA) {
        String strP = p(context, obj, dVar.i());   // dVar.i() = 格式串，p() 做占位符替换
        int[]  iArrS = dVar.s();                   // 颜色序列
        float[] fArrT = dVar.t();                  // 字号序列
        for (int i9 = 0; i9 < strP.length(); i9++) {
            // 逐个字符生成 (颜色, 字号) 对
        }
    }
}
```

**关键**：`C()` 只在格式串含 `颜色=` 或 `大小=` 时才返回非 null。
没有序列的预设走另一条普通路径（直接 setText）。

### 1.2 `w()` 解析入口（带缓存）`u.java:570`

```java
private final a w(String str) {
    a aVar = f17071k;
    if (aVar != null && o5.o.c(aVar.f(), str)) return aVar;   // 同一个格式串直接复用
    synchronized (this) {
        ...
        a5.l<List<w4.d>, v> lVarE = e.f16942a.e(str);         // ← 调 e.e()
        List<w4.d> listA = lVarE.a();                          // 块列表
        v vVarB = lVarE.b();                                   // 全局参数
        if (listA.isEmpty()) {
            // 没有解析出块 → 退化为按 \n 数行数
            int i6 = 0;
            for (...) if (str.charAt(i7) == '\n') i6++;
        }
    }
}
```

**单例缓存**：`f17071k` 缓存上一次的解析结果，靠 `str` 相等判断是否复用。

---

## 二、权威占位符清单（✅ `u.java:74` 的正则，比我上轮整理的更全）

```java
private static final w5.j f17070j =
    new w5.j("[HhKkmsSyMdEaDwWF]|GZSC|JQ|SC|NL|zm|CPUWD|WDX|WD|DL|E1|/GH|GH|CFD|TQ|N月|距离|生肖|干支");
```

拆开看：

| 类 | 占位符 | 说明 |
|---|---|---|
| 单字符 | `H h K k m s S y M d E a D w W F` | **DateFormat 字母表子集**。注意含 `w W F`（周/年周/星期几本地化） |
| 4 字 | `GZSC` | 干支时辰 |
| 3 字 | `CPUWD` / `WDX` | CPU 温度 / 电池温度变体 |
| 2 字 | `SC` / `NL` / `zm` / `WD` / `DL` / `E1` / `GH` / `TQ` / `N月` / `距离` / `生肖` / `干支` | |
| 带 `/` | `/GH` | 功耗取绝对值 |

**我上轮漏掉的三个**：`距离`（独立触发词，不只在 `NL=` 里）、`生肖`、`干支`。

### 2.1 重要：这个正则不是用来直接替换的

实测把 `u.java:74` 的正则拿去 `re.findall` 会出现单字符抢先匹配：

```
'SC'      → ['S']              ← S 被单字符类先吃掉，SC 匹配不到
'GZSC'    → ['GZSC']           ← 正常（因为正则里 GZSC 排在前面）
'H H:mm'  → ['H','H','m','m']  ← 正常
```

**但这不代表 Flux 错了。** 这个正则的用途是**判断「这一段是不是纯占位符」**
（配合 `j.s(char)` 的字符白名单），不是拿去 `replaceAll`。

真正的替换逻辑在 `j.p()` 里手动按顺序做：

```java
strM = replace(strM, "E1",   F(now));
strM = replace(strM, "GZSC", q(now));   // 必须在 SC 之前
strM = replace(strM, "SC",   B(hour));
```

**所以自己实现时**：别偷懒用一条正则 `replaceAll`，要按
`GZSC → SC`、`CPUWD → WD` 的顺序逐个手动替换。

### 2.2 正则里的单字符类其实是 DateFormat 字母表

`[HhKkmsSyMdEaDwWF]` 这 15 个字母是 `java.text.SimpleDateFormat` 的模式字母子集
（`H` 时-24 / `h` 时-12 / `K` 时-12-0基 / `k` 时-24-1基 / `m` 分 / `s` 秒 /
`S` 毫秒 / `y` 年 / `M` 月 / `d` 日 / `E` 星期 / `a` 上午下午 / `D` 年日 /
`w` 年周 / `W` 月周 / `F` 月内第几个星期几）。

**这意味着**：这些字符**直接透传给 `DateFormat`**，Flux 不自己实现。
只有非 `DateFormat` 的（`SC`/`GZSC`/`NL`/`zm`/`WD`/`DL`/`GH`/`CFD`/`TQ`/`N月`/`距离`/`生肖`/`干支`/`E1`）
才走自己的替换表。

**注意顺序**：正则里 `CPUWD` 排在 `WD` 前、`GZSC` 排在 `SC` 前 —— 这是正则交替的
**最长优先**要求，实现在 `u.java:74` 就靠这一条写死。

---

## 三、天气数据层（`w4/z.java`，我上轮误判为渲染层）

### 3.1 两个天气正则（✅ `z.java:119,122`）

```java
private static final w5.j f17105c = new w5.j("TQ[1-8]");                        // TQ1..TQ8
private static final w5.j f17106d = new w5.j("TQ(?![1-8])([\\u4e00-\\u9fff]+)"); // TQ杭州市
```

第二个正则的**否定预查 `(?![1-8])`** 是关键：确保 `TQ1` 不会被当成城市名 `TQ1`。
城市名限定 **2–12 个汉字**（`[\\u4e00-\\u9fff]+`，另一个正则限定 `{2,12}市`）。

### 3.2 城市名清洗（✅ `z.java:1035` `i()`）

```java
public final String i(String str) {
    if (str.isEmpty()) return "--";
    // 优先取「XX市」形式
    Matcher m = Pattern.compile("([\\u4e00-\\u9fff]{2,12}市)").matcher(str);
    if (m.find()) return trim(m.group(1), "市");
    return trim(trim(str, "市"), "地区");     // 依次剥掉「市」「地区」后缀
}
```

**实现时照这个做**：先匹配 `2-12字 + 市`，取到就去掉「市」；否则剥「市」再剥「地区」。

### 3.3 天气字段的完整映射（✅ `z.java:1044` `l(Cursor)`）

从 SQLite 游标读取，每个字段都有**多个候选列名**（兼容不同版本的表结构）：

| 字段 | 候选列名（按顺序尝试） | 备注 |
|---|---|---|
| 城市 | `city_name` | 再过 `i()` 清洗 |
| 现象代码 | `weatherType` → `weathertype` → `weather_type` | 转 int，-1 表示无效 |
| 现象文字 | `description` → `weatherDescription` | 走 `n(desc, code)` 本地化 |
| 当前温度 | `temperature` | `T()` 处理 |
| 最低温 | `tmplows` → `low` | 空则从 `temperature_range` 拆 |
| 最高温 | `tmphighs` → `high` | 同上 |
| 湿度 | `humidity` | |
| AQI 等级 | `aqilevel` → `aqi` | `f(Integer)` 转成「优/良/…」 |
| 风力 | `wind` | `A()` 处理 |

**任何字段取不到都返回 `"--"`**，不是空串。

### 3.4 温度范围拆分（✅ `z.java:1359` `z()`）

`temperature_range` 是一个字符串（如 `"12~20"`），`z()` 拆成两个值。
`y(low, high)` 再组装成显示用的 lows/highs 对。

---

## 四、Span 的实际绘制（`w4/l.java`，`ReplacementSpan` 子类）

### 4.1 构造参数（✅ `l.java:137`，10 个）

```java
public l(
    float f7,      // 偏移 X
    float f8,      // 偏移 Y
    Integer num,   // 前景色
    Float f9,      // 背景透明度
    float f10,     // 圆角弧度
    Float f11,     // 字距
    boolean z6,    // 是否加粗
    Integer num2,  // 背景色
    int[] iArr,    // 颜色序列
    float[] fArr   // 字号序列
)
```

### 4.2 `draw()` 的实际动作（✅ `l.java:265-304`）

```java
public void draw(Canvas canvas, CharSequence cs, int start, int end,
                 float x, int top, int y, int bottom, Paint paint) {
    // 1) 无背景色 → 直接 drawText，只加偏移
    if (无背景) {
        canvas.drawText(cs, start, end, x + this.f17017a, y - this.f17018b, paint);
        return;
    }
    // 2) 有背景 → 先画背景矩形，再逐字符 drawText
    for (每个字符 i12) {
        canvas.drawText(cs, i12, i13,
            x2 + (i12 == start ? 0.0f : paint.measureText(cs, start, i12)),
            y2, paint);
    }
}
```

### 4.3 `getSize()` 负责宽度测量（✅ `l.java:304`）

`ReplacementSpan` 的 `getSize` 必须返回 span 宽度，否则 TextView 排版会错。

**结论**：背景矩形 + 文字都在 `draw()` 里画，但它是**作为 Span 挂在一个 TextView 上**，
不是自己 `onDraw`。这就是为什么能做「一个 TextView 里多块不同背景」。

---

## 五、完整可复刻的实现路径（给下一步用）

要自己实现同样的效果，按这个顺序：

### 5.1 数据结构

```java
class Block {                    // 对应 w4.d
    String format;               // 格式串
    Float  size;                 // 字号
    float[] sizeSeq;             // 字号序列
    Integer color;               // 颜色
    int[]  colorSeq;             // 颜色序列
    float  bold;                 // 加粗 0.1~6
    Float  letterSpacing;        // 字距
    float  offsetX, offsetY;     // 偏移
    Integer bgColor;             // 背景色
    float  bgAlpha;              // 背景透明度
    float  bgTop, bgBottom, bgLeft, bgRight;   // 四边外扩
    float  cornerRadius;         // 圆角弧度
    String cornerDir;            // 圆角方向
    float  borderWidth;          // 边框
    Integer borderColor;
    float  borderAlpha;
    int    newline;              // 换行标志
}

class Group {                    // 对应 w4.v
    Float  lineSpacing;          // 整体行距
    Float  offsetY, offsetX;     // 整体位置
    Integer alignment;           // 对齐方式 0/1/2
    Float  width, height;        // 整体宽高
}
```

### 5.2 解析

1. `Pattern.compile("\\{([^}]*)\\}")` 切块
2. `Pattern.compile("\\{\\s*全局参数\\s*[：:]\\s*([^}]*)\\}")` 挑出全局块
3. 每块：`格式=` 特判切第一个逗号 → 剩余按逗号切 → `偏移` 后跟孤立数字要拼回
4. 键的别名归一见 `flux-engine-verified.md` 第二、四节

### 5.3 占位符替换

按 `u.java:74` 的正则顺序做最长优先匹配，然后：
- 日期类 → `android.text.format.DateFormat.format(占位符, date)`
- `SC` / `GZSC` → 12 时辰表 + 干支天干地支表
- `NL=` / `GL=` → 节日表（含月日），差值 = 目标日 - 今天
- `N月e` → `android.icu.util.ChineseCalendar`
- 电池类 → `/sys/class/power_supply/battery/temp` 等
- 天气类 → 自己查数据库

### 5.4 渲染

```java
SpannableString sb = new SpannableString(text);
for (每个字符区间) {
    sb.setSpan(new MySpan(block字段...), start, end, SPAN_EXCLUSIVE_EXCLUSIVE);
}
textView.setText(sb);
textView.setLineSpacing(0, group.lineSpacing);
textView.setTextAlignment(alignment);
```

`MySpan extends ReplacementSpan`，`draw()` 里先画背景（`canvas.drawRect` 或
`canvas.drawRoundRect` 视圆角方向）再 `drawText`。

---

## 六、完整度评估（这次是逐层核过的）

| 层 | 类 | 状态 | 证据 |
|---|---|---|---|
| 切块正则 | `e.java:20,23` | ✅ 完整 | 两个 Pattern 源码 |
| 切键值 | `e.l()` | ✅ 完整 | 逐行读过，含特例 |
| 全局参数 | `e.g()` | ✅ 完整 | 11 个键含别名 |
| 块数据 | `d` 21 字段 | ✅ 完整 | 构造参数顺序 |
| 占位符清单 | `u.java:74` | ✅ **完整（本轮新增 `生肖`/`干支`/`距离`）** | 正则原文 |
| 占位符处理链 | `j.p()` | ✅ 完整 | 执行顺序 |
| 12 个预设原文 | `k.<clinit>` | ✅ 完整 | 逐字节 |
| 节日表 | `j.java:30,33` | ✅ 完整 | 含月日 |
| 天气数据 | `z.java` | ✅ **完整（本轮新增）** | 正则 + 字段映射 + 清洗 |
| Span 生成 | `u.C()` | ✅ **完整（本轮新增）** | 逐字符生成 |
| Span 绘制 | `l.draw()` | ✅ **完整（本轮新增）** | 背景 + drawText |
| TextView 应用 | `u.d()` | ✅ **完整（本轮新增）** | 行距/对齐/尺寸 |

**结论：五层全部打通，可以自己实现了。**

---

## 七、仍未做的（如实说明）

| 项 | 为什么没做 | 影响 |
|---|---|---|
| `q1/`、`s4/`、`l4/` 等混淆包的 3000+ 类 | 那些是它的 UI 设置面板与配置管理层，与格式引擎无关 | 无。格式引擎只在 `w4/` + `n/` |
| `hook/e2.java` 那 24 个 hook 安装点的逐个职责 | 需要逐个解密 1000–3000 行的类，不影响格式逻辑 | 无。只影响「它 hook 了哪些系统控件」 |
| `u.java` 里 145 处加密字符串的**全部**逐个核对 | 已解出并就地替换（`plain/u.java` 45 KB 可读） | 无。文件本身就是证据 |

---

## 八、可复现

```bash
cd 状态栏功能/tools
python3 dejava.py <某.java>           # 把加密串就地换成明文
# 本轮新增解密的：l f a0 b0 c0 d0 e0 f0 i r u v w + n/e
# 全部在 research/flux_dec/plain/
```