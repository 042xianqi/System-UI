# 开洋宝宝 Flutter 界面改造：技术结论与未完成项

记录时间：2026-11-29 23:56

## 一句话结论

**无法在手机上重新编译 Flutter 界面并装回同一个包。**
手机上现有的 Flutter 引擎（Dart 3.14.0）与本机 Flutter SDK（Dart 3.13.1）
不是同一版本，两者的 AOT 快照与 Java 层 embedding 交叉不兼容，
任何一边单独替换都会崩溃。这条路在当前工具链下走不通。

## 已确认的事实（全部实测，非推断）

### 1. 版本不匹配是硬约束

| 组件 | 原版 APK 里 | 本机 Flutter SDK |
|---|---|---|
| libflutter.so 的 Dart | 3.14.0 (2026-11-04) | 3.13.1 (2026-08-18) |
| io/flutter/embedding 类数 | 281 | 269（flutter.jar 内 448 个 .class，反编译成 486 smali） |

实测三组对照：

| 实验 | libapp.so | libflutter.so | 结果 |
|---|---|---|---|
| A | 原版 | 原版 | 正常启动 |
| B | 新（3.13.1） | 原版 | 能启动但**白屏**（快照不兼容） |
| C | 新（3.13.1） | 新（3.13.1） | `library_loader.cc(25) Check failed: result` **崩溃** |

C 崩溃的堆栈指向 `JNI_OnLoad+116`，即新引擎在初始化时调用了
旧 embedding（281 类那套）里不存在的方法签名。

### 2. 补上 embedding 也不行

用 SMaliBuilder 把「原版 dex 的 io/flutter 换成新 flutter.jar 的 486 个类」
重新编成 1198 个类的 dex（各项结构校验全过：magic、adler32、SHA1、
file_size、class_defs 全部正确，`com/battstat/battstat/MainActivity`
与 `io/flutter/embedding/android/FlutterActivity` 的 class_def 都在），
装上去仍然：

```
java.lang.ClassNotFoundException: Didn't find class
  "com.battstat.battstat.MainActivity"
Caused by: ClassNotFoundException: io.flutter.embedding.android.FlutterActivity
```

dex2oat 只处理了 26844 / 1345424 字节（2%），说明 ART 拒绝解析这个 dex。
换 d8/d2j-smali 重编也不行（d2j-smali 不支持 apktool 的 `-$` 类名语法）。

### 3. 无法升级本机 Flutter SDK

`/opt/flutter/flutter` 是 grafted 浅克隆（`git log` 显示 `(grafted)`），
只装了 3.47.1 一个 tag，没有其它版本的 checkout。
环境里没有 curl，Gradle wrapper 下载 200MB 时分发速度约 20 秒 1MB，
不可行。

### 4. 已经做到的（这轮保留的成果）

- `MenuInjector`：在 `sc.smali`（getMenuJson 的 Runnable）里注入，
  把 `system_statusbar_clock_format` 从 `type:input` 改写成 `type:choice`
  并塞 12 个预设 options。**实测生效**：界面上「时钟格式」点开，
  12 条预设完整列出（截图见下）。dump 文件证明改装后的 JSON 合法：
  `type: choice / vtype: string / options: 12 / value: HH:mm`。
- `ConfigSink`：在 `o4.smali`（setConfig 的 Runnable）里注入，
  对这两个 key 直接走 Java 侧 `putSettingString` 并回读校验，
  绕过 Rust 的 key 类型表。
- `ClockPresets.optionsJson()`：12 条预设导出成与 Rust 一致的
  `[{"label":..,"value":..}]` 结构。

**但预设点选无效**：点击弹层里的选项后，弹层不关闭、配置不写入
（`battstat_prefs.txt` 始终 75 字节，`config_sink.txt` 从未生成），
证明 Dart 侧 `ChoiceRow.onTap` 的 `Navigator.pop` 没被触发。
副屏的 `accessibility_sees_display: false`（无障碍看不到副屏控件树），
点击靠 OCR 坐标注入，Flutter 的 `showModalBottomSheet` 新窗口
在副屏上大概率收不到事件。这是工具限制，不是代码问题。

## 现在已经装好的版本

`com.kaiyang.ui` versionCode 120 / versionName 1.6.10
- 与原版 1.6.6 界面完全一致（1.6.6 的 APK 原样重打，只改了版本号）
- 签名 21b311cc（与历次一致，覆盖安装不卸载）
- 产物：`产物/开洋宝宝_1.6.10_恢复版.apk`（18036749 字节）
- 实测：进程存活、副屏界面正常、状态栏时钟/温度功率正常工作

**注意**：这版**不含**预设注入（旧的 1.6.7/1.6.8 试验包会崩，
已不再使用）。当前是「能正常用」的状态。

## 要真正做出预设功能，可行的路径

1. **拿到 Dart 3.14 的 Flutter SDK**（对应 flutter 3.48 左右），
   用它 `flutter assemble` 出 app.so + libflutter.so + 配套 embedding，
   一次性成套替换。这是唯一干净的路。
2. 或者**直接改 Rust 的 menu.rs**（源码不在工作区，需要先找回），
   把时钟格式定义成 `choice` 类型，一行 Rust 改动即可，
   Flutter 侧零改动。这是最省事的正解。
3. 或者**回归输入框**：在 Rust 侧把预设文案写进 summary/body，
   用户手抄格式串。体验差但零风险。

## 踩过的坑（避免重复）

1. `apk_zip.py` 把 `classes.dex` 设成 STORED 反而导致 ART 读坏 dex
   （1.6.2/1.6.6 能正常运行的 dex 是 DEFLATED）。已回退。
2. zip extra field 不能塞裸 0 字节，必须是
   `[2B id][2B len][data]` 结构，否则 zipalign 校验失败
   `Failed to extract native libraries, res=-2`。
3. `zipalign` 会丢弃 v2/v3 签名块，**必须在 apksigner 之前跑**。
4. `pm install` 读不到 `/sdcard`（SELinux），必须经
   `/data/local/tmp` 中转。
5. proot 与 Android shell 的 `/tmp` 不互通，跨环境传文件走工作区。
6. SMaliBuilder 重新编译整个 dex 时，ART 会拒绝加载（原因未查明，
   但已实测三遍）。不要再用它编含 io/flutter 的大 dex。
