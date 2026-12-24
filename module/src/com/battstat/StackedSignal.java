package com.battstat;

import android.content.Context;
import android.graphics.ColorFilter;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import android.content.res.ColorStateList;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 双卡信号「上下堆叠」显示。
 *
 * ══════════════════════════════════════════════════════════════
 * 本文件是反编译原包 io.github.symphonyhook.hooks.StackedMobileSignalHooks
 * （4676 行 / 47 个方法）的移植。v73~v79 我们连续失败 4 次，
 * 根因是架构完全不同，不是参数没调对。以下是逐项对照：
 *
 * ┌────────────┬──────────────────────────────────┬─────────────────────┐
 * │ 环节       │ 原包                             │ 我们 v79（错）      │
 * ├────────────┼──────────────────────────────────┼─────────────────────┤
 * │ 信号数据   │ hook NetworkControllerImpl.      │ 查 SubscriptionMgr  │
 * │            │ setCurrentSubscriptionsLocked +  │ → getSignalStrength │
 * │            │ MobileSignalController.          │ 在 SystemUI 里没    │
 * │            │ notifyListeners，自建            │ 权限，恒返回 null   │
 * │            │ SUBSCRIPTIONS 表                 │                     │
 * │ 找图标     │ findViewByIdByName(root,         │ 用 hook 参数里的    │
 * │            │ "mobile_signal")                 │ ImageView           │
 * │ 缓存 key   │ 外层 root View（稳定）           │ ImageView（每次都变）│
 * │ 父容器     │ nearestFrameLayout() 向上找      │ signal.getParent()  │
 * │ 对齐       │ translationX/Y = getLeft/getTop  │ LayoutParams 布局   │
 * │ 反色       │ drawable 每帧调 ColorProvider    │ 一次性 getDefault   │
 * │            │ 三级降级取色                     │ Color()，永久失效   │
 * └────────────┴──────────────────────────────────┴─────────────────────┘
 *
 * ══════════════════════════════════════════════════════════════
 * 六个 hook 点（原包 ensure() 安装的四组）：
 *
 * 1. MiuiMobileIconBinder.bind(container,…)
 *    拿到整棵子树 → rememberRoot(container)
 * 2. ModernStatusBarMobileView.setSubId(int)
 *    同样 rememberRoot（receiver 就是那张卡的根）
 * 3. ModernStatusBarMobileView.isIconVisible() → 返回 false
 *    第二张卡整个 View 不参与布局，省出宽度
 * 4. ModernStatusBarMobileView.onDarkChanged(…)
 *    状态栏明暗切换时立刻重绘堆叠图（反色的触发点）
 * 5. NetworkControllerImpl.setCurrentSubscriptionsLocked(List)
 *    直接读 List<SubscriptionInfo>，建 SUBSCRIPTIONS 表
 * 6. MobileSignalController.notifyListeners()
 *    读 mCurrentState.level 更新信号等级
 * 7. ImageView.setImageDrawable / setColorFilter / setImageTintList / …
 *    MIUI 重设图标后立刻重绘（signalFollowHook）
 *
 * ══════════════════════════════════════════════════════════════
 * 数据流：
 *   hook 5/6 → SUBSCRIPTIONS{subId → (slot, level)}
 *   hook 1/2 → ROOT_SUBSCRIPTIONS{rootView → subId}
 *   refresh() 遍历 rootView：
 *     slot == 0 → 建 StackedView 画上下两半，原图标 INVISIBLE
 *     slot >  0 → isIconVisible 返回 false（整个 View 让位）
 */
public final class StackedSignal {

    // ==================== hook 目标类名 ====================

    /** 图标 binder，bind 时能拿到整棵子树 */
    private static final String[] BINDER_CLASSES = {
            "com.android.systemui.statusbar.pipeline.mobile.ui.binder.MiuiMobileIconBinder",
    };

    /** 单卡根 View。HyperOS 在 ui.view 下，早期版本在 mobile.view 下 */
    private static final String[] MODERN_VIEW_CLASSES = {
            "com.android.systemui.statusbar.pipeline.mobile.ui.view.ModernStatusBarMobileView",
            "com.android.systemui.statusbar.pipeline.mobile.view.ModernStatusBarMobileView",
    };

    /** 信号数据来源 1：订阅列表变化 */
    private static final String CLS_NETWORK_CONTROLLER =
            "com.android.systemui.statusbar.connectivity.NetworkControllerImpl";
    /** 信号数据来源 2：信号强度变化 */
    private static final String CLS_MOBILE_CONTROLLER =
            "com.android.systemui.statusbar.connectivity.MobileSignalController";

    // ==================== 全局状态 ====================

    private static final Object LOCK = new Object();

    /** install 时保存的 classLoader，供各子步骤使用。 */
    private static volatile ClassLoader S_LOADER;

    /** subId → 该卡的状态（slot + level + airplane） */
    private static final Map<Integer, SubState> SUBSCRIPTIONS =
            new LinkedHashMap<Integer, SubState>();

    /** 根 View → subId。WeakHashMap：View 回收后不泄漏 */
    private static final Map<View, Integer> ROOT_SUBSCRIPTIONS =
            Collections.synchronizedMap(new WeakHashMap<View, Integer>());

    /** 根 View → 我们插入的堆叠单元 */
    private static final Map<View, StackedView> STACKED_VIEWS =
            Collections.synchronizedMap(new WeakHashMap<View, StackedView>());

    /** 我们改过的原图标，用于 signalFollowHook 反查根 View */
    private static final Set<ImageView> SIGNAL_VIEWS =
            Collections.newSetFromMap(new WeakHashMap<ImageView, Boolean>());

