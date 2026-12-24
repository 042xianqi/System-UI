package com.battstat;

import android.content.ContentResolver;
import android.content.Context;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 把 BattStat 的设置项追加到宿主 Fragment 的 PreferenceScreen。
 *
 * 照抄原包 MiuiSystemUiPowerSettingsPage.render(PageBuilder) 的思路，
 * 但不用它那个 PageBuilder（那在 payload 里，外部拿不到），
 * 而是直接用 androidX/miuix 的 Preference 类来搭。
 */
public final class SettingsPage {

    private static final String[] FONTS = {
            "mipro-normal", "mipro-regular", "mipro-medium", "mipro-bold",
            "miclock-time", "miclock-time-thin", "miclock-thin-tibetan"
    };
    private static final String[] FONT_LABELS = {
            "MiSans 常规", "MiSans 标准", "MiSans 中等", "MiSans 粗体",
            "MIUI 时钟", "MIUI 时钟 细", "MIUI 藏文 细"
    };
    /** 入口 header 与页面共用的标记键 / 值，必须 public 供 SettingsEntry 使用 */
    public static final String PAGE_KEY_PUBLIC = "symphony_miuisystem_page";
    public static final String PAGE_ID_PUBLIC = "battstat";
    private static final String PAGE_KEY = PAGE_KEY_PUBLIC;

    private SettingsPage() { }


    /** 从 fragment 取 Context：依次试 getContext() / getActivity() */
    private static Context contextOf(Object fragment) {
        for (String name : new String[]{"getContext", "getActivity"}) {
            Class<?> c = fragment.getClass();
            while (c != null && c != Object.class) {
                try {
                    Method m = c.getDeclaredMethod(name);
                    m.setAccessible(true);
                    Object r = m.invoke(fragment);
                    if (r instanceof Context) return (Context) r;
                } catch (Throwable ignored) { }
                c = c.getSuperclass();
            }
        }
        return null;
    }

    /** 从 fragment 取 PreferenceScreen */
    public static Object screenOf(Object fragment) {
        Object screen = callNoArg(fragment, "getPreferenceScreen");
        if (screen != null) return screen;
        // 退一步：通过 getPreferenceManager().createPreferenceScreen(ctx) 造一个
        Object mgr = callNoArg(fragment, "getPreferenceManager");
        if (mgr == null) return null;
        Context ctx = contextOf(fragment);
        if (ctx == null) return null;
        try {
            Method m = mgr.getClass().getMethod("createPreferenceScreen", Context.class);
            Object created = m.invoke(mgr, ctx);
            if (created != null) {
                // 装回 fragment
                Class<?> fresh = fragment.getClass();
                while (fresh != null && fresh != Object.class) {
                    try {
                        Method sp = fresh.getDeclaredMethod("setPreferenceScreen", created.getClass().getSuperclass());
                        sp.setAccessible(true);
                        sp.invoke(fragment, created);
                        break;
                    } catch (Throwable ignored) { }
                    fresh = fresh.getSuperclass();
                }
                SelfCheck.log("BattStatPage: created fresh PreferenceScreen");
                return created;
            }
        } catch (Throwable t) {
            SelfCheck.log("createPreferenceScreen failed: " + t);
        }
        return null;
    }

    /**
     * 读入口携带的页面标记。照抄原包 SettingsUi.requestedPage：
     * fragment.getArguments().getString("symphony_miuisystem_page")。
     * 返回 null 表示这个页面不是我们打开的，必须原样放过。
     */
    private static String requestedPage(Object fragment) {
        try {
            Object args = callNoArg(fragment, "getArguments");
            if (args == null) return null;
            Method m = args.getClass().getMethod("getString", String.class);
            Object v = m.invoke(args, PAGE_KEY);
            return v == null ? null : String.valueOf(v);
        } catch (Throwable t) {
            SelfCheck.log("requestedPage failed: " + t);
            return null;
        }
    }

