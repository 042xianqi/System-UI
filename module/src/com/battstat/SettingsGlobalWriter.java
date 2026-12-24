package com.battstat;

import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;

/**
 * Settings.Global 读写小工具。
 *
 * ── 为什么单独一层 ───────────────────────────────────────────
 * 本 App 的 Flutter 进程（com.kaiyang.ui）受 scoped storage 限制，
 * 写不了 /sdcard/Download（实测：tmp 文件能建、rename 失败，
 * 正式文件永远停在旧内容）。
 *
 * Settings.Global 不一样：普通应用对自己写入的 key 有读写权，
 * 本 ROM 上实测可写。被注入的 SystemUI 读同一个 key 也拿得到，
 * 跨进程同步就靠它。
 */
public final class SettingsGlobalWriter {

    private SettingsGlobalWriter() { }

    /**
     * Settings.Global 里的 key 都带这个前缀（与 Prefs.GLOBAL_PREFIX 一致）。
     * 直接写不带前缀的 key 会读不到——实测 Global 里存的是
     * battstat_system_statusbar_clock_font_weight 这种形式。
     */
    private static final String PREFIX = "battstat_";

    /** 写；成功返回 true */
    public static boolean put(String key, String value) {
        try {
            ContentResolver cr = resolver();
            if (cr == null) return false;
            return Settings.Global.putString(cr, PREFIX + key, value);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 读；读不到返回 null */
    public static String get(String key) {
        try {
            ContentResolver cr = resolver();
            if (cr == null) return null;
            return Settings.Global.getString(cr, PREFIX + key);
        } catch (Throwable t) {
            return null;
        }
    }

    private static ContentResolver resolver() {
        Context ctx = appContext();
        return ctx == null ? null : ctx.getContentResolver();
    }

    /**
     * 取当前进程的 Application Context。
     *
     * 不能只依赖 RustBridge.sContext：那是 Hook 在注入 SystemUI 时塞进去的，
     * Flutter 前端进程里没人调用 setContext，拿到的永远是 null。
     * 前端进程本身就是一个正常 App，用 ActivityThread 反射一定拿得到。
     */
    static Context appContext() {
        Context c = RustBridge.context();
        if (c != null) return c;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            java.lang.reflect.Method m = at.getMethod("currentApplication");
            Object app = m.invoke(null);
            if (app instanceof Context) {
                return (Context) app;
            }
        } catch (Throwable ignored) { }
        return null;
    }
}