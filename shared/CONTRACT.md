# shared/ —— 模块与 App 之间的契约

这个目录不产出代码，只定义两侧必须一致的东西。改这里就要同时改两侧。

## 配置文件

| 项 | 值 |
|---|---|
| 路径 | `/sdcard/Download/battstat_prefs.txt` |
| 格式 | Java `Properties`（`key=value`，`#` 开头为注释） |
| 写入方 | `app/` |
| 读取方 | `module/`（SystemUI 进程 / Settings 进程） |
| 权限 | 需要 `MANAGE_EXTERNAL_STORAGE` 或至少 `WRITE_EXTERNAL_STORAGE` |

## 三级读取回退

```
1. 文件 /sdcard/Download/battstat_prefs.txt
2. Settings.Global  battstat_<key>
3. Settings.System  <key>
4. 代码内默认值
```

顺序不能反。原因：`Settings.Global` 在部分 ROM 上被 SystemUI 缓存，
用户改了 App 里的开关后 SystemUI 仍读到旧值；文件通道没有缓存层。

## 配置键

以下键名来自 `module/src/com/battstat/Prefs.java` 的 `KEY_*` 常量。

| 键 | 类型 | 默认 | 含义 | 所属功能 |
|---|---|---|---|---|
| `system_statusbar_clock_custom_enable` | int(0/1) | 0 | 接管状态栏时钟 | 时钟 |
| `system_statusbar_clock_format` | string | `HH:mm` | 时钟格式串 | 时钟 |
| `system_statusbar_power_indicator_enable` | int(0/1) | 0 | 显示电池温度/功率 | 功率 |
| `symphony_systemui_stacked_mobile_signal` | int(0/1) | 0 | 双卡信号堆叠 | 信号 |
| `battstat_switches_reset_v74` | int(0/1) | — | v74 版本开关重置标记 | 迁移 |
| `KEY_ONLY_CHARGE` | int(0/1) | 0 | 仅充电时显示功率 | 功率 |
| `KEY_FONT_STYLE` | string | `mipro-medium` | 时钟字体 | 时钟 |
| `KEY_TEXT_STYLE` | int | 0 | 文字样式枚举 | 时钟 |
| `KEY_TEXT_SIZE` | int | 50 | 字号（百分比） | 时钟 |
| `KEY_LINE_SPACING` | int | 100 | 行距（百分比） | 时钟 |
| `KEY_FONT_WEIGHT` | int | — | 字重 | 时钟 |

> 上表后 5 项的默认值抄自 `Prefs.java` 的 `DEF_*` 常量。
> 精确键名以 `Prefs.java` 源码为准，本表是索引，不是权威定义。

## 写入协议

App 侧写配置时三路同时写：

```java
Settings.Global.putString(cr, "battstat_" + key, value);  // 可能被 ROM 拦
// 文件写 /sdcard/Download/battstat_prefs.txt
Settings.System.putString(cr, key, value);                // 需要 canWrite
```

返回成功只要有一路成功。`Prefs.lastWriteError` 记录最后一条失败原因。

## 生效时机

模块侧用 `SettingsObserver` 轮询文件修改时间，检测到变化后重排。

日志里的实证：

```
11-29 09:51:06.369  SettingsObserver: poll alive stamp=0 last=-1
```

`stamp=0` 说明轮询跑起来了，但文件时间戳读到 0 —— 这可能是配置不生效的线索之一，尚未查证。

## 不改的部分

以下属于模块内部，App 不应直接依赖：

- `RustBridge` 的 native 方法签名
- `StackedSignal` 的内部状态机
- `Hook` 的 hook 安装顺序

App 只应通过配置键交互，不通过反射或 IPC 触碰模块内部。