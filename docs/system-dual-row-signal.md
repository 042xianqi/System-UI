# 系统设置「附加功能 → 双排移动网络图标信号堆叠」实现分析

> 分析对象：**系统自带的 MiuiSystemUI.apk**（`/system_ext/priv-app/MiuiSystemUI/MiuiSystemUI.apk`）。
> 开关 UI 在 Settings.apk 的 `res/xml/ad_service_settings.xml`，键名 `dual_row_mobile_signal_switch`。
> 真实读取的配置键：`Settings.System` 里的 `jn_dual_row_mobile_signal`（0/1）。
> 实现类是 SystemUI 第 8 个 dex 里的 `jn.dualsignal.DualRowSignal`（已编进 ROM，不是外挂 Xposed 模块）。

## 0. 怎么确认是它的

- Settings.apk 里搜到 `res/xml/ad_service_settings.xml` 有 `双排移动网络图标信号堆叠` 和 `dual_row_mobile_signal_switch`。
- Settings.apk 的 `classes2.dex`、`classes13.dex` 里有 `dual_row_mobile_signal_switch` 字符串。
- MiuiSystemUI.apk 的 `classes8.dex` 里 pinyin 键 `jn_dual_row_mobile_signal`，并包含整个 `jn.dualsignal.*` 包。

## 1. 它如何接入 SystemUI（不是 hook，是源码级整合）

SystemUI 本体里直接调 `DualRowSignal`，没有 Xposed 反射：

| 调用点（MiuiSystemUI 反编译） | 做的事 |
|---|---|
| `ModernStatusBarMobileView.setup()`（classes3.dex）末 `jnBindDualRowSignal()` | `DualRowSignal.bind(view, subId)`：建立 `Entry`，挂 attach/layout 监听 |
| `ModernStatusBarMobileView.setVisibility(int)` 覆盖 | `filterVisibility(view, vis)`：返回 8(INVISIBLE) 或原值 |
| `ModernStatusBarView.isIconVisible()` | `suppressed(view)` → 返回 false |
| `AlphaOptimizedImageView.onDraw(canvas)`（classes2.dex） | `DualRowSignal.draw(iv, canvas)`：用 Canvas 直接画上下两排 |
| `NetworkControllerImpl.setCurrentSubscriptionsLocked(List)` | `DualRowSignal.subscriptions(list)`：更新订阅表 |
| `MobileSignalController.notifyListeners(cb)` | `DualRowSignal.onSignal(this)`：读 mNetworkController → 更新快照 → schedule() |

## 2. 关键机制：它为什么不会重叠

### 2.1 根本不同：它不改第二张卡 View 的可见性，而是「拦截一次 setVisibility 调用」
`ModernStatusBarMobileView.setVisibility(int vis)` 被覆写：

```
execute setVisibility(int vis):
    vis = DualRowSignal.filterVisibility(this, vis)
    super.setVisibility(vis)
```

`filterVisibility`（DualRowSignal.smali L1382-1440）:
- 把系统本来要设的值记到 `entry.stockVisibility`
- 若 `DualRowSignal.enabled && entry.suppressed && vis == 0 (VISIBLE)` → **返回 8 (INVISIBLE)**
- 其余原样返回

所以系统之后再调 `setVisibility(VISIBLE)`（bind 重刷、状态变化），也不会把已让位的第二张卡重新显示出来。
我们的做法是事后 `root.setVisibility(INVISIBLE)`，下一次系统 `setVisibility(VISIBLE)` 把它覆盖回可见 → 重叠。
**这是最核心的差异。**

### 2.2 `isIconVisible()` 也被拦截
`ModernStatusBarView.isIconVisible()` 先问 `DualRowSignal.suppressed(view)`，返回 true 直接返回 false。
`suppressed()` 条件：`enabled && entry.suppressed && entry.stockVisibility == 0`。

