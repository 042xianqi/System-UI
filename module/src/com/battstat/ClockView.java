package com.battstat;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.view.View;
import android.widget.TextView;

import java.util.Calendar;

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
        final Runnable tick;
        /**
         * 开关关闭后用来持续刷新文本的 Runnable。
         *
         * 必须存成字段只创建一次：每次 restore 都 new 一个再 postDelayed，
         * 会导致已排队的任务越积越多（每秒一个，几分钟就是几百个）。
         */
        Runnable restoreTick;
        /** 上一次写进控件的文本，用于把渲染日志限流成「文本变化时才记」 */
        String lastLoggedText;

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
            // 这里**不再**记录接管前的文本。
            //
            // 曾经记过 originalText，restore() 时 setText 回去。这是错的：
            //   - 记下的是「接管那一刻」的旧时间（比如 10:05:42）
            //   - restore() 被 updateTime 的 hook 每一秒调用一次
            //   - 每次 setText(旧时间) 都会覆盖系统 updateTime 刚写好的新时间
            // 结果就是「关了时钟开关，时间停在那一刻不再走」——用户报的正是这个。
            //
            // 正确做法：restore() 只归还「外观」（字号/对齐/字体/描边），
            // 文本完全交给系统自己的 updateTime 去写，不再碰 setText。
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
            // 这里**不再**调用 RustBridge.onClockRender。
            //
            // 原来调用它是想让 Rust 把文本还原成系统默认，但方向反了：
            // Rust 的职责是「接管渲染」，它收到 onClockRender 就可能 setText
            // 写回自定义格式，等于开关关了还在改文本。
            // 开关关闭时唯一正确的动作是归还外观后立刻放手，文本由系统管。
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

            // ── 富文本排版（块式 DSL）───────────────────────────────
            // 格式串里出现 '{' 就走新引擎：支持多块、背景、圆角、逐字上色。
            // 没有 '{' 的普通格式串仍然走原来的单行 setText，行为不变。
            SpannableString rich = null;
            String srcForLog = fmt;
            if (fmt != null && fmt.indexOf('{') >= 0) {
                try {
                    String src = fmt.replace("\\r\\n", "\n")
                                    .replace("\\n", "\n")
                                    .replace("\\r", "\n");
                    srcForLog = src;
                    FormatSpec.Spec spec = FormatSpec.parse(src);
                    if (!spec.blocks.isEmpty()) {
                        Calendar now = Calendar.getInstance();
                        Telemetry.get().refresh(ctx);
                        // 逐块打印渲染原文，用来定位「冒号丢失」发生在
                        // Placeholders 还是 RichText。两段都正常说明问题在装配。
                        StringBuilder raw = new StringBuilder();
                        for (FormatSpec.Block b : spec.blocks) {
                            raw.append('[').append(b.text).append("=>")
                               .append(Placeholders.render(b.text, now, Telemetry.get()))
                               .append(']');
                        }
                        SelfCheck.log("blocks raw: " + raw
                                + " fmtHex=" + hex(fmt));
                        rich = RichText.build(spec, now, Telemetry.get(), st.originalTextSize);
                        SelfCheck.log("rich text: "
                                + (rich == null ? "null" : rich.toString()));
                    }
                } catch (Throwable t) {
                    SelfCheck.log("rich text build failed, fallback: " + t);
                    rich = null;
                }
                if (rich == null) {
                    FormatSpec.Spec dbg = FormatSpec.parse(srcForLog);
                    SelfCheck.log("block format parse failed, fallback to HH:mm"
                            + " blocks=" + (dbg.blocks == null ? -1 : dbg.blocks.size())
                            + " len=" + srcForLog.length()
                            + " head=" + srcForLog.substring(
                                    0, Math.min(40, srcForLog.length()))
                                    .replace('\n', '~'));
                    fmt = "HH:mm";
                }
            }

            // 文本必须在 fmt 可能被改写之后再构建，否则用的还是原串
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
            if (rich != null) {
                clock.setText(rich);
                logRenderOnce(st, loc, rich.toString());
            } else {
                clock.setText(text);
                logRenderOnce(st, loc, text);
            }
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
        try {
            if (st.applied) {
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
                st.applied = false;
            }
            // 文本交还系统：直接按系统默认格式写当前时间。
            //
            // ── 这里踩过两个坑，都记下来 ────────────────────────────
            // 坑1：原来第二行是 `if (!st.applied) return;`。第一次归还后
            //      applied 变 false，之后每秒的 restore 全部直接 return，
            //      再也不刷新文本 → 时钟永久停在我们最后渲染的那一秒。
            //      用户报的「打开再关闭开关，时间不对」就是这个。
            // 坑2：改成每次无条件调 XposedHelpers.callMethod(clock,
            //      "updateTime") 之后，仍然停住。原因：restore 是从
            //      render() 里调进来的，此时 st.rendering == true，
            //      而 updateTime 的 afterHook 又会进入 render()，
            //      被重入保护 return 掉 —— 于是系统自己的文本刷新
            //      也跟着被跳过了。
            //
            // 现在改为自己写文本：用系统的 12/24 小时偏好格式化当前时间，
            // 不依赖 updateTime 的副作用，也不会被重入保护影响。
            writeSystemTime(st, clock);
            // 继续每秒 tick，让文本自己走动。
            //
            // 系统原来的 updateTime 是按分钟调的；开关关闭后我们必须
            // 自己保证「至少每分钟刷一次」，否则时钟会停在这一分钟内不动。
            // 这里用与刷新同源的 mainHandler 轮询，代价可以忽略。
            scheduleRestoreTick(st, clock);
            SelfCheck.log("restored " + st.loc.name);
        } catch (Throwable t) {
            SelfCheck.log("restore failed: " + t);
        }
    }

    // ==================== 格式化 ====================

    /**
     * 开关关闭后，让时钟继续保持走动。
     *
     * 系统对状态栏时钟是按分钟更新的，我们关闭接管后不再有每秒 tick，
     * 只靠系统那次更新也能走，但实测在小米上「关闭后文本停住」——
     * 因为 updateTime 的 afterHook 会进 render，重入保护把整条链路断掉。
     * 所以这里自己排一个每分钟一次的轻量刷新，只写文本不碰样式。
     */
    private static void scheduleRestoreTick(final State st, final TextView clock) {
        try {
            if (st.restoreTick == null) {
                st.restoreTick = new Runnable() {
                    @Override public void run() {
                        try {
                            if (!clock.isAttachedToWindow()) return;
                            if (Prefs.clockEnabled(
                                    clock.getContext().getContentResolver(), st.loc)) {
                                return;      // 又打开了，交给正常渲染链路
                            }
                            writeSystemTime(st, clock);
                            // 用同一个实例重排，配合 removeCallbacks 保证只有一条链
                            clock.postDelayed(this, 1000L);
                        } catch (Throwable ignored) { }
                    }
                };
            }
            clock.removeCallbacks(st.restoreTick);
            clock.removeCallbacks(st.tick);
            clock.postDelayed(st.restoreTick, 1000L);
        } catch (Throwable t) {
            SelfCheck.log("scheduleRestoreTick failed: " + t);
        }
    }

    private static String hex(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() * 3);
        for (int i = 0; i < s.length(); i++) {
            sb.append(String.format("%02x", (int) s.charAt(i)));
            if (i + 1 < s.length()) sb.append('.');
        }
        return sb.toString();
    }

    private static void logRenderOnce(State st, ClockLocation loc, String text) {
        // 只在文本变化时记一条，用于事后确认「显示的时间是否等于系统时间」。
        // 每秒都记会把日志刷爆，而且看不出有用信息。
        try {
            String t = text == null ? "null" : text.replace('\n', '~');
            if (t.equals(st.lastLoggedText)) return;
            st.lastLoggedText = t;
            SelfCheck.log("render: loc=" + loc.name + " text=" + t);
        } catch (Throwable ignored) { }
    }

    /**
     * 按系统自己的偏好把「当前时间」写进时钟控件。
     *
     * 用于关闭自定义时钟后的文本交还。要点：
     *  · 小时制跟随 Settings.System.TIME_12_24，没设就按系统默认（中国区 24 小时）；
     *  · 不调用 updateTime，避免重入保护把它挡掉；
     *  · 每次 restore 都写一次，所以时间会跟着走，不会停在某一秒。
     */
    private static void writeSystemTime(State st, TextView clock) {
        try {
            java.util.Calendar c = java.util.Calendar.getInstance();
            String tf = null;
            try {
                Context ctx = clock.getContext();
                if (ctx != null) {
                    tf = android.provider.Settings.System.getString(
                            ctx.getContentResolver(),
                            android.provider.Settings.System.TIME_12_24);
                }
            } catch (Throwable ignored) { }
            boolean h12 = "12".equals(tf);
            String fmt = h12 ? "h:mm" : "HH:mm";
            if (st.loc.isShade) {
                // 通知栏大时钟通常带星期/日期，跟随系统语义即可
                fmt = h12 ? "h:mm" : "HH:mm";
            }
            String text = new java.text.SimpleDateFormat(fmt,
                    java.util.Locale.getDefault()).format(c.getTime());
            clock.setText(text);
            st.applied = false;
        } catch (Throwable t) {
            SelfCheck.log("writeSystemTime failed: " + t);
        }
    }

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