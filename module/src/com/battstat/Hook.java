package com.battstat;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;

import java.lang.reflect.Method;
import java.util.List;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * BattStat 入口。
 *
 * 三个 hook，分属两个进程：
 *   SystemUI：LayoutInflater.inflate（挂功率 View）、MiuiClock.updateTime（接管时钟）
 *   Settings：MiuiSettings.updateHeaderList（插入设置入口）
 *
 * 所有关键节点都写 /sdcard/Download/battstat_log.txt，
 * 这样没有 adb 也能看自检结果。
 */
public class Hook implements IXposedHookLoadPackage {

    private static final String TAG = "BattStat";
    private static final String PKG_SYSTEMUI = "com.android.systemui";
    private static final String PKG_SETTINGS = "com.android.settings";

    /**
     * SystemUI 进程可能上报的包名。
     *
     * 这是 v86 之前全部失败的总根源：LSPosed 在 SystemUI 主进程里
     * 传进来的 lp.packageName 是 "system"（Android 给 system uid 的标识），
     * 不是 "com.android.systemui"。日志实测：
     *   === LOAD system proc=com.android.systemui pid=6950 ===
     * 于是 PKG_SYSTEMUI.equals(lp.packageName) 恒为 false，
     * 整个 SystemUI 分支从未执行 —— 时钟 hook、StackedSignal、
     * SettingsObserver 一次都没装过。
     * 而功率之所以看起来正常，是因为它挂在 LayoutInflater 上，
     * 由另一条与本判断无关的路径触发。
     */
    private static boolean isSystemUiProcess(XC_LoadPackage.LoadPackageParam lp) {
        if (PKG_SYSTEMUI.equals(lp.processName)) return true;
        if (PKG_SYSTEMUI.equals(lp.packageName)) return true;
        // "system" 是本 ROM SystemUI 主进程上报的 packageName
        if ("system".equals(lp.packageName)
                && lp.processName != null
                && lp.processName.startsWith(PKG_SYSTEMUI)) return true;
        return false;
    }
    private static final String CLS_CLOCK =
            "com.android.systemui.statusbar.views.MiuiClock";
    private static final String CLS_CLOCK_ALT =
            "com.android.systemui.statusbar.policy.MiuiClock";
    private static final String CLS_MIUI_SETTINGS = "com.android.settings.MiuiSettings";

    /**
     * 类加载器兜底链。
     *
     * 实测日志：handleLoadPackage 的 first=false，说明 LSPosed 对同一进程
     * 回调了不止一次；此时 lp.classLoader 拿不到 MiuiClock 等类
     * （Hook FAIL: MiuiClock 两个路径都找不到），但类在 dex 里确实存在：
     *   Lcom/android/systemui/statusbar/views/MiuiClock;
     * 所以不能只信 lp.classLoader，要依次尝试当前进程真实使用的
     * PathClassLoader（ActivityThread 持有），再用系统 ClassLoader 兜底。
     */
    private static ClassLoader resolveLoader(ClassLoader fromLp) {
        if (canSeeSystemUi(fromLp)) return fromLp;
        for (int i = 0; i < 3; i++) {
            ClassLoader cl = probeLoader(i);
            if (canSeeSystemUi(cl)) return cl;
        }
        return fromLp;
    }

