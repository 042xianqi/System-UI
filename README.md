# System-UI

Android 状态栏增强：Xposed 模块 + 配套 App。

| 目录 | 产物 | 说明 |
|---|---|---|
| `module/` | `System-UI-module.apk` | Xposed / LSPosed 模块。hook SystemUI 与 Settings |
| `app/` | `System-UI-app.apk` | 配套 App。Flutter 设置界面，读写共享配置 |
| `shared/` | — | 两侧共用的配置键名与读取协议（纯文档 + JSON） |
| `tools/` | — | 源码恢复、dex 反解、方法级比对、推送前脱敏 |
| `verify/` | — | 比对证据：APK 方法清单、源码方法清单 |
| `docs/` | — | 版本对齐记录、装机实测日志 |

## 三个功能

1. **状态栏时钟** — 接管 `MiuiClock`，自定义格式、字重、描边、两行排版
2. **电池温度与功率** — 挂在 `LayoutInflater` 上插入 `PowerView`
3. **双卡信号堆叠** — 接管 `StackedSignal`，双卡信号叠画成一个图标

## 两个产物的关系

```
                ┌─────────────────────┐
                │  /sdcard/Download/  │
                │  battstat_prefs.txt │  ← 唯一事实来源
                └──────────┬──────────┘
                           │
        ┌──────────────────┴───────────────────┐
        │                                      │
┌───────▼────────┐                    ┌────────▼───────┐
│  module/       │  读                 │  app/          │  写
│  运行在        │                     │  普通 App 进程 │
│  SystemUI 进程 │                     │  Flutter UI    │
│  / Settings    │                     │                │
└────────────────┘                    └────────────────┘
```

模块在 SystemUI 里**读**配置，App 在前台**写**配置。两者不直接通信，
靠 `battstat_prefs.txt` + `Settings.Global` + `Settings.System` 三级回退。

## 配置读取优先级

```
文件 /sdcard/Download/battstat_prefs.txt
  ↓ 读不到
Settings.Global  battstat_<key>
  ↓ 读不到
Settings.System  <key>
  ↓ 都没有
默认值
```

写入时三路同时写，任一成功即算成功。这是可靠性优先的选择——
不同 ROM 对 `Settings.Global` 写入的拦截策略不同，单通道会失效。

## 构建

两台机器上的构建路径不同，这里都给出。

### 有 Android SDK 的常规环境

```bash
# module
cd module && ./gradlew assembleRelease

# app
cd app && flutter build apk --release
```

### 本机（无 Gradle、无网络依赖缓存）

本机没有 Gradle 可用，走手工链路，`tools/build_module.sh` 已封装：

```
javac (JDK17) → d8 → zipalign → apksigner
```

实测产出 `classes.dex` 117 956 字节，51 个 class，0 error。

依赖的二进制都在 `../kong项目/_toolchain/` 下，不在本仓库里（体积太大）。

## 已知限制

1. **源码是恢复出来的，不是原始文件。** 原始项目目录已丢失，源码从 Operit 对话数据库
   的 627 条消息中重建。`Hook.java` 补过一处括号，`RustBridge.java` 是增量拼接。
   方法级校验通过（363 个 APK 方法，业务类零缺失），但注释顺序可能与原文件有差异。

2. **版本对齐到 1.6.0+100。** 与手机上实际安装的 `com.battstat.battstat` 一致
   （`versionCode=100` / `versionName=1.6.0`，装机时间 2026-11-26 22:26）。
   详见 `docs/version-alignment.md`。

3. **Flutter 设置界面源码缺失。** 原 APK 的 `MainActivity` 是 `FlutterActivity`，
   设置 UI 是 Dart 写的，不在恢复范围内。`app/` 目录目前只有接口契约和占位。

4. **未实机验证。** 编译通过 ≠ 能运行。没有重新打包安装、没有验证三个功能的实际效果。

## 环境事实（这台机器）

- SystemUI 上报的 `packageName` 是 `"system"`，不是 `com.android.systemui`。
  漏判会导致全部 hook 静默失效。判定逻辑见 `Hook.isSystemUiProcess()`。
- Android 10+ 禁止从可写目录 `dlopen`，Rust 侧 `.so` 从未加载成功，
  实际全部走 Java 分支。日志里有实证：`Rust: .so 加载失败，使用 Java 实现`。
- 目标机：Xiaomi 2509FPN0BC，Android 17（SDK 37），HyperOS V816，KernelSU。

## 许可

源码恢复自用户自有项目，未声明许可。如需开源请自行补充。
