# Flux Decor 4.3.1 功能规格（用于互操作研究）

反编译对象：`Flux_Decor_OS4-4.3.1.apk.1`（`归档/Download快照/QQ/`）
md5 `0d2e873cdb59905efcc2fe9bdef9c968`，17 302 145 字节

## 一、版权声明（先读这条）

这是一个**闭源商业 LSPosed 模块**，包内带 `assets/donate_qr.png` 与 `assets/donors.json`，
有赞助体系。本文件只用于**理解互操作性**，不包含任何 smali/反编译代码。

从这份规格写自己的实现是可行的；直接复制 smali 代码进仓库会构成侵权，
GitHub 收到 DMCA 会直接下架仓库。两边后果不对等，所以只取规格。

## 二、包元信息

| 项 | 值 | 来源 |
|---|---|---|
| 包名 | `io.github.prinon001.fluxdecor` | module.prop |
| 显示名 | Flux Decor | module.prop |
| module.prop 版本 | 4.2.1 | module.prop |
| APK 实际版本 | **4.3.1**（versionCode 1117） | apktool.yml |
| 目标 ROM | HyperOS 4（`description=HyperOS4:状态栏相关自定义`） | module.prop |
| Xposed API | `io.github.libxposed.api` **API 101** | module.prop + smali |
| 入口类 | `flux.decor.hook.MainHook` | java_init.list |
| scope | `flux.decor`, `com.android.systemui` | scope.list |
| minSdk / targetSdk | 33 / 34 | apktool.yml |
| 体积 | 17.3 MB，10 878 个 smali | 实测 |

> 版本号不一致是个真实差异：module.prop 写 4.2.1，APK 是 4.3.1。
> 说明他们发版时忘了更新 module.prop，或者 APK 是从更新的构建改名而来。

## 三、代码组织

```
flux.decor/
├── hook/      853 个类   ← 全部 hook 逻辑
├── ui/        201 个类   ← 设置界面
├── desktop/    15 个类   ← 桌面小组件 1x1/1x2/2x2/2x4/4x4
└── a~y         ~70 个类  ← R8 混淆的工具类
```

`MainHook extends io.github.libxposed.api.XposedModule`。
注意**不是**传统的 `de.robv.android.xposed.IXposedHookLoadPackage`——
新版 libxposed API 用 `XposedModule` 基类 + `hook` 注册。

## 四、状态栏时间功能规格

这些是 `res/values/strings.xml` 里的真实字符串键与中文文案（原文照录）。

### 4.1 状态栏时钟

| 字符串键 | 文案 | 语义 |
|---|---|---|
| `label_status_bar_clock` | 启用状态栏时间 | 总开关 |
| `label_status_bar_custom_clock` | 启用自定义时间 | 自定义格式开关 |
| `label_status_bar_clock_schedule` | 定时更换 | 按时间段自动换格式 |
| `label_clock_format_schedule` | 格式定时更换 | 同上（另一处入口） |
| `btn_add_clock_schedule` | 添加 | 增加一条定时规则 |
| `menu_status_bar_clock` | 状态栏时间 | 设置菜单项 |
| `preset_status_bar_format_time` | 时间显秒 | 预设：HH:mm:ss |
| `preset_status_bar_format_time_date` | 留白时序 | 预设：带日期排版 |

**能力点**：总开关 + 自定义格式 + 显秒 + 按时间段自动换格式（可多条规则）。

### 4.2 温度与功率（状态栏时钟同区显示）

| 字符串键 | 文案 |
|---|---|
| `label_status_bar_clock_temp_refresh_interval` | 温度刷新间隔 |
| `label_status_bar_clock_power_refresh_interval` | 功耗刷新间隔 |

**能力点**：温度、功耗，各自可配刷新间隔。这是独立可调的两条通道——
温度可以慢刷、功耗可以快刷，说明他们视两者成本不同。

### 4.3 通知栏大时间（独立于状态栏）

| 字符串键 | 文案 | 备注 |
|---|---|---|
| `label_hide_shade_big_time` | 屏蔽系统时间 | 关掉原生大时间 |
| `label_shade_big_time_format` | 时间格式 | |
| `label_shade_big_time_show_seconds` | 显秒 | |
| `label_shade_big_time_font_scale` | 字号 | 带 `_value` 占位 `%1$d` |
| `label_shade_big_time_offset_x` | 左右 | 带 `_value` |
| `label_shade_big_time_offset_y` | 上下 | 带 `_value` |
| `preset_shade_big_time_seconds` | 显秒 | 预设 |
| `preset_shade_big_time_red_colon` | 红冒号 | 预设 |

**能力点**：通知栏大时间可以完全接管，含格式、秒、字号、X/Y 偏移、冒号颜色。

### 4.4 iOS 风格时间

| 字符串键 | 文案 |
|---|---|
| `label_nc_time_style` | 时间样式调整 |
| `label_nc_time_style_ios` | 时间样式仿iOS |
| `label_nc_ios_time` | 时间 |
| `preset_nc_ios_big_time` | 大时间 |
| `tab_nc_ios_time_digit` | 数字 |
| `tab_nc_ios_time_text` | 默认 |
| `tab_ls_glass_clock` | 样式2 |

**能力点**：仿 iOS 的大时间排版，锁屏（`ls`）与通知中心（`nc`）两套样式。

### 4.5 组合图标里的时间

| 字符串键 | 文案 |
|---|---|
| `label_status_bar_combo_time_format` | 格式 |
| `label_status_bar_combo_time_bold` | 时间加粗 |
| `label_status_bar_combo_time_size` | 时间大小 |
| `label_status_bar_combo_split`（推测） | 三合一组合图标 |

**能力点**：时间可以嵌进"三合一组合图标"（电量/信号/时间合成一个图标）。

### 4.6 其他相关

| 字符串键 | 文案 |
|---|---|
| `label_nc_header_click` | 时间日期支持点击 |
| `label_shade_collapse_land_align` | 收起动画时间对齐 |
| `label_widget_countdown_time` | 时间（桌面小组件） |
| `label_widget_follow_big_time` | 位置跟随 |
| `label_widget_timer` | 计时器 |

## 五、状态栏其他功能（非时间，同模块内）

从字符串键可以看出模块的整体能力面：

| 领域 | 字符串键 |
|---|---|
| 电池图标 | `label_diff_battery` 状态栏电池图标自定义 |
| 三合一组合 | `label_diff_combo` 状态栏三合一组合图标 |
| 互联图标 | `label_diff_conn_icons` |
| 信息条 | `label_diff_info_bar` |
| 图案 | `label_diff_pattern` 状态栏图案 |
| 信号柱 | `label_diff_signal_edit` 状态栏信号柱编辑 |
| 状态图标 | `label_diff_status_icons` |
| WIFI 条 | `label_diff_wifi_edit` |
| 整体样式 | `label_cc_style` / `label_cc_style_ios` 仿 iOS |
| 手势 | `gesture_action_hide_bar` 隐藏状态栏、`gesture_side_left/right` 左右侧状态栏 |
| 锁屏 | `label_keyguard_hide_status_bar` |
| 歌词 | `label_recommend_lyrics` Flux Lyrics 状态栏歌词 |

左侧状态栏图标（19 套资源）：闹钟、蓝牙、相机、车载、勿扰、眼镜、耳机、热点、
定位、静音、PC、电话、漫游、音箱、平板、电视、VPN。

## 六、对我们自己实现的意义

对比本项目 `module/`（开洋宝宝 1.6.0+100）的差距：

| 能力 | 开洋宝宝 | Flux Decor |
|---|---|---|
| 状态栏时钟自定义格式 | ✅ | ✅ |
| 显秒 | ✅ | ✅ |
| 按时间段自动换格式 | ❌ | ✅ |
| 温度 + 功耗各自刷新间隔 | ❌（单一间隔） | ✅ |
| 通知栏大时间接管 | ❌ | ✅ |
| 时间字号/偏移微调 | 部分（字号有，偏移无） | ✅ |
| 时间加粗 | ✅（字重） | ✅ |
| 仿 iOS 时间排版 | ❌ | ✅ |
| 时间嵌入组合图标 | ❌ | ✅ |
| 桌面小组件时间 | ❌ | ✅ |

**最值得抄的三个设计（抄思路不抄代码）**：

1. **格式化定时切换**——按小时段自动换格式（比如白天 `HH:mm`、夜间加日期）。
   实现成本低，用户感知明显。
2. **温度与功耗分频刷新**——两个读 sysfs 的成本不同，分开控频能省电。
   这与我们 `PowerView` 现在同频轮询的做法不同。
3. **X/Y 偏移 + 字号独立可调**——不依赖 ROM 布局，纯 offset 微调，
   跨机型兼容性比靠 padding/margin 好。

## 七、未验证的项

1. **具体 hook 点没读出来。** 类名与字段名全部 R8 混淆（`flux.decor.hook.a`~`y`），
   且 `MainHook` 通过反射解析 `com.android.systemui` 的类名（字符串在运行时构造），
   静态 grep 拿不到。要拿到 hook 点得做动态跟踪（frida / 运行时打日志）。
2. **状态栏时钟是否用了和开洋宝宝相同的 `MiuiClock` 类**，未确认。
   HyperOS4 与 HyperOS V816 的类路径可能不同。
3. **`assets/status_bar_patterns`** 里是图案素材，未展开看格式。
4. 这是 4.3.1；`module.prop` 说 4.2.1，两者功能集可能不同，我按 APK 实际内容写。
