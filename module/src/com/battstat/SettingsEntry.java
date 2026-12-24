package com.battstat;

import android.content.Context;
import android.content.Intent;

import java.lang.reflect.Field;
import java.util.List;

import de.robv.android.xposed.XposedHelpers;

/**
 * 往系统设置首页 header 列表里插一条「BattStat」入口。
 *
 * 结构照搬原包 SymphonyHookSettingsPanel.installHomepageEntry：
 *   new Header() → 填字段 → 插到「我的设备」后面
 *
 * 三处与原件不同（每处都有理由）：
 *  1. hook 点：原包 hook MiuiSettings.AddGoogleSettingsHeaders(List)V，
 *     但那方法只在 IS_GLOBAL_BUILD 时调用（国内版不走）。
 *     改 hook MiuiSettings.updateHeaderList(List)V —— public，总入口。
 *  2. 用 intent 不用 fragment：fragment 在 Settings 进程里加载，
 *     找不到 com.battstat.SettingsActivity；intent 可跨进程。
 *  3. 字段设置走 setDeclaredField：Header 的字段可能是 public 也可能是包私有，
 *     只用 getField 会漏。
 */
public final class SettingsEntry {

    private static final String TAG = "BattStat";
    /** 显示名称。改这一处即可，入口标题与去重判断都用它。 */
    public static final String APP_NAME = "开洋宝宝";

    /**
     * 本 APK 的 applicationId。
     *
     * 同一份源码编出两种产物，包名不同：
     *   单包（模块+Flutter） = com.battstat.battstat
     *   小模块（只有 hook）  = com.battstat
     * 而 Java 类始终在 com.battstat 包下。
     *
     * 系统设置进程里拿不到「我们自己的」Context（getPackageName() 返回的是
     * com.android.settings），所以不能靠 Context 取，只能查包管理器：
     * 依次探测候选包名，取第一个真的装着的。
     *
     * 写死单包名会让小模块的入口指向一个不存在的包 → 点了没反应。
     */
    public static final String PKG_SINGLE = "com.battstat.battstat";
    public static final String PKG_MODULE = "com.battstat";
    /** 单包优先（功能完整），退到小模块。 */
    private static final String[] PKG_CANDIDATES = {PKG_SINGLE, PKG_MODULE};

    private static volatile String sResolvedPkg;

    /**
     * 解析本模块真实的包名。解析失败时退回单包名（至少不比写死更差）。
     */
    public static String modulePackage(Context ctx) {
        String cached = sResolvedPkg;
        if (cached != null) return cached;

        if (ctx != null) {
            try {
                android.content.pm.PackageManager pm = ctx.getPackageManager();
                for (String pkg : PKG_CANDIDATES) {
                    try {
                        android.content.pm.ApplicationInfo ai =
                                pm.getApplicationInfo(pkg, 0);
                        if (ai != null) {
                            sResolvedPkg = pkg;
                            SelfCheck.log("module package resolved: " + pkg);
                            return pkg;
                        }
                    } catch (Throwable ignored) { }
                }
            } catch (Throwable t) {
                SelfCheck.log("modulePackage probe failed: " + t);
            }
        }
        SelfCheck.log("module package unresolved, fallback " + PKG_SINGLE);
        return PKG_SINGLE;
    }
    private static final String HEADER_CLASS =
            "com.android.settingslib.miuisettings.preference.PreferenceActivity$Header";
    private static final String MARKER_ACTION = "com.battstat.SETTINGS_ENTRY";

    /** 与 Flutter 设置页的 _kEntryVisible 必须是同一个字符串 */
    public static final String KEY_ENTRY_VISIBLE = "battstat_system_settings_entry_visible";

    private SettingsEntry() { }

    /**
     * 是否在系统设置首页显示本模块入口。
     *
     * 默认显示：用户装了模块就是想用它，没写过配置时不该是隐藏状态。
     * 走 Prefs.getInt 而不是自己读文件，这样与状态栏侧的数据来源一致
     * （文件 → Global → System 的完整降级顺序）。
     */
    private static boolean entryEnabled(Context ctx) {
        try {
            return Prefs.getInt(ctx.getContentResolver(), KEY_ENTRY_VISIBLE, 1) != 0;
        } catch (Throwable t) {
            // 读失败按「显示」处理：宁可多一个入口，也不要让用户找不到设置
            return true;
        }
    }

