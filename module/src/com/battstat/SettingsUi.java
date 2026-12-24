package com.battstat;

import android.content.Context;

import java.lang.reflect.Method;

/**
 * 往 Settings 进程里**已有** Fragment 的 PreferenceScreen 追加设置项。
 *
 * 这就是原包的做法：它不创建自己的 Fragment，
 * 而是借用 com.android.settings.IconDisplayCustomizationSettings，
 * 往它的 screen 里塞 Preference。所以界面完全是系统设置原生样式。
 *
 * 实测本 ROM 的这个 Fragment 用 androidx.preference（不是 miuix.preference），
 * 所以优先 androidx，miuix 作兜底。
 */
public final class SettingsUi {

    private static final String[] PREF_PKG = {
            "androidx.preference.",    // 实测本 ROM 用这个
            "miuix.preference.",
            "android.preference."
    };

    private static String sPkg;

    private SettingsUi() { }

    /** 选一个可用的 Preference 实现包 */
    private static String pkg(Context ctx) {
        if (sPkg != null) return sPkg;
        for (String p : PREF_PKG) {
            try {
                Class.forName(p + "Preference", false, ctx.getClassLoader());
                sPkg = p;
                SelfCheck.log("preference impl = " + p);
                return sPkg;
            } catch (Throwable ignored) { }
        }
        sPkg = "android.preference.";
        SelfCheck.log("preference impl = android.preference (fallback)");
        return sPkg;
    }

    private static Class<?> load(Context ctx, String simpleName) {
        try {
            return Class.forName(pkg(ctx) + simpleName, false, ctx.getClassLoader());
        } catch (Throwable t) {
            return null;
        }
    }

    public static Object newCategory(Context ctx, String title) {
        return build(ctx, "PreferenceCategory", title);
    }

    public static Object newPreference(Context ctx, String title, String summary) {
        Object o = build(ctx, "Preference", title);
        if (o != null && summary != null) set(o, "setSummary", CharSequence.class, summary);
        return o;
    }

    public static Object newCheckBox(Context ctx, String title, String key, boolean def) {
        Object o = build(ctx, "CheckBoxPreference", title);
        if (o == null) return null;
        set(o, "setKey", String.class, key);
        set(o, "setChecked", boolean.class, def);
        bindWriteBack(ctx, o, key);
        return o;
    }

    public static Object newList(Context ctx, String title, String key,
                                 String[] labels, String[] values, String def) {
        Object o = build(ctx, "ListPreference", title);
        if (o == null) return null;
        set(o, "setKey", String.class, key);
        CharSequence[] e = new CharSequence[labels.length];
        for (int i = 0; i < labels.length; i++) e[i] = labels[i];
        CharSequence[] v = new CharSequence[values.length];
        for (int i = 0; i < values.length; i++) v[i] = values[i];
        set(o, "setEntries", CharSequence[].class, e);
        set(o, "setEntryValues", CharSequence[].class, v);
        set(o, "setValue", String.class, def);
        bindWriteBack(ctx, o, key);
        return o;
    }

    public static Object newSeek(Context ctx, String title, String key, int max, int def) {
        return newSeek(ctx, title, key, 0, max, 1, def, null);
    }

