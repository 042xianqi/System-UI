package com.battstat;

/**
 * Rust ↔ Java 的唯一桥。
 *
 * ── 设计原则 ──────────────────────────────────────────────────
 * Java 侧只提供「能力」（能读什么、能写什么），
 * 所有「什么时候做、做什么、怎么算」都在 Rust 里。
 *
 * 加新功能时：
 *   - 能复用下面已有方法 → 只改 Rust，Java 一行不用动
 *   - 需要新能力 → 在 ABILITIES 区加一个方法，Rust 里调它
 *
 * ── 线程约定 ──────────────────────────────────────────────────
 * 所有方法都可能被 Rust 从任意线程调用。
 * 涉及 View 的方法必须在主线程；需要时用 postToMain。
 */
public final class RustBridge {

    private RustBridge() { }

    // ==================== 初始化 ====================

    /**
     * 加载 Rust 库并交给它控制权。
     * 由 Hook 在 handleLoadPackage 里调用一次。
     *
     * @return true 表示 Rust 已接管；false 表示退化为纯 Java 模式
     */
    public static native boolean init(String packageName);

    /** Rust 侧版本号，用于确认 .so 与 Java 代码匹配 */
    public static native String version();

    // ==================== 日志 ====================

    /**
     * 指定 Rust 日志文件路径。
     *
     * 前端进程（com.battstat.battstat）受 scoped storage 限制，
     * 写不了 /sdcard/Download，必须由 Java 告诉 Rust 一个可写路径。
     * 传 getFilesDir()/battstat_log.txt 这类 app 私有路径。
     */
    public static native void setLogFile(String path);

    /** 当前生效的日志文件路径 */
    public static native String logFilePath();
    /** 写日志到 /sdcard/Download/battstat_log.txt，并镜像到 logcat */
    public static native void log(String msg);

    // ==================== 时钟 ====================

    /**
     * 时钟渲染入口。Rust 决定全部样式与文本。
     *
     * @param clock     系统时钟 TextView（MiuiClock 实例）
     * @param location  0=状态栏 1=通知栏
     * @param hour/min/sec 当前时间，由 Java 从系统读取后传入
     * @return 是否接管（false 时 Java 保持原生渲染）
     */
    public static native boolean onClockRender(
            android.widget.TextView clock, int location, int hour, int min, int sec);

    // ==================== 功率 ====================

    /**
     * 功率视图创建后调用一次，由 Rust 决定初始样式。
     *
     * @param tv     我们插入的 TextView
     * @param isShade 是否通知栏位置
     */
    public static native void onPowerAttach(android.widget.TextView tv, boolean isShade);

    /**
     * 电量数据变化时调用，Rust 负责格式化与显示判定。
     *
     * @param tempRaw   0.1℃ 单位
     * @param voltageMv mV
     * @param currentUa µA，负数为放电
     * @param status    BatteryManager 状态码
     * @param keyguardLocked 是否锁屏
     */
    public static native void onBatteryChanged(
            int tempRaw, int voltageMv, int currentUa, int status, boolean keyguardLocked);

    /** 时钟 tint 变化，Rust 决定功率文字跟不跟随 */
    public static native void onClockTintChanged(int color);

    // ==================== 设置变更 ====================

    /** 设置项变化，Rust 自行读配置并决定重渲染什么 */
    public static native void onSettingsChanged(String key);

    // ==================== 双卡信号 ====================

    /**
     * 信号图标 drawable 即将被系统设置时调用。
     * Rust 返回 >0 表示「用这个 resId 替换」，0 表示不改动。
     *
     * @param subId    卡槽 subscription id
     * @param rawResId 系统原本要设的 resId（可从 ImageView.getTag 拿到）
     */
    public static native int onSignalResId(int subId, int rawResId);

    // ==================== 以下是供 Rust 调用的能力 ====================

    /** 当前进程 Context（SystemUI 或 Settings） */
    public static android.content.Context context() {
        return sContext;
    }

    private static android.content.Context sContext;

    public static void setContext(android.content.Context ctx) {
        sContext = ctx;
    }

