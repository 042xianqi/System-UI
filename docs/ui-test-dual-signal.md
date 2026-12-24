# 双卡信号 设置页 UI 测试流程（真机实测）

测试对象：`com.kaiyang.ui`（开洋宝宝 v2.5.3 / vc153）
目标：验证「双卡信号 → 堆叠显示双卡信号」开关能开、能关、状态落盘一致。

## 0. 前提

- 已安装新版 APK（`adb install -r` 或 `pm install -r` 成功）
- SystemUI 已被 Xposed 模块注入（日志里有 `StackedSignal: install done, hooks=16`）
- 有 root 的终端可执行 `input`、`dumpsys`、`screencap`

## 1. 环境坑（先看，别再踩）

| 现象 | 原因 | 处理 |
|---|---|---|
| `operate_ui` 报 `Android rejected focus for the selected window` | 小窗是虚拟窗，系统拒绝 focus 请求 | 不要用 `focus_window`/`operate_ui`；改用 `get_page_info` 读树 + `input -d <displayId> tap` |
| `Automatic_ui_base:click_element` 报 `UI_TARGET_NOT_FOUND` / `INJECT_EVENTS` | 无障碍节点在虚拟窗里不可点，且宿主无注入权限 | 同上，只用 `get_page_info` 取 bounds 中心，再 `input` |
| `input tap` 点不到小窗 | 小窗在 **displayId 5**（虚拟屏），默认 `input` 打到 display 0 主屏 | 必须带 `-d 5` |
| `screencap -d 0` 报 invalid | 0 不是合法 id 形式 | 直接 `screencap -p`（默认首屏）或用 display id |

用小窗启动方式（Automatic_ui_base）：
```
app_launch(package_name="com.kaiyang.ui")
list_windows() → 找到 packageName=com.kaiyang.ui 的 windowId（形如 xxxxxxxx-xxxx-...）
```
拿页面树：
```
get_page_info(window_id=<该 windowId>)
```

## 2. 步骤（每步给期望）

| # | 操作 | 期望 |
|---|---|---|
| 1 | `app_launch("com.kaiyang.ui")`，`list_windows` 取窗口 | 出现 `com.kaiyang.ui` 小窗，bounds 约 [209,234][992,1409] |
| 2 | `get_page_info(window_id)` | 摘要含 `状态栏时钟`、`状态栏功率温度`、`双卡信号 上下堆叠显示…` 三张卡 |
| 3 | `input -d 5 tap 600 958`（「双卡信号」卡中心，按树里 bounds [36,831][1164,1086] 取中） | 进入「双卡信号」页 |
| 4 | `get_page_info(window_id)` | 出现 `Switch [948,371][1128,491] clickable`，初始状态 `checked` 或 `unchecked` 之一；有 `SeekBar desc="50%"` 缩放缓 |
| 5 | 读 `/sdcard/Download/battstat_prefs.txt` 里 `symphony_systemui_stacked_mobile_signal` | 应与 UI 的 Switch 状态一致（1=checked） |
| 6 | `input -d 5 tap 1038 431`（Switch 中心） | Switch 变 `unchecked`；prefs 里该键变 `0`；SystemUI 日志无异常 |
| 7 | 再 `input -d 5 tap 1038 431` | Switch 变 `checked`；prefs 变 `1`；日志出现 `StackedSignal: 开关打开 on=true cards=2`、`slot 映射 {1=0, 2=1}`、`新建容器…`、`首次生效 level=…` |
| 8 | `screencap -p` 看状态栏 | 双卡应上下堆叠、不重叠 |
| 9 | 返回功能页（或 `input -d 5 tap 84 84` 返回按钮） | 回到三卡功能页 |

## 3. 快速验证命令（终端，Android shell）

```sh
# 1) 拉起小窗
#    (UI 插件) app_launch / list_windows
# 2) 读页面
#    (UI 插件) get_page_info(window_id)
# 3) 点进「双卡信号」（坐标按 bounds 中心算）
input -d 5 tap 600 958
# 4) 读状态
grep -a symphony_systemui_stacked_mobile_signal /sdcard/Download/battstat_prefs.txt
# 5) 关
input -d 5 tap 1038 431
# 6) 开
input -d 5 tap 1038 431
# 7) 看日志
grep -a 'StackedSignal' /sdcard/Download/battstat_log.txt | tail -8
# 8) 截图
screencap -p /data/local/tmp/bar.png
```

## 4. 实测结果（2026-12-24 11:12 ~ 11:18）

| 项 | 结果 |
|---|---|
| 进入「双卡信号」页 | ✅ 成功 |
| Switch 初始状态 | checked（prefs=1） |
| 关闭 → prefs | ✅ `=0`，UI 变 unchecked |
| 再打开 → prefs | ✅ `=1`，UI 变 checked |
| SystemUI 日志 | ✅ `开关打开 on=true cards=2`、`slot 映射 {1=0, 2=1}`、`新建容器 idx=6 parent=MobileSignalAnimatorView`、`首次生效 level=4/4 cards=2` |
| 状态栏是否不重叠 | ❌ **仍重叠**（截图 600~1200×0~110 区域里 `5G` 与 `5GA` 叠在一起，两排柱子也重影） |

## 5. 清理项

测试产生的临时文件在结束后删除：
- `/data/local/tmp/{cur,app1,app2,bar,bar_crop}.png`
- `/data/local/tmp/fix251*.apk`、`fix251b.apk`、`f252.apk`、`f253.apk`
- `/data/local/tmp/Settings.apk`、`MiuiSystemUI.apk`（逆向用副本）
- 工作区 `_out/tmpshot/`

## 6. 2026-12-24 11:26 复测（v2.5.4 全卡隐藏）

修复内容：`hideOne()` 现在对整张卡的 root View 设 INVISIBLE（不再只藏 mobile_signal），
并新增 `HIDDEN_ROOTS` 在 `restoreAll()` 时恢复可见。

| 项 | 结果 |
|---|---|
| 开关 ON（prefs=1） | 状态栏只剩一个 `4G` 徽标 + 上下两排柱子（堆叠正常，无重叠）✅ |
| 开关 OFF（prefs=0） | 恢复系统默认：`5GA` 单徽标 + 单排柱 ✅ |
| 日志 | `首次生效 level=4/4 cards=2`；容器 3 次后不再重建 ✅ |

### 关键坑（本次）

- 叠加的不是信号柱，而是**两个「5G」文字徽标**：它在 root 的其它子 View 里，
  只把 `mobile_signal` 设 INVISIBLE 藏不住它。必须对 root 整张卡设 INVISIBLE。
- 关掉开关后要恢复 root：新增 `HIDDEN_ROOTS` 集合在 `restoreAll()` 里统一设回 VISIBLE，
  否则关开关后第二张卡的信号和 5G 徽标会一直不显示。
- 小窗的虚拟屏 displayId 每次重建都会变（见过 5 和 6），脚本必须自动探测。