    /**
     * 滑条。照抄原包 addSeekBar + updateSeekBarDisplay：
     *  - 用 miuisettings 的 SeekBarPreference
     *  - setLayoutResource(miuix_preference_widget_seekbar) 拿 MIUI 外观
     *  - mShowSeekBarValue=false 关掉右侧重复数值
     *  - 标题显示「标题 · 值」，值随拖动实时更新（仿原包 updateSeekBarDisplay）
     */
    public static Object newSeek(Context ctx, String title, String key,
                                 int min, int max, int step, int def, String unit) {
        Object o = null;
        try {
            Class<?> c = Class.forName(
                    "com.android.settingslib.miuisettings.preference.SeekBarPreference",
                    false, ctx.getClassLoader());
            o = c.getConstructor(Context.class).newInstance(ctx);
        } catch (Throwable t) {
            o = build(ctx, "SeekBarPreference", title);
        }
        if (o == null) return null;

        set(o, "setKey", String.class, key);
        set(o, "setPersistent", boolean.class, false);
        if (unit != null) set(o, "setSummary", CharSequence.class, unit);

        // MIUI 滑条布局，让它跟页面其它项风格一致
        try {
            int layout = ctx.getResources().getIdentifier(
                    "miuix_preference_widget_seekbar", "layout", "com.android.settings");
            if (layout != 0) set(o, "setLayoutResource", int.class, layout);
        } catch (Throwable ignored) { }

        set(o, "setMax", int.class, max);
        if (min > 0) set(o, "setMin", int.class, min);
        if (step > 1) set(o, "setSeekBarIncrement", int.class, step);
        // 关掉右侧数值，值显示在标题里（原包 mShowSeekBarValue = false）
        set(o, "setShowSeekBarValue", boolean.class, false);
        // 初始值也量化，避免旧配置里的 798 这种非整步值继续显示
        int start = def;
        if (step > 1) start = Math.round(start / (float) step) * step;
        start = Math.max(min, Math.min(max, start));
        set(o, "setValue", int.class, start);
        updateSeekTitle(o, title, start);
        // 一次挂好：写回配置 + 拖动时量化并同步标题值
        bindWriteBack(ctx, o, key, title, step);
        return o;
    }

    /** 标题显示「标题 · 值」，仿原包 updateSeekBarDisplay */
    static void updateSeekTitle(Object pref, String title, int value) {
        set(pref, "setTitle", CharSequence.class, title + " · " + value);
    }

    public static Object newEdit(Context ctx, String title, String key, String def) {
        Object o = build(ctx, "EditTextPreference", title);
        if (o == null) return null;
        set(o, "setKey", String.class, key);
        set(o, "setText", String.class, def);
        bindWriteBack(ctx, o, key);
        return o;
    }

    /** 带单位/说明的滑条。min 固定 0，step 固定 1，与原包 intSeekBar(min, max, step, def, unit) 对齐 */
    public static Object newSeekUnit(Context ctx, String title, String key,
                                     int max, int def, String unit) {
        return newSeek(ctx, title, key, 0, max, 1, def, unit);
    }

    /** 可指定 min/step 的滑条，用于字重这种 100~900、步进 100 的范围 */
    public static Object newSeekRange(Context ctx, String title, String key,
                                      int min, int max, int step, int def, String unit) {
        return newSeek(ctx, title, key, min, max, step, def, unit);
    }

    /**
     * 颜色选择项。照抄原包 colorPicker：
     * 用普通 Preference，summary 显示当前颜色，点击弹颜色选择框。
     * 原包 showColorPickerDialog 用系统 API，这里用 AlertDialog + 常用色板，
     * 因为我们拿不到 Settings 进程里的 MiuiColorPicker 实现。
     */
    public static Object newColorPicker(Context ctx, String title, String key, int def) {
        Object o = build(ctx, "Preference", title);
        if (o == null) return null;
        final String k = key;
        final Object pref = o;
        final android.content.ContentResolver cr = ctx.getContentResolver();
        int cur = Prefs.getInt(cr, key, def);
        updateColorSummary(pref, cur);

        try {
            Class<?> listenerCls = Class.forName(
                    pkg(ctx) + "Preference$OnPreferenceClickListener",
                    false, ctx.getClassLoader());
            final Context fctx = ctx;
            Object listener = java.lang.reflect.Proxy.newProxyInstance(
                    ctx.getClassLoader(), new Class<?>[]{ listenerCls },
                    new java.lang.reflect.InvocationHandler() {
                        @Override public Object invoke(Object p, Method m, Object[] a) {
                            if ("onPreferenceClick".equals(m.getName())) {
                                showColorDialog(fctx, pref, k);
                                return Boolean.TRUE;
                            }
                            return Boolean.TRUE;
                        }
                    });
            set(o, "setOnPreferenceClickListener", listenerCls, listener);
        } catch (Throwable t) {
            SelfCheck.log("colorPicker bind failed: " + t);
        }
        return o;
    }