    /**
     * 清空 PreferenceScreen 的所有子项。照抄原包 renderSecondaryPage：
     * removeAll() 之后再 setOrderingAsAdded(true) 按添加顺序排列。
     */
    private static void clearScreen(Object screen) {
        boolean ok = false;
        Class<?> c = screen.getClass();
        while (c != null && c != Object.class) {
            try {
                Method m = c.getDeclaredMethod("removeAll");
                m.setAccessible(true);
                m.invoke(screen);
                ok = true;
                break;
            } catch (Throwable ignored) { }
            c = c.getSuperclass();
        }
        SelfCheck.log("BattStatPage: removeAll=" + ok);
        // setOrderingAsAdded(true)：让页面严格按我们 add 的顺序显示
        Class<?> d = screen.getClass();
        while (d != null && d != Object.class) {
            try {
                Method m = d.getDeclaredMethod("setOrderingAsAdded", boolean.class);
                m.setAccessible(true);
                m.invoke(screen, true);
                break;
            } catch (Throwable ignored) { }
            d = d.getSuperclass();
        }
    }

    private static Object callNoArg(Object target, String name) {
        if (target == null) return null;
        Class<?> c = target.getClass();
        while (c != null && c != Object.class) {
            try {
                Method m = c.getDeclaredMethod(name);
                m.setAccessible(true);
                return m.invoke(target);
            } catch (Throwable ignored) { }
            c = c.getSuperclass();
        }
        return null;
    }

