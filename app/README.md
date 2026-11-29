# app/ —— 配套 App（Flutter）

从对话数据库恢复出 **9 个 Dart 文件**，路径保持原项目的 `lib/` 结构。

## 恢复状态

| 文件 | 行数 | 缺失行 | 花括号差 | 状态 |
|---|---|---|---|---|
| `lib/main.dart` | 120 | 0 | +1 | PARTIAL |
| `lib/models/menu_data.dart` | 224 | 0 | +1 | PARTIAL |
| `lib/pages/features_page.dart` | 146 | 0 | +1 | PARTIAL |
| `lib/pages/home_page.dart` | 161 | 0 | +1 | PARTIAL |
| `lib/pages/page_detail.dart` | 159 | 0 | +1 | PARTIAL |
| `lib/pages/settings_page.dart` | 132 | 0 | 0 | PARTIAL |
| `lib/services/config_service.dart` | 71 | 0 | +1 | PARTIAL |
| `lib/widgets/glass.dart` | 198 | 0 | 0 | **OK** |
| `lib/widgets/setting_card.dart` | 137 | 0 | +1 | PARTIAL |

「缺失行 0」但「花括号差 +1」的意思是：行是连续的，没有中间断行，
但**最后一行被 read_file 截断了**——正好差一个收尾的 `}`。

这是 `read_file` 输出长度上限造成的，不是提取脚本的问题。补齐方式是
在文件末尾补一个 `}`，或者找出后续 `read_file_part` 读取的尾部续上。

## 源码与模块的通信方式（已修正前期判断）

之前我根据 APK 里 `MainActivity` 只有 `configureFlutterEngine` 没有显式注册
MethodChannel，推断「Dart 侧不通过原生通道」。**这个推断是错的。**

`lib/services/config_service.dart` 里明确有：

```dart
static const MethodChannel _ch = MethodChannel('com.battstat/config');

Future<MenuData> loadMenu() async {
  final json = await _ch.invokeMethod<String>('getMenuJson');
  return MenuData.parse(json);
}

Future<String> engineInfo() async {
  final s = await _ch.invokeMethod<String>('getEngineInfo');
  ...
}
```

所以真实架构是：

```
Flutter UI (Dart)
    │  MethodChannel 'com.battstat/config'
    │    方法: getMenuJson / getEngineInfo / 写配置
    ▼
MainActivity + Kotlin/Java 桥
    │
    ▼
Rust（菜单与业务逻辑的真正持有者）
    │
    ▼
读 / 写 /sdcard/Download/battstat_prefs.txt
```

注释里写得很清楚：

> 所有业务逻辑在 Rust，这里只做三件事：取菜单、写单个配置、取引擎状态。
> 不做本地缓存：缓存会让「改了没生效」查不出来。

这条信息很重要——**配置的真实写入方不是 Dart，是 Rust**。
而本机日志显示 Rust 从未加载成功（`Rust: .so 加载失败，使用 Java 实现`），
意味着 `getMenuJson` 这条通道在当前装机上应该是失败的。

## 缺失的关键件

恢复出的是 **Dart 侧**。要让 App 能跑，还缺：

1. `pubspec.yaml`（依赖声明、Flutter 版本约束）
2. `MainActivity` 的 Kotlin/Java 源码（MethodChannel 注册与服务端实现）
3. Rust 侧源码（`getMenuJson` / `getEngineInfo` / 写配置的实现）
4. 未恢复的 8 个 Dart 文件：`pages/features_tab.dart`、`pages/settings_tab.dart`、
   `pages/root_shell.dart`、`pages/shell_page.dart`、`services/app_log.dart`、
   `services/log_service.dart`、`widgets/glass_nav.dart`、`widgets/setting_items.dart`

第 4 项在对话里只出现过文件名（`ls` 输出），没有正文读取记录，无法恢复。

## 目录

```
app/
├── README.md          ← 本文件
├── lib/               9 个恢复的 Dart 文件
│   ├── main.dart
│   ├── models/menu_data.dart
│   ├── pages/{features,home,page_detail,settings}_page.dart
│   ├── services/config_service.dart
│   └── widgets/{glass,setting_card}.dart
└── （待补）pubspec.yaml / android/ / rust/
```

## 能否构建

**当前不能。** 缺 `pubspec.yaml`，且 9 个文件里有 7 个末尾缺 `}`。
本机也没有 Flutter SDK（只有 Flutter 的 dart-sdk snapshot，不是完整 SDK）。

补齐的最小路径：

1. 给 7 个 PARTIAL 文件补末尾 `}`
2. 手写 `pubspec.yaml`（依赖可从 import 语句反推：`flutter` + 系统自带库，无第三方依赖）
3. 写 `android/app/src/main/kotlin/.../MainActivity.kt` 实现 MethodChannel 服务端
4. Rust 侧短期内可以用 Java 直接读写 `battstat_prefs.txt` 顶替

## 与模块的关系

两侧**不共享代码**，只共享配置协议（见 `../shared/CONTRACT.md`）。
模块在 SystemUI 进程读配置，App 在普通进程经 MethodChannel 写配置。
