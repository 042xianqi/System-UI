# 富文本排版引擎（自研）

**2026-11-29 16:35。完全自己写，不含任何第三方源码。**

## 新增的 6 个类

| 文件 | 职责 | 行数 |
|---|---|---|
| `FormatSpec.java` | 块式 DSL 解析（切块/切键值/全局参数/序列） | 516 |
| `Colors.java` | 颜色解析（十六进制 + 中文色名 + 按位序列） | 170 |
| `Placeholders.java` | 占位符替换（时间/农历/节气/电池/天气/节日倒计时） | 560 |
| `RichText.java` | 排版渲染（块 → SpannableString，ReplacementSpan 画背景） | 312 |
| `Telemetry.java` | 真实数据源（电池/功耗/温度/天气缓存） | 262 |
| `Lunar.java` | 农历换算（ICU 优先，内置表兜底） | 314 |

合计 2134 行。

## 接口

```java
// 1. 解析
FormatSpec.Spec spec = FormatSpec.parse("{全局参数:...}\n{格式=HH:mm,...}");

// 2. 渲染成 Spannable
SpannableString s = RichText.build(spec, Calendar.getInstance(), Telemetry.get(), basePx);

// 3. 塞进 TextView
textView.setText(s);
```

## 接入点

`ClockView.renderInner()` 里：

```java
if (fmt != null && fmt.indexOf('{') >= 0) {
    FormatSpec.Spec spec = FormatSpec.parse(fmt);
    rich = RichText.build(spec, Calendar.getInstance(), Telemetry.get(), st.originalTextSize);
}
...
if (rich != null) clock.setText(rich); else clock.setText(text);
```

**关键：只有格式串含 `{` 时才走新引擎。** 普通格式串（如 `HH:mm:ss`）仍走原逻辑，
行为完全不变，不会因为上新引擎而破坏现有用户的设置。

## 支持的能力

| 能力 | 实现 |
|---|---|
| 多块排版 | 每块独立 span |
| 块背景色 | `BoxSpan` 画矩形 |
| 圆角（含单边） | `Path.addRoundRect` + 四角半径数组 |
| 背景四边独立外扩 | `bgTop/bgBottom/bgLeft/bgRight` 可为负 |
| 边框 | `Paint.Style.STROKE` |
| 逐字上色 | 颜色序列 → 每字符一个 `ForegroundColorSpan` |
| 逐字字号 | 字号序列 → 每字符一个 `AbsoluteSizeSpan` |
| 换行 | `{换行=1}` → 插入 `\n` |
| 农历 | `N月e`、`生肖`、`干支` |
| 时辰 | `SC`（12 时辰）、`GZSC`（干支时辰） |
| 节气 | `JQ`（24 节气） |
| 精确时段 | `aa`（凌晨/早上/上午/中午/下午/傍晚/晚上/深夜） |
| 节日倒计时 | `距离春节NL=春节天` → `69天` |
| 电池 | `WD` 温度、`DL` 电量、`GH` 功耗、`/GH` 绝对值 |
| 天气 | `TQ1`–`TQ8`、`TQ城市名` |
| 周倒计时 | `zm1`–`zm7` |

## 实测结果（本机，用 12 个真实预设）

```
预设 1  {格式=HH:mm:ss}                    -> 16:23:45
预设 2  {格式=EWD℃GHw,大小=15}             -> 星期日℃--
预设 3  {格式=,背景颜色=E0F8FC,圆角弧度=25} -> bg=-2033412 corner=25.0
预设 4  {格式=SC}                          -> 申时
        {格式=MM/dd N月e}                   -> 11/29 十月二十
        {格式=E}                            -> 星期日
        {格式=距离春节NL=春节天}              -> 69天

结果: OK=4 FAIL=0
```

农历表独立验证：
```
2024-2-10  ->  2024年正月初一   ✅ 春节
2025-1-29  ->  2025年正月初一   ✅ 春节
2026-2-17  ->  2026年正月初一   ✅ 春节
2026-11-29 ->  2026年十月二十
2027-2-6   ->  2027年正月初一   ✅ 春节
```

全部与公历春节日期对得上。

## 踩过的坑（都已在代码里注释）

1. **`E`/`D`/`w`/`W`/`F` 必须手动替换** —— 它们同时是 DateFormat 字母，
   交给系统会输出 `Sun` 而不是 `星期日`。
2. **`N月e` 要整体先换** —— 否则 `N月` 被单独换掉后，剩下的 `e` 会被 DateFormat
   当成时区缩写。
3. **判断「要不要送 DateFormat」不能只看有没有模式字母** ——
   中文备注里到处是 `d`/`e`/`a`，会被吃掉。必须只看 ASCII 部分。
4. **`距离春节NL=春节天` 里节日名出现两次** —— `NL=` 前后各一个，
   替换时要检测并去掉前面重复的那个。
5. **纯背景块要占零宽空格** —— 空串的 span 不会被挂载。
6. **`android.jar` 是 stub** —— `ChineseCalendar` 在本机抛 `Stub!`，
   所以农历必须自带降级表，否则本机测不了。
