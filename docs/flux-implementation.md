# Flux Decor 实现逻辑分析

分析对象：`io.github.prinon001.fluxdecor` 4.3.1（versionCode 1117）
分析时间：2026-11-29
材料：`research/flux_dec/java/`（jadx 3428 个 java）、
`research/flux_dec/dec/`（apktool 10878 个 smali）

> **版权说明**：Flux Decor 是闭源商业软件。本文只描述机制、引用类名与方法名，
> 不包含可直接编译的代码。要照此实现需自行写代码。
>
> **可信度分级**：本文每条结论标了「已验证」或「推测」。
> 已验证 = 有解密字符串或代码行为直接佐证；推测 = 有间接依据但未走通全链。

---

## 零、一句话结论

**Flux Decor 的架构是「一个 Choreographer 驱动的常驻重绘循环 + 全自绘 View」，
而不是「hook 系统控件改属性」。** 它几乎不碰 SystemUI 的时钟 View 本身，
而是把目标 ViewGroup 找出来，在自己插入的自定义 View 里用 Canvas 重新画一遍。

这个选择让它跨 ROM 版本能力强（不依赖具体控件类名），代价是 CPU 占用和实现复杂度。

---

## 一、启动链（已验证）

### 1.1 进程入口

`flux.decor.hook.MainHook extends io.github.libxposed.api.XposedModule`
（`hook/MainHook.java`）

`onPackageLoaded` 里按包名分派（字符串来自 lsparanoid 解密，已验证）：

| 包名 | 动作 |
|---|---|
| 本模块自己 | `a(param)` — 探活标记 |
| `com.android.systemui` | `e2.u(param)` — 主战场 |
| `miui.systemui.plugin` | `e2.I(param)` — MIUI 插件进程 |

`e2` 是 SystemUI 侧的总控单例（`hook/e2.java`，768 行）。

### 1.2 用 Choreographer 连等 4 帧（这是关键设计）

`e2.h()` 装完 hook 后不立刻初始化，而是：

```
Handler.post → i() → postFrameCallback → j() → postFrameCallback
                                                    → k() → postFrameCallback → l()
```

也就是**连续 4 个 vsync 之后**才真正执行 `W()` / `Y()`。

为什么这么做（推测，依据是 `k()` 和 `l()` 都检查 `v4.t1.N()` 的相反状态）：
SystemUI 的 View 树在启动早期还没 attach 完，太早去找 ViewGroup 会拿到 null。
等 4 帧是个经验值，够 View 树稳定又不明显延迟。

**源码位置**：`hook/e2.java:495-548`

### 1.3 24 个 hook 安装点

`e2.N(ClassLoader)` 一口气调 24 个模块的安装方法（`hook/e2.java:239-264`），
每个是一个独立单例（`a1`、`w1`、`f1`、`b2`、`c2`、`d1`、`t0`、`v0`、`p0`、`e1`…）。
名字全被 R8 混淆成单字母，无法从名字判断职责，只能靠内容。

---

## 二、跨 ROM 的类名解析策略（已验证，有完整代码路径）

这是 Flux Decor 最值得学的一点。

**它不硬编码 `com.android.systemui.statusbar.phone.PhoneStatusBarView` 这种全名。**

### 2.1 代码路径

`hook/e2.java:293-314`，方法 `Q(View) → boolean`：

```
view 非空时，最多向上走 24 层父链：
    name = view.getClass().getName()
    lower = name.toLowerCase(Locale.ROOT)
    if lower 包含 "keyguardstatusbar"  → return false   // 锁屏状态栏，跳过
    if lower 包含 "fakestatus"          → return false   // 假状态栏，跳过
    if lower 包含 "phonestatusbarview"  → 标记命中
    view = view.getParent()
返回是否命中
```

三个匹配串都是解密得到的（`getString(-6439829195152212591L)` 等，已验证解密成功）。

### 2.2 为什么这样写

1. **用全限定名的小写子串**，而不是 `getSimpleName()`：
   能匹配到 `com.android.systemui.statusbar.phone.PhoneStatusBarView`
   里的 `phonestatusbarview`，不受包路径影响。
2. **向上找 24 层**：hook 拿到的可能是目标 View 的某个子 View，
   必须爬父链才能找到真正的容器。
3. **排除 `keyguardstatusbar`**：锁屏状态栏是另一个 View，混进去会重复绘制。
4. **排除 `fakestatus`**：SystemUI 里有给 SystemUI 自身用的"假状态栏"，
   不是给用户看的。