    /**
     * 构造弹窗 Builder。照抄原包 showMessageDialog：
     * 用 miuix.appcompat.app.AlertDialog$Builder，才能和系统设置界面风格一致。
     * android.app.AlertDialog 在 MIUI 上是方角、白色、无圆角，一眼看出不是原生。
     */
    private static Object newMiuixBuilder(Context ctx) {
        try {
            Class<?> c = Class.forName("miuix.appcompat.app.AlertDialog$Builder",
                    false, ctx.getClassLoader());
            return c.getConstructor(Context.class).newInstance(ctx);
        } catch (Throwable t) {
            SelfCheck.log("miuix AlertDialog unavailable, fallback: " + t);
            return new android.app.AlertDialog.Builder(ctx);
        }
    }

    /** 反射调用 Builder 的无返回值链式方法 */
    private static Object bcall(Object b, String name, Class<?>[] sig, Object[] args) {
        if (b == null) return b;
        Class<?> c = b.getClass();
        while (c != null && c != Object.class) {
            try {
                Method m = c.getDeclaredMethod(name, sig);
                m.setAccessible(true);
                Object r = m.invoke(b, args);
                return r == null ? b : r;   // 链式返回自身
            } catch (Throwable ignored) { }
            c = c.getSuperclass();
        }
        SelfCheck.log("builder." + name + " not found");
        return b;
    }

    /** 通用提示弹窗：标题 + 正文 + 「知道了」。照抄原包 showMessageDialog。 */
    public static void showMessageDialog(Context ctx, String title, String body) {
        try {
            Object b = newMiuixBuilder(ctx);
            b = bcall(b, "setTitle", new Class<?>[]{CharSequence.class}, new Object[]{title});
            b = bcall(b, "setMessage", new Class<?>[]{CharSequence.class}, new Object[]{body});
            b = bcall(b, "setPositiveButton",
                    new Class<?>[]{CharSequence.class, android.content.DialogInterface.OnClickListener.class},
                    new Object[]{"知道了", null});
            bcall(b, "show", new Class<?>[]{}, new Object[]{});
        } catch (Throwable t) {
            SelfCheck.log("showMessageDialog failed: " + t);
        }
    }
    /** 颜色项 summary："跟随系统" 或 #AARRGGBB */
    static void updateColorSummary(Object pref, int color) {
        String s = (color == -1) ? "跟随系统" : String.format("#%08X", color);
        set(pref, "setSummary", CharSequence.class, s);
    }