    public static void install(Object fragment) {
        try {
            if (fragment == null) return;

            // 注意：Fragment 不是 Context！必须通过 getActivity() / getContext() 取。
            // 之前写成 fragment instanceof Context，恒为 false，直接 return，页面永远是空的。
            Context ctx = contextOf(fragment);
            if (ctx == null) {
                SelfCheck.log("BattStatPage: cannot get Context from fragment");
                return;
            }

            // 守卫：只有入口带了我们自己的 page 标记才接管页面。
            // 照抄原包 requestedPage()：标记为 null 直接返回，不碰宿主页面。
            // 否则用户从系统设置正常打开「通知图标显示个数」时也会被清空。
            String page = requestedPage(fragment);
            if (page == null) {
                SelfCheck.log("BattStatPage: not our page, leave untouched");
                return;
            }

            Object screen = screenOf(fragment);
            if (screen == null) {
                SelfCheck.log("BattStatPage: no PreferenceScreen");
                return;
            }
            // 照抄原包 renderSecondaryPage：先 removeAll 清空宿主自带分组，
            // 再按顺序重建整页。之前只追加不清空，所以顶部一直残留
            // 「通知图标显示个数 / 系统状态 / 互联设备」。
            // 清空后重建天然幂等，不再需要 DONE 标记（保留它反而会让第二次进页面显示空白）。
            clearScreen(screen);
            ContentResolver cr = ctx.getContentResolver();

            SelfCheck.log("BattStatPage: injecting into " + fragment.getClass().getName());

            // 一次性把旧的 px / 字重值换算成百分比，避免首屏显示 798 这种怪值
            Prefs.migrateIfNeeded(cr);

            // ===== 开洋宝宝：页面顶部的真开关（不是跳转链接）=====
            // 总开关单独置顶，不装前端 App 也能在系统设置里直接开关状态栏功率指示器。
            // 读：Prefs.getBool(cr, key, def)；写：newCheckBox 内部 bindWriteBack -> Prefs.putInt
            //（Prefs.putInt 内部先试 Settings.System.putInt，失败落文件兜底，
            // 不要在这里直接 Settings.System.putInt，本 ROM 会拦截）。
            // 刷新感知：SystemUI 侧 SettingsObserver（ContentObserver + 文件时间戳轮询）
            // 检测到值变化后调 PowerView.refreshNow() 重排，见其 install()。
            // 注意 LiveRefresh.nudge() 的根 View 是 SystemUI 进程内的静态弱引用，
            // 在 Settings 进程里调它是空操作，跨进程刷新只能靠 SettingsObserver。
            Object catMaster = SettingsUi.newCategory(ctx, "开洋宝宝");
            SettingsUi.add(ctx, screen, catMaster);
            addSwitch(ctx, cr, catMaster, "状态栏功率指示器总开关",
                    Prefs.KEY_POWER_ENABLE, Prefs.DEF_ENABLE);

            // ===== 温度与功率：照抄原包 PowerSettingsPage.render 的两段式结构 =====
            // 原包分两个分类：①「开关」②「显示样式」
            // 总开关已移到顶部「开洋宝宝」分类。同一个 key 只保留一个控件：
            // CheckBox 各自 setPersistent(false)，两处状态互不联动，
            // 重复添加会出现「点了一个、另一个仍显示旧值」的假象。
            Object catPowerSw = SettingsUi.newCategory(ctx, "温度与功率");
            SettingsUi.add(ctx, screen, catPowerSw);
            addSwitch(ctx, cr, catPowerSw, "仅充电时显示", Prefs.KEY_ONLY_CHARGE, Prefs.DEF_ONLY_CHARGE);

            Object catPower = SettingsUi.newCategory(ctx, "显示样式");
            SettingsUi.add(ctx, screen, catPower);
            // 字体系列：字体 → 文字样式（粗细/斜体）→ 字体大小 → 上下间距
            addFontList(ctx, cr, catPower, Prefs.KEY_FONT_STYLE, Prefs.DEF_FONT_STYLE);
            SettingsUi.add(ctx, catPower, SettingsUi.newList(ctx, "文字样式", Prefs.KEY_TEXT_STYLE,
                    TEXT_STYLE_LABELS, TEXT_STYLE_VALUES,
                    String.valueOf(Prefs.getInt(cr, Prefs.KEY_TEXT_STYLE, Prefs.DEF_TEXT_STYLE))));
            // 字重滑条：1~100，50 = 常规，越大越粗
            SettingsUi.add(ctx, catPower, SettingsUi.newSeekRange(ctx, "字体粗细",
                    Prefs.KEY_FONT_WEIGHT, FontWeight.MIN, FontWeight.MAX,
                    1, FontWeight.get(cr),
                    "1~100，50 为常规，越大越粗"));
            // 字体大小：1~100，50 = 默认大小
            SettingsUi.add(ctx, catPower, SettingsUi.newSeekRange(ctx, "字体大小",
                    Prefs.KEY_TEXT_SIZE, 1, 100, 1,
                    Prefs.getInt(cr, Prefs.KEY_TEXT_SIZE, Prefs.DEF_TEXT_SIZE),
                    "1~100，50 为默认大小"));
            // 照抄原包 PowerSettingsPage line 64-68：上下间距用 percentInput（输入框），
            // 范围 50~150，默认 100，单位 %。
            SettingsUi.add(ctx, catPower, SettingsUi.newEdit(ctx, "上下间距",
                    Prefs.KEY_LINE_SPACING,
                    String.valueOf(Prefs.getInt(cr, Prefs.KEY_LINE_SPACING, Prefs.DEF_LINE_SPACING_PCT))));

            // ===== 状态栏时钟（照抄原包：开关单独一个分类）=====
            Object sbCat = SettingsUi.newCategory(ctx, "状态栏时钟");
            SettingsUi.add(ctx, screen, sbCat);
            addSwitch(ctx, cr, sbCat, "自定义状态栏时钟", ClockLocation.STATUS_BAR.enableKey, false);

            Object sbStyle = SettingsUi.newCategory(ctx, "状态栏时钟样式");
            SettingsUi.add(ctx, screen, sbStyle);
            addClockStyle(ctx, cr, sbStyle, ClockLocation.STATUS_BAR, false);
            SettingsUi.add(ctx, sbStyle, SettingsUi.newSeekUnit(ctx, "字体大小",
                    ClockLocation.STATUS_BAR.textSizeKey, 66,
                    Prefs.getInt(cr, ClockLocation.STATUS_BAR.textSizeKey, 0),
                    "0 表示跟随原版，单位 px"));

            // ===== 通知栏时钟（开关 + 跟随）=====
            Object shCat = SettingsUi.newCategory(ctx, "通知栏时钟");
            SettingsUi.add(ctx, screen, shCat);
            addSwitch(ctx, cr, shCat, "自定义通知栏时钟",
                    ClockLocation.NOTIFICATION_SHADE.enableKey, false);
            addSwitch(ctx, cr, shCat, "格式跟随状态栏",
                    "system_notification_shade_clock_follow_statusbar", true);

            Object shStyle = SettingsUi.newCategory(ctx, "通知栏时钟样式");
            SettingsUi.add(ctx, screen, shStyle);
            addClockStyle(ctx, cr, shStyle, ClockLocation.NOTIFICATION_SHADE, true);
            SettingsUi.add(ctx, shStyle, SettingsUi.newSeekUnit(ctx, "字体大小比例",
                    ClockLocation.NOTIFICATION_SHADE.textSizeKey, 200,
                    Prefs.getInt(cr, ClockLocation.NOTIFICATION_SHADE.textSizeKey, 100),
                    "50~200，100% = 原大"));
// ===== 双卡信号 =====
            Object sigCat = SettingsUi.newCategory(ctx, "双卡信号");
            SettingsUi.add(ctx, screen, sigCat);
            addSwitch(ctx, cr, sigCat, "堆叠显示双卡信号", Prefs.KEY_STACKED_SIGNAL, false);
            SettingsUi.add(ctx, sigCat, SettingsUi.newSeekRange(ctx, "图标缩放",
                    Prefs.KEY_STACKED_SCALE, 50, 150, 5,
                    Prefs.getInt(cr, Prefs.KEY_STACKED_SCALE, 100),
                    "50~150，100 为原始大小"));
            SettingsUi.add(ctx, sigCat, SettingsUi.newPreference(ctx, "说明",
                    "两张卡上下堆叠显示，省一半横向空间。仅双卡时生效。"));

            // ===== 其他 =====
            Object otherCat = SettingsUi.newCategory(ctx, "其他");
            SettingsUi.add(ctx, screen, otherCat);
            SettingsUi.add(ctx, otherCat, SettingsUi.newActionLink(ctx, "重启系统界面",
                    "点一下重启状态栏（SystemUI），立即生效", new Runnable() {
                        @Override public void run() {
                            RestartSystemUI.restart(ctx);
                        }
                    }));

            // ===== 说明 =====
            Object helpCat = SettingsUi.newCategory(ctx, "说明");
            SettingsUi.add(ctx, screen, helpCat);
            SettingsUi.add(ctx, helpCat, SettingsUi.newDialogLink(ctx, "时钟格式说明",
                    "点击查看格式串写法", "时钟格式说明", "时间字段（区分大小写）：H/HH=24小时（H不补零）；h/hh=12小时；m/mm=分钟；s/ss=秒（只有秒字段才每秒刷新）；a=AM/PM；aa=细分时段。日期：y/yy/yyyy=年；M/MM=数字月；MMM=短月；MMMM=完整月；d/dd=日；E/EEE=短星期；EEEE=完整星期。占位符：T=当前温度；TT=当日温度范围；W=天气描述；C=城市；双竖线=换行；单引号包住=原样显示。注意 M 是月、m 是分；H 是24小时、h 是12小时。建议用页面里的时段显示与时段位置，不要在格式里再写 a/aa，否则时段会重复。示例：HH:mm 得到 14:30；MM-dd EEE HH:mm 得到 08-05 周三 14:30；C HH:mm双竖线T W 得到城市时间换行显示温度与天气。"));
            SelfCheck.log("BattStatPage: injected");
        } catch (Throwable t) {
            SelfCheck.log("BattStatPage install failed: " + t);
        }
    }

