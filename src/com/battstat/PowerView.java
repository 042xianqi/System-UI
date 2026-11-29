package com.battstat;

import android.content.Context;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

import de.robv.android.xposed.XposedHelpers;

/**
 * 状态栏左侧「温度 + 功率」双排 TextView。
 *
 * 逻辑全部照搬原包实现（见 SPEC_完整实现.md）：
 *   - 格式串 "%.1f℃\n%.2fw"
 *   - 温度 raw/10，功率 |µA/1e6| × mV / 1000
 *   - setGravity(0x11) + setSingleLine(false) + setMaxLines(2)
 *   - 插到 notification_icon_area 前，marginEnd 4dp
 *   - postDelayed 2500ms 自续期
 */
public final class PowerView {

    private static final String TAG = "BattStat";

    /** 实测存在的锚点 id（见 SPEC_完整实现.md 附录 A） */
    private static final String ID_LEFT_CONTAINER = "phone_status_bar_left_container";
    private static final String ID_NOTIF_ICON_AREA = "notification_icon_area";
    private static final String PKG_SYSTEMUI = "com.android.systemui";

    private static final long REFRESH_MS = 2500L;
    private static final String VIEW_TAG = "com.battstat.power.left";

    private PowerView() { }

    // 缓存 getIdentifier 结果。SystemUI 每秒 inflate 几十次，
    // 每次都调 getIdentifier 会造成明显开销。
    private static int sIdLeft = -1;
    private static int sIdNotif = -1;

    /** 一次性诊断标志，避免 2.5s 刷屏 */
    private static boolean sPrefsProbed;
    private static boolean sDisabledLogged;
    private static boolean sShownLogged;

    /** 日志限流指纹：仅在参数变化时记录，避免高频调用刷满日志 */
    private static volatile String sLastSizeSig = "";
    private static volatile String sLastFinalSig = "";

    /** 状态栏时钟引用，用来取「当前系统色调」，让功率文字跟着状态栏变色 */
    private static volatile TextView sClock;

    /**
     * 当前真正显示在状态栏上的 PowerView。
     *
     * 为什么需要：SystemUI 会反复 inflate 状态栏布局，每次都新建一个 TextView
     * 并挂上自己的 2.5s 刷新循环。旧实例只是从 ViewGroup 里被移除，
     * 但它的 Runnable 还在跑——于是日志里能看到刷新，而屏幕上是另一个实例，
     * 样式改不到它。这就是「日志显示加粗成功、画面无变化」的根因。
     */
    private static volatile TextView sActive;

    /**
     * 在 root 里找时钟视图，供取色用。
     * 照抄原包 currentClockTint：优先读 mNonAdaptedColor，退化到 getCurrentTextColor。
     */
    static void bindClock(View root) {
        if (root == null) return;
        try {
            // 已绑定的实例若已离屏（SystemUI 重建了状态栏），必须重新绑定，
            // 否则颜色永远读的是那个僵尸时钟的旧值——表现为「取色很慢」。
            TextView old = sClock;
            if (old != null && old.isAttachedToWindow()) return;

            Class<?> clockCls = Class.forName(
                    "com.android.systemui.statusbar.views.MiuiClock", false,
                    root.getContext().getClassLoader());
            TextView found = findClock(root, clockCls, 0);
            if (found != null) {
                sClock = found;
                StringBuilder sb = new StringBuilder();
                int n = countClocks(root, clockCls, 0, sb);
                SelfCheck.log("power tint source bound: " + found.getClass().getName()
                        + " rebind=" + (old != null)
                        + " count=" + n + " picked=" + found.getId()
                        + " px=" + found.getTextSize() + sb);
            }
        } catch (Throwable t) {
            SelfCheck.log("bindClock failed: " + t);
        }
    }