    public static void install(Context ctx, List<?> headers) {
        if (headers == null || headers.isEmpty()) return;

        try {
            // 用户在 App 设置页把「在系统设置中显示」关掉后，这里直接返回，
            // 首页就不再出现入口。必须在 alreadyInstalled 之前判，
            // 否则已经插过一次的会话关掉开关后仍然能看到。
            if (!entryEnabled(ctx)) {
                return;
            }

            if (alreadyInstalled(headers)) return;

            int anchor = findAnchorIndex(ctx, headers);
            boolean fallbackEnd = false;
            if (anchor < 0) {
                // 没找到锚点：追加到末尾。宁可位置不完美，也不要没有入口。
                SelfCheck.log("no anchor, fallback: append at end");
                fallbackEnd = true;
            }

            Object header = buildHeader(ctx);
            if (header == null) return;

            if (!isMutable(headers)) {
                SelfCheck.log("header list is immutable ("
                        + headers.getClass().getName() + "), cannot insert");
                return;
            }

            @SuppressWarnings("unchecked")
            List<Object> list = (List<Object>) headers;
            int at = fallbackEnd ? list.size() : anchor + 1;
            list.add(at, header);

            SelfCheck.log("settings entry inserted at " + at
                    + " (total " + list.size() + ")");
        } catch (Throwable t) {
            SelfCheck.log("install entry failed: " + t);
        }
    }

    /**
     * 幂等检查。
     * 不只查 intent（Header 可能不直接用 intent 字段），
     * 同时查 title 字符串，双保险。
     */
    private static boolean alreadyInstalled(List<?> headers) {
        for (Object h : headers) {
            if (h == null) continue;
            try {
                Object title = readField(h, "title");
                if (title instanceof CharSequence
                        && APP_NAME.contentEquals((CharSequence) title)) {
                    return true;
                }
            } catch (Throwable ignored) { }
            try {
                Object intent = readField(h, "intent");
                if (intent instanceof Intent
                        && MARKER_ACTION.equals(((Intent) intent).getAction())) {
                    return true;
                }
            } catch (Throwable ignored) { }
        }
        return false;
    }

