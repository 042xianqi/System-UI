package com.battstat;

import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

/**
 * 监听我们自己的设置项变化，一变就通知状态栏重排。
 *
 * 照抄原包 io.github.symphonyhook.hooks.SystemUiSettingsObserver 的思路：
 * 注册 ContentObserver 到 Settings.System，onChange 时统一调 applyAll()。
 *
 * 与原包的一处必要差异：
 * 原包直接监听 Settings.System 的每个 key，但本 ROM 会拦截
 * Settings.System.putInt（v24 已实测报 "You cannot keep your settings
 * in the secure settings"），我们的值实际写在文件里。
 * 所以这里额外挂一个「文件时间戳轮询」作为兜底——不是靠 2.5 秒的属性刷新，
 * 而是 500ms 的轻量 stat，只在文件真的变了才触发刷新。
 *
 * 为什么刷新要三步一起（applyAll）：只 nudge 根 View 不会重读配置，
 * 只 refreshNow 又不会重算布局。之前文件轮询走三步、Settings.System
 * 走一步，导致同一个开关从不同路径改，表现不一致。
 */
public final class SettingsObserver {

    /** 文件检查间隔。500ms 足够跟手，又不会明显耗电。 */
    private static final long POLL_MS = 500L;

    private static volatile boolean sInstalled;
    private static volatile long sLastStamp = -1L;
    /** 心跳计时，仅用于让日志区分「轮询没跑」和「跑了但没变化」 */
    private static volatile long sLastHeartbeat = 0L;

    private SettingsObserver() { }

    /**
     * 设置发生变化时的统一入口。
     *
     * 四个动作必须一起做，少一个就会出现「改了一部分、另一部分还是旧值」：
     *   LiveRefresh.nudge()        —— 让状态栏根 View 重新布局（尺寸/间距变化靠它）
     *   PowerView.refreshNow()     —— 立即重绘温度功率（不等 2.5s 周期）
     *   Hook.refreshClocks()       —— 立即重渲染所有已知时钟实例
     *   StackedSignal.refreshNow() —— 重读双卡开关，关掉时要复原堆叠图
     *
     * 最后一项是 v82 补的：之前漏了它，双卡开关关掉后没有任何代码路径
     * 执行 restoreAll()，堆叠图就留在状态栏上不消失。
     *
     * 只在 SystemUI 进程里有效；Settings 进程里这些集合都是空的，
     * 调用无副作用（跨进程刷新靠文件时间戳轮询触发本方法）。
     */
    private static void applyAll() {
        try {
            LiveRefresh.nudge();
        } catch (Throwable ignored) { }
        try {
            PowerView.refreshNow();
        } catch (Throwable ignored) { }
        try {
            Hook.refreshClocks();
        } catch (Throwable ignored) { }
        try {
            StackedSignal.refreshNow();
        } catch (Throwable ignored) { }
    }

    /** 在 SystemUI 进程里安装。重复调用无副作用。 */
    public static void install(final Context ctx) {
        if (sInstalled || ctx == null) return;
        sInstalled = true;

        // 1) Settings.Global —— 现在的主通道（不依赖文件权限）
        try {
            ContentObserver obs = new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override public void onChange(boolean selfChange) {
                    applyAll();
                }
                @Override public void onChange(boolean selfChange, Uri uri) {
                    applyAll();
                }
            };
            ctx.getContentResolver().registerContentObserver(
                    Settings.Global.CONTENT_URI, true, obs);
            SelfCheck.log("SettingsObserver: registered on Settings.Global");
        } catch (Throwable t) {
            SelfCheck.log("SettingsObserver Global register failed: " + t);
        }

        // 2) Settings.System（历史通道，部分 ROM 仍可写）
        try {
            ContentObserver obs = new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override public void onChange(boolean selfChange) {
                    applyAll();
                }
                @Override public void onChange(boolean selfChange, Uri uri) {
                    applyAll();
                }
            };
            ctx.getContentResolver().registerContentObserver(
                    Settings.System.CONTENT_URI, true, obs);
            SelfCheck.log("SettingsObserver: registered on Settings.System");
        } catch (Throwable t) {
            SelfCheck.log("SettingsObserver System register failed: " + t);
        }

        // 2) 配置文件时间戳（本 ROM 的真实存储位置）
        //    用 View 的 postDelayed 而不是 Handler 线程，保证 nudge 在主线程执行
        try {
            final android.os.Handler h = new android.os.Handler(Looper.getMainLooper());
            Runnable poll = new Runnable() {
                @Override public void run() {
                    try {
                        long stamp = Prefs.fileStamp();
                        if (stamp > 0 && stamp != sLastStamp) {
                            boolean first = (sLastStamp == -1L);
                            long prev = sLastStamp;
                            sLastStamp = stamp;
                            if (!first) {
                                // 只在内容真的变了才重排，首次读不触发
                                SelfCheck.log("SettingsObserver: 检测到配置变化 stamp="
                                        + stamp + " prev=" + prev + " -> applyAll");
                                applyAll();
                            }
                        }
                        // 心跳：每 30 秒一行，用来区分「轮询没跑」和「轮询跑了但没变化」。
                        // 之前这两个情况在日志里完全一样，无法定位 App 改配置不生效的原因。
                        long nowMs = System.currentTimeMillis();
                        if (nowMs - sLastHeartbeat > 30_000L) {
                            sLastHeartbeat = nowMs;
                            SelfCheck.log("SettingsObserver: poll alive stamp=" + stamp
                                    + " last=" + sLastStamp);
                        }
                    } catch (Throwable t) {
                        SelfCheck.log("SettingsObserver poll failed: " + t);
                    }
                    h.postDelayed(this, POLL_MS);
                }
            };
            h.postDelayed(poll, POLL_MS);
            SelfCheck.log("SettingsObserver: file poll started");
        } catch (Throwable t) {
            SelfCheck.log("SettingsObserver poll start failed: " + t);
        }
    }
}