**这套「父链爬升 + 小写子串 + 黑名单」是本轮最有价值的具体发现。**

### 2.3 对照我们自己的做法

`com/battstat/Hook.java` 的 `isSystemUiProcess()` 用 `packageName` 判断，
这个是必要的（这台机器 SystemUI 上报 `"system"` 而非 `com.android.systemui`，
漏判会全部 hook 静默失效）。

但找 View 时我们用 `MiuiClock` 这种固定类名，**跨 ROM 版本会碎**。
HyperOS 一旦改类名或挪包，我们的时钟就失效，而 Flux Decor 不受影响。

**建议移植**：把找 View 的方式改成「父链爬升 + 关键字子串匹配」，
关键字从 strings.xml 里做成可配。改动量约几十行，收益是整个模块的抗版本能力。

---

## 二·补、24 个 hook 安装点里能确认的几个

`e2.N(ClassLoader)` 顺序调 24 个单例的安装方法（`hook/e2.java:239-264`）。
单字母命名没法靠名字判断，但能通过「调用处带条件判断」反推功能归属：

| 行 | 单例 | 触发条件（`w1` 是配置单例） | 推测职责 |
|---|---|---|---|
| 250 | `f1.W1(cl)` | — | 未确定 |
| 254 | `b2.i0(cl)` | — | 未确定 |
| 257 | `d1.E(cl)` | — | 未确定 |
| 249 | `w1.d0(cl)` | — | 配置相关（`w1` 是设置单例）|
| 291 | `b2.h0(cl)`（在 `P()` 里）| `w1.A3() \|\| w1.x3()` | 与两个开关绑定的功能 |

**其余 19 个的职责本轮未确定**（见第八节未确定项 #1）。
不做没有依据的猜测。

---

## 三、配置的跨进程传递（已验证，设计很讲究）

`flux/decor/q.java`（2819 行）是配置桥，同一个 `q` 类同时实现三段：

```
SharedPreferences  ──b(context)──→  Properties  ──→ Bundle（跨进程）
     ↑                                  │
     └──────── 2038 行反向写回 ←───────┘
```

三段的键完全一致，共 200+ 个 `status_bar_*`。

**为什么要绕这一圈**：hook 后的代码跑在 SystemUI 进程里，读不到设置 App 的
`SharedPreferences`（不同进程、不同 UID）。`Properties` 可以序列化塞进 `Bundle`
通过 Binder 传给 SystemUI 那一侧。

**这与我们 `shared/CONTRACT.md` 的设计高度相似**（我们也是文件 + Settings 三级回退）。
差异：

| | Flux Decor | 开洋宝宝 |
|---|---|---|
| 主通道 | Bundle 经 Binder | `/sdcard/Download/battstat_prefs.txt` 文件 |
| 优点 | 快、无需权限、无挂载问题 | 可人工编辑、崩溃后仍在 |
| 缺点 | 依赖 Binder 存活、进程重启需重传 | 需要存储权限、轮询有延迟 |

我们 `CONTRACT.md` 里记的那个未解决问题「`SettingsObserver: poll alive stamp=0 last=-1`」
——Flux Decor 的方案可以完全避开轮询（Bundle 是推送式的）。**这是可以借鉴的改进方向。**

---

## 四、时钟相关：三个不同的东西，别混为一谈

我在排查中一度把它们搞混，这里明确分开。

### 4.1 状态栏图标清单（`flux/decor/hook/a.java`，1551 行）

**先纠正一个我最初的误判**：我一开始以为 `a.java` 是「状态栏图标渲染器」，
但读到 `a.java:1290-1340` 发现那里在 `setOnClickListener`、
`setTextSize(2, 12f)`、`setAlpha(z7 ? 0.4f : 1.0f)`、铺 `GradientDrawable` 圆角背景
——**这是「选择图标」的 UI 面板，不是状态栏渲染。**

所以 `a.java` 同时含两个东西：
1. 状态栏可用图标的名字清单（下面三组列表）
2. 图标选择面板的几个辅助方法（`A`/`B`/`E`/`p`/`q`/`u`/`v`…）

**清单内容（已解密，`a.java:49-57`）**：

