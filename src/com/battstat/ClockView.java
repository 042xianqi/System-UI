package com.battstat;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Typeface;
import android.view.View;
import android.widget.TextView;

import de.robv.android.xposed.XposedHelpers;

/**
 * 时钟接管。照搬原包 ClockState 的 capture / render / restore 三段式。
 *
 * 双排实现：setSingleLine(false) + setMaxLines(2)，格式串里 || → 换行。
 * 格式化用 miuix.pickerwidget.date.Calendar（不是 SimpleDateFormat）。
 */
public final class ClockView {

    private static final String TAG = "BattStat";
    private static final int ID_CLOCK = 0;

    private ClockView() { }

    /** 每个时钟 View 一份状态 */
    public static final class State {
        final ClockLocation loc;
        boolean captured;
        boolean applied;
        /** 防止 tick -> updateTime -> render -> postDelayed 的重入 */
        boolean rendering;
        /** Rust 首次渲染日志，只打一次 */
        boolean firstRustLog;
        int originalGravity;
        int originalMaxLines;
        float originalTextSize;
        Typeface originalTypeface;
        /**
         * 接管前的原始文本。
         *
         * 必须在 capture() 里记下来：restore() 只还原字体字号是不够的，
         * 我们 setText() 写进去的自定义格式会留在控件里，
         * 表现为「时钟开关关了，时间还是自定义格式（带秒、带星期）」。
         */
        String originalText;
        final Runnable tick;

        State(final TextView clock, ClockLocation loc) {
            this.loc = loc;
            this.tick = new Runnable() {
                @Override
                public void run() {
                    try {
                        if (!clock.isAttachedToWindow()) return;
                        XposedHelpers.callMethod(clock, "updateTime");
                    } catch (Throwable t) {
                        SelfCheck.log("tick failed: " + t);
                    }
                }
            };
        }
    }

    /**
     * 根据 View 的 id 判断它属于哪个时钟位置。
     * 返回 null 表示不是时钟 View。
     */
    // 缓存 id。updateTime 每秒可能调多次，getIdentifier 很贵。
    private static int sIdClock = -1;
    private static int sIdBig = -1;
    private static int sIdHoriz = -1;