    private static TextView findClock(View v, Class<?> clockCls, int depth) {
        if (v == null || depth > 12) return null;
        if (clockCls.isInstance(v) && v instanceof TextView) return (TextView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                TextView r = findClock(g.getChildAt(i), clockCls, depth + 1);
                if (r != null) return r;
            }
        }
        return null;
    }

    /** 统计 root 下 MiuiClock 实例数并逐个打印，用于判断是否抓错了副本 */
    private static int countClocks(View v, Class<?> clockCls, int depth, StringBuilder sb) {
        if (v == null || depth > 12) return 0;
        int n = 0;
        if (clockCls.isInstance(v) && v instanceof TextView) {
            TextView t = (TextView) v;
            sb.append("\n  clock id=").append(t.getId())
              .append(" vis=").append(t.getVisibility())
              .append(" px=").append(t.getTextSize())
              .append(" attached=").append(t.isAttachedToWindow())
              .append(" txt=").append(String.valueOf(t.getText()));
            n = 1;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                n += countClocks(g.getChildAt(i), clockCls, depth + 1, sb);
            }
        }
        return n;
    }

    /** 取状态栏当前文字色调，取不到就返回 0（表示不设颜色） */
    static int clockTint() {
        TextView c = sClock;
        if (c == null) return 0;
        try {
            Object v = XposedHelpers.getObjectField(c, "mNonAdaptedColor");
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) { }
        try {
            return c.getCurrentTextColor();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 立即用当前配置重绘活跃的功率视图。设置变化时由 SettingsObserver 调用。 */
    static void refreshNow() {
        TextView tv = sActive;
        if (tv == null) return;
        try {
            if (tv.isAttachedToWindow()) update(tv);
        } catch (Throwable t) {
            SelfCheck.log("PowerView.refreshNow failed: " + t);
        }
    }

    /** 立即把颜色同步给当前活跃的功率视图（供 hook 与首绑调用） */
    static void syncTint(int color) {
        TextView tv = sActive;
        if (tv == null) return;
        if (sSyncing) return;          // 防重入：避免我们自己调 setTextColor 又触发 hook
        sSyncing = true;
        try {
            tv.setTextColor(color);
        } catch (Throwable ignored) {
        } finally {
            sSyncing = false;
        }
    }

    private static volatile boolean sSyncing;

    private static volatile boolean sTintHooked;

    /**
     * 照抄原包 MiuiSystemUiClockTintHook：时钟改色的瞬间把同一颜色同步给功率。
     *
     * 为什么必须这么做：之前功率颜色靠 2.5 秒轮询读时钟的当前色，
     * 时钟已经变色、功率要等下一轮才跟上，看起来就是「取色很慢」。
     * 原包是事件驱动（hook setTextColor），零延迟。
     *
     * 优先 hook MiuiClock 自己声明的 setTextColor；若它没重写，
     * 退化为 hook TextView.setTextColor 并用实例引用过滤，
     * 这样每次调用只多一次引用比较，开销可忽略。
     */
    static void hookClockTint(Class<?> clockCls) {
        if (sTintHooked) return;
        try {
            java.lang.reflect.Method target = null;
            if (clockCls != null) {
                try {
                    target = clockCls.getDeclaredMethod("setTextColor", int.class);
                } catch (Throwable ignored) { }
            }
            if (target == null) {
                target = TextView.class.getDeclaredMethod("setTextColor", int.class);
            }
            final boolean exact = (clockCls != null && target.getDeclaringClass() == clockCls);
            de.robv.android.xposed.XposedBridge.hookMethod(target,
                    new de.robv.android.xposed.XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!exact && param.thisObject != sClock) return;
                        syncTint((Integer) param.args[0]);
                    } catch (Throwable ignored) { }
                }
            });
            sTintHooked = true;
            SelfCheck.log("tint hook installed on " + target.getDeclaringClass().getName()
                    + ".setTextColor exact=" + exact);
        } catch (Throwable t) {
            SelfCheck.log("tint hook failed: " + t);
        }
    }

    /** 在一个已 inflate 的 root 上尝试挂载。已挂过就跳过。 */
    public static void tryAttach(View root) {
        if (root == null) return;

        try {
            Context ctx = root.getContext();
            if (ctx == null) return;

            if (sIdLeft == -1) {
                sIdLeft = ctx.getResources().getIdentifier(
                        ID_LEFT_CONTAINER, "id", PKG_SYSTEMUI);
                sIdNotif = ctx.getResources().getIdentifier(
                        ID_NOTIF_ICON_AREA, "id", PKG_SYSTEMUI);
            }
            int idLeft = sIdLeft;
            if (idLeft == 0) return;   // 不是状态栏布局，直接返回（大多数 inflate 都走这里）

            View container = root.findViewById(idLeft);
            if (container == null) return;
            if (!(container instanceof ViewGroup)) return;

            ViewGroup parent = (ViewGroup) container;
            if (parent.findViewWithTag(VIEW_TAG) != null) return;  // 已挂过

            View notifArea = sIdNotif != 0 ? parent.findViewById(sIdNotif) : null;

            TextView tv = buildTextView(ctx);
            int index = notifArea != null ? parent.indexOfChild(notifArea) : parent.getChildCount();
            if (index < 0) index = parent.getChildCount();

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            lp.gravity = Gravity.CENTER_VERTICAL;
            lp.setMarginEnd(dp(ctx, 4f));

            parent.addView(tv, index, lp);
            SelfCheck.log("power view attached at index " + index);

            // 交给 Rust：样式与后续文本都由它管
            if (Hook.rustReady()) {
                try {
                    RustBridge.onPowerAttach(tv, false);
                } catch (Throwable t) {
                    SelfCheck.log("Rust onPowerAttach failed: " + t);
                }
            }
            // 记住状态栏根 View 供 LiveRefresh 立即重排，并装上设置变化监听
            LiveRefresh.rememberRoot(root);
            SettingsObserver.install(ctx);
            bindClock(root);   // 绑定时钟，供取色用
            // 关键：每次 attach 都是新的 TextView。旧实例若还挂着刷新循环，
            // 会继续刷日志但不在屏幕上，造成「日志显示加粗成功、画面无变化」。
            // 这里记录当前活跃实例，刷新循环只处理它。
            sActive = tv;
            startRefresh(tv);
        } catch (Throwable t) {
            SelfCheck.log("tryAttach failed: " + t);
        }
    }

    private static TextView buildTextView(Context ctx) {
        TextView tv = new TextView(ctx);
        tv.setTag(VIEW_TAG);
        tv.setGravity(Gravity.CENTER);          // 0x11 = CENTER_HORIZONTAL|CENTER_VERTICAL
        tv.setSingleLine(false);
        tv.setMaxLines(2);
        tv.setVisibility(View.GONE);            // 等首次数据；样式在 update() 里按配置设
        return tv;
    }

    private static int dp(Context ctx, float dp) {
        return (int) (dp * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 每 2500ms 刷新一次，借用 View 自己的 Handler。 */
    private static void startRefresh(final TextView tv) {
        final Runnable task = new Runnable() {
            @Override
            public void run() {
                try {
                    // 只更新「当前活跃且仍挂在窗口上」的实例。
                    // 旧实例会自然退出循环，不再刷日志也不再改不可见的 View。
                    if (tv == sActive && tv.isAttachedToWindow()) {
                        update(tv);
                    } else if (tv != sActive) {
                        return;   // 已被新实例取代，停止自续期
                    }
                } catch (Throwable t) {
                    SelfCheck.log("refresh failed: " + t);
                }
                tv.removeCallbacks(this);
                tv.postDelayed(this, REFRESH_MS);
            }
        };
        tv.removeCallbacks(task);
        tv.post(task);
    }

    /** 读电池数据并渲染。数据源照搬原包：sticky BATTERY_CHANGED + getIntProperty(2)。 */
    private static void update(TextView tv) {
        // Rust 托管：数据读取与判定都交给它，Java 只负责喂数据
        if (Hook.rustReady()) {
            try {
                android.content.IntentFilter f =
                        new android.content.IntentFilter(
                                android.content.Intent.ACTION_BATTERY_CHANGED);
                android.content.Intent it =
                        RustBridge.context().registerReceiver(null, f);
                if (it != null) {
                    int tempRaw = it.getIntExtra("temperature", 0);
                    int voltage = it.getIntExtra("voltage", 0);
                    int status = it.getIntExtra("status", 1);

                    int currentUa = 0;
                    try {
                        android.os.BatteryManager bm =
                                (android.os.BatteryManager) RustBridge.context().getSystemService(
                                        android.content.Context.BATTERY_SERVICE);
                        if (bm != null) {
                            currentUa = bm.getIntProperty(
                                    android.os.BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                        }
                    } catch (Throwable ignored) { }

                    boolean locked = false;
                    try {
                        android.app.KeyguardManager km =
                                (android.app.KeyguardManager) RustBridge.context().getSystemService(
                                        android.content.Context.KEYGUARD_SERVICE);
                        locked = km != null && km.isKeyguardLocked();
                    } catch (Throwable ignored) { }

                    RustBridge.onBatteryChanged(tempRaw, voltage, currentUa, status, locked);
                    return;
                }
            } catch (Throwable t) {
                SelfCheck.log("Rust power update failed, fallback: " + t);
            }
        }
        Context ctx = tv.getContext();
        if (ctx == null) return;

        IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        Intent battery = ctx.registerReceiver(null, filter);   // receiver=null → 取 sticky
        if (battery == null) {
            tv.setVisibility(View.GONE);
            return;
        }

        int tempRaw = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
        int voltageMv = battery.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0);
        int status = battery.getIntExtra(BatteryManager.EXTRA_STATUS,
                BatteryManager.BATTERY_STATUS_UNKNOWN);

        int currentUa = 0;
        Object bm = ctx.getSystemService(Context.BATTERY_SERVICE);
        if (bm != null) {
            Object v = XposedHelpers.callMethod(bm, "getIntProperty",
                    BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
            if (v instanceof Integer) currentUa = (Integer) v;
        }

        // 诊断：首次读配置时报告文件是否可见（区分「读不到配置」与「渲染失败」）
        if (!sPrefsProbed) {
            sPrefsProbed = true;
            String diag = Prefs.diagnose(ctx.getContentResolver());
            SelfCheck.log("power prefs: " + diag);
        }

        // 原包逻辑：总开关 + 仅充电时显示 + 非锁屏
        if (!Prefs.powerEnabled(ctx.getContentResolver())) {
            if (!sDisabledLogged) {
                sDisabledLogged = true;
                SelfCheck.log("power view hidden: 开关未开启");
            }
            tv.setVisibility(View.GONE);
            return;
        }
        if (Prefs.onlyChargeShow(ctx.getContentResolver())
                && status != BatteryManager.BATTERY_STATUS_CHARGING) {
            tv.setVisibility(View.GONE);
            return;
        }

        // 按配置应用样式（字体/字号/行距），每次刷新都重设以响应设置变更
        ContentResolver cr = ctx.getContentResolver();
        // 首次渲染时顺带做一次迁移，保证 SystemUI 侧也能归位到默认粗细
        if (!sPrefsProbed) {
            Prefs.migrateIfNeeded(cr);
        }
        // sClock 用于取色和取基准字号。若 tryAttach 时没抓到（时钟尚未 inflate），
        // 这里补绑一次，避免一直拿不到。
        if (sClock == null) {
            android.view.View r = tv.getRootView();
            if (r != null) bindClock(r);
        }
        String font = Prefs.getString(cr, Prefs.KEY_FONT_STYLE, Prefs.DEF_FONT_STYLE);
        int style = Prefs.getInt(cr, Prefs.KEY_TEXT_STYLE, Prefs.DEF_TEXT_STYLE);
        int sizePx = Prefs.getInt(cr, Prefs.KEY_TEXT_SIZE, Prefs.DEF_TEXT_SIZE);
        int weight = FontWeight.get(cr);
        float spacing = Prefs.lineSpacing(cr);

        // ===== 照抄时钟的实际渲染状态 =====
        // 关键：配置值相同不代表视觉相同。时钟由 MiuiClock 渲染，
        // 它的 Typeface 和字号是 MIUI 自己设的，和 mipro-medium + 20px 未必一致。
        // ===== 统一公式：两行文字，每行基准 = 时钟字号的 50% =====
        // 为什么是 50%：功率是「两行」，时钟是「一行」。
        // 两行总高必须不超过时钟单行高，否则系统会压缩整个 TextView，
        // 导致每行看起来比时钟小（这是前几版一直没对齐的真正原因）。
        //
        // 48~52 视为「默认」：直接克隆时钟的 Typeface，保证视觉完全一致。
        // 其余档位按基准换算，滑条拖动时平滑变化，不会跳变。
        float clockPx = (sClock != null) ? sClock.getTextSize() : 0f;
        float perLineBase = (clockPx > 4f) ? clockPx * 0.5f : 10f;   // 取不到时钟时退回 10px
        boolean atDefault = (weight == FontWeight.DEF)
                && (sizePx >= 48 && sizePx <= 52);

        if (atDefault && sClock != null) {
            // 默认档：完全跟随时钟的字体与字号
            tv.setTextSize(0, perLineBase);
            tv.setTypeface(sClock.getTypeface());
            FontWeight.applyStroke(tv, weight);   // weight == DEF，重置为常规
        } else {
            int pct = Math.max(1, Math.min(100, sizePx));
            tv.setTextSize(0, perLineBase * pct / 50f);
            FontWeight.apply(tv, font, weight, style);
        }
        // 只在参数变化时记录：这条每秒被调用多次，
        // 全量打日志会把 512KB 日志迅速填满、挤掉进程启动头。
        String sizeSig = clockPx + "|" + perLineBase + "|" + sizePx
                + "|" + weight + "|" + atDefault + "|" + tv.getTextSize();
        if (!sizeSig.equals(sLastSizeSig)) {
            sLastSizeSig = sizeSig;
            SelfCheck.log("power size: clockPx=" + clockPx + " base=" + perLineBase
                    + " size=" + sizePx + " weight=" + weight
                    + " atDefault=" + atDefault
                    + " -> powerPx=" + tv.getTextSize());
        }
        // 照抄原包：功率文字颜色跟随时钟当前色调，而不是固定黑。
        // 取不到（0）时不设颜色，保持原样。
        int tint = clockTint();
        if (tint != 0) {
            tv.setTextColor(tint);
        }
        tv.setLineSpacing(0f, spacing);
        tv.setText(formatPowerText(tempRaw, voltageMv, currentUa));
        tv.setVisibility(View.VISIBLE);
        // ===== 最后一步应用字重 =====
        // setTextSize / setTypeface / setText 内部会重建 TextPaint，
        // 把之前设的描边状态覆盖掉，所以必须放在 setText 之后。
        FontWeight.applyStroke(tv, weight);
        try {
            android.graphics.Paint p = tv.getPaint();
            // 同理按参数变化记录。attached/vis/h 会频繁变化，
            // 放进指纹会让它每帧都变，等于没限流，所以排除。
            String finalSig = weight + "|" + tv.getTextSize()
                    + "|" + p.getStyle() + "|" + p.getStrokeWidth()
                    + "|" + (tv == sActive);
            if (!finalSig.equals(sLastFinalSig)) {
                sLastFinalSig = finalSig;
                SelfCheck.log("weight final: w=" + weight
                        + " px=" + tv.getTextSize()
                        + " paintStyle=" + p.getStyle()
                        + " stroke=" + p.getStrokeWidth()
                        + " isBold=" + (tv.getTypeface() != null && tv.getTypeface().isBold())
                        + " active=" + (tv == sActive)
                        + " attached=" + tv.isAttachedToWindow()
                        + " vis=" + tv.getVisibility()
                        + " h=" + tv.getHeight());
            }
        } catch (Throwable t) {
            SelfCheck.log("weight final failed: " + t);
        }
        if (!sShownLogged) {
            sShownLogged = true;
            SelfCheck.log("power view VISIBLE: " + oneLine(tempRaw, voltageMv, currentUa));
        }
    }

    /** 诊断用：把双排文本压成单行，避免日志里出现真实换行 */
    static String oneLine(int tempRaw, int voltageMv, int currentUa) {
        float temp = tempRaw / 10.0f;
        float currentA = currentUa / 1000000.0f;
        float powerW = Math.abs(currentA) * voltageMv / 1000.0f;
        return String.format(Locale.ROOT, "%.1fC %.2fW (temp=%d volt=%d curr=%d)",
                temp, powerW, tempRaw, voltageMv, currentUa);
    }

    /** 照搬原包 MiuiSystemUiModule.formatPowerText(III)String */
    static String formatPowerText(int tempRaw, int voltageMv, int currentUa) {
        float temp = tempRaw / 10.0f;
        float currentA = currentUa / 1000000.0f;
        float powerW = Math.abs(currentA) * voltageMv / 1000.0f;
        return String.format(Locale.ROOT, "%.1f℃\n%.2fw", temp, powerW);
    }
}