    /** 从 Settings.System 读 int，读不到返回 def */
    public static int getSettingInt(String key, int def) {
        try {
            android.content.ContentResolver cr = sContext.getContentResolver();
            return android.provider.Settings.System.getInt(cr, key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    /** 从 Settings.System 读 String */
    public static String getSettingString(String key, String def) {
        try {
            android.content.ContentResolver cr = sContext.getContentResolver();
            String v = android.provider.Settings.System.getString(cr, key);
            return v == null ? def : v;
        } catch (Throwable t) {
            return def;
        }
    }

    public static boolean getSettingBool(String key, boolean def) {
        return getSettingInt(key, def ? 1 : 0) != 0;
    }
    /**
     * 按 Prefs 的完整读取顺序读 int（文件 → Global → System）。
     *
     * 与 getSettingInt 的区别：那个只读 Settings.System，而本 ROM 会拦截
     * 普通应用写自定义键，实际值只落在共享文件里。前端要读回自己的配置
     * （比如「是否在系统设置显示入口」）必须走这里，否则永远读到默认值。
     */
    public static int readPrefInt(String key, int def) {
        try {
            android.content.Context ctx = sContext;
            if (ctx == null) return def;
            return Prefs.getInt(ctx.getContentResolver(), key, def);
        } catch (Throwable t) {
            SelfCheck.log("readPrefInt " + key + " failed: " + t);
            return def;
        }
    }
    /**
     * 写 int 配置。走 Prefs，即 Settings.System + 文件双写。
     *
     * 为什么不直接 Settings.System.putInt：本 ROM 会拦截普通应用写自定义键
     * （"You cannot keep your settings in the secure settings"），
     * Prefs 已经处理了这个降级，写文件后 SystemUI 仍能读到。
     *
     * 注意：Flutter 前端进程（com.battstat.battstat）和被注入的 SystemUI
     * 是两个进程，靠同一个 Settings.System key + 同一个文件同步。
     */
    public static boolean putSettingInt(String key, int value) {
        try {
            android.content.Context ctx = sContext;
            if (ctx == null) {
                SelfCheck.log("putSettingInt " + key + " failed: no context");
                return false;
            }
            return Prefs.putInt(ctx.getContentResolver(), key, value);
        } catch (Throwable t) {
            SelfCheck.log("putSettingInt " + key + " failed: " + t);
            return false;
        }
    }

    /** 写 String 配置。同上。 */
    public static boolean putSettingString(String key, String value) {
        try {
            android.content.Context ctx = sContext;
            if (ctx == null) {
                SelfCheck.log("putSettingString " + key + " failed: no context");
                return false;
            }
            return Prefs.putString(ctx.getContentResolver(), key, value);
        } catch (Throwable t) {
            SelfCheck.log("putSettingString " + key + " failed: " + t);
            return false;
        }
    }

    /** 按名字取 Typeface，name 无效时回退 default */
    public static android.graphics.Typeface typeface(String name, int style) {
        try {
            return android.graphics.Typeface.create(name, style);
        } catch (Throwable t) {
            return android.graphics.Typeface.create(
                    android.graphics.Typeface.DEFAULT, style);
        }
    }

    /** 读资源 dimens 之类的 dp 值，供 Rust 做布局计算 */
    public static float dpToPx(float dp) {
        try {
            return dp * sContext.getResources().getDisplayMetrics().density;
        } catch (Throwable t) {
            return dp;
        }
    }

    /** 把 Runnable 抛到主线程 */
    public static void postToMain(Runnable r) {
        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
        } catch (Throwable t) {
            try { r.run(); } catch (Throwable ignored) { }
        }
    }

    // ==================== 菜单（Flutter 前端的唯一数据源）====================

    /**
     * 完整菜单 JSON。分组、标题、范围、默认值、选项全部由 Rust 决定，
     * Flutter 只按 JSON 画界面。
     *
     * 返回 null 表示 Rust 不可用，Flutter 会显示错误而不是假装正常。
     */
    public static native String menuJson();

    /**
     * 写配置。值统一以字符串传，由 Rust 按 key 的类型决定 putInt 还是 putString。
     *
     * @return true 表示已写入
     */
    public static native boolean setConfig(String key, String value);

    /** 引擎状态文本，例如 "Rust 0.1.0 已接管" */
    public static native String engineInfo();

    /** 强制状态栏重新布局（LiveRefresh 的等价能力） */
    public static void requestStatusBarRelayout() {
        LiveRefresh.nudge();
    }

    /**
     * Flutter 前端专用初始化。
     *
     * 与 init(packageName) 分开的原因：init 是给被注入进程（SystemUI/Settings）
     * 用的，里面会标记「Rust 已接管状态栏」。前端只是要菜单和读写配置，
     * 不该把那个标记置上，否则引擎信息会误报。
     */
    public static boolean initForUi(android.content.Context ctx) {
        if (ctx == null) return false;
        sContext = ctx.getApplicationContext();
        try {
            System.loadLibrary("battstat");
        } catch (Throwable t) {
            SelfCheck.log("loadLibrary battstat failed: " + t);
            return false;
        }
        // 走一次 init，让 Rust 拿到 JavaVM 和 Bridge Class 引用，
        // 否则 state::vm() 为空，getSettingXxx 全部返回默认值。
        try {
            boolean ok = init(ctx.getPackageName());
            UiLog.i("RustBridge", "initForUi rust init = " + ok
                    + ", version=" + (ok ? version() : "n/a"));
            return ok;
        } catch (Throwable t) {
            UiLog.e("RustBridge", "initForUi failed: " + t);
            return false;
        }
    }
}