### 2.3 绘制方式：不改 drawable，直接拦截 onDraw
`AlphaOptimizedImageView.onDraw(Canvas)`：

```
execute onDraw(canvas):
    if DualRowSignal.draw(this, canvas): return   # 自己画完，跳过 super
    super.onDraw
```

`DualRowSignal.draw`：
- 只对 `id == 0x7f0b0796`（mobile_signal ImageView）生效
- `enabled` 且 `entry.upper >= 0 && entry.lower >= 0`
- 用 `Canvas` 裁剪/重绘两排柱子（不是包一层 FrameLayout，也不插新 View）
- 因此**不会在视图树里多出一个容器**，不存在「容器和原图并存」的问题。

### 2.4 自己维护 `Entry`：不依赖全局「主 root」选取
`HOSTS: WeakHashMap<View, Entry>`，按 host View 建条目；
`Entry` 存 `root/image/subId/upper/lower/suppressed/stockVisibility`。
刷新时对每个 Entry：
- `eligible(entry)`：root 已 attach、有 parent、`stockVisibility==0`、image 可见且有 drawable
- 从 `snapshot`（两张卡的 `Sim{id,slot,level,data}`）取自己的 level 和对方的 level
- 在**同一个 parent** 里查有没有另一个 subId 的 eligible Entry（同父容器 = 同一组图标）
- 决定 `suppressed`（谁是 lower）后调 `apply(entry, suppressed, upper, lower, ...)`

`apply` 里只在 suppressed 值变化时才写 `root.setVisibility(stockVisibility)`，并 `requestLayout()`；
`draw` 拿到的就是最新的 upper/lower。**没有 windowKey 这层逻辑**，因为同 parent 比较即可。

### 2.5 开关：读 Settings.System，本 ROM 里给它写的键
`readSetting()`：
- `key = "jn_dual_row_mobile_signal"`
- 用 `Settings.System.getIntForUser(cr, key, 0, -2)`，失败回退 `getInt(cr, key, 0)`
- 另外检查 `global airplane_mode_on`
- `enabled = 该值 != 0 && !airplane && ready`
- 通过 `ContentObserver` 监听 `Settings.System.getUriFor("jn_dual_row_mobile_signal")`，一变就 `readSetting()` → `schedule()`

→ 与我们的 `Prefs` 完全无关。它只看 Settings.System 的那一个键。

### 2.6 状态快照与线程
- `onSignal(Object controller)`：反射取 `controller.mNetworkController` → `mCurrentSubscriptions`(List 必须 size==2) 与 `mMobileSignalControllers`(SparseArray) → `readSim()` 得两张卡 → 建 `Snapshot(host, other)`，`schedule()`
- `subscriptions(List)`：更新订阅
- `schedule()`：用 `AtomicBoolean PENDING` 合并，`MAIN.post(...)` 到主线程执行 `refresh()`
- `initialize()` 只在第一次 bind 时跑；装 `ContentObserver` 和（广播）监听

### 2.7 我们自己踩的坑 vs 它的做法

| 我们（StackedSignal.java） | 系统 DualRowSignal |
|---|---|
| hook `isIconVisible` 返回 false | 覆写 `isIconVisible` 调 `suppressed()` |
| hook `bind`/`setSubId`，事后 `setVisibility(INVISIBLE)` | 覆写 `setVisibility` 调 `filterVisibility()`，**在系统写入时拦截** |
| 新建 FrameLayout 容器 + ImageView 插进父容器，再 `setTranslationX/Y` 对齐 | 直接截 `onDraw`，用 Canvas 自绘，不插任何 View |
| `windowKey`/`PRIMARY_ROOT` 选主 root | 同 `parent` 比较，无全局主 root |
| 读 `battstat_prefs.txt` | 读 `Settings.System` 的 `jn_dual_row_mobile_signal` |
| 未 attach 时跳过 → 挂 attach 再 refresh | `eligible()` 只接受已 attach 的 Entry；`apply` 在 attach 前保持 `stockVisibility` |