    /** 常用色板 + 恢复跟随系统。用 miuix Builder，保证与系统设置风格一致。 */
    private static void showColorDialog(final Context ctx, final Object pref, final String key) {
        final int[] colors = {
                0xFFFFFFFF, 0xFF000000, 0xFFFF3B30, 0xFFFF9500, 0xFFFFCC00,
                0xFF34C759, 0xFF32ADE6, 0xFF5856D6, 0xFFAF52DE, 0xFFFF2D55
        };
        final String[] names = {
                "白", "黑", "红", "橙", "黄", "绿", "蓝", "靛", "紫", "粉"
        };
        CharSequence[] items = new CharSequence[colors.length + 1];
        for (int i = 0; i < colors.length; i++) items[i] = names[i];
        items[colors.length] = "恢复跟随系统";

        android.content.DialogInterface.OnClickListener l =
                new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int which) {
                        int c = (which == colors.length) ? -1 : colors[which];
                        Prefs.putInt(ctx.getContentResolver(), key, c);
                        updateColorSummary(pref, c);
                        SelfCheck.log("setting " + key + " = " + c);
                    }
                };
        try {
            Object b = newMiuixBuilder(ctx);
            b = bcall(b, "setTitle", new Class<?>[]{CharSequence.class}, new Object[]{"选择颜色"});
            b = bcall(b, "setItems",
                    new Class<?>[]{CharSequence[].class, android.content.DialogInterface.OnClickListener.class},
                    new Object[]{items, l});
            b = bcall(b, "setNegativeButton",
                    new Class<?>[]{CharSequence.class, android.content.DialogInterface.OnClickListener.class},
                    new Object[]{"取消", null});
            bcall(b, "show", new Class<?>[]{}, new Object[]{});
        } catch (Throwable t) {
            SelfCheck.log("showColorDialog failed: " + t);
        }
    }

    /**
     * 只读链接项（点击弹窗），用于「时钟格式说明」。
     * 照抄原包 dialogLink：setShowRightArrow(true) 显示右侧箭头，
     * 点击走 showMessageDialog（miuix Builder），与系统设置风格一致。
     */
    public static Object newDialogLink(final Context ctx, String title, String summary,
                                       final String dialogTitle, final String dialogBody) {
        return newActionLink(ctx, title, summary, new Runnable() {
            @Override public void run() {
                showMessageDialog(ctx, dialogTitle, dialogBody);
            }
        });
    }

    /**
     * 可点击、点了就执行一段代码的设置项（不弹任何窗口）。
     *
     * ── 为什么需要它 ─────────────────────────────────────────────
     * ListPreference 的取值要弹 AlertDialog，而 AlertDialog 是独立窗口：
     *  · 在 Agent-VScreen 的虚拟屏上，无障碍看不到弹层，点不到也关不掉；
     *  · 弹层还会把宿主页面顶掉，表现为「点一下就退回上一页」。
     * 这类项改成「点一下直接执行」就没有弹层，任何环境下都能用。
     *
     * 返回的 Preference 右侧带 ›，summary 用来显示当前值/提示。
     */
    public static Object newActionLink(Context ctx, String title, String summary,
                                       final Runnable action) {
        if (!(ctx instanceof Context)) {
            // 兼容旧调用：newDialogLink 传了 null context 的情形
        }
        Object o = build(ctx, "Preference", title);
        if (o == null) return null;
        if (summary != null) set(o, "setSummary", CharSequence.class, summary);
        set(o, "setShowRightArrow", boolean.class, true);
        set(o, "setPersistent", boolean.class, false);
        try {
            Class<?> listenerCls = Class.forName(
                    pkg(ctx) + "Preference$OnPreferenceClickListener",
                    false, ctx.getClassLoader());
            final Context fctx = ctx;
            Object listener = java.lang.reflect.Proxy.newProxyInstance(
                    ctx.getClassLoader(), new Class<?>[]{ listenerCls },
                    new java.lang.reflect.InvocationHandler() {
                        @Override public Object invoke(Object p, Method m, Object[] a) {
                            if ("onPreferenceClick".equals(m.getName())) {
                                try {
                                    if (action != null) action.run();
                                } catch (Throwable t) {
                                    SelfCheck.log("actionLink failed: " + t);
                                    showMessageDialog(fctx, "操作失败", String.valueOf(t));
                                }
                                return Boolean.TRUE;
                            }
                            return Boolean.TRUE;
                        }
                    });
            set(o, "setOnPreferenceClickListener", listenerCls, listener);
        } catch (Throwable t) {
            SelfCheck.log("actionLink bind failed: " + t);
        }
        return o;
    }
    /**
     * 可点击的跳转项：点一下拉起前端 App 的对应二级页。
     *
     * 为什么不用「在系统设置里再画一套页面」：
     *   App 的二级页结构由 Rust menu.rs 统一定义（clock / power / signal 三个 page），
     *   前端 Flutter 按它渲染。系统设置这边如果另写一套 Java 版，
     *   两边的项、顺序、默认值必然各自漂移 —— 用户看到的就是「两个界面不一样」。
     *   跳过去用的是同一份 UI，不会漂。
     *
     * @param pageId Rust MenuPage 的 id（clock / power / signal），
     *               前端据此直接打开对应二级页
     */
    public static Object newNavLink(Context ctx, String title, String summary,
                                    final String pageId) {
        Object o = build(ctx, "Preference", title);
        if (o == null) return null;
        if (summary != null) set(o, "setSummary", CharSequence.class, summary);
        set(o, "setShowRightArrow", boolean.class, true);
        try {
            Class<?> listenerCls = Class.forName(
                    pkg(ctx) + "Preference$OnPreferenceClickListener",
                    false, ctx.getClassLoader());
            final Context fctx = ctx;
            Object listener = java.lang.reflect.Proxy.newProxyInstance(
                    ctx.getClassLoader(), new Class<?>[]{ listenerCls },
                    new java.lang.reflect.InvocationHandler() {
                        @Override public Object invoke(Object p, Method m, Object[] a) {
                            if ("onPreferenceClick".equals(m.getName())) {
                                openAppPage(fctx, pageId);
                                return Boolean.TRUE;
                            }
                            return Boolean.TRUE;
                        }
                    });
            set(o, "setOnPreferenceClickListener", listenerCls, listener);
        } catch (Throwable t) {
            SelfCheck.log("navLink bind failed: " + t);
        }
        return o;
    }

    /** 拉起前端 App，并带上要打开的页面 id */
    private static void openAppPage(Context ctx, String pageId) {
        try {
            String pkg = SettingsEntry.modulePackage(ctx);
            android.content.Intent it = new android.content.Intent();
            it.setClassName(pkg, pkg + ".MainActivity");
            it.putExtra("battstat_page", pageId);
            it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
            ctx.startActivity(it);
            SelfCheck.log("open app page: " + pageId + " -> " + pkg);
        } catch (Throwable t) {
            SelfCheck.log("openAppPage failed (" + pageId + "): " + t);
            try {
                showMessageDialog(ctx, "无法打开开洋宝宝",
                        "请确认「开洋宝宝」App 已安装。\n\n" + t);
            } catch (Throwable ignored) { }
        }
    }

    private static Object build(Context ctx, String simpleName, String title) {
        try {
            Class<?> c = load(ctx, simpleName);
            if (c == null) {
                SelfCheck.log("class not found: " + pkg(ctx) + simpleName);
                return null;
            }
            Object o = c.getConstructor(Context.class).newInstance(ctx);
            // 照抄原包 configurePreference: setPersistent(false)。
            // 必须有：否则 Preference 把值写进它自己的 SharedPreferences，
            // 而 SystemUI 读的是 Settings.System / battstat_prefs.txt，
            // 两边完全不相干——这就是「设置改了状态栏不动」的根因。
            set(o, "setPersistent", boolean.class, false);
            if (title != null) set(o, "setTitle", CharSequence.class, title);
            return o;
        } catch (Throwable t) {
            SelfCheck.log("build " + simpleName + " failed: " + t);
            return null;
        }
    }

    public static void bindWriteBack(Context ctx, Object pref, final String key) {
        bindWriteBack(ctx, pref, key, null, 0);
    }

    public static void bindWriteBack(Context ctx, Object pref, final String key,
                                     final String seekTitle) {
        bindWriteBack(ctx, pref, key, seekTitle, 0);
    }

    /**
     * 挂写回监听。
     *
     * @param seekTitle 非 null 时把新值同步进标题（「标题 · 值」）
     * @param step      >1 时把值量化到 step 的整数倍。
     *                  MIUI 的 SeekBarPreference 不认 setSeekBarIncrement，
     *                  实测拖动会得到 786/798/819 这种任意值，必须自己取整。
     */
    public static void bindWriteBack(Context ctx, Object pref, final String key,
                                     final String seekTitle, final int step) {
        if (pref == null) return;
        try {
            Class<?> listenerCls = Class.forName(
                    pkg(ctx) + "Preference$OnPreferenceChangeListener",
                    false, ctx.getClassLoader());
            final Object self = pref;
            Object listener = java.lang.reflect.Proxy.newProxyInstance(
                    ctx.getClassLoader(), new Class<?>[]{ listenerCls },
                    new java.lang.reflect.InvocationHandler() {
                        @Override public Object invoke(Object p, Method m, Object[] a) {
                            if (!"onPreferenceChange".equals(m.getName()) || a == null || a.length != 2) {
                                return Boolean.TRUE;
                            }
                            Object nv = a[1];
                            android.content.ContentResolver cr =
                                    ((Context) ctx).getContentResolver();
                            if (nv instanceof Boolean) {
                                Prefs.putInt(cr, key, ((Boolean) nv) ? 1 : 0);
                                return Boolean.TRUE;
                            }
                            if (nv instanceof Number) {
                                int v = ((Number) nv).intValue();
                                if (step > 1) v = Math.round(v / (float) step) * step;
                                Prefs.putInt(cr, key, v);
                                if (seekTitle != null) updateSeekTitle(self, seekTitle, v);
                                SelfCheck.log("setting " + key + " = " + v);
                                return Boolean.TRUE;
                            }
                            if (nv != null) {
                                Prefs.putString(cr, key, String.valueOf(nv));
                                SelfCheck.log("setting " + key + " = " + nv);
                            }
                            return Boolean.TRUE;   // true = 接受改动
                        }
                    });
            set(pref, "setOnPreferenceChangeListener", listenerCls, listener);
        } catch (Throwable t) {
            SelfCheck.log("bindWriteBack " + key + " failed: " + t);
        }
    }

    /** 追加到 parent（PreferenceCategory 或 PreferenceScreen） */
    public static boolean add(Context ctx, Object parent, Object child) {
        if (parent == null || child == null) return false;
        for (Method m : parent.getClass().getMethods()) {
            if (!"addPreference".equals(m.getName())) continue;
            if (m.getParameterTypes().length != 1) continue;
            try {
                m.invoke(parent, child);
                return true;
            } catch (Throwable ignored) { }
        }
        SelfCheck.log("addPreference failed for " + child.getClass().getName());
        return false;
    }

    /** 给开关挂变更监听，写回 Prefs */
    public static void bindCheckBox(Context ctx, Object pref, final String key) {
        try {
            Class<?> listenerCls = Class.forName(
                    "androidx.preference.Preference$OnPreferenceChangeListener",
                    false, ctx.getClassLoader());
            Object listener = java.lang.reflect.Proxy.newProxyInstance(
                    ctx.getClassLoader(),
                    new Class<?>[]{ listenerCls },
                    new java.lang.reflect.InvocationHandler() {
                        @Override public Object invoke(Object p, Method m, Object[] a) {
                            if ("onPreferenceChange".equals(m.getName()) && a != null && a.length == 2) {
                                boolean v = Boolean.TRUE.equals(a[1]);
                                Prefs.putInt(ctx.getContentResolver(), key, v ? 1 : 0);
                                SelfCheck.log("setting " + key + " = " + v);
                                return Boolean.TRUE;
                            }
                            return Boolean.TRUE;
                        }
                    });
            set(pref, "setOnPreferenceChangeListener", listenerCls, listener);
        } catch (Throwable t) {
            SelfCheck.log("bindCheckBox failed: " + t);
        }
    }

    private static boolean set(Object target, String name, Class<?> sig, Object arg) {
        if (target == null) return false;
        Class<?> c = target.getClass();
        while (c != null && c != Object.class) {
            try {
                Method m = c.getDeclaredMethod(name, sig);
                m.setAccessible(true);
                m.invoke(target, arg);
                return true;
            } catch (Throwable ignored) { }
            c = c.getSuperclass();
        }
        return false;
    }
}