    public static ClockLocation locate(TextView clock) {
        try {
            Context ctx = clock.getContext();
            if (ctx == null) return null;
            int id = clock.getId();
            if (id == View.NO_ID) return null;

            if (sIdClock == -1) {
                sIdClock = ctx.getResources().getIdentifier(
                        "clock", "id", "com.android.systemui");
                sIdBig = ctx.getResources().getIdentifier(
                        "big_time", "id", "com.android.systemui");
                sIdHoriz = ctx.getResources().getIdentifier(
                        "horizontal_time", "id", "com.android.systemui");
            }

            if (sIdClock != 0 && id == sIdClock) return ClockLocation.STATUS_BAR;
            if (sIdBig != 0 && id == sIdBig) return ClockLocation.NOTIFICATION_SHADE;
            if (sIdHoriz != 0 && id == sIdHoriz) return ClockLocation.NOTIFICATION_SHADE;
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    public static void capture(State st, TextView clock) {
        if (st.captured) return;
        try {
            st.originalGravity = clock.getGravity();
            st.originalMaxLines = clock.getMaxLines();
            st.originalTextSize = clock.getTextSize();
            st.originalTypeface = clock.getTypeface();
            // 记录接管前的文本，restore() 时用它还原。
            // 注意这必须在任何 setText 之前发生，否则记下的是我们自己的输出。
            try {
                CharSequence cur = clock.getText();
                st.originalText = cur == null ? "" : cur.toString();
            } catch (Throwable ignored) { }
            st.captured = true;
            SelfCheck.log("captured " + st.loc.name
                    + " gravity=" + st.originalGravity
                    + " maxLines=" + st.originalMaxLines
                    + " textSize=" + st.originalTextSize);
        } catch (Throwable t) {
            SelfCheck.log("capture failed: " + t);
        }
    }

    /** 按当前配置渲染 */
    public static boolean render(State st, TextView clock) {
        Context ctx = clock.getContext();
        if (ctx == null) return false;
        ContentResolver cr = ctx.getContentResolver();
        ClockLocation loc = st.loc;

        if (st.rendering) return false;   // 重入保护
        st.rendering = true;
        try {
            return renderInner(st, clock, ctx, cr, loc);
        } finally {
            st.rendering = false;
        }
    }

    private static boolean renderInner(State st, TextView clock, Context ctx,
                                       ContentResolver cr, ClockLocation loc) {
        capture(st, clock);

        // ── 开关检查必须放在 Rust 分支之前 ──────────────────────────
        // 之前放在后面，导致 Rust 接管时（rustReady && taken）直接 return，
        // 开关关闭也不会走 restore()，表现为「时钟开关关了但时钟样式还在」。
        // 功率那边没这个问题，因为 PowerView.refreshNow 每次都先读开关。
        if (!Prefs.clockEnabled(cr, loc)) {
            restore(st, clock);
            // 仍要让 Rust 把文字还原成系统默认，否则样式撤了、文本还是定制格式
            try {
                if (Hook.rustReady()) {
                    java.util.Calendar c = java.util.Calendar.getInstance();
                    RustBridge.onClockRender(clock, loc.isShade ? 1 : 0,
                            c.get(java.util.Calendar.HOUR_OF_DAY),
                            c.get(java.util.Calendar.MINUTE),
                            c.get(java.util.Calendar.SECOND));
                }
            } catch (Throwable ignored) { }
            return false;
        }

        // ── Rust 托管分支 ────────────────────────────────────────
        // Rust 可用时，样式与文本全部由它决定，Java 只提供时间与 View。
        // Rust 返回 false（功能未启用）则继续走下面的 Java 实现。
        if (Hook.rustReady()) {
            try {
                java.util.Calendar c = java.util.Calendar.getInstance();
                int h = c.get(java.util.Calendar.HOUR_OF_DAY);
                int m = c.get(java.util.Calendar.MINUTE);
                int sec = c.get(java.util.Calendar.SECOND);
                int location = loc.isShade ? 1 : 0;

                boolean taken = RustBridge.onClockRender(clock, location, h, m, sec);
                if (st.firstRustLog != true) {
                    st.firstRustLog = true;
                    SelfCheck.log("clock render via Rust: loc=" + loc.name
                            + " taken=" + taken);
                }
                if (taken) {
                    return true;
                }
                // 未接管：交回 Java 原生路径
            } catch (Throwable t) {
                SelfCheck.log("Rust clock render failed, fallback to Java: " + t);
            }
        }

        try {
            String fmt = Prefs.clockFormat(cr, loc);
            int periodStyle = Prefs.clockPeriodStyle(cr, loc);
            int periodPos = Prefs.clockPeriodPosition(cr, loc);
            int gravity = Prefs.clockGravity(cr, loc);
            int textSize = Prefs.clockTextSize(cr, loc);
            String font = Prefs.clockFontStyle(cr, loc);
            int style = Prefs.clockTextStyle(cr, loc);
            int customColor = Prefs.clockCustomColor(cr, loc);

            // 通知栏：如果「格式跟随状态栏」开启，用状态栏格式
            if (loc.isShade && Prefs.getBool(cr,
                    "system_notification_shade_clock_follow_statusbar", true)) {
                fmt = Prefs.clockFormat(cr, ClockLocation.STATUS_BAR);
            }

            String text = buildClockText(clock, ctx, fmt, periodStyle, periodPos);

            clock.setSingleLine(false);
            clock.setMaxLines(2);
            clock.setGravity(gravity);

            // 字号：状态栏用绝对 px；通知栏用百分比缩放
            if (loc.isShade) {
                int pct = textSize > 0 ? textSize : 100;   // 50~200
                if (pct != 100) {
                    clock.setTextSize(0, st.originalTextSize * pct / 100f);
                } else {
                    clock.setTextSize(0, st.originalTextSize);
                }
            } else {
                clock.setTextSize(0, textSize > 0 ? textSize : st.originalTextSize);
            }

            if (customColor != -1) {
                clock.setTextColor(customColor);
            }
            // customColor == -1 时不碰颜色，交给原生 tint 机制

            // 粗细用时钟自己的 key，不能读功率的 KEY_FONT_WEIGHT，
            // 否则调功率粗细会连带改变时钟外观。
            int clockWeight = Prefs.getInt(cr, loc.fontWeightKey, FontWeight.DEF);
            FontWeight.apply(clock, font, clockWeight, style);
            clock.setText(text);
            // setText 内部会重建 TextPaint，粗细必须在其后再设一次
            FontWeight.applyStroke(clock, clockWeight);

            st.applied = true;

            clock.removeCallbacks(st.tick);
            if (ClockFormat.needsSecondTicks(fmt)) {
                clock.postDelayed(st.tick,
                        ClockFormat.refreshDelayMillis(fmt, System.currentTimeMillis()));
            }
            return true;
        } catch (Throwable t) {
            SelfCheck.log("render " + loc.name + " failed: " + t);
            return false;
        }
    }

    public static void restore(State st, TextView clock) {
        if (!st.applied) return;
        try {
            clock.removeCallbacks(st.tick);
            clock.setSingleLine(st.originalMaxLines == 1);
            clock.setMaxLines(st.originalMaxLines);
            clock.setGravity(st.originalGravity);
            clock.setTextSize(0, st.originalTextSize);
            if (st.originalTypeface != null) clock.setTypeface(st.originalTypeface);
            // 清除我们加的描边，避免关闭时钟样式后仍残留粗细
            clock.getPaint().setStyle(android.graphics.Paint.Style.FILL);
            clock.getPaint().setStrokeWidth(0f);
            clock.getPaint().setFakeBoldText(false);
            // 恢复原始文本。
            //
            // 旧实现漏了这一步：只还原字体/字号/对齐，但 setText() 写进去的
            // 自定义格式文本还留在控件里，于是关掉开关后时钟仍然显示
            // 「10:05:42」这种带秒的格式 —— 用户看到的就是「时钟开关没用」。
            // 还原成 capture() 时记下的原文，系统自己的 onTimeChanged
            // 下一分钟会继续按它自己的格式刷新。
            if (st.originalText != null && st.originalText.length() > 0) {
                clock.setText(st.originalText);
            }
            st.applied = false;
            SelfCheck.log("restored " + st.loc.name);
        } catch (Throwable t) {
            SelfCheck.log("restore failed: " + t);
        }
    }

    // ==================== 格式化 ====================

    private static String buildClockText(TextView clock, Context ctx,
                                          String fmt, int periodStyle, int periodPos) {
        int hour = currentHour(clock);
        String period = ClockFormat.periodLabel(hour, periodStyle);
        String decorated = ClockFormat.decorate(fmt, period, periodPos);

        Object cal = null;
        try {
            Object controller = XposedHelpers.getObjectField(clock, "mMiuiStatusBarClockController");
            if (controller != null) {
                cal = XposedHelpers.getObjectField(controller, "mCalendar");
            }
        } catch (Throwable ignored) { }

        if (cal == null) {
            try {
                cal = XposedHelpers.newInstance(
                        XposedHelpers.findClass("miuix.pickerwidget.date.Calendar",
                                ctx.getClassLoader()),
                        java.util.TimeZone.getDefault());
            } catch (Throwable t) {
                return fallback(fmt, period, periodPos, hour);
            }
        }

        try {
            XposedHelpers.callMethod(cal, "setTimeInMillis", System.currentTimeMillis());
            Object r = XposedHelpers.callMethod(cal, "format", ctx, decorated);
            String s = r == null ? null : r.toString();
            return ClockFormat.applyLineBreaks(s);
        } catch (Throwable t) {
            SelfCheck.log("miuix format failed, fallback: " + t);
            return fallback(fmt, period, periodPos, hour);
        }
    }

    private static String fallback(String fmt, String period, int periodPos, int hour) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        String s;
        try {
            s = new java.text.SimpleDateFormat(fmt, java.util.Locale.getDefault())
                    .format(c.getTime());
        } catch (Throwable t) {
            s = String.format(java.util.Locale.ROOT, "%02d:%02d",
                    hour, c.get(java.util.Calendar.MINUTE));
        }
        if (period != null && !period.isEmpty()) {
            s = periodPos == 0 ? period + " " + s : s + " " + period;
        }
        return ClockFormat.applyLineBreaks(s);
    }

    private static int currentHour(TextView clock) {
        try {
            Object controller = XposedHelpers.getObjectField(clock, "mMiuiStatusBarClockController");
            if (controller != null) {
                Object cal = XposedHelpers.getObjectField(controller, "mCalendar");
                if (cal != null) {
                    Object h = XposedHelpers.callMethod(cal, "get", 18);
                    if (h instanceof Integer) return (Integer) h;
                }
            }
        } catch (Throwable ignored) { }
        return java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
    }
}