    /** 被我们藏起来的整张卡 View（root）。关开关时要恢复可见，所以记着。 */
    private static final Set<View> HIDDEN_ROOTS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());

    /**
     * 根 View → 该根下的原图标。
     *
     * 用途：让位（hideOne）时如果容器已经不存在，仍需要把原图标藏起来。
     * 旧实现在这种情况下什么也做不了，第二张卡的原图就一直挂着，
     * 和第一张卡的堆叠图并排显示 —— 用户看到的就是「重叠」。
     */
    private static final Map<View, ImageView> ROOT_SIGNALS =
            Collections.synchronizedMap(new WeakHashMap<View, ImageView>());

    /**
     * 我们插过容器的父 ViewGroup。
     *
     * WeakHashMap 会丢 key（root View 被回收），但它的容器还挂在父视图上，
     * 一旦丢了 key 就再也找不到那个容器 —— 只能绕过缓存，
     * 直接对「曾经用过的所有 parent」按 tag 扫一遍。
     * 这里存强引用是刻意的：数量极少（双卡就是几个），不会泄漏。
     */
    private static final Set<ViewGroup> PARENTS =
            java.util.Collections.newSetFromMap(
                    java.util.Collections.synchronizedMap(
                            new java.util.WeakHashMap<ViewGroup, Boolean>()));

    private static volatile boolean sInstalled;
    private static volatile boolean sLoggedFirst;
    /** 上一次见到的开关状态，仅用于状态变化时打一行日志，避免刷屏 */
    private static volatile boolean sLastOn;
    /** 上一次的 slot 映射签名，变化时才打日志 */
    private static volatile String sLastSlotSig = "";

    /**
     * 连续读到「开关关闭」的次数。
     * 只有连续 2 次才真正复原，避免把「配置读取瞬时失败」误判成用户关闭。
     */
    private static volatile int sOffStreak;

    /**
     * 「窗口 + subId」→ 该组合下负责画堆叠图的那个 root View。
     *
     * 两个维度都必须参与 key，原因不同：
     *   subId  —— 一张卡在 SystemUI 里有多份 View 副本（状态栏、下拉通知栏、
     *             锁屏各有独立的 ModernStatusBarMobileView）。每份都画就会
     *             在同一位置叠出多张图，这就是「双卡信号重叠」。
     *   窗口    —— 但不同窗口各自都需要显示信号，若全局只留一份，
     *             下拉通知栏/锁屏就会没有信号图标（空掉）。
     *
     * key 格式 "subId@窗口id"：窗口 id 用附加到 window 上的 token 的 identity。
     */
    private static final Map<String, java.lang.ref.WeakReference<View>> PRIMARY_ROOT =
            Collections.synchronizedMap(
                    new java.util.HashMap<String, java.lang.ref.WeakReference<View>>());


    /** 只对单卡信号 View 生效：setVisibility 会沿继承链挂上 FrameLayout，必须过滤，
     *  否则每个 FrameLayout 都会进这个 hook。 */
    private static boolean isMobileSignalView(Object o) {
        if (o == null) return false;
        String n = o.getClass().getName();
        return n != null && n.contains("ModernStatusBarMobileView");
    }
    /**
     * 计算某个 root 属于哪个「窗口 + subId」。
     *
     * 取顶层祖先的 identityHashCode 作为窗口标识：状态栏和下拉通知栏的
     * ModernStatusBarMobileView 位于不同的顶层窗口（WindowRootView /
     * StatusBarWindowView 等），所以顶层祖先不同。
     * 同一窗口内的多份副本会得到相同 key，正是我们要去重的对象。
     */
    private static String windowKeyOf(View v, int subId) {
        // 优先用 WindowToken 作为窗口标识：View 还没 attach 时最顶层祖先可能
        // 只是它自己，导致同一窗口的两张卡算出不同 key、各画一份堆叠图 → 重叠。
        // WindowToken 只在真正 attach 后才有值，同一窗口的副本必然拿到同一个。
        Object token = null;
        try { token = v.getWindowToken(); } catch (Throwable ignored) { }
        if (token != null) {
            return subId + "@w" + System.identityHashCode(token);
        }
        View top = v;
        try {
            ViewParent p = v.getParent();
            while (p instanceof View) {
                top = (View) p;
                p = top.getParent();
            }
        } catch (Throwable ignored) { }
        return subId + "@" + System.identityHashCode(top);
    }

    /** 等这个 View 真正挂进窗口后再触发一次 refresh（避免在未 attach 时重复画）。 */
    private static void refreshOnAttach(final View root) {
        if (root == null) return;
        try {
            root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) {
                    try {
                        v.removeOnAttachStateChangeListener(this);
                    } catch (Throwable ignored) { }
                    refresh();
                }
                @Override public void onViewDetachedFromWindow(View v) { }
            });
        } catch (Throwable ignored) { }
    }

    /**
     * 我们自己插入的 FrameLayout 容器的身份标记。
     *
     * 为什么要用 tag 而不是「类型 + 子节点结构」判断：
     * MIUI 会对 drawable 做包装，`getDrawable() instanceof StackedMobileDrawable`
     * 在某些时机不成立，导致扫描 0 次命中、旧容器清不掉、越插越多。
     * tag 是我们自己写的值，判断绝对可靠，也不会误删系统 View。
     */
    private static final String STACKED_TAG = "battstat_stacked_container";

    /** 一张卡的状态 */
    private static final class SubState {
        int slot = -1;
        int level = 0;
        boolean airplane;
    }

    /** 一个堆叠单元 */
    private static final class StackedView {
        final ImageView signal;       // 原 mobile_signal 图标
        final FrameLayout container;  // 我们插入的容器
        final ImageView dualSignal;   // 容器里画堆叠图的 ImageView

        StackedView(ImageView signal, FrameLayout container, ImageView dualSignal) {
            this.signal = signal;
            this.container = container;
            this.dualSignal = dualSignal;
        }
    }

    private StackedSignal() { }

    // ============================================================
    //  安装
    // ============================================================

    public static void install(ClassLoader cl) {
        if (cl == null) {
            SelfCheck.log("StackedSignal: install 跳过，classLoader 为 null");
            return;
        }
        if (sInstalled) {
            SelfCheck.log("StackedSignal: install 跳过，已装过");
            return;
        }
        S_LOADER = cl;
        synchronized (LOCK) {
            if (sInstalled) return;
            int n = 0;
            // 每个子步骤都单独兜异常并记录命中数：
            // 旧实现里任一子 hook 静默返回 0 都不会打日志，
            // 结果日志只看到 install returned、看不到 install done，
            // 无法区分「类找不到」和「hook 装失败」。
            n += step("installBinderHooks", 0);
            n += step("installModernViewHooks", 1);
            n += step("installControllerHooks", 2);
            n += step("installFollowHooks", 3);
            sInstalled = true;
            SelfCheck.log("StackedSignal: install done, hooks=" + n);
        }
    }

    /** 执行第 idx 个子安装步骤，返回新增 hook 数，异常不外抛。 */
    private static int step(String name, int idx) {
        try {
            int got;
            switch (idx) {
                case 0: got = installBinderHooks(S_LOADER); break;
                case 1: got = installModernViewHooks(S_LOADER); break;
                case 2: got = installControllerHooks(S_LOADER); break;
                default: got = installFollowHooks(); break;
            }
            SelfCheck.log("StackedSignal: " + name + " -> " + got);
            return got;
        } catch (Throwable t) {
            SelfCheck.log("StackedSignal: " + name + " THREW " + t);
            return 0;
        }
    }

    /** 1. MiuiMobileIconBinder.bind —— 拿整棵子树 */
    private static int installBinderHooks(ClassLoader cl) {
        int n = 0;
        for (String name : BINDER_CLASSES) {
            Class<?> cls = findClass(name, cl);
            if (cls == null) continue;
            for (Method m : cls.getDeclaredMethods()) {
                if (!"bind".equals(m.getName())) continue;
                if (m.getParameterTypes().length < 1) continue;
                try {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (param.args[0] instanceof View) {
                                    rememberRoot((View) param.args[0]);
                                    refresh();
                                }
                            } catch (Throwable t) {
                                logOnce("bind hook: " + t);
                            }
                        }
                    });
                    n++;
                } catch (Throwable t) {
                    SelfCheck.log("hook bind failed: " + t);
                }
            }
        }
        if (n > 0) SelfCheck.log("StackedSignal: hooked bind x" + n);
        return n;
    }

    /**
     * 2/3/4. ModernStatusBarMobileView 的 setSubId / isIconVisible / onDarkChanged
     *
     * 原包 installModernViewHooks（smali:2197）沿继承链找，三个方法都挂。
     */
    private static int installModernViewHooks(ClassLoader cl) {
        int n = 0;
        for (String name : MODERN_VIEW_CLASSES) {
            Class<?> cls = findClass(name, cl);
            if (cls == null) continue;

            for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Method m : c.getDeclaredMethods()) {
                    String mn = m.getName();
                    Class<?>[] ps = m.getParameterTypes();

                    // setSubId(int)：记下「这个 View 是哪张卡」
                    if ("setSubId".equals(mn) && ps.length == 1 && ps[0] == int.class) {
                        try {
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void afterHookedMethod(MethodHookParam param) {
                                    try {
                                        if (!(param.thisObject instanceof View)) return;
                                        Object a = param.args[0];
                                        if (!(a instanceof Integer)) return;
                                        int subId = (Integer) a;
                                        if (subId < 0) return;
                                        ROOT_SUBSCRIPTIONS.put((View) param.thisObject, subId);
                                        refresh();
                                    } catch (Throwable t) {
                                        logOnce("subIdHook: " + t);
                                    }
                                }
                            });
                            n++;
                            SelfCheck.log("StackedSignal: hooked setSubId(int)");
                        } catch (Throwable t) {
                            SelfCheck.log("hook setSubId failed: " + t);
                        }
                        continue;
                    }

                    // setVisibility(int)：系统每次想把第二张卡刷回 VISIBLE 时拦下来。
                    //
                    // 系统自带的 DualRowSignal 之所以不重叠，靠的是它直接覆写了
                    // ModernStatusBarMobileView.setVisibility(int)，在 super 调用之前
                    // 把要显示的第二张卡改成 INVISIBLE（filterVisibility）。
                    // 我们没改 ROM，只能在 after hook 里把值压回去：系统先 setVisibility(0)
                    // 再 bind；after 阶段若已判定该卡让位，就再设一次 INVISIBLE。
                    if ("setVisibility".equals(mn) && ps.length == 1 && ps[0] == int.class) {
                        try {
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void afterHookedMethod(MethodHookParam param) {
                                    try {
                                        if (!(param.thisObject instanceof View)) return;
                                        if (!isMobileSignalView(param.thisObject)) return;
                                        Object a = param.args[0];
                                        if (!(a instanceof Integer)) return;
                                        if (((Integer) a) != View.VISIBLE) return;
                                        View v = (View) param.thisObject;
                                        if (!shouldSuppress(v)) return;
                                        if (v.getVisibility() == View.INVISIBLE) return;
                                        v.setVisibility(View.INVISIBLE);
                                    } catch (Throwable t) {
                                        logOnce("visHook: " + t);
                                    }
                                }
                            });
                            n++;
                            SelfCheck.log("StackedSignal: hooked setVisibility(int)");
                        } catch (Throwable t) {
                            SelfCheck.log("hook setVisibility failed: " + t);
                        }
                        continue;
                    }

                    // isIconVisible()Z：第二张卡整个隐藏
                    if ("isIconVisible".equals(mn) && ps.length == 0
                            && m.getReturnType() == boolean.class) {
                        try {
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    try {
                                        if (!(param.thisObject instanceof View)) return;
                                        if (shouldSuppress((View) param.thisObject)) {
                                            param.setResult(Boolean.FALSE);
                                        }
                                    } catch (Throwable t) {
                                        logOnce("iconVisibleHook: " + t);
                                    }
                                }
                            });
                            n++;
                            SelfCheck.log("StackedSignal: hooked isIconVisible()");
                        } catch (Throwable t) {
                            SelfCheck.log("hook isIconVisible failed: " + t);
                        }
                        continue;
                    }

                    // onDarkChanged(...)：状态栏明暗切换，立刻重绘（反色触发点）
                    if ("onDarkChanged".equals(mn) && ps.length == 3) {
                        try {
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void afterHookedMethod(MethodHookParam param) {
                                    try {
                                        if (!(param.thisObject instanceof View)) return;
                                        renderInPlace((View) param.thisObject);
                                    } catch (Throwable t) {
                                        logOnce("darkChangedHook: " + t);
                                    }
                                }
                            });
                            n++;
                            SelfCheck.log("StackedSignal: hooked onDarkChanged(3 args)");
                        } catch (Throwable t) {
                            SelfCheck.log("hook onDarkChanged failed: " + t);
                        }
                    }
                }
            }
            if (n > 0) break;
        }
        return n;
    }

    /**
     * 5/6. 信号数据来源。
     *
     * 这是 v79 最致命的缺失：SystemUI 进程查 SubscriptionManager
     * 拿不到 SignalStrength（权限不足，返回 null），所以 readLevels 恒失败。
     *
     * 原包直接 hook 两个内部方法，从它们的字段里读：
     *   setCurrentSubscriptionsLocked(List<SubscriptionInfo>) → 建 subId 表
     *   notifyListeners() → 从 mCurrentState.level 读等级
     */
    private static int installControllerHooks(ClassLoader cl) {
        int n = 0;

        // 5. NetworkControllerImpl.setCurrentSubscriptionsLocked(List)
        Class<?> nc = findClass(CLS_NETWORK_CONTROLLER, cl);
        if (nc != null) {
            for (Method m : nc.getDeclaredMethods()) {
                if (!"setCurrentSubscriptionsLocked".equals(m.getName())) continue;
                try {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                for (Object a : param.args) {
                                    if (a instanceof List) {
                                        readSubscriptionList((List<?>) a);
                                        break;
                                    }
                                }
                                refresh();
                            } catch (Throwable t) {
                                logOnce("subscriptionsHook: " + t);
                            }
                        }
                    });
                    n++;
                    SelfCheck.log("StackedSignal: hooked setCurrentSubscriptionsLocked");
                } catch (Throwable t) {
                    SelfCheck.log("hook subscriptions failed: " + t);
                }
                break;
            }
            if (n == 0) SelfCheck.log("StackedSignal: setCurrentSubscriptionsLocked 未找到");
        } else {
            SelfCheck.log("StackedSignal: " + CLS_NETWORK_CONTROLLER + " 未找到");
        }

        // 6. MobileSignalController.notifyListeners() / updateConnectivity()
        Class<?> mc = findClass(CLS_MOBILE_CONTROLLER, cl);
        if (mc != null) {
            int m2 = 0;
            for (Method m : mc.getDeclaredMethods()) {
                String mn = m.getName();
                if (!"notifyListeners".equals(mn) && !"updateConnectivity".equals(mn)) continue;
                try {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                readControllerState(param.thisObject);
                                refresh();
                            } catch (Throwable t) {
                                logOnce("controllerHook: " + t);
                            }
                        }
                    });
                    m2++;
                } catch (Throwable t) {
                    SelfCheck.log("hook " + mn + " failed: " + t);
                }
            }
            if (m2 > 0) {
                n += m2;
                SelfCheck.log("StackedSignal: hooked MobileSignalController x" + m2);
            }
        } else {
            SelfCheck.log("StackedSignal: " + CLS_MOBILE_CONTROLLER + " 未找到");
        }

        return n;
    }

    /**
     * 7. ImageView 的 setImageDrawable / setColorFilter / … 全部挂上。
     *
     * 反色的关键：MIUI 切换明暗时只会调 setColorFilter / setImageTintList，
     * 我们插入的 View 收不到任何通知。挂这些方法后，原图标一被重设，
     * 就立刻让堆叠图重绘一次，颜色自然跟上。
     */
    private static int installFollowHooks() {
        int n = 0;
        String[] names = {
                "setImageDrawable", "setImageResource", "setImageTintList",
                "setColorFilter", "clearColorFilter", "refreshDrawableState",
        };
        try {
            for (Method m : ImageView.class.getDeclaredMethods()) {
                String mn = m.getName();
                boolean hit = false;
                for (String want : names) {
                    if (want.equals(mn)) { hit = true; break; }
                }
                if (!hit) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (!(param.thisObject instanceof ImageView)) return;
                            ImageView iv = (ImageView) param.thisObject;
                            if (!SIGNAL_VIEWS.contains(iv)) return;
                            View root = findRootOf(iv);
                            if (root == null) return;
                            postRender(root);
                        } catch (Throwable t) {
                            logOnce("signalFollowHook: " + t);
                        }
                    }
                });
                n++;
            }
        } catch (Throwable t) {
            SelfCheck.log("installFollowHooks failed: " + t);
        }
        if (n > 0) SelfCheck.log("StackedSignal: hooked ImageView setters x" + n);
        return n;
    }

    // ============================================================
    //  数据读取（原包 readSubscriptionInfo / readControllerState）
    // ============================================================

    /**
     * 从 List<SubscriptionInfo> 建表。
     *
     * 注意：这里不清空 SUBSCRIPTIONS，因为 list 可能只是更新部分；
     * 但会重置 slot，避免旧数据残留。
     */
    private static void readSubscriptionList(List<?> list) {
        List<Integer> seen = new ArrayList<Integer>();
        for (Object info : list) {
            if (info == null) continue;
            int subId = invokeInt(info, "getSubscriptionId");
            int slot = invokeInt(info, "getSimSlotIndex");
            if (subId < 0 || slot < 0) continue;
            seen.add(subId);

            synchronized (LOCK) {
                SubState st = SUBSCRIPTIONS.get(subId);
                boolean created = false;
                if (st == null) {
                    st = new SubState();
                    SUBSCRIPTIONS.put(subId, st);
                    created = true;
                }
                st.slot = slot;
                if (created) st.level = 0;
            }
        }
        if (!seen.isEmpty()) {
            SelfCheck.log("StackedSignal: 订阅表 " + seen.size() + " 张卡 " + seen);
        }
    }

    /**
     * 从 MobileSignalController 的 mCurrentState 读等级。
     *
     * 原包 readControllerState（smali:2608）：
     *   mSubscriptionInfo → subId + slot
     *   mCurrentState.level / getLevel() → 等级
     *   mCurrentState.airplaneMode → 飞行模式
     */
    private static void readControllerState(Object controller) {
        if (controller == null) return;
        Object info = getField(controller, "mSubscriptionInfo");
        if (info == null) return;

        int subId = invokeInt(info, "getSubscriptionId");
        int slot = invokeInt(info, "getSimSlotIndex");
        if (subId < 0 || slot < 0) return;

        Object state = getField(controller, "mCurrentState");
        int level = 0;
        boolean airplane = false;
        if (state != null) {
            Object lv = getField(state, "level");
            if (lv instanceof Integer) level = (Integer) lv;
            if (level < 0) level = invokeInt(state, "getLevel");
            Object air = getField(state, "airplaneMode");
            airplane = Boolean.TRUE.equals(air);
        }
        updateSubscription(subId, slot, Math.max(0, level), airplane);
    }

    /** 原包 updateSubscription（smali:1027） */
    private static void updateSubscription(int subId, int slot, int level, boolean airplane) {
        int lv = Math.max(0, Math.min(4, level));
        synchronized (LOCK) {
            SubState st = SUBSCRIPTIONS.get(subId);
            if (st == null) {
                st = new SubState();
                SUBSCRIPTIONS.put(subId, st);
            }
            st.slot = slot;
            st.level = lv;
            st.airplane = airplane;
        }
    }

    /** 当前有几张卡（原包 activeSubscriptionCount，smali:586） */
    private static int activeCount() {
        synchronized (LOCK) {
            return SUBSCRIPTIONS.size();
        }
    }

    /** 上半卡等级：这张卡自己的等级（原包 readUpperLevel，smali:776） */
    private static int upperLevel(View root) {
        Integer subId = ROOT_SUBSCRIPTIONS.get(root);
        if (subId == null) return -1;
        synchronized (LOCK) {
            SubState st = SUBSCRIPTIONS.get(subId);
            return st == null ? -1 : st.level;
        }
    }

    /** 下半卡等级：另一张卡的等级（原包 readLowerLevel，smali:786） */
    private static int lowerLevel(View root) {
        Integer mine = ROOT_SUBSCRIPTIONS.get(root);
        synchronized (LOCK) {
            for (Map.Entry<Integer, SubState> e : SUBSCRIPTIONS.entrySet()) {
                if (mine != null && mine.equals(e.getKey())) continue;
                return e.getValue().level;
            }
            if (mine == null) return -1;
            SubState st = SUBSCRIPTIONS.get(mine);
            return st == null ? -1 : st.level;
        }
    }

    /** 这张卡是否该整体隐藏：有效 slot > 0，或不是该卡的主 root（原包 shouldSuppressRoot，smali:923） */
    private static boolean shouldSuppress(View root) {
        if (!sInstalled) return false;
        Context ctx = root.getContext();
        if (ctx == null) return false;
        if (!Prefs.stackedSignal(ctx.getContentResolver())) return false;
        if (activeCount() < 2) return false;

        Integer subId = ROOT_SUBSCRIPTIONS.get(root);
        if (subId == null) return false;

        Map<Integer, Integer> slots = effectiveSlots();
        int eff = slots.containsKey(subId) ? slots.get(subId) : 0;
        if (eff > 0) return true;

        // 同一窗口内该卡的非主 root 副本也要让位，否则会与堆叠图并存。
        java.lang.ref.WeakReference<View> pr = PRIMARY_ROOT.get(windowKeyOf(root, subId));
        View pv = pr == null ? null : pr.get();
        return pv != null && pv != root;
    }

    // ============================================================
    //  渲染
    // ============================================================

    /** 原包 rememberRoot（smali:492）：记下「这个 View 是哪张卡」 */
    private static void rememberRoot(View root) {
        if (root == null) return;
        int subId = readSubId(root);
        if (subId < 0) return;
        ROOT_SUBSCRIPTIONS.put(root, subId);
    }

    /** 从 View 自己身上读 subId（原包 readSubId，smali:503） */
    private static int readSubId(View root) {
        try {
            Method m = root.getClass().getMethod("getSubId");
            Object v = m.invoke(root);
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) { }
        Object v = getField(root, "subId");
        if (v instanceof Integer) return (Integer) v;
        return -1;
    }

    /**
     * 供 SettingsObserver 调用：配置一变就重读开关并重画/复原。
     *
     * 必须是 public。之前是 private，SettingsObserver 根本调不到它，
     * 导致「双卡开关关掉后堆叠图仍在」——没有任何代码路径去执行 restoreAll()。
     * 功率之所以能正常关闭，是因为 applyAll 里调了 PowerView.refreshNow()，
     * 而它每次都会先读开关。
     */
    public static void refreshNow() {
        try {
            if (!sInstalled) return;
            refresh();
        } catch (Throwable t) {
            logOnce("refreshNow: " + t);
        }
    }

    /** 主线程 Handler 缓存，避免每次 refresh 都 new */
    private static volatile android.os.Handler sMainHandler;

    /** 合并重复投递：同一时刻只排一个 refresh 到主线程 */
    private static final java.util.concurrent.atomic.AtomicBoolean sPendingRefresh =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * 把重画动作投递到主线程。
     *
     * ⚠ 这不是优化，是必须的。
     * 触发 refresh() 的都是 hook：bind / setSubId / notifyListeners /
     * setCurrentSubscriptionsLocked —— 它们的调用线程由 SystemUI 决定，
     * 实测有 SysUiBg 等后台线程。而 refresh() 内部直接 addView/removeView，
     * 非主线程操作视图会抛：
     *   ViewRootImpl$CalledFromWrongThreadException: Only the original thread
     *   that created a view hierarchy can touch its views.
     * 抛异常的那一轮容器建了一半就中断，下一轮又重新建 ——
     * 日志里 197 次「新建容器」和持续抖动就是这么来的。
     */
    private static void refresh() {
        if (!sInstalled) return;

        android.os.Looper main = android.os.Looper.getMainLooper();
        if (main != null && android.os.Looper.myLooper() == main) {
            refreshInternal();
            return;
        }
        if (main == null) return;

        // 已经有一次待执行就不再排，避免高频 hook 把主线程消息队列打满
        if (!sPendingRefresh.compareAndSet(false, true)) return;

        android.os.Handler h = sMainHandler;
        if (h == null) {
            synchronized (StackedSignal.class) {
                h = sMainHandler;
                if (h == null) {
                    h = new android.os.Handler(main);
                    sMainHandler = h;
                }
            }
        }
        boolean posted = h.post(new Runnable() {
            @Override public void run() {
                sPendingRefresh.set(false);
                try {
                    refreshInternal();
                } catch (Throwable t) {
                    logOnce("refresh(main): " + t);
                }
            }
        });
        if (!posted) sPendingRefresh.set(false);
    }

    /** 真正的重画逻辑，必须在主线程执行 */
    private static void refreshInternal() {
        if (!sInstalled) return;

        List<View> roots;
        synchronized (ROOT_SUBSCRIPTIONS) {
            roots = new ArrayList<View>(ROOT_SUBSCRIPTIONS.keySet());
        }

        // 开关状态：任一 View 都能拿到 Context。
        // 注意顺序：必须先判开关，再判 roots 是否为空。
        // 如果先 return（roots.isEmpty），开关关闭时 restoreAll() 永不执行，
        // 而 STACKED_VIEWS 里可能还留着上次插入的容器（WeakHashMap 的
        // ROOT_SUBSCRIPTIONS key 被回收后就会出现这种不一致）。
        Context ctx = null;
        for (View v : roots) {
            if (v.getContext() != null) { ctx = v.getContext(); break; }
        }
        if (ctx == null) {
            // 拿不到 Context 也要尝试复原，用 STACKED_VIEWS 自己的 key
            restoreAll();
            return;
        }

        boolean on = Prefs.stackedSignal(ctx.getContentResolver());
        float scale = Prefs.stackedSignalScale(ctx.getContentResolver());

        // ── 关闭确认 ──
        // 单次读到 off 不足以认定用户关掉了开关。
        // /sdcard 上的配置在「原地截断重写」瞬间是空文件，读出来所有键都缺失，
        // getInt 回落到默认 false —— 一次误判就会 restoreAll() 拆掉所有容器，
        // 下一轮读到 1 再重建。这正是「开关自己在 OFF/ON 之间抖动」的来源。
        // Prefs.load() 已加了瞬时截断保护，这里再加一道门槛：
        // 必须连续 sOffStreak >= 2 次读到 off 才真正复原，
        // 而打开是立即生效的（不影响手感）。
        if (!on) {
            sOffStreak++;
            if (sOffStreak >= 2) {
                restoreAll();
                if (sLastOn) {
                    sLastOn = false;
                    SelfCheck.log("StackedSignal: 开关关闭，已复原");
                }
            }
            return;
        }
        sOffStreak = 0;

        if (activeCount() < 2) {
            restoreAll();
            return;
        }
        if (!sLastOn) {
            sLastOn = true;
            SelfCheck.log("StackedSignal: 开关打开 on=" + on + " cards=" + activeCount());
        }
        if (roots.isEmpty()) return;

        // 有效 slot 表：本 ROM 上 getSimSlotIndex() 对两张卡都返回 0，
        // 直接用 st.slot 判「谁是主卡」会导致每张卡都画一份堆叠图。
        Map<Integer, Integer> slots = effectiveSlots();
        logSlotsOnce(slots);
        logDataCardOnce();

        // 每个「窗口 + subId」只留一个主 root。
        //
        // 两个维度都要去重：
        //   subId   —— 同一张卡有多个 View 副本（状态栏、下拉、锁屏各一份）
        //   窗口     —— 不同窗口都要显示信号，全局只留一份会让别的窗口空掉
        //
        // 旧实现不做这层去重，2 张卡 × 2 个窗口 = 4 份堆叠图并存 → 重叠。
        Map<View, Integer> subOf = new LinkedHashMap<View, Integer>();
        Map<String, List<View>> byWin = new LinkedHashMap<String, List<View>>();
        for (View v : roots) {
            Integer s = ROOT_SUBSCRIPTIONS.get(v);
            if (s == null) continue;
            subOf.put(v, s);
            String key = windowKeyOf(v, s);
            List<View> l = byWin.get(key);
            if (l == null) { l = new ArrayList<View>(); byWin.put(key, l); }
            l.add(v);
        }

        Map<String, View> primary = new LinkedHashMap<String, View>();
        for (Map.Entry<String, List<View>> e : byWin.entrySet()) {
            String key = e.getKey();
            List<View> cands = e.getValue();

            // 1. 上一轮选定的主 root 若仍在候选里且还 attached，就继续用它。
            //    判据必须稳定：如果每轮都重选，主 root 可能在多个副本之间
            //    来回跳，堆叠图会闪烁。
            View keep = null;
            java.lang.ref.WeakReference<View> prev = PRIMARY_ROOT.get(key);
            if (prev != null) {
                View pv = prev.get();
                if (pv != null && cands.contains(pv) && pv.isAttachedToWindow()) {
                    keep = pv;
                }
            }

            if (keep == null) {
                // 2. 优先选真正显示在屏幕上的那份（状态栏通常 isShown=true，
                //    下拉面板/锁屏副本在收起时 isShown=false）。
                for (View v : cands) {
                    if (v.isShown()) { keep = v; break; }
                }
            }
            if (keep == null) {
                // 3. 都不可见时，取面积最大的（非零尺寸者是已 layout 的真实副本）
                for (View v : cands) {
                    if (keep == null) { keep = v; continue; }
                    int a1 = keep.getWidth() * keep.getHeight();
                    int a2 = v.getWidth() * v.getHeight();
                    if (a2 > a1) keep = v;
                }
            }
            primary.put(key, keep);
        }
        synchronized (PRIMARY_ROOT) {
            // 先写入新值，再淘汰旧 key。
            // 不能先 clear() 再填：isIconVisible hook 是别处线程调的，
            // 一旦在空窗期读到空表就会返回 false，第二张卡的原图标短暂闪现。
            for (Map.Entry<String, View> e : primary.entrySet()) {
                PRIMARY_ROOT.put(e.getKey(),
                        new java.lang.ref.WeakReference<View>(e.getValue()));
            }
            java.util.Iterator<String> it = PRIMARY_ROOT.keySet().iterator();
            while (it.hasNext()) {
                String k = it.next();
                if (!primary.containsKey(k)) it.remove();
            }
        }

        for (View root : roots) {
            try {
                Integer subId = subOf.get(root);
                if (subId == null) continue;
                SubState st;
                synchronized (LOCK) {
                    st = SUBSCRIPTIONS.get(subId);
                }
                if (st == null) continue;

                int effSlot = slots.containsKey(subId)
                        ? slots.get(subId) : Math.max(0, st.slot);

                if (st.airplane) {
                    restoreOne(root);
                    continue;
                }
                if (effSlot > 0) {
                    // 第二张及以后：这张卡的信号已画进第一张卡的堆叠图，
                    // 所以它的原图标必须让位（隐藏），而不是「恢复可见」。
                    // 旧实现调 restoreOne，里面无条件 setVisibility(VISIBLE)，
                    // 一旦 isIconVisible hook 失效就会叠加显示 —— 即「重叠」。
                    hideOne(root);
                    continue;
                }
                if (primary.get(windowKeyOf(root, subId)) != root) {
                    // 同窗口内这张卡的其它 View 副本：堆叠图已由主 root 画了，
                    // 这里必须让位，否则就是同一份信号叠两次。
                    hideOne(root);
                    continue;
                }
                if (!root.isAttachedToWindow()) {
                    // 还没挂进窗口：现在画会算错窗口 key、在多个副本间重复插入。
                    // 挂上后再画一次即可。
                    refreshOnAttach(root);
                    continue;
                }
                applyStacked(root, st.level, scale);
            } catch (Throwable t) {
                logOnce("refresh: " + t);
            }
        }
    }

    /**
     * 计算「有效 slot」：保证同一时刻只有一个 subId 落在 slot 0。
     *
     * 为什么要自己算：本 ROM 上 SubscriptionInfo.getSimSlotIndex() 对两张卡
     * 都返回 0（实测订阅表 [1, 3] 却从不进入 slot>0 分支）。slot 判据失效后
     * 每张卡都认为自己是主卡，各画一份堆叠图 —— 用户看到的就是重叠。
     *
     * 判据顺序：
     *   1. 真实 slot 互不冲突 → 直接用
     *   2. 出现重复（ROM 缺陷）→ 按订阅表顺序重新编号，第一个为 0
     *
     * 订阅表是 LinkedHashMap，顺序即 setCurrentSubscriptionsLocked 传入的
     * List 顺序，对双卡而言稳定。
     */
    /**
     * 取「默认数据卡（上网卡）」的 subId，取不到返回 -1。
     *
     * 系统自带实现（jn.dualsignal.DualRowSignal.refresh）就是这么做的：
     * 用 SubscriptionManager.getDefaultDataSubscriptionId() 决定谁是 host，
     * 因为网络类型徽标（4G/5G）是跟着「保持可见的那张卡的 View」走的。
     * 我们之前按订阅表顺序编号，结果上网卡在卡二时被当成 slot 1 隐藏，
     * 状态栏显示的是卡一的 4G —— 用户看到「上网卡是卡二却显示 4G」。
     */
    private static int dataSubId() {
        try {
            Class<?> sm = Class.forName("android.telephony.SubscriptionManager");
            Object v = sm.getMethod("getDefaultDataSubscriptionId").invoke(null);
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) { }
        return -1;
    }

    private static Map<Integer, Integer> effectiveSlots() {
        Map<Integer, Integer> out = new LinkedHashMap<Integer, Integer>();
        synchronized (LOCK) {
            if (SUBSCRIPTIONS.isEmpty()) return out;
            Set<Integer> seen = new java.util.HashSet<Integer>();
            boolean dup = false;
            for (Map.Entry<Integer, SubState> e : SUBSCRIPTIONS.entrySet()) {
                int s = Math.max(0, e.getValue().slot);
                if (!seen.add(s)) { dup = true; break; }
            }
            if (dup) {
                // 数据卡（上网卡）优先拿 slot 0：它的 View 保持可见，
                // 状态栏的网络类型徽标才会显示数据卡的（如 5G）。
                int data = dataSubId();
                int i = 0;
                if (data >= 0 && SUBSCRIPTIONS.containsKey(data)) {
                    out.put(data, i++);
                }
                for (Integer subId : SUBSCRIPTIONS.keySet()) {
                    if (out.containsKey(subId)) continue;
                    out.put(subId, i++);
                }
            } else {
                // 真实 slot 不冲突时也要把数据卡放在 slot 0：
                // 它的 View 保持可见，状态栏网络类型徽标才会是数据卡的（如 5G）。
                int data = dataSubId();
                if (data >= 0 && SUBSCRIPTIONS.containsKey(data)
                        && Math.max(0, SUBSCRIPTIONS.get(data).slot) != 0) {
                    int n = 0;
                    if (SUBSCRIPTIONS.containsKey(data)) out.put(data, n++);
                    for (Map.Entry<Integer, SubState> e : SUBSCRIPTIONS.entrySet()) {
                        if (out.containsKey(e.getKey())) continue;
                        out.put(e.getKey(), n++);
                    }
                } else {
                    for (Map.Entry<Integer, SubState> e : SUBSCRIPTIONS.entrySet()) {
                        out.put(e.getKey(), Math.max(0, e.getValue().slot));
                    }
                }
            }
        }
        return out;
    }


    private static volatile String sLastDataSig = "";

    /** 日志：当前默认数据卡是哪个 subId（便于确认哪个是上网卡） */
    private static void logDataCardOnce() {
        int data = dataSubId();
        String sig = "data=" + data;
        if (sig.equals(sLastDataSig)) return;
        sLastDataSig = sig;
        SelfCheck.log("StackedSignal: 默认数据卡 " + sig);
    }
    /** slot 映射变化时打一行，便于从日志判断判据走的是真实值还是兜底编号 */
    private static void logSlotsOnce(Map<Integer, Integer> slots) {
        String sig = slots.toString();
        if (sig.equals(sLastSlotSig)) return;
        sLastSlotSig = sig;
        SelfCheck.log("StackedSignal: slot 映射 " + sig);
    }

    /** onDarkChanged 后立刻重画（原包 renderRootInPlace，smali:384） */
    private static void renderInPlace(final View root) {
        if (!sInstalled || root == null) return;

        // onDarkChanged 也可能在后台线程被调（MIUI 反色通知走 SysUiBg），
        // 直接改视图同样会抛 CalledFromWrongThreadException。统一切主线程。
        android.os.Looper main = android.os.Looper.getMainLooper();
        if (main != null && android.os.Looper.myLooper() != main) {
            root.post(new Runnable() {
                @Override public void run() {
                    try { renderInPlace(root); } catch (Throwable ignored) { }
                }
            });
            return;
        }

        Context ctx = root.getContext();
        if (ctx == null) return;
        if (!Prefs.stackedSignal(ctx.getContentResolver())) return;
        if (activeCount() < 2) return;

        Integer subId = ROOT_SUBSCRIPTIONS.get(root);
        if (subId == null) return;
        SubState st;
        synchronized (LOCK) {
            st = SUBSCRIPTIONS.get(subId);
        }
        if (st == null || st.airplane) return;

        // 与 refresh() 保持同一套判据：非主卡、非主 root 副本都不重画。
        // 否则 onDarkChanged 一触发，被 hideOne 让位的副本会重新长出容器。
        Map<Integer, Integer> slots = effectiveSlots();
        int eff = slots.containsKey(subId) ? slots.get(subId) : 0;
        if (eff > 0) return;
        java.lang.ref.WeakReference<View> pr = PRIMARY_ROOT.get(windowKeyOf(root, subId));
        View pv = pr == null ? null : pr.get();
        if (pv != null && pv != root) return;

        applyStacked(root, st.level, Prefs.stackedSignalScale(ctx.getContentResolver()));
    }

    /** 原包 applyStacked → applyStackedInternal（smali:375-795） */
    private static void applyStacked(View root, int level, float scale) {
        Context ctx = root.getContext();
        if (ctx == null) return;

        // 1. 在子树里按名字找 mobile_signal（原包 findViewByIdByName）
        View v = findViewByIdByName(root, "mobile_signal");
        if (!(v instanceof ImageView)) {
            restoreOne(root);
            return;
        }
        ImageView signal = (ImageView) v;

        // 2. 父容器：必须用 signal 的「直接父容器」，不能向上找 FrameLayout。
        //
        // 原包用 nearestFrameLayout()，前提是 signal 是 FrameLayout 的直系子节点。
        // 本 ROM 实测不成立：ModernStatusBarMobileView 本身就是 FrameLayout 子类，
        // 而 mobile_signal 嵌在它内部更深一层。向上找「最近的 FrameLayout」会直
        // 接命中 root 自己 —— 日志里 parentH == rootH 就是这个。
        //
        // 后果有两条，正好对应「排列错位」和「idx=0」：
        //   indexOfChild(signal) == -1  → 插入位置算错（日志打出的 idx=0 即 -1+1）
        //   getLeft()/getTop() 与容器不同坐标系 → translationX/Y 偏移
        //
        // 用直接父容器后，容器和原图标是兄弟节点，坐标系一致，
        // indexOfChild 也必然 >= 0。
        ViewParent p = signal.getParent();
        if (!(p instanceof ViewGroup)) {
            restoreOne(root);
            return;
        }
        ViewGroup parent = (ViewGroup) p;

        // 3. 取/建堆叠单元（缓存 key 是 root，不是 signal）
        ROOT_SIGNALS.put(root, signal);
        StackedView sv = STACKED_VIEWS.get(root);
        if (sv == null || sv.signal != signal || sv.container.getParent() == null) {
            // 复用前必须先把旧的从视图树里摘掉，否则连续开关/rebind 会
            // 在同一个 parent 里堆出多个 FrameLayout —— 表现就是
            // 「信号连续开关后出现重叠和错误」。
            if (sv != null) removeContainerQuietly(sv);
            sv = ensureStackedView(root, signal, parent);
        }
        if (sv == null) return;

        int upper = level;
        int lower = lowerLevel(root);
        if (lower < 0) lower = 0;

        // 4. 等级变了就重设 drawable（原包 lastUpper/lastLower 比对）
        Drawable cur = sv.dualSignal.getDrawable();
        boolean needNew = !(cur instanceof StackedMobileDrawable);
        if (!needNew) {
            // 我们不在 drawable 里存等级，改为每次重建，代价可忽略（仅在变化时）
            needNew = true;
        }
        if (needNew) {
            final ImageView src = signal;
            StackedMobileDrawable d = new StackedMobileDrawable(upper, lower,
                    new StackedMobileDrawable.ColorProvider() {
                        @Override
                        public int getColor() {
                            return resolveSignalColor(src);
                        }
                    });
            sv.dualSignal.setImageDrawable(d);
        }

        // 5. 透明度与 colorFilter 跟随原图标
        sv.dualSignal.setImageAlpha(signal.getImageAlpha());
        ColorFilter cf = signal.getColorFilter();
        if (cf == null) {
            Drawable sd = signal.getDrawable();
            if (sd != null) cf = sd.getColorFilter();
        }
        if (cf != null) sv.dualSignal.setColorFilter(cf);
        else sv.dualSignal.clearColorFilter();

        // 6. 对齐到原图标坐标（原包 alignToSignal，smali:712）
        //
        // 注意：这里 setTranslationX/Y 用的 getLeft/getTop 在「刚 addView、
        // layout 还没跑」时都是 0，直接设会让容器贴到父容器左上角 ——
        // 表现就是「信号图标排列错位」。
        // 所以先按当前值设一次（layout 已完成的情况立刻生效），
        // 再 post 一次到 layout 之后重新对齐。
        final ImageView alignSig = signal;
        final android.view.View alignBox = sv.container;
        alignBox.setTranslationX(alignSig.getLeft());
        alignBox.setTranslationY(alignSig.getTop());
        alignBox.post(new Runnable() {
            @Override public void run() {
                try {
                    alignBox.setTranslationX(alignSig.getLeft());
                    alignBox.setTranslationY(alignSig.getTop());
                } catch (Throwable ignored) { }
            }
        });

        // 7. 宽度同步（原包 smali:670-679）
        int width = signal.getWidth();
        if (width <= 0 && signal.getLayoutParams() != null) {
            width = signal.getLayoutParams().width;
        }
        width = Math.max(1, width);
        ViewGroup.LayoutParams lp = sv.container.getLayoutParams();
        if (lp != null && lp.width != width) {
            lp.width = width;
            sv.container.setLayoutParams(lp);
        }

        // 8. 缩放与可见性（原包 smali:679-684）
        sv.container.setScaleX(1.06f * scale);
        sv.container.setScaleY(scale);
        sv.container.setVisibility(View.VISIBLE);

        // 原图标必须让位，且不能依赖 getWidth()。
        //
        // 旧实现：signal.setVisibility(container.getWidth() > 0 ? INVISIBLE : VISIBLE)
        // 容器刚 addView、layout 未跑时 getWidth()==0，于是原图标保持 VISIBLE，
        // 和我们的堆叠图同时显示 —— 这就是「双卡信号重叠」的直接原因。
        // 现在只要容器已经挂上父容器，就立刻把原图标设为 INVISIBLE；
        // 容器自己要等布局完成才显示，所以不会出现空白空档。
        signal.setVisibility(View.INVISIBLE);

        SIGNAL_VIEWS.add(signal);
        requestParentLayout(root);

        if (!sLoggedFirst) {
            sLoggedFirst = true;
            SelfCheck.log("StackedSignal: 首次生效 level=" + upper + "/" + lower
                    + " cards=" + activeCount() + " color=" + Integer.toHexString(resolveSignalColor(signal)));
        }
    }

    /** 建容器并插入（原包 ensureStackedView，smali:803） */
    private static StackedView ensureStackedView(View root, ImageView signal, ViewGroup parent) {
        try {
            Context ctx = signal.getContext();

            FrameLayout container = new FrameLayout(ctx);
            container.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            container.setVisibility(View.INVISIBLE);

            ImageView mine = new ImageView(ctx);
            mine.setScaleType(ImageView.ScaleType.FIT_CENTER);
            mine.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            container.addView(mine);

            int idx = parent.indexOfChild(signal);
            // 插之前清掉同一 parent 里「不属于任何活 StackedView」的孤儿容器。
            //
            // ⚠ 必须保留活容器：v95 的实现见 tag 就删，把同 parent 里
            // 另一张卡刚建好的容器也删掉了，导致两边互相重建（197 次）。
            // 这里先算出活容器集合，只删不在集合里的。
            Set<View> liveContainers = new java.util.HashSet<View>();
            synchronized (STACKED_VIEWS) {
                for (StackedView s2 : STACKED_VIEWS.values()) {
                    if (s2 != null && s2.container != null) liveContainers.add(s2.container);
                }
            }
            for (int i = parent.getChildCount() - 1; i >= 0; i--) {
                View child = parent.getChildAt(i);
                if (child == container) continue;
                if (!STACKED_TAG.equals(child.getTag())) continue;
                if (liveContainers.contains(child)) continue;   // 活容器，保留
                parent.removeView(child);
                SelfCheck.log("StackedSignal: 清理残留容器 idx=" + i);
            }
            container.setTag(STACKED_TAG);
            parent.addView(container, Math.max(0, idx) + 1);
            // 记下这个 parent，供 restoreAll 时按 tag 全局清扫。
            // 不记的话，一旦 STACKED_VIEWS 的 weak key 被回收，
            // 这个容器就再也找不到、永远留在视图树上。
            PARENTS.add(parent);

            StackedView sv = new StackedView(signal, container, mine);
            STACKED_VIEWS.put(root, sv);
            SIGNAL_VIEWS.add(signal);
            StringBuilder sb = new StringBuilder("StackedSignal: 新建容器 idx=" + (idx + 1)
                    + " parent=" + parent.getClass().getSimpleName());
            // rootH/parentH 用来区分两种情况：
            //   多个不同 root 各建一个（正常，双卡就是 2 个）
            //   同一个 root 反复建（缓存失效，导致重叠）
            sb.append(" rootH=").append(System.identityHashCode(root));
            sb.append(" parentH=").append(System.identityHashCode(parent));
            sb.append(" stackH=").append(System.identityHashCode(signal));
            SelfCheck.log(sb.toString());
            return sv;
        } catch (Throwable t) {
            SelfCheck.log("ensureStackedView failed: " + t);
            return null;
        }
    }

    /** 把容器从视图树里摘掉，不抛异常、不改 signal 可见性 */
    private static void removeContainerQuietly(StackedView sv) {
        if (sv == null) return;
        try {
            ViewParent p = sv.container.getParent();
            if (p instanceof ViewGroup) {
                ((ViewGroup) p).removeView(sv.container);
            }
        } catch (Throwable ignored) { }
    }

    /** 复原单个根（原包 restoreStackedQuietly） */
    private static void restoreOne(View root) {
        StackedView sv = STACKED_VIEWS.remove(root);
        if (sv == null) return;
        try {
            sv.signal.setVisibility(View.VISIBLE);
        } catch (Throwable ignored) { }
        removeContainerQuietly(sv);
    }

    /**
     * 让某个根的原始图标让位：摘掉我们插的容器，并把原图标设为不可见。
     *
     * 为什么必须和 restoreOne 分开：
     *   restoreOne 的语义是「还原到系统原样」，所以把 signal 设成 VISIBLE。
     *   但「第二张卡让位」恰恰相反 —— 它要的是「不要显示这张卡的原图标」，
     *   因为该卡的信号已经画进第一张卡的堆叠里了。
     *
     *   旧实现让这两种情况共用 restoreOne，结果 slot>0 的卡被强制
     *   setVisibility(VISIBLE)。一旦 isIconVisible hook 没生效，
     *   用户就会同时看到「堆叠图」和「第二张卡的原图」——
     *   表现为「连续开关后信号重叠、图标错乱」。
     */
    private static void hideOne(View root) {
        StackedView sv = STACKED_VIEWS.remove(root);
        ImageView sig = null;

        // 关键：让位的应该是「整张卡的 View（root）」而不是只藏 mobile_signal 图标。
        //
        // 实测重叠的是两个「5G」文字徽标：它不在 mobile_signal 里，而在 root 的其它子 View。
        // 只把 mobile_signal 设 INVISIBLE，文字徽标照样显示 → 两张卡的 5G 叠在一起。
        // 系统自带的 DualRowSignal 做的正是 root.setVisibility(INVISIBLE)
        // （它的 filterVisibility 把系统想设给 root 的 VISIBLE 改成 INVISIBLE）。
        try {
            root.setVisibility(View.INVISIBLE);
            HIDDEN_ROOTS.add(root);
        } catch (Throwable ignored) { }

        // 同时把原图标也置 INVISIBLE：ensureStackedView 的取值/对齐还引用它。
        if (sv != null && sv.signal != null) {
            sig = sv.signal;
        }
        if (sig == null) {
            Object o = ROOT_SIGNALS.get(root);
            if (o instanceof ImageView) sig = (ImageView) o;
        }
        if (sig == null) {
            // 没有容器时（例如系统刚建好这张卡的 View、我们还没画过堆叠图），
            // ROOT_SIGNALS 里查不到。必须直接从子树里按 id 找原图标，
            // 否则第二张卡的原图标会一直和堆叠图同时显示 ——
            // 用户看到的就是「打开开关后信号重叠，重启桌面才正常」。
            View v = findViewByIdByName(root, "mobile_signal");
            if (v instanceof ImageView) sig = (ImageView) v;
        }
        if (sig != null) {
            try {
                sig.setVisibility(View.INVISIBLE);
            } catch (Throwable ignored) { }
            try {
                ROOT_SIGNALS.put(root, sig);
                SIGNAL_VIEWS.add(sig);
            } catch (Throwable ignored) { }
        }
        removeContainerQuietly(sv);
        requestParentLayout(root);
    }

    /** 复原全部（原包 restoreAll，smali:3966） */
    private static void restoreAll() {
        List<View> all;
        synchronized (STACKED_VIEWS) {
            all = new ArrayList<View>(STACKED_VIEWS.keySet());
        }
        for (View v : all) restoreOne(v);

        // 上面那圈只能清到「STACKED_VIEWS 里还在的 key」。
        // 但这张表是 WeakHashMap：root View 一旦被系统回收，key 自动消失，
        // 它下面我们插进去的容器却还挂在父视图里 —— 清不到。
        //
        // 实测症状：只有 2 张卡，一次开关却建了 4 个容器；
        // 每开关一次就再叠一批，用户看到的就是「信号重叠、排列错乱」。
        // 所以关掉时必须按 tag 把所有已知父容器扫一遍兜底。
        sweepOrphanContainers();

        // 兜底后仍要让所有原图标恢复可见（开关关闭=还原系统原样）
        synchronized (SIGNAL_VIEWS) {
            for (ImageView iv : new ArrayList<ImageView>(SIGNAL_VIEWS)) {
                try { iv.setVisibility(View.VISIBLE); } catch (Throwable ignored) { }
            }
        }

        // 被 hideOne 藏起来的整张卡 View 也要恢复，否则关掉开关后
        // 第二张卡的信号和 5G 徽标会一直不见。
        synchronized (HIDDEN_ROOTS) {
            for (View rv : new ArrayList<View>(HIDDEN_ROOTS)) {
                try { rv.setVisibility(View.VISIBLE); } catch (Throwable ignored) { }
            }
            HIDDEN_ROOTS.clear();
        }
    }

    /**
     * 只清「孤儿」容器：带 STACKED_TAG，但不被任何存活的 StackedView 引用。
     *
     * ⚠ 这里必须判「是否有活引用」，不能见 tag 就删。
     * v95 的实现是无条件删除所有带 tag 的子 View，结果两张卡的容器互相
     * 成为对方的「残留」：A 建好后 B 建时把 A 扫掉，A 下一轮又把 B 扫掉。
     * 日志表现为「清扫残留容器 1 个」与「新建容器」无限交替 ——
     * 197 次新建容器就是这么来的，画面持续抖动、重叠。
     *
     * 现在先收集所有活容器（STACKED_VIEWS 的 values），只有不在这个集合里
     * 的标记容器才算孤儿。WeakHashMap 的 key 被回收后其 value 也随之消失，
     * 那种容器正是我们要清的对象 —— 语义正好对上。
     */
    private static void sweepOrphanContainers() {
        // 1. 收集所有仍然存活的容器
        Set<View> live = new java.util.HashSet<View>();
        synchronized (STACKED_VIEWS) {
            for (StackedView sv : STACKED_VIEWS.values()) {
                if (sv != null && sv.container != null) live.add(sv.container);
            }
        }

        // 2. 待扫描的 parent 集合
        List<ViewGroup> parents = new ArrayList<ViewGroup>();
        synchronized (PARENTS) {
            parents.addAll(PARENTS);
        }
        synchronized (STACKED_VIEWS) {
            for (StackedView sv : STACKED_VIEWS.values()) {
                if (sv == null || sv.container == null) continue;
                ViewParent p = sv.container.getParent();
                if (p instanceof ViewGroup && !parents.contains(p)) parents.add((ViewGroup) p);
            }
        }

        // 3. 只删不在 live 里的
        int removed = 0;
        for (ViewGroup parent : parents) {
            try {
                for (int i = parent.getChildCount() - 1; i >= 0; i--) {
                    View child = parent.getChildAt(i);
                    if (child == null) continue;
                    if (!STACKED_TAG.equals(child.getTag())) continue;
                    if (live.contains(child)) continue;   // 活容器，保留
                    parent.removeView(child);
                    removed++;
                }
            } catch (Throwable ignored) { }
        }
        if (removed > 0) {
            SelfCheck.log("StackedSignal: 清扫残留容器 " + removed + " 个");
        }
    }

    // ============================================================
    //  取色（反色的核心，原包 resolveSignalColor smali:722-733）
    // ============================================================

    /**
     * 三级降级取当前图标颜色：
     *   1. ImageView.getColorFilter() → 反射读 mColor
     *   2. getDrawable().getTintList() → getColorForState(drawableState)
     *   3. getImageTintList().getColorForState(drawableState)   ← 注意带 state
     *
     * v79 只做了第 3 级且用 getDefaultColor() 丢了 state，
     * 同时漏掉第 1 级 —— 而 MIUI 恰恰用 setColorFilter 做反色。
     */
    private static int resolveSignalColor(ImageView iv) {
        if (iv == null) return -1;

        // 1. colorFilter（MIUI 反色走这条）
        Integer c = resolveColorFilterColor(iv.getColorFilter());
        if (c != null) return c;

        // 2. drawable 自身的 tint
        Drawable d = iv.getDrawable();
        c = resolveDrawableTintColor(d);
        if (c != null) return c;

        // 3. imageTintList，带 drawableState
        try {
            ColorStateList tint = iv.getImageTintList();
            if (tint != null) {
                return tint.getColorForState(iv.getDrawableState(), tint.getDefaultColor());
            }
        } catch (Throwable ignored) { }

        return -1;
    }

    /** 从 ColorFilter 反射读颜色（原包 resolveColorFilterColor，smali:744） */
    private static Integer resolveColorFilterColor(ColorFilter cf) {
        if (cf == null) return null;
        try {
            Method m = cf.getClass().getMethod("getColor");
            Object v = m.invoke(cf);
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) { }
        // 部分实现（如 PorterDuffColorFilter）只有字段
        Object v = getField(cf, "mColor");
        if (v instanceof Integer) return (Integer) v;
        return null;
    }

    /** 从 Drawable 的 tint 读颜色（原包 resolveDrawableTintColor，smali:760） */
    private static Integer resolveDrawableTintColor(Drawable d) {
        if (d == null) return null;
        try {
            Method m = d.getClass().getMethod("getTintList");
            Object v = m.invoke(d);
            if (v instanceof ColorStateList) {
                ColorStateList csl = (ColorStateList) v;
                int def = csl.getDefaultColor();
                return csl.getColorForState(d.getState(), def);
            }
        } catch (Throwable ignored) { }
        return null;
    }

    // ============================================================
    //  反射与布局工具
    // ============================================================

    /**
     * 按资源名找 View（原包 findViewByIdByName，smali:980）
     *
     * 用 context.getPackageName() 而不是硬编码 "com.android.systemui"：
     * MIUI 的 SystemUI 包名在不同版本上可能不同。
     */
    private static View findViewByIdByName(View root, String name) {
        try {
            Context ctx = root.getContext();
            int id = root.getResources().getIdentifier(
                    name, "id", ctx.getPackageName());
            if (id != 0) return root.findViewById(id);
        } catch (Throwable ignored) { }
        // 兜底：递归找第一个 ImageView
        return findFirstImage(root, 0);
    }

    private static ImageView findFirstImage(View v, int depth) {
        if (v == null || depth > 8) return null;
        if (v instanceof ImageView) return (ImageView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                ImageView r = findFirstImage(g.getChildAt(i), depth + 1);
                if (r != null) return r;
            }
        }
        return null;
    }

    /** 向上找最近的 FrameLayout（原包 nearestFrameLayout，smali:848） */
    private static ViewGroup nearestFrameLayout(View v) {
        try {
            ViewParent p = v.getParent();
            while (p instanceof ViewGroup) {
                if (p instanceof FrameLayout) return (FrameLayout) p;
                p = ((ViewGroup) p).getParent();
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /** 反查 ImageView 属于哪个根 View（原包 findRootOf，smali:836） */
    private static View findRootOf(ImageView iv) {
        synchronized (STACKED_VIEWS) {
            for (Map.Entry<View, StackedView> e : STACKED_VIEWS.entrySet()) {
                if (e.getValue().signal == iv) return e.getKey();
            }
        }
        return null;
    }

    /** 让父容器重新布局（原包 requestParentLayout，smali:966） */
    private static void requestParentLayout(View v) {
        try {
            ViewParent p = v.getParent();
            if (p instanceof View) ((View) p).requestLayout();
        } catch (Throwable ignored) { }
    }

    /** 投递到下一帧重绘（原包 postRender，smali:447） */
    private static void postRender(final View root) {
        try {
            root.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        renderInPlace(root);
                    } catch (Throwable ignored) { }
                }
            });
        } catch (Throwable ignored) { }
    }

    private static Class<?> findClass(String name, ClassLoader cl) {
        try {
            return XposedHelpers.findClass(name, cl);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object getField(Object obj, String name) {
        if (obj == null) return null;
        try {
            Method m = obj.getClass().getMethod("get" + Character.toUpperCase(name.charAt(0))
                    + name.substring(1));
            return m.invoke(obj);
        } catch (Throwable ignored) { }
        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(obj);
            } catch (Throwable ignored) { }
        }
        return null;
    }

    private static int invokeInt(Object obj, String method) {
        if (obj == null) return -1;
        try {
            Method m = obj.getClass().getMethod(method);
            Object v = m.invoke(obj);
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) { }
        return -1;
    }

    /** 同一类日志只打一次，避免 refresh 高频刷屏 */
    private static void logOnce(String msg) {
        SelfCheck.logThrottled("StackedSignal", msg);
    }
}