    // 以下四组常量从原包 MiuiSystemUiClockSettingsPage.<clinit> 逐行提取，不再用推测值
    private static final String[] TEXT_STYLE_LABELS = {"正常", "粗体", "斜体", "斜体加粗"};
    private static final String[] TEXT_STYLE_VALUES = {"0", "1", "2", "3"};
    private static final String[] GRAVITY_LABELS = {"居左", "居中", "居右"};
    private static final String[] GRAVITY_VALUES = {"19", "17", "21"};
    // 原包：PERIOD_STYLE_LABELS = {不显示, 中文时段, 英文时段}，VALUES = {0, 1, 2}
    private static final String[] PERIOD_LABELS = {"不显示", "中文时段", "英文时段"};
    private static final String[] PERIOD_VALUES = {"0", "1", "2"};
    // 原包：PERIOD_POSITION_LABELS = {时间前, 时间后}，VALUES = {0, 1}
    private static final String[] PERIOD_POS_LABELS = {"时间前", "时间后"};
    private static final String[] PERIOD_POS_VALUES = {"0", "1"};

    /** 时钟样式项，顺序照抄原包 render() */
    private static void addClockStyle(Context ctx, ContentResolver cr, Object cat,
                                      ClockLocation loc, boolean shade) {
        // 原包顺序：文字样式 → 字体 → 双行对齐 → 格式 → 时段显示 → 时段位置
        SettingsUi.add(ctx, cat, SettingsUi.newList(ctx, "文字样式", loc.textStyleKey,
                TEXT_STYLE_LABELS, TEXT_STYLE_VALUES,
                String.valueOf(Prefs.getInt(cr, loc.textStyleKey, loc.defaultTextStyle))));
        addFontList(ctx, cr, cat, loc.fontStyleKey, loc.defaultFont);
        // 时钟自己的粗细，1~100，与功率的粗细互不影响
        SettingsUi.add(ctx, cat, SettingsUi.newSeekRange(ctx, "字体粗细",
                loc.fontWeightKey, FontWeight.MIN, FontWeight.MAX, 1,
                Prefs.getInt(cr, loc.fontWeightKey, FontWeight.DEF),
                "1~100，50 为常规，越大越粗"));
        SettingsUi.add(ctx, cat, SettingsUi.newList(ctx, "双行对齐", loc.gravityKey,
                GRAVITY_LABELS, GRAVITY_VALUES,
                String.valueOf(Prefs.getInt(cr, loc.gravityKey, 19))));
        SettingsUi.add(ctx, cat, SettingsUi.newEdit(ctx,
                shade ? "独立格式" : "时钟格式", loc.formatKey,
                Prefs.getString(cr, loc.formatKey, "HH:mm")));
        // 样式预设：12 条内置格式串，选中即写进 formatKey。
        //
        // 为什么不复用上面的「时钟格式」输入框：那个要用户手打格式串，
        // 而且这里点一下就能套用整套样式，比手打可靠得多。
        // 走的是 SettingsUi.newList → ListPreference，点击弹单选框，
        // bindWriteBack 里直接 Prefs.putString，全程不经过 Flutter。
        addClockPresets(ctx, cr, cat, loc);
        SettingsUi.add(ctx, cat, SettingsUi.newList(ctx, "时段显示", loc.periodStyleKey,
                PERIOD_LABELS, PERIOD_VALUES,
                String.valueOf(Prefs.getInt(cr, loc.periodStyleKey, 0))));
        SettingsUi.add(ctx, cat, SettingsUi.newList(ctx, "时段位置", loc.periodPositionKey,
                PERIOD_POS_LABELS, PERIOD_POS_VALUES,
                String.valueOf(Prefs.getInt(cr, loc.periodPositionKey, 1))));
        // 照抄原包 line 157/232：时钟颜色（colorPicker，默认 -1 = 跟随系统）
        SettingsUi.add(ctx, cat, SettingsUi.newColorPicker(ctx, "时钟颜色",
                loc.customColorKey, -1));
    }

