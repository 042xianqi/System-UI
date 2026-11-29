# 开洋宝宝（com.battstat.battstat）源码恢复与验证

工作区创建：2026-11-29 09:34（UTC+08:00）
模块：Xposed 模块「开洋宝宝」，三个功能——状态栏时钟、电池温度与功率、双卡信号堆叠

## 起点

原始项目目录 `/data/user/0/com.ai.assistance.operit.kong/files/workspace/开洋宝宝` 已丢失，
手机和 PC 都没有 `.java` 原件。源码只能从 Operit 对话数据库恢复
（对话 `702d03ab-f4f3-468a-96a6-8d5cce7fa1ac`，标题「刷机包制作」，627 条消息）。

上一轮已交付三个包到 `/sdcard/Download/`：

| 文件 | 大小 | 内容 |
|---|---|---|
| `开洋宝宝_数据与源码.zip` | 9.0 MB | 原始数据 + 恢复结果 + 提取脚本，26 个文件 |
| `开洋宝宝_完整源码.zip` | 105 KB | 21 个 `.java`，`src/com/battstat/` 结构 |
| `状态栏功能源码.zip` | 119 KB | 早期给官改包作者的拼接版，未改动 |

## 本轮做了什么

### 1. 修掉交付包里的真实缺陷

上一轮报告说「21 个 .java 已恢复」，但把源码放进工作区后 **javac 直接报 6 个语法错误**：

```
LiveRefresh.java:49          error: class, interface, enum, or record expected
MiuiRow.java:250             error: ...
MiuiTheme.java:141           error: ...
NativeSettingsActivity.java:613  error: ...
SettingsActivity.java:147    error: ...
UiLog.java:117               error: ...
```

根因：提取时把工具返回的外层包裹也写进了文件尾——每个文件最后一行是

```
}]]></file-diff><file-request-content><![CDATA[[linux] Successfully created new file: /.../Foo.java
```

这是 `create_file` 的回显残留，不是源码。21 个文件里有 6 个中招，占 29%。
`extract_sources.py` 的括号平衡检查没发现它，因为多出来的 `<` `>` `[` 不在检查范围内。

另外 19 个文件开头有一个多余的前导空格（`␣package com.battstat;`），也是提取残留。

修复：删掉尾行垃圾、去掉前导空格。修复后的副本在本工作区 `src/com/battstat/`，
`/sdcard/Download/` 下的原包未改动（避免覆盖你的交付物）。

### 2. 首次真正编译通过

上一轮报告写「Android SDK 已被清空，javac 做不了实际编译」。这个结论现在不成立：

| 需要的东西 | 实际位置 | 状态 |
|---|---|---|
| JDK 17 | `../kong项目/_toolchain/java17`（自包含，走 sysroot 的 ld） | 可用，`openjdk 17.0.21.1` |
| `android.jar` | `../kong项目/_toolchain/opt/android-sdk/platforms/android-36/android.jar` | 27 MB，完整 |
| Xposed API | 需另行获取，见下 | 已取到 |

Xposed API 获取（maven central 404，jcenter 已下线）：

```bash
curl -L -o api-82.jar https://maven.aliyun.com/repository/jcenter/de/robv/android/xposed/api/82/api-82.jar
# 或 https://api.xposed.info/de/robv/android/xposed/api/82/api-82.jar
# md5 校验：25 478 字节，PK 头
```

编译命令（`build.sh` 已封装）：

```bash
sh build.sh                 # → /tmp/battstat-classes
sh build.sh /tmp/xxx        # 指定输出目录
```

结果：

```
编译 18 个文件 → /tmp/bsfinal
OK: 51 个 class
```

**18 个有效文件全部编译通过，0 error。** 3 个死代码（`MiuiRow` / `MiuiTheme` /
`NativeSettingsActivity`）不参与编译，它们引用的是早期 `com.battstat.sysui` 实验 API，
在当前 `Prefs` 上已不存在（`Prefs.putBool` 被删、`Switch` 未导入），确认是废弃代码。

### 3. APK 方法级交叉验证（重做了上一轮的验证）

上一轮说「APK 实名方法 245，源码缺失 0」。本轮重做，得到更严格也更有信息量的结果，
同时纠正了上一轮的一个事实错误。

**事实纠正：目标 APK 不是纯 Xposed 模块，是 Flutter 壳 + Xposed 入口。**

```
com.battstat.battstat.MainActivity
  onCreate(Bundle) / onDestroy() / configureFlutterEngine(FlutterEngine)
assets/flutter_assets/...  (MaterialIcons、ink_sparkle.frag、NOTICE.Z ...)
classes.dex 仅 1.0 MB
```

`assets/xposed_init` 内容是 `com.battstat.Hook`——入口正确。但 `MainActivity` 是
Flutter Activity，说明模块的设置界面是 Flutter 写的。这一条上一轮完全没提。

**验证方法（比上一轮严格）**

用自写的 DEX 解析器直读 `base.apk` 的 `classes.dex`：