| 列表 | 内容 |
|---|---|
| `f7852b`（17 个） | ringer, dnd, zen, hearing, dolby, vibrate, quietmode, mute, reduce_bright, cast, ui_mode, dark, screenlock, papermode, night, rotation, flashlight |
| `f7853c`（10 个） | autobrightness, flux_5g, 5g, sync, vpn, uwb, milink, wirelesspower |
| `f7854d`（10 个） | location, gps, nfc, hotspot, airplane, bluetooth, bt, wifi, cell, vowifi |

这**证明它支持自定义状态栏显示哪些图标**，也证明图标名是它自己的词汇表
（`cell` 而不是 `mobile`、`flux_5g` 是自己的命名空间）。

**状态栏图标的实际绘制代码在哪，本轮未定位到**（见第八节未确定项 #2）。

### 4.2 通知栏大时间（`flux/decor/hook/o0.java`，2600 行，最大文件）

**这个是「下拉通知栏顶部的大时间」，不是状态栏时钟。**

证据：`o0.a0(ViewGroup)` 里解密出的 tag（`o0.java:1800-1830`）：
`"MiuiNotificationHeaderClock"`、`"big_time"`、`"date_time"`、
`"ios-time"`、`"ios-time-digits"`、`"ios-time-host"`、`"flux.nc.ios.overlay"`、
`"$header"`、`"$overlay"`。

`a0()` 的逻辑（`o0.java:1790+`）：
1. `isAttachedToWindow()` 才继续
2. `D1(viewGroup)` 判断是不是目标
3. 用 `findViewWithTag` 找自己上次插的 View
4. 找得到且结构完好 → 只做 `B1()` 刷新
5. 找不到或结构变了 → 先 `removeView` 再 `i0()` 重建
6. 设 `setClipChildren(false)` / `setClipToPadding(false)` / `setClipToOutline(false)`
   —— 因为自绘内容会超出原控件边界

这个「找 tag → 判断要不要重建」的幂等模式值得学：**hook 会被反复调用，
不幂等就会重复插入 N 个 View。**

### 4.3 时间格式化（已验证：用系统 `DateFormat`，不是 SimpleDateFormat）

`o0.java:2597 / 2609 / 2645` 三处都是：

```
android.text.format.DateFormat.format(格式串, new Date()).toString()
```

**没有自己写格式化器。** 这意味着：

- 支持的是 `java.text.SimpleDateFormat` 的格式符子集（Android 文档口径）
- 但 `flux-time-presets.md` 里那些自定义占位符（`N`月`e`、`EWD℃GHw`、`SC`、`距离春节NL=春节天`）
  **不是** `DateFormat` 能识别的，所以必定在传给 `DateFormat` 之前被自己的解析器替换过

`o0.java:2588` 有一个"空格式串降级"逻辑：格式为空时用硬编码的 `"M月d日 E"`。
这是**唯一能确定的自定义默认值**。

### 4.4 时钟配置项的真实默认值（已验证，`flux/decor/q.java`）

| 键 | 默认值 | 取值范围（读时 clamp） |
|---|---|---|
| `status_bar_clock_enabled` | **false** | — |
| `status_bar_clock_font_size_sp` | 13 | 10–20 |
| `status_bar_clock_left_margin_dp` | 0 | 0–40 |
| `status_bar_clock_right_margin_dp` | 0 | 0–40 |
| `status_bar_clock_offset_x_dp` | 0 | -20–20 |
| `status_bar_clock_offset_y_dp` | 0 | -20–20 |
| `status_bar_clock_custom_format` | `{全局参数:整体宽度=130}\n{格式=HH:mm:ss}` | — |
| `status_bar_clock_show_seconds` | — | — |
| `status_bar_clock_temp_refresh_sec` | **30** | 10–50 |
| `status_bar_clock_power_refresh_sec` | **20** | 10–50 |
| `status_bar_clock_schedule_enabled` | false | — |
| `status_bar_clock_schedule_json` | `"[]"` | — |

**注意 `status_bar_clock_custom_format` 的默认值**：它本身就是一段
`{全局参数:...}\n{格式=...}` 的多行块——和 `flux-time-presets.md` 里那些预设在
**同一个语法体系**内。这印证了之前的判断：格式串不是单独一个字符串，
而是「块式排版 DSL」，一行一个 `{k=v,...}` 块。

**`temp` 和 `power` 的默认刷新率不同（30s vs 20s）**，证实了之前从
strings.xml 推测的「双频刷新」设计确实存在。

---

## 五、双卡信号（已验证有，且比预想复杂）

从 `g.java:9654` 那一长行配置写入里，能完整看到双卡信号的全部键：