    /** 字体下拉：显示中文名，存内部名 */
    private static void addFontList(Context ctx, ContentResolver cr, Object cat,
                                    String key, String def) {
        SettingsUi.add(ctx, cat, SettingsUi.newList(ctx, "字体", key,
                FONT_LABELS, FONTS, Prefs.getString(cr, key, def)));
    }

    /**
     * 时钟样式预设：12 条内置格式串做成下拉。
     *
     * 与上面「时钟格式」输入框共用 formatKey，但两者不会打架：
     *  - 输入框只用于手填任意格式串；
     *  - 下拉的 entryValues 就是格式串本身，选中即 Prefs.putString(formatKey, 格式串)。
     * 同一个 key 有两处控件时，进入页面各自读一次当前值，显示是一致的；
     * 改动其中一处后，另一处要重新进页面才会同步——这是 ListPreference /
     * EditTextPreference 的固有行为，不影响实际生效（SystemUI 只读 key）。
     *
     * 之前误以为是「没有这个功能」，真正的原因是预设根本不存在于这个页面
     * （只在 Flutter 界面里做过，而那个界面的开关链路是断的）。现在它
     * 直接挂在系统设置的原生页里，点击就是 ListPreference 的标准写回。
     */
    private static void addClockPresets(final Context ctx, final ContentResolver cr,
                                        Object cat, final ClockLocation loc) {
        final java.util.List<ClockPresets.Preset> list = ClockPresets.all();
        final int n = list.size();
        String curFmt = Prefs.getString(cr, loc.formatKey, "HH:mm");
        int curIdx = ClockPresets.indexOfFormat(curFmt);
        String summary = curIdx >= 0
                ? "当前：" + list.get(curIdx).name + "（点一下换下一个）"
                : "点一下逐个切换 " + n + " 种内置样式";
        // 不用 ListPreference：它的选项列表是 AlertDialog（独立窗口），
        // 在虚拟副屏上无障碍看不到也点不到，还会把宿主页顶掉。
        // 改成「点一下直接切到下一个预设并立刻写入 formatKey」：
        //  · 不弹任何窗口，哪里都能点；
        //  · 每点一次就写一次 Prefs.putString，SystemUI 侧 SettingsObserver
        //    立刻感知并重渲染，状态栏当场看到变化；
        //  · 12 个样式循环一遍就能挑到想要的，比弹列表更直接。
        SettingsUi.add(ctx, cat, SettingsUi.newActionLink(ctx, "样式预设", summary,
                new Runnable() {
                    @Override public void run() {
                        String cur = Prefs.getString(cr, loc.formatKey, "HH:mm");
                        int idx = ClockPresets.indexOfFormat(cur);
                        int next = (idx < 0) ? 0 : (idx + 1) % n;
                        ClockPresets.Preset p = list.get(next);
                        Prefs.putString(cr, loc.formatKey, p.format);
                        SelfCheck.log("preset -> " + next + " " + p.name);
                        try {
                            LiveRefresh.nudge();
                        } catch (Throwable ignored) { }
                    }
                }));
    }

    private static void addSwitch(Context ctx, ContentResolver cr, Object parent,
                                  String title, String key, boolean def) {
        boolean cur = Prefs.getBool(cr, key, def);
        // newCheckBox 内部已通过 bindWriteBack 挂好写回监听，这里不要再挂第二个，
        // 否则后挂的会覆盖前一个。
        Object cb = SettingsUi.newCheckBox(ctx, title, key, cur);
        if (cb != null) SettingsUi.add(ctx, parent, cb);
    }
}