    private static boolean canSeeSystemUi(ClassLoader cl) {
        if (cl == null) return false;
        try {
            Class.forName(CLS_CLOCK, false, cl);
            return true;
        } catch (Throwable ignored) {
        }
        try {
            Class.forName("com.android.systemui.statusbar.views.MiuiBatteryMeterView",
                    false, cl);
            return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static ClassLoader probeLoader(int kind) {
        try {
            if (kind == 0) {
                // 当前进程的 Application classloader（最可靠）
                Class<?> at = Class.forName("android.app.ActivityThread");
                Object app = null;
                try {
                    java.lang.reflect.Method cur = at.getDeclaredMethod("currentApplication");
                    cur.setAccessible(true);
                    app = cur.invoke(null);
                } catch (Throwable ignored) {
                }
                if (app != null) {
                    ClassLoader cl = app.getClass().getClassLoader();
                    if (cl != null) return cl;
                }
            } else if (kind == 1) {
                // ActivityThread 里的 mInitialApplication / 系统 classloader
                Class<?> at = Class.forName("android.app.ActivityThread");
                java.lang.reflect.Method m = at.getDeclaredMethod("currentActivityThread");
                m.setAccessible(true);
                Object thread = m.invoke(null);
                if (thread != null) {
                    java.lang.reflect.Field f = at.getDeclaredField("mSystemContext");
                    f.setAccessible(true);
                    Object ctx = f.get(thread);
                    if (ctx != null) return ctx.getClass().getClassLoader();
                }
            } else {
                return ClassLoader.getSystemClassLoader();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }


    private static final java.util.Map<Object, ClockView.State> CLOCK_STATES =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    // ==================== Context 提取 ====================

    private static android.content.Context sCtx;

    /**
     * 拿当前进程的 Context。
     * 通过 hook Application.attach 获取，拿不到时返回 null。
     */
    public static android.content.Context currentContext() {
        return sCtx;
    }

    /** 在最早时机抓 Context */
    private static void hookContext(ClassLoader cl) {
        try {
            Class<?> appCls = cl.loadClass("android.app.Application");
            de.robv.android.xposed.XposedBridge.hookAllMethods(
                    appCls, "attach",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.thisObject instanceof android.content.Context) {
                                sCtx = (android.content.Context) param.thisObject;
                                SelfCheck.log("context captured: "
                                        + sCtx.getPackageName());
                                // Context 到手后再加载 Rust，确保 getSetting 可用
                                initRust(cl, sCtx, sCtx.getPackageName());

                                // ── 配置变化监听必须在 SystemUI 进程里立刻装上 ──
                                //
                                // 历史 bug（v83 及更早）：SettingsObserver.install()
                                // 只写在 PowerView.tryAttach() 里。也就是说，
                                // 「监听配置变化」这件基础设施，被绑定在
                                // 「功率 View 是否成功创建」上。一旦功率没 attach
                                // （开关关闭 / 找不到插入点 / tryAttach 抛异常），
                                // 整个 SettingsObserver 就不会安装，于是：
                                //   时钟开关改了没人管 -> 不实时生效
                                //   双卡开关改了没人管 -> 不撤销、连续开关重叠
                                //   而功率自己有独立刷新循环 -> 只有它正常
                                // 这才是「只有功率生效」的真正原因。
                                //
                                // 现在改为与具体功能无关，Context 一到手就装。
                                SettingsObserver.install(sCtx);
                            }
                        }
                    });
            SelfCheck.log("HOOK OK: Application.attach");
        } catch (Throwable t) {
            SelfCheck.log("HOOK FAIL: Application.attach -> " + t);
        }
    }

    // ==================== Rust 核心 ====================

    /** Rust 是否加载成功。失败时退回原有 Java 实现，不影响功能。 */
    private static boolean sRustOk = false;
    private static boolean sRustTried = false;

    /**
     * 加载 Rust .so 并移交控制权。
     *
     * System.loadLibrary 会在 APK 的 lib/<abi>/ 下找；
     * LSPosed 模块的 .so 需要显式给出路径，所以优先直接 load 绝对路径。
     */
    /**
     * 加载 Rust .so。
     *
     * LSPosed 模块与普通 App 不同：模块 APK 不会被正常安装，
     * getApplicationInfo().sourceDir 指向的是**宿主进程**（SystemUI）的 APK，
     * 里面当然没有我们的 .so。所以：
     *
     *   1) 从模块自身的 xposed_init 所在 APK 取 .so
     *   2) 解压到可写目录（模块私有目录 /data/data/<宿主>/… 不可写，用 files）
     *   3) System.load(绝对路径)
     *
     * 任何一步失败都退回 Java 实现，不影响功能。
     */
    private static void initRust(ClassLoader cl, android.content.Context ctx, String pkg) {
        if (sRustTried) return;
        sRustTried = true;

        // 配置路径必须在任何一次 Prefs 读之前切到「跨进程共享」的那一份，
        // 否则这里读到的是 /sdcard/Download/ 的旧文件，
        // 而前端写的是自己的外部私有目录 —— 两边永远不同步。
        // 放在 initRust 最前面：它由 Application.attach 触发，
        // 早于任何 PowerView / ClockView 的读配置。
        try {
            Prefs.adoptSharedPath(ctx);
        } catch (Throwable t) {
            SelfCheck.log("adoptSharedPath threw: " + t);
        }

        try {
            java.io.File soFile = extractSo(ctx);
            boolean loaded = false;
            String how = "";

            if (soFile != null && soFile.exists()) {
                try {
                    System.load(soFile.getAbsolutePath());
                    loaded = true;
                    how = "extracted:" + soFile.getAbsolutePath();
                } catch (Throwable t) {
                    SelfCheck.log("load(absolute) failed: " + t);
                }
            }

            // 兜底：若 .so 恰好被系统解压过（extractNativeLibs=true）
            if (!loaded) {
                try {
                    System.loadLibrary("battstat");
                    loaded = true;
                    how = "loadLibrary";
                } catch (Throwable t) {
                    SelfCheck.log("loadLibrary failed: " + t);
                }
            }

            if (!loaded) {
                SelfCheck.log("Rust: .so 加载失败，使用 Java 实现");
                return;
            }

            RustBridge.setContext(ctx);
            sRustOk = RustBridge.init(pkg);
            SelfCheck.log("Rust: loaded via " + how
                    + " init=" + sRustOk
                    + " version=" + (sRustOk ? RustBridge.version() : "n/a"));
        } catch (Throwable t) {
            sRustOk = false;
            SelfCheck.log("Rust init failed: " + t);
        }
    }

    /**
     * 把 .so 从模块 APK 解出来放到可执行目录。
     *
     * 模块 APK 的真实路径来自 ModulePath 反射；拿不到时用本类
     * 的 ClassLoader 资源定位，再不行就直接扫常见目录。
     */
    private static java.io.File extractSo(android.content.Context ctx) {
        java.io.File cacheDir = null;
        try {
            if (ctx != null) {
                cacheDir = ctx.getDir("battstat_native", android.content.Context.MODE_PRIVATE);
            }
        } catch (Throwable ignored) { }
        if (cacheDir == null) {
            // SystemUI 私有目录不可用时退化到 /data/local/tmp
            cacheDir = new java.io.File("/data/local/tmp/battstat_native");
        }
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            SelfCheck.log("cannot create dir: " + cacheDir);
        }

        java.io.File out = new java.io.File(cacheDir, "libbattstat.so");

        // 已解压且大小一致就复用
        try {
            if (out.exists() && out.length() > 10000) {
                return out;
            }
        } catch (Throwable ignored) { }

        // 找模块 APK 路径
        String apkPath = moduleApkPath();
        if (apkPath == null) {
            SelfCheck.log("module apk path unknown, cannot extract .so");
            return null;
        }

        java.util.zip.ZipFile zf = null;
        java.io.InputStream in = null;
        java.io.FileOutputStream fos = null;
        try {
            zf = new java.util.zip.ZipFile(apkPath);
            java.util.zip.ZipEntry e = zf.getEntry("lib/arm64-v8a/libbattstat.so");
            if (e == null) {
                SelfCheck.log("no lib/arm64-v8a/libbattstat.so in " + apkPath);
                return null;
            }
            in = zf.getInputStream(e);
            fos = new java.io.FileOutputStream(out);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
            }
            fos.flush();
            SelfCheck.log("extracted .so -> " + out.getAbsolutePath()
                    + " (" + out.length() + " bytes)");
            // 必须可执行
            out.setReadable(true, false);
            out.setExecutable(true, false);
            return out;
        } catch (Throwable t) {
            SelfCheck.log("extract .so failed: " + t);
            return null;
        } finally {
            try { if (fos != null) fos.close(); } catch (Throwable ignored) { }
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
            try { if (zf != null) zf.close(); } catch (Throwable ignored) { }
        }
    }

    /**
     * 拿本模块 APK 的真实路径。
     *
     * 实测结论（v47 实机日志）：
     *   LspModuleClassLoader 下 CodeSource 拿不到路径，
     *   但 ClassLoader.toString() 里直接带着：
     *
     *   LspModuleClassLoader[module=/data/app/~~xxx/com.battstat-xxx/base.apk, o1[...]]
     *
     * 所以优先解析 ClassLoader 的描述串，这是唯一被证实可用的途径。
     */
    private static String moduleApkPath() {
        // 方法一（实测有效）：解析 ClassLoader.toString() 里的 module= 字段
        try {
            String desc = Hook.class.getClassLoader().toString();
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("module=([^,\\]]+\\.apk)")
                    .matcher(desc);
            if (m.find()) {
                String p = m.group(1).trim();
                if (new java.io.File(p).exists()) {
                    return p;
                }
            }
        } catch (Throwable ignored) { }

        // 方法二：CodeSource（部分环境有效）
        try {
            java.security.CodeSource cs =
                    Hook.class.getProtectionDomain().getCodeSource();
            if (cs != null && cs.getLocation() != null) {
                String p = cs.getLocation().getPath();
                if (p != null) {
                    if (p.startsWith("file:")) {
                        p = p.substring(5);
                    }
                    int bang = p.indexOf("!/");
                    if (bang > 0) p = p.substring(0, bang);
                    if (p.endsWith(".apk") && new java.io.File(p).exists()) {
                        return p;
                    }
                }
            }
        } catch (Throwable ignored) { }

        // 方法三：包管理器（模块已作为 App 安装时有效）
        try {
            if (sCtx != null) {
                // 包名不能写死：单包是 com.battstat.battstat，小模块是 com.battstat。
                // 写死会让另一种形态取不到 sourceDir → 找不到 .so → 退回 Java 实现。
                android.content.pm.ApplicationInfo ai = sCtx.getPackageManager()
                        .getApplicationInfo(SettingsEntry.modulePackage(sCtx), 0);
                if (ai != null && ai.sourceDir != null) {
                    return ai.sourceDir;
                }
            }
        } catch (Throwable ignored) { }

        return null;
    }

    /** 供其他类判断是否走 Rust 通道 */
    public static boolean rustReady() {
        return sRustOk;
    }

    /**
     * 立即用当前配置重渲染所有已知时钟实例。
     * 设置变化时由 SettingsObserver 调用，避免等下一次 updateTime。
     */
    public static void refreshClocks() {
        try {
            int total = CLOCK_STATES.size();
            int rendered = 0;
            int skipped = 0;
            int restored = 0;
            for (java.util.Map.Entry<Object, ClockView.State> e : CLOCK_STATES.entrySet()) {
                Object k = e.getKey();
                ClockView.State st = e.getValue();
                if (!(k instanceof android.widget.TextView) || st == null) { skipped++; continue; }
                android.widget.TextView tv = (android.widget.TextView) k;
                if (!tv.isAttachedToWindow()) { skipped++; continue; }
                // 先看开关：关闭时只复原、不渲染。
                // 旧实现无条件 render()，虽然 renderInner 内部也会再查一次开关并
                // restore()，但那条路径会多跑一次 capture/样式计算，
                // 且日志上「restored」和「rendered=4」挤在同一毫秒，看不出真实意图。
                android.content.Context ctx = tv.getContext();
                if (ctx == null) {
                    // 拿不到 Context 就无从判断开关。
                    // 之前这里默认 on=true，结果 ctx 为 null 的那个实例
                    // 永远走 render —— 表现为 total=4 但 restored=3、rendered=1，
                    // 也就是「开关关了仍有一个时钟保留自定义样式」。
                    // 判断不了就不动它，并计入 skipped，让日志能看出是这一种情况。
                    skipped++;
                    continue;
                }
                boolean on;
                try {
                    on = Prefs.clockEnabled(ctx.getContentResolver(), st.loc);
                } catch (Throwable t) {
                    skipped++;
                    continue;
                }
                if (!on) {
                    ClockView.restore(st, tv);
                    restored++;
                    continue;
                }
                ClockView.render(st, tv);
                rendered++;
            }
            // 这条日志是判断「时钟开关为什么不能实时生效」的唯一依据：
            // total=0   → CLOCK_STATES 空（updateTime 没跑过或 State 没建）
            // skipped>0 → 有实例但 not attached，refresh 无法作用到它
            // restored>0→ 开关关闭，本次是撤销而不是渲染
            SelfCheck.log("refreshClocks: total=" + total
                    + " rendered=" + rendered + " restored=" + restored
                    + " skipped=" + skipped
                    + " proc=" + android.os.Process.myPid());
        } catch (Throwable t) {
            SelfCheck.log("refreshClocks failed: " + t);
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) throws Throwable {
        // 这行必须是最早的输出之一。
        // 如果日志文件写不进去（早期存储未就绪），至少 xposedLog 里有记录，
        // 可以从 LSPosed 的日志里确认「模块是否注入了这个进程」。
        // 之前连续多次误判「SystemUI 没注入」，就是因为文件日志被 sDead 打死、
        // 而 xposedLog 也没打这行，两边都看不到。
        SelfCheck.log("=== LOAD " + lp.packageName
                + " proc=" + lp.processName
                + " pid=" + android.os.Process.myPid()
                + " ===");
        SelfCheck.log("handleLoadPackage pkg=" + lp.packageName
                + " proc=" + lp.processName
                + " first=" + lp.isFirstApplication);

        // SystemUI 判定必须用 isSystemUiProcess()，不能直接比 packageName。
        // 本 ROM 的 SystemUI 主进程上报 packageName="system"，
        // 旧的 PKG_SYSTEMUI.equals(lp.packageName) 恒 false，整个分支从未执行。
        if (isSystemUiProcess(lp)) {
            SelfCheck.section("SystemUI " + lp.processName
                    + " pkg=" + lp.packageName);

            // LSPosed 对同一进程可能回调多次（日志 first=false），
            // 此时 lp.classLoader 看不到 MiuiClock 等类。
            // 先解析出真正能看到 SystemUI 类的 loader，再往下 hook。
            ClassLoader cl = resolveLoader(lp.classLoader);
            boolean lpOk = canSeeSystemUi(lp.classLoader);
            boolean finalOk = canSeeSystemUi(cl);
            SelfCheck.log("loader: lp=" + lpOk + " resolved=" + finalOk
                    + " same=" + (cl == lp.classLoader)
                    + " name=" + (cl == null ? "null" : cl.getClass().getName()));
            if (!finalOk) {
                SelfCheck.log("loader: 所有来源都看不到 SystemUI 类，本次注入跳过");
            }

            // 分步打点：任何一步抛未捕获异常，都能从日志看出卡在哪。
            // 之前 StackedSignal.install 排在最后且无任何输出，
            // 无法区分「没被调用」和「调用了但内部静默返回」。
            try {
                hookContext(cl);
                SelfCheck.log("step: hookContext done");
            } catch (Throwable t) {
                SelfCheck.log("step: hookContext THREW " + t);
            }
            try {
                hookInflate();
                SelfCheck.log("step: hookInflate done");
            } catch (Throwable t) {
                SelfCheck.log("step: hookInflate THREW " + t);
            }
            try {
                hookClock(cl);
                SelfCheck.log("step: hookClock done");
            } catch (Throwable t) {
                SelfCheck.log("step: hookClock THREW " + t);
            }
            try {
                StackedSignal.install(cl);
                SelfCheck.log("step: StackedSignal.install returned");
            } catch (Throwable t) {
                SelfCheck.log("step: StackedSignal.install THREW " + t);
            }
            try {
                SettingsObserver.install(sCtx);
                SelfCheck.log("step: SettingsObserver.install returned");
            } catch (Throwable t) {
                SelfCheck.log("step: SettingsObserver THREW " + t);
            }
            return;
        }

        if (PKG_SETTINGS.equals(lp.packageName)) {
            if (!PKG_SETTINGS.equals(lp.processName)) {
                SelfCheck.log("skip sub-process " + lp.processName);
                return;
            }
            SelfCheck.section("Settings " + lp.processName);
            hookContext(lp.classLoader);
            hookSettingsHeader(lp.classLoader);
            hookSettingsPage(lp.classLoader);
        }
    }

    // ==================== SystemUI: inflate ====================

    private void hookInflate() {
        try {
            Method m = LayoutInflater.class.getDeclaredMethod(
                    "inflate", int.class, android.view.ViewGroup.class, boolean.class);
            de.robv.android.xposed.XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object r = param.getResult();
                    if (r instanceof View) {
                        try {
                            PowerView.tryAttach((View) r);
                        } catch (Throwable t) {
                            SelfCheck.log("tryAttach threw: " + t);
                        }
                    }
                }
            });
            SelfCheck.log("HOOK OK: LayoutInflater.inflate(int,ViewGroup,boolean)");
        } catch (Throwable t) {
            SelfCheck.log("HOOK FAIL: inflate -> " + t);
        }
    }

    // ==================== SystemUI: clock ====================

    private void hookClock(ClassLoader cl) {
        Class<?> clockCls = tryFind(cl, CLS_CLOCK);
        if (clockCls == null) {
            SelfCheck.log("NOT FOUND: " + CLS_CLOCK + "，尝试备选路径");
            clockCls = tryFind(cl, CLS_CLOCK_ALT);
        }
        if (clockCls == null) {
            SelfCheck.log("HOOK FAIL: MiuiClock 两个路径都找不到，时钟功能不可用");
            return;
        }
        SelfCheck.log("FOUND: " + clockCls.getName()
                + " (super=" + (clockCls.getSuperclass() == null ? "?" : clockCls.getSuperclass().getName()) + ")");

        // 自检：把 updateTime 及同类方法列出来
        try {
            Method[] all = clockCls.getDeclaredMethods();
            StringBuilder sb = new StringBuilder();
            for (Method m : all) {
                String n = m.getName();
                if (n.toLowerCase().contains("updatetime") || n.toLowerCase().contains("clock")) {
                    sb.append(n).append("(");
                    Class<?>[] ps = m.getParameterTypes();
                    for (int i = 0; i < ps.length; i++) {
                        if (i > 0) sb.append(",");
                        sb.append(ps[i].getSimpleName());
                    }
                    sb.append(") ");
                }
            }
            SelfCheck.log("methods: " + sb);
        } catch (Throwable t) {
            SelfCheck.log("list methods failed: " + t);
        }

        // 自检：确认 mMiuiStatusBarClockController 字段存在
        try {
            java.lang.reflect.Field f = clockCls.getDeclaredField("mMiuiStatusBarClockController");
            SelfCheck.log("FIELD OK: mMiuiStatusBarClockController : "
                    + f.getType().getName());
        } catch (Throwable t) {
            SelfCheck.log("FIELD MISSING: mMiuiStatusBarClockController -> "
                    + t.getClass().getSimpleName()
                    + "，时钟将走 SimpleDateFormat 兜底");
        }

        try {
            Method m = clockCls.getDeclaredMethod("updateTime");
            de.robv.android.xposed.XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object self = param.thisObject;
                    if (!(self instanceof android.widget.TextView)) {
                        SelfCheck.log("updateTime: thisObject 不是 TextView -> "
                                + (self == null ? "null" : self.getClass().getName()));
                        return;
                    }
                    android.widget.TextView clock = (android.widget.TextView) self;

                    ClockView.State st = CLOCK_STATES.get(self);
                    if (st == null) {
                        ClockLocation loc = ClockView.locate(clock);
                        if (loc == null) {
                            // 未识别时钟实例：静默跳过（每分钟整点会刷 5 条，纯噪音）
                            return;
                        }
                        st = new ClockView.State(clock, loc);
                        CLOCK_STATES.put(self, st);
                        SelfCheck.log("CLOCK ATTACHED: loc=" + loc.name + " id=" + clock.getId());
                    }
                    ClockView.render(st, clock);
                }
            });
            SelfCheck.log("HOOK OK: MiuiClock.updateTime");
        } catch (Throwable t) {
            SelfCheck.log("HOOK FAIL: updateTime -> " + t);
        }

        // 事件驱动取色：时钟改色的瞬间同步功率颜色。
        // 照抄原包 MiuiSystemUiClockTintHook；不装这个就只能靠轮询，最慢差 2.5 秒。
        PowerView.hookClockTint(clockCls);
    }

    // ==================== Settings: 借用宿主 Fragment 注入设置项 ====================

    /**
     * 原包的做法：header.fragment 指向 Settings 自己已有的
     * com.android.settings.IconDisplayCustomizationSettings，
     * 再 hook 它的 onResume，往 PreferenceScreen 里追加设置项。
     *
     * 这样界面完全是系统设置原生样式——不是我自绘的那种。
     */
    private static final String CLS_HOST_FRAGMENT =
            "com.android.settings.IconDisplayCustomizationSettings";

    private void hookSettingsPage(ClassLoader cl) {
        Class<?> cls = tryFind(cl, CLS_HOST_FRAGMENT);
        if (cls == null) {
            SelfCheck.log("HOOK FAIL: 找不到 " + CLS_HOST_FRAGMENT + "，设置页将走 intent 跳转");
            return;
        }
        SelfCheck.log("FOUND host fragment: " + cls.getName());
        try {
            Method m = cls.getDeclaredMethod("onResume");
            de.robv.android.xposed.XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        SettingsPage.install(param.thisObject);
                    } catch (Throwable t) {
                        SelfCheck.log("inject page failed: " + t);
                    }
                }
            });
            SelfCheck.log("HOOK OK: " + CLS_HOST_FRAGMENT + ".onResume -> inject settings page");
        } catch (Throwable t) {
            SelfCheck.log("HOOK FAIL: onResume -> " + t);
        }
    }

    private Class<?> tryFind(ClassLoader cl, String name) {
        try {
            return XposedHelpers.findClass(name, cl);
        } catch (Throwable t) {
            return null;
        }
    }

    // ==================== Settings: header ====================

    private void hookSettingsHeader(ClassLoader cl) {
        Class<?> cls = tryFind(cl, CLS_MIUI_SETTINGS);
        if (cls == null) {
            SelfCheck.log("HOOK FAIL: 找不到 " + CLS_MIUI_SETTINGS);
            return;
        }
        SelfCheck.log("FOUND: " + cls.getName());

        try {
            Method m = cls.getDeclaredMethod("updateHeaderList", List.class);
            de.robv.android.xposed.XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object arg = param.args[0];
                        if (!(arg instanceof List)) {
                            SelfCheck.log("updateHeaderList: 参数不是 List");
                            return;
                        }
                        Object self = param.thisObject;
                        if (!(self instanceof Context)) {
                            SelfCheck.log("updateHeaderList: thisObject 不是 Context");
                            return;
                        }
                        SettingsEntry.install((Context) self, (List<?>) arg);
                    } catch (Throwable t) {
                        SelfCheck.log("insert header threw: " + t);
                    }
                }
            });
            SelfCheck.log("HOOK OK: MiuiSettings.updateHeaderList(List)");
        } catch (Throwable t) {
            SelfCheck.log("HOOK FAIL: updateHeaderList -> " + t);
        }
    }
}