    /** 探测 List 是否可增删（Arrays.asList / unmodifiableList 不可） */
    private static boolean isMutable(List<?> list) {
        String n = list.getClass().getName();
        if (n.contains("Arrays$ArrayList") || n.contains("Unmodifiable")
                || n.contains("ImmutableCollections")) {
            return false;
        }
        try {
            @SuppressWarnings("unchecked")
            List<Object> raw = (List<Object>) list;
            int before = raw.size();
            raw.add(null);
            if (raw.size() == before + 1) {
                raw.remove(before);
                return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 锚点定位，照抄原包 findMyDeviceIndex / findMoreSettingsIndex 的思路：
     * 不比对 title 文本（MIUI 的 title 是资源引用，常未解析），
     * 而是读 header 的 id 字段（资源 int），用 getResourceEntryName 拿资源名匹配。
     * 返回「应插在其后」的下标；-1 表示没找到，调用方决定兜底策略。
     */
    private static int findAnchorIndex(Context ctx, List<?> headers) {
        int moreSettings = -1;
        for (int i = 0; i < headers.size(); i++) {
            Object h = headers.get(i);
            if (h == null) continue;
            String resName = idResourceName(ctx, h);
            if (resName == null) continue;
            String n = resName.toLowerCase(java.util.Locale.ROOT);
            if (n.contains("my_device")) return i;
            if (n.contains("more_settings") || n.contains("other_personal_settings")) {
                if (moreSettings < 0) moreSettings = i;
            }
        }
        // 兜底：打印前几个 header 的资源名，便于诊断
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < headers.size() && i < 12; i++) {
            Object h = headers.get(i);
            if (h == null) { sb.append("null "); continue; }
            String rn = idResourceName(ctx, h);
            Object title = readField(h, "title");
            sb.append(i).append("=").append(rn == null ? "?" : rn)
              .append("/").append(title == null ? "?" : title.toString())
              .append(" ");
        }
        SelfCheck.log("headers: " + sb);
        return moreSettings;
    }

    /** 读 header 的 id 字段并解析为资源名；非资源 id 返回 null */
    private static String idResourceName(Context ctx, Object header) {
        try {
            Object id = readField(header, "id");
            if (!(id instanceof Number)) return null;
            int v = ((Number) id).intValue();
            if (v == 0) return null;
            return ctx.getResources().getResourceEntryName(v);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object buildHeader(Context ctx) {
        try {
            Class<?> cls = XposedHelpers.findClass(HEADER_CLASS, ctx.getClassLoader());
            Object header = cls.getDeclaredConstructor().newInstance();

            boolean okId = setFieldSmart(header, "id", Long.valueOf(System.currentTimeMillis()));
            boolean okTitle = setFieldSmart(header, "title", APP_NAME);
            boolean okSummary = setFieldSmart(header, "summary", "状态栏温度与功率显示");
            boolean okIcon = applyIcon(ctx, header);

                        // 照抄原包：入口用 fragment 字段，页面嵌进 Settings 进程渲染，
            // 获得系统设置原生样式。fragment 类由 LSPosed 注入的模块 classloader 提供。
            // 同时保留 intent 兜底：fragment 加载失败时至少能跳到自己的 Activity。
            Intent intent = new Intent();
            // 包名必须动态解析：单包是 com.battstat.battstat，小模块是 com.battstat，
            // 而类始终在 com.battstat 下。写死任一都会让另一种形态点了没反应。
            intent.setClassName(modulePackage(ctx), "com.battstat.SettingsActivity");
            intent.setAction(MARKER_ACTION);
            boolean okIntent = setFieldSmart(header, "intent", intent);
            // fragment 方式实测不可行：LSPosed 的 classloader 只在 hook 回调内有效，
            // Settings 实例化 header fragment 时用的是它自己的 classloader，
            // 必然 ClassNotFoundException → 空白页。
            // 因此只设 intent，跳到模块自己的 Activity。
            // 照抄原包：fragment 指向 Settings 自己已有的类，页面由 hook 注入内容，
            // 因此天然是系统设置原生样式。
            boolean okFragment = setFieldSmart(header, "fragment",
                    "com.android.settings.IconDisplayCustomizationSettings");

            // 照抄原包：header 必须带 fragmentArguments，里面写页面标记。
            // 宿主 Fragment 靠这个标记判断「这一页是我的，才清空重建」。
            // 没有标记时我们什么都不做，避免污染系统原本的图标显示页面。
            boolean okArgs = false;
            try {
                android.os.Bundle args = new android.os.Bundle();
                args.putString(SettingsPage.PAGE_KEY_PUBLIC, SettingsPage.PAGE_ID_PUBLIC);
                okArgs = setFieldSmart(header, "fragmentArguments", args);
            } catch (Throwable t) {
                SelfCheck.log("build fragmentArguments failed: " + t);
            }

            SelfCheck.log("header fields id=" + okId + " title=" + okTitle
                    + " summary=" + okSummary + " icon=" + okIcon
                    + " intent=" + okIntent
                    + " fragment=" + okFragment + " fragmentArguments=" + okArgs);

            if (!okTitle) {
                SelfCheck.log("cannot set title, header useless");
                return null;
            }
            return header;
        } catch (Throwable t) {
            SelfCheck.log("buildHeader failed: " + t);
            return null;
        }
    }

    /**
     * 给 header 设图标。
     *
     * 为什么之前是空白：
     *   首页每一行的图标不是由独立字段承载的，而是 MIUI 用 header.id 这个
     *   资源 id 去查图标。我们把 id 填成了 System.currentTimeMillis()，
     *   拿时间去查资源必然查不到，于是那一行左边什么都没有。
     *
     * 做法：优先直接给 Drawable / 资源 id 字段赋值（AOSP Header 用 icon，
     * 部分 MIUI 版本用 iconRes / iconResId）。都失败时退回「借用一个已有
     * 入口的资源 id」，保证至少有图标而非空白。
     */
    private static boolean applyIcon(Context ctx, Object header) {
        // 1. 先看这个 Header 类到底有哪些图标相关字段，便于日后对照日志
        StringBuilder names = new StringBuilder();
        try {
            for (Class<?> c = header.getClass(); c != null && c != Object.class;
                 c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    String n = f.getName();
                    if (n.toLowerCase(java.util.Locale.ROOT).contains("icon")) {
                        names.append(n).append(':').append(f.getType().getSimpleName()).append(' ');
                    }
                }
            }
        } catch (Throwable ignored) { }
        SelfCheck.log("header icon fields: " + (names.length() == 0 ? "(none)" : names.toString()));

        // 2. 依次尝试 Set<Integer>(资源 id) 的常见字段名
        int resId = iconResourceId(ctx);
        boolean ok = false;
        if (resId != 0) {
            for (String n : new String[]{"iconRes", "iconResId", "icon", "iconResource"}) {
                if (setFieldSmart(header, n, Integer.valueOf(resId))) {
                    ok = true;
                    SelfCheck.log("icon set via field " + n + " res=" + resId);
                    break;
                }
            }
        }

        // 3. 再试 Drawable 字段（AOSP 老版本的 Header.icon 是 Drawable）
        if (!ok) {
            try {
                android.graphics.drawable.Drawable d =
                        ctx.getPackageManager().getApplicationIcon(modulePackage(ctx));
                if (setFieldSmart(header, "icon", d)) {
                    ok = true;
                    SelfCheck.log("icon set via Drawable field");
                }
            } catch (Throwable t) {
                SelfCheck.log("icon drawable failed: " + t);
            }
        }

        if (!ok) {
            SelfCheck.log("icon NOT set, row will be blank");
        }
        return ok;
    }

    /**
     * 取一个可用的图标资源 id。
     *
     * 用设置自己「首页某一行」的图标资源做兜底，而不是随便找一个：
     * 同一套 icon 集合，尺寸与配色都匹配系统首页的呈现风格。
     * 优先用我们自己的图标（packages 里查得到就用），否则借 settings 的。
     */
    private static int iconResourceId(Context ctx) {
        // 1. 本模块自带图标
        try {
            int id = ctx.getResources().getIdentifier(
                    "ic_launcher", "mipmap", modulePackage(ctx));
            if (id != 0) return id;
        } catch (Throwable ignored) { }

        // 2. 借 settings 自己的某一个首页条目图标
        for (String cand : new String[]{
                "ic_settings_my_device", "ic_settings_device",
                "ic_settings_wifi", "ic_settings_bluetooth"}) {
            try {
                int id = ctx.getResources().getIdentifier(cand, "drawable", "com.android.settings");
                if (id != 0) {
                    SelfCheck.log("icon fallback to settings res " + cand + "=" + id);
                    return id;
                }
            } catch (Throwable ignored) { }
        }
        return 0;
    }

    // ==================== 反射辅助 ====================

    /** 读字段：先 public，再 declared（含父类） */
    private static Object readField(Object target, String name) {
        Field f = findField(target.getClass(), name);
        if (f == null) return null;
        try {
            f.setAccessible(true);
            return f.get(target);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 写字段，并处理类型不匹配：
     *   id 在 AOSP 是 long，若 MIUI 改成 int 则转 int 再试。
     */
    private static boolean setFieldSmart(Object target, String name, Object value) {
        Field f = findField(target.getClass(), name);
        if (f == null) {
            SelfCheck.log("field " + name + " not found");
            return false;
        }
        try {
            f.setAccessible(true);
            f.set(target, coerce(f.getType(), value));
            return true;
        } catch (Throwable t) {
            SelfCheck.log("set " + name + " failed: " + t);
            return false;
        }
    }

    /** 把值转成字段声明类型 */
    private static Object coerce(Class<?> type, Object v) {
        if (v == null) return null;
        if (type.isInstance(v)) return v;
        if (type == int.class || type == Integer.class) {
            return v instanceof Number ? ((Number) v).intValue() : 0;
        }
        if (type == long.class || type == Long.class) {
            return v instanceof Number ? ((Number) v).longValue() : 0L;
        }
        if (type == String.class) return v.toString();
        if (type == CharSequence.class) return v.toString();
        return v;
    }

    /** 沿继承链找字段 */
    private static Field findField(Class<?> cls, String name) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }
}