## 3. 给我们的修复方向（待实施）

要让「开关之后立刻出现上下堆叠、且不重叠」，光在 View 层 `setVisibility(INVISIBLE)` 不够，因为系统每次 bind/状态更新都会把它 `setVisibility(VISIBLE)` 刷回来。

可行做法（按侵入从低到高）：
1. **hook `ModernStatusBarMobileView.setVisibility(int)`（after 阶段）**：如果这张卡是被隐藏的（slot>0 / 非主 root），而且它正要变成 VISIBLE（0），就把它改回 INVISIBLE。等价于系统的 `filterVisibility`。
2. **hook `ModernStatusBarView.isIconVisible()`**：已做，但仅在 `shouldSuppress` 判断正确时有效；问题在于 `shouldSuppress` 依赖 `ROOT_SUBSCRIPTIONS` + `effectiveSlots` 两个表，`setSubId` 未触发时表为空 → 返回 false → 不拦。
3. **hook `ImageView.onDraw`（或 AlphaOptimizedImageView）**：直接画两排，不插容器 —— 更接近系统做法，但需要重写我们的 drawable 逻辑。

最省事又对症的是 1：**在 setVisibility 的 after hook 里把被隐藏的卡再压回 INVISIBLE**。这样每次系统想显示它都被拦下，不会再出现「重叠」。

## 4. 证据文件（本地）

- `/tmp/ssui/MiuiSystemUI.apk`（从 `/system_ext/priv-app/MiuiSystemUI/` 拷出）
- `/tmp/ssui/dec8/smali/jn/dualsignal/DualRowSignal.smali`（核心类，3060 行）
- `/tmp/ssui/dec2/smali/com/android/systemui/statusbar/AlphaOptimizedImageView.smali`（onDraw 调 draw）
- `/tmp/ssui/dec2/smali/com/android/systemui/statusbar/connectivity/MobileSignalController.smali`（notifyListeners 调 onSignal）
- `/tmp/ssui/dec2/smali/com/android/systemui/statusbar/connectivity/NetworkControllerImpl.smali`（setCurrentSubscriptionsLocked 调 subscriptions）
- `/tmp/ssui/dec3/smali/com/android/systemui/statusbar/pipeline/mobile/ui/view/ModernStatusBarMobileView.smali`（setVisibility / jnBindDualRowSignal）
- `/tmp/ssui/dec3/smali/com/android/systemui/statusbar/pipeline/shared/ui/view/ModernStatusBarView.smali`（isIconVisible → suppressed）

## 5. 2026-12-24 11:38 修复：网络类型徽标跟着数据卡

**现象**：上网卡是卡二（subId=2），但状态栏徽标显示的是卡一的 `4G`。

**根因**：`effectiveSlots()` 按订阅表顺序把 subId=1 编为 slot 0（保持可见的那张卡），
而徽标是跟着「保持可见的 View」走的。系统自带 `DualRowSignal.refresh()` 用
`SubscriptionManager.getDefaultDataSubscriptionId()` 决定谁是 host，我们没照做。

**修复**（`module/src/com/battstat/StackedSignal.java`）：
- 新增 `dataSubId()`：反射调 `SubscriptionManager.getDefaultDataSubscriptionId()`
- `effectiveSlots()` 两条分支（dup / 非 dup）都让数据卡拿 slot 0，其余按原顺序
- 新增日志 `StackedSignal: 默认数据卡 data=2` 便于核对

**实测**（v2.5.6 / vc155，`slot 映射 {2=0, 1=1}`，`默认数据卡 data=2`）：
- 开关开 → 状态栏 `5GA` 徽标 + 上下两排柱子（数据卡卡二的 5G）✅
- 之前 v2.5.5 仍是 `{1=0, 2=1}` → 显示 `4G`（卡一）❌ —— 非 dup 分支漏改，已补