| 键 | 含义 |
|---|---|
| `status_bar_dual_sim_signal_enabled` | 双卡叠加总开关 |
| `status_bar_dual_sim_display_scheme` | 显示方案（clamp 0–1，即两种） |
| `status_bar_dual_sim_signal_style` | 样式（字符串） |
| `status_bar_dual_sim_bars_json` | **信号柱定义，JSON** |
| `status_bar_dual_sim_bar_cycle` | 柱形循环方式 |
| `status_bar_dual_sim_switch_single` | 单卡时切回单显示 |
| `status_bar_dual_sim_virtual` | 虚拟卡支持 |
| `status_bar_dual_sim_left/right_margin_dp` | 左右边距 |
| `status_bar_dual_sim_vertical_offset_dp` | 垂直偏移（clamp -80–80）|
| `status_bar_dual_sim_black_depth` | 黑色深度 |
| `status_bar_dual_sim_white_depth` | 白色深度 |
| `status_bar_dual_sim_signal_scale_percent` | 缩放百分比 |
| `status_bar_os15_dual_sim_*` | **专门一套 OS15 适配**（switch_single / bars_json / scale_percent / virtual / black_depth）|

**关键设计**：`bars_json` —— 信号柱不是用系统的图标资源，而是
**自己用 JSON 定义柱子的形状和数量**。这解释了为什么它能做到「双卡叠成一个图标」
这种系统做不到的效果：它根本不画系统图标。

`os15_dual_sim_*` 是**平行的第二套**，说明 OS15 的 SystemUI 结构和之前版本差异大到
不能共用一套参数，他们选择复制一整套而不是加分支。

**`status_bar_dual_sim_black_depth` / `white_depth`** 这两个参数暗示：
柱子是自绘的，需要根据主题手动调黑白深度来适配深色/浅色模式，
而不是用 `tint` 自动处理。这是自绘方案的代价。

---

## 六、其他值得注意的发现

### 6.1 温度/功耗采样独立于时钟

`status_bar_clock_temp_refresh_sec`(30) 与 `status_bar_clock_power_refresh_sec`(20)
挂在 `status_bar_clock_*` 前缀下，说明**温度和功耗的值是嵌进时钟那一栏渲染的**，
不是独立控件。

另有一套 `status_bar_temp_power_refresh_sec` / `status_bar_speed_power_refresh_sec`（clamp 10–50），
对应「网速 + 温度/功耗合并在一个槽位」的显示方案
（`status_bar_network_speed_temp_power_*` 一整组，含 4 个 slot、每个 slot 独立小数位）。

**这个「slot + 独立小数位」的设计很实用**：用户可以让 slot1 显示温度（0 位小数）、
slot2 显示功率（1 位小数）、slot3 显示电压……而不是只能显示一组固定内容。

### 6.2 网络速度有一整套独立配置

`status_bar_network_speed_*` 约 30 个键：字号、横纵偏移、粗体、自动隐藏阈值（KB）、
锁屏隐藏、隐藏单位、双行、与功耗交换位置、与温度合并……
说明网速显示在他们产品里是一等公民，不是附属功能。

### 6.3 隐私保护：`n.f9737a.g() && !d1.f13777a.f1()` 时强制关

`q.java:37-39`：

```
if (n.f9737a.g() && !d1.f13777a.f1()) {
    c0118gE3.c8(false);   // 把某个开关强制关掉
}
```

推测：某个隐私/安全状态下（可能是不安全锁屏、或设备被标记），
强制禁用某项功能。**具体是哪个条件没解出来**，因为 `n.g()` 和 `d1.f1()`
内部都是混淆调用。这是**未确定项**。

---

## 七、与我们（开洋宝宝 1.6.0+100）的对比

| 维度 | Flux Decor | 开洋宝宝 | 判断 |
|---|---|---|---|
| View 获取 | 小写子串匹配类名 | 固定类名 `MiuiClock` | **他们更抗版本变化** |
| 时钟渲染 | Canvas 全自绘 | 改 TextView 属性 | 他们灵活，我们省电 |
| 配置传递 | Bundle 经 Binder | 文件 + Settings 轮询 | **他们避开轮询延迟** |
| 双频刷新 | 有（30/20s 独立） | 单一间隔 | **他们省电** |
| 幂等重建 | 找 tag → 判断 → 重建 | 未系统化 | **他们的做法更稳** |
| 代码规模 | 10878 smali / 3428 java | 18 java / 51 class | 完全不是一个量级 |

**最该移植的三条**（按性价比排序）：

1. **类名模糊匹配**（改 `Hook.java` 找 View 的方式，几十行代码，收益最大）
2. **双频刷新**（温度慢、功率快，我们 `PowerView` 现在是同频，改起来便宜）
3. **找 tag → 判断 → 重建的幂等模式**（防止 hook 重复插入）

**不该学的**：

- 全自绘（我们功能少，用系统控件改属性足够了，自绘的维护成本摊不平）
- OS15 那套并行参数（我们只跟一个 ROM）

---

## 八、未确定项（如实记录）

| # | 问题 | 为什么没确定 | 怎么验 |
|---|---|---|---|
| 1 | `e2.N()` 里 24 个单例各自负责什么 | 单字母命名 + 每个类 1000–3000 行，逐个读超本轮预算 | 按 `e2.N` 顺序逐个 grep 其内部 hook 的类名字符串再解密 |
| 2 | 状态栏图标的实际绘制代码在哪 | `a.java` 里 `C0119a` 只出现在图标选择面板（有 OnClickListener），状态栏渲染处未定位 | 搜 `addView` 调用者里"父 ViewGroup 从哪来"的那一层 |
| 3 | `n.f9737a.g()` 是什么隐私条件 | 内部调用全混淆 | 反查 `n.g()` 的 smali 实现 |
| 4 | 自定义占位符（`N月e`、`EWD℃GHw`）的解析器在哪 | `o0` 里只看到最终调 `DateFormat`，没找到替换逻辑 | 全库搜 `"EWD"` 或 `"℃"` 的字符串比较 |
| 5 | jadx 报 65 处反编译错误，涉及哪些关键类 | 未逐条核对 | 查 `o0.java` 里那些 `JADX WARN` 注释的位置 |

**这 5 条都没有编答案。** 需要的话可以继续挖，但按当前掌握的信息，
上面第二到七节的结论已足够支撑「改进开洋宝宝」的决策。

---

## 八·补、本轮已验证到的最硬证据清单

以下每条都有可复现的原文：

| 结论 | 证据 | 复现方式 |
|---|---|---|
| 用 `getName().toLowerCase()` 做子串匹配 | `e2.java:296,298` | 读文件 |
| 匹配串是 `keyguardstatusbar`/`fakestatus`/`phonestatusbarview` | 解密 `0xa6a12177/0xa6a12165/0xa6a1215a` | `deobf` 工具 |
| 父链最多爬 24 层 | `e2.java:295` 的 `i6 < 24` | 读文件 |
| 连等 4 帧才初始化 | `e2.java:495-548` 的 i→j→k→l | 读文件 |
| 时钟自定义格式默认值是多行块 | `q.java:6958` 与 `g.java:6958` | 读文件 |
| 温度 30s / 功耗 20s 双频 | `g.java:7661,7886`；clamp 10–50 | 读文件 |
| `status_bar_clock_enabled` 默认 false | `g.java:7796` | 读文件 |
| 双卡信号用 JSON 定义柱形 | `g.java` 里的 `status_bar_dual_sim_bars_json` | 读文件 |
| 有平行的 OS15 专用参数集 | `g.java` 里 5 个 `status_bar_os15_dual_sim_*` | 读文件 |
| 通知栏大时间通过 tag 幂等重建 | `o0.java:1790+` 的 `findViewWithTag` 分支 | 读文件 |
| 时间格式化用 `android.text.format.DateFormat` | `o0.java:2597,2609,2645` | 读文件 |

---

## 九、分析过程中踩到的坑（留给后来者）

1. **`grep --include` 在这台机器上不工作**（BusyBox v1.37 不支持），
   带它的检索会静默返回空。必须 `find | xargs grep`。
2. **jadx 的 `--deobf` 会改包名**：`flux/decor/ui` 变成 `flux/decor/p008ui`，
   跨文件引用对不上。解字符串要用 lsparanoid 解密器，别开 `--deobf`。
3. **类名混淆后 `a`、`o0`、`e2` 这种名字全是字母，不能靠名字判断职责**，
   只能靠：①解密的字符串 ②类里 `Paint`/`Path` 字段（判断是自绘）
   ③`extends` 什么（`h2` 是 hook 回调基类）。
4. **同一个类里可能混着多个功能**：`o0` 2600 行里既有通知栏大时间，
   又有一堆 `A0`~`O0` 的 `int (Class)` 辅助方法。别以为一个类只干一件事。