```bash
# 1. 从 DEX 读出 APK 里 com/battstat/ 下每个类的「方法名 + 描述符」
python3 tools/dex_methods.py classes.dex > apk_methods.txt

# 2. 用 javap 从编译产物读出源码侧的方法清单
javap -p -s <所有 .class> > javap.txt
python3 tools/javap_to_list.py javap.txt > src_methods.txt

# 3. 比对
python3 tools/compare_names.py apk_methods.txt src_methods.txt
```

结果：

```
APK   : 45 classes, 363 methods
源码  : 51 classes, 340 method names
混淆名(单/双字母): 35，不参与判定
缺失  : 5
  com.battstat.battstat.MainActivity  <clinit>
  com.battstat.battstat.MainActivity  <init>
  com.battstat.battstat.MainActivity  configureFlutterEngine
  com.battstat.battstat.MainActivity  onCreate
  com.battstat.battstat.MainActivity  onDestroy
```

**唯一缺失的是 `MainActivity` 全类**，它属于 `com.battstat.battstat` 子包（Flutter 宿主），
本来就不在 `com.battstat` 的恢复范围里。18 个业务类零缺失。

**上一轮的 245 vs 本轮的 363**

上一轮只统计了「实名方法」，把 R8 混淆掉的单字母方法排除了。本轮 363 是全量，
其中 35 个是混淆名。两个数字不矛盾，但 245 这个口径会掩盖混淆方法的存在。

**为什么不能按描述符比对**

目标 APK 被 R8 混淆过，私有方法名变成 `a()` / `b()` / `c()`，描述符也跟着变
（例如 `StackedMobileDrawable.<init>(IILyh;)`，`Lyh` 是混淆后的类型）。
描述符比对在这种 APK 上必然全红，只能作方法名比对。`tools/compare.py` 保留了
描述符比对的实现，但在混淆 APK 上不可用作「缺失」证据。

### 4. DEX 解析的两个真实坑（都已修）

```python
# 坑 1：method_id_item 的字段偏移
#   class_idx(u2) @ +0
#   proto_idx(u2) @ +2   ← 写成 +6 会读到 name_idx 的高半字
#   name_idx (u4) @ +4
```

```python
# 坑 2：method_idx_diff 在两组之间必须重置计数器
for group in (direct_methods_size, virtual_methods_size):
    idx = 0                 # ← 每组重新从 0 累加
    for _ in range(group):
        diff, off = read_uleb(...)
        idx += diff
```

上一轮报告已经提到坑 2，本轮复核确认它确实存在；坑 1 是上一轮没记录的，
第一次跑出来 363 个方法名全是 `B` 就是它导致的。

## 目录

```
状态栏功能/
├── src/com/battstat/        18 个有效 .java（已修掉提取残留，编译通过）
├── tools/
│   ├── dex_methods.py       DEX → (类, 方法名+描述符)，纯 stdlib
│   ├── javap_to_list.py     javap -p -s → TSV
│   ├── compare.py           按描述符严格比对（混淆 APK 上不可用作缺失证据）
│   └── compare_names.py     按方法名比对（混淆 APK 上唯一可靠的判据）
├── verify/
│   ├── apk_methods.txt      APK 侧 363 个方法
│   ├── src_methods.txt      源码侧 340 个方法名
│   └── javap.txt            原始 javap 输出
└── build.sh                 编译脚本（封装 JDK + android.jar + api-82.jar）
```

## 仍未解决 / 不能声称的

1. **恢复的是 v100 时刻状态。** v100 之后若有无完整读取记录的改动，无法还原。
2. **`Hook.java` 补的括号和 `RustBridge.java` 的增量拼接是手工产物**，不是原样搬运。
   方法级校验过了，注释顺序和空行可能与原文件有差异。
3. **3 个死代码文件未经 APK 交叉验证**——APK 里没有它们，无从比对。
4. **编译通过 ≠ 能运行。** 只验证了语法与符号可解析，没有打包成 APK、
   没有在 LSPosed 里加载、没有实机验证三个功能。要做完整验证，下一步是
   用 `d8` 打包 + `apksigner` 签名 + 实机安装。
5. **`MainActivity`（Flutter 宿主）没有源码**，若需重建设置界面，这部分要从
   `状态栏功能源码.zip` 或 Flutter 侧另找。

## 装机版本 vs 源码版本

### 手机上的实际安装

```
$ dumpsys package com.battstat.battstat
versionCode=100  minSdk=24  targetSdk=34
versionName=1.6.0
firstInstallTime=2026-11-26 22:26:20
lastUpdateTime =2026-11-26 22:26:20
codePath=/data/app/~~tPsFYgum3PnmMvec2LLiNQ==/com.battstat.battstat-2C51U9jH2_GDUU241a2B2w==
base.apk md5 = f383e8c34f7a7aa346c61a48da8e5e5e
base.apk 大小 = 17 959 124 字节
```

`firstInstallTime == lastUpdateTime`，说明是**一次装上的，从未升级过**。

### 源码对应的版本

从对话记录里查到版本演进：

```
$ grep -oE 'version: 1\.[0-9]+\.[0-9]+\+[0-9]+' 原始数据/messages.jsonl
...
version: 1.5.9+99
version: 1.6.0+100      ← 最后一次改动
version: 1.5.9+99
```

对应的构建命令：

```
sed -i 's/^version: 1.5.9+99/version: 1.6.0+100/' ui/pubspec.yaml
nohup bash ui/tool/build_apk.sh 开洋宝宝_v100.apk &
```

构建产物序列最高到 `开洋宝宝_v100.apk`，没有任何 `v101+` 或 `1.6.1+` 的记录。

**结论：版本一致。** 恢复的源码正是 `versionCode=100 / versionName=1.6.0` 这一版，
就是手机上安装的那个包。不存在「源码比装机新」或「装机比源码新」的问题。

### 但"版本一致"不等于"代码完全一致"

必须说清楚这两件事的区别：

| 层面 | 结论 |
|---|---|
| 版本号 | `1.6.0+100` 对齐，APK 的 versionCode 100 / versionName 1.6.0 |
| 公开方法名 | 18 个业务类、363 个方法，零缺失（见下节验证） |
| 字节级一致 | **无法验证**。手工拼接的括号修复、注释顺序可能与原文件不同 |
| 运行行为 | **未验证**。没重打包、没安装、没看日志 |

所以可以说"这是 1.6.0+100 的源码"，但不能说"这是原样字节相同的源码"。

### 装机包的真实结构

```
base.apk (17.9 MB)
├── classes.dex        1.03 MB   ← Xposed 代码 + R8 混淆
├── assets/xposed_init  "com.battstat.Hook"
└── assets/flutter_assets/...    ← 设置界面是 Flutter 写的
```

`MainActivity` 是 `FlutterActivity` 子类，实现 `configureFlutterEngine`。
所以这个模块 = **Xposed hook 主体（Java）+ Flutter 设置界面（Dart）**。
恢复的 21 个 java 只覆盖前者，Flutter UI 部分没有源码。

## 装机运行状态（来自 /sdcard/Download/battstat_log.txt）

日志 1867 行，最后写入 2026-11-29 09:52（就在本次对话期间），模块**正在运行**：

```
11-29 09:00:42.803  loader: lp=false resolved=true same=false name=dalvik.system.PathClassLoader
11-29 09:00:42.810  step: hookContext done
11-29 09:00:42.819  step: hookInflate done
11-29 09:00:42.819  FOUND: com.android.systemui.statusbar.views.MiuiClock (super=android.widget.TextView)
11-29 09:00:42.820  methods: setClockMode(int) updateClockVisibility() updateTime()
11-29 09:00:42.822  step: hookClock done
11-29 09:00:42.823  StackedSignal: install 跳过，已装过
11-29 09:00:42.825  step: StackedSignal.install returned
11-29 09:00:42.828  step: SettingsObserver.install returned
11-29 08:59:29.927  StackedSignal: 订阅表 1 张卡 [2]
11-27 10:01:15.337  Rust: .so 加载失败，使用 Java 实现
```

四个 hook 安装点全部 `done`，`MiuiClock` 类定位成功，`Rust` 按预期降级到 Java。

**但有一个必须先确认的现象**：

```
$ grep -oE 'rendered=[0-9]+' battstat_log.txt | sort | uniq -c
   1281 rendered=0
```

1281 条 `refreshClocks` 记录里，**`rendered` 全部是 0**，`restored=4` 全部是 4。
即：hook 装上了、时钟对象也找到了，但每一轮都在"恢复原样"而不是"渲染自定义样式"。

这与 `battstat_prefs.txt` 里 `system_statusbar_clock_custom_enable=1` 矛盾——
开关是开的，但实际没渲染。可能的解释：

1. 配置读取路径在 SystemUI 进程里失败（文件读不到 / Global 读不到）
2. `ClockView.render()` 内部条件判断把渲染跳过了
3. `rendered` 字段的语义不是"成功渲染次数"，而是别的含义

**这一条我没有查证，不能下结论。** 要定位得读 `ClockView.renderInner()`
和 `Hook.refreshClocks()` 里的计数逻辑。

## 目标机环境事实（来自上一轮，本轮未复核）

- SystemUI 上报 `packageName == "system"`，不是 `com.android.systemui`——漏判会导致全部功能失效
- Rust 侧从未加载成功（Android 10+ 禁止从可写目录加载 `.so`），渲染实际全走 Java 分支
- 配置文件 `/sdcard/Download/battstat_prefs.txt`，读取顺序：文件 → `Settings.Global` → `Settings.System`

当前 `battstat_prefs.txt` 实际内容（本轮读取）：

```properties
system_statusbar_clock_custom_enable=1
system_statusbar_power_indicator_enable=1
system_statusbar_clock_format=HH\:mm\:ss
battstat_switches_reset_v74=1
symphony_systemui_stacked_mobile_signal=1
```

三个功能都是开启状态。`clock_format=HH:mm:ss` 说明秒级刷新是打开的。