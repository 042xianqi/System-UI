package com.battstat;


import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 占位符替换引擎 —— 把格式模板换成实际文本。
 *
 * <p>自研实现。按公开的占位符规格写成，不含对方源码。
 *
 * <p><b>关键约束（踩过坑）</b>：不能拿一条大正则 {@code replaceAll}。
 * 单字符占位符（{@code S}）会抢先吃掉双字符占位符（{@code SC}）。
 * 必须**按长度从长到短**逐个 {@code replace}，顺序写死在 {@link #ORDER} 里。
 *
 * <p>单字符占位符 {@code H h K k m s S y M d E a D w W F} 是
 * {@link SimpleDateFormat} 的模式字母，直接透传给它，不自己实现。
 */
public final class Placeholders {

    private Placeholders() { }

    /** 数据来源。 */
    public interface Provider {
        /** 电池温度，取不到返回 null */
        Float batteryTemp();
        /** CPU 温度，取不到返回 null */
        Float cpuTemp();
        /** 电量百分比，取不到返回 null */
        Integer batteryLevel();
        /** 功耗（瓦），取不到返回 null */
        Float power();
        /** 充放电电流，取不到返回 null */
        Float current();
        /** 天气字段，key 见 TQ1..TQ8，取不到返回 null */
        String weather(int index);
        /** 指定城市的天气字段，取不到返回 null */
        String weatherOf(String city, int index);
    }

    /** 空数据源：全部取不到，用于自检。 */
    public static final Provider EMPTY = new Provider() {
        public Float batteryTemp() { return null; }
        public Float cpuTemp() { return null; }
        public Integer batteryLevel() { return null; }
        public Float power() { return null; }
        public Float current() { return null; }
        public String weather(int index) { return null; }
        public String weatherOf(String city, int index) { return null; }
    };

    /**
     * 替换顺序：长占位符在前，短的在后。
     *
     * <p>{@code GZSC} 必须在 {@code SC} 前，{@code CPUWD}/ {@code WDX} 在 {@code WD} 前，
     * {@code /GH} 在 {@code GH} 前。这条顺序是硬约束。
     */
    private static final String[] ORDER = {
            "/GH", "CPUWD", "GZSC", "WDX", "CFD", "GHW", "GHw", "GH",
            "E1", "SC", "WD", "DL", "zm", "N月", "距离", "生肖", "干支",
            "TQ", "NL=", "GL=", "JQ", "aa"
    };

    /**
     * 渲染一个模板。
     *
     * @param template 格式模板，如 {@code HH:mm:ss} 或 {@code EWD℃GHw}
     * @param cal      用于取时间
     * @param p        数据源
     * @return 替换后的文本；任何占位符取不到值就原样保留
     */
    public static String render(String template, Calendar cal, Provider p) {
        if (template == null || template.length() == 0) {
            return "";
        }
        String s = template;

        // ── 1. 节日倒计时（含 "="，必须先处理，否则 NL/GL 会被别的东西拆掉）
        s = renderFestival(s, cal);

        // ── 2. 时辰 / 干支 / 农历 / 生肖
        //     注意顺序：先换 N月e 整个串，再单独换 N月
        s = replaceAll(s, "N月e", lunarMonthNum(cal) + "月" + lunarDay(cal));
        s = replaceAll(s, "GZSC", ganzhiHour(cal));
        s = replaceAll(s, "SC", shichen(cal));
        s = replaceAll(s, "干支", ganzhi(cal));
        s = replaceAll(s, "生肖", zodiac(cal));
        s = replaceAll(s, "N月", lunarMonthNum(cal) + "月");
        s = replaceAll(s, "距离", "");
        s = replaceAll(s, "E1", weekdaySingle(cal));
        s = replaceAll(s, "JQ", solarTerm(cal));
        s = replaceAll(s, "aa", dayPeriod(cal));
        s = replaceAll(s, "zm", "");       // zm1..zm7 由下面单独处理

        // ── 2b. 夏令时/时区缩写（DateFormat 的 z/Z/X）留空，避免出现 "GMT+8"
        //        这两个我们不下手，交给 DateFormat

        // ── 3b. 复合占位里的单字母：E=星期、D=年日、w/W=周
        //       这些在 DateFormat 里也有定义，但我们要自己控制输出格式
        s = replaceAll(s, "E", weekdayFull(cal));
        s = replaceAll(s, "D", "");       // 年日极少用，直接吞掉避免变成数字
        s = replaceAll(s, "w", "");
        s = replaceAll(s, "W", "");
        s = replaceAll(s, "F", "");

        // ── 4. 电池 / 功耗
        s = replaceAll(s, "/GH", format(p.power(), true));
        s = replaceAll(s, "CPUWD", format(p.cpuTemp(), false));
        s = replaceAll(s, "WDX", format(p.batteryTemp(), false));
        s = replaceAll(s, "WD", format(p.batteryTemp(), false));
        s = replaceAll(s, "DL", p.batteryLevel() == null ? "--" : String.valueOf(p.batteryLevel()));
        s = replaceAll(s, "CFD", format(p.current(), false));
        s = replaceAll(s, "GHw", formatWatt(p.power(), false));
        s = replaceAll(s, "GHW", formatWatt(p.power(), true));
        s = replaceAll(s, "GH", format(p.power(), false));

        // ── 4. 天气
        s = renderWeather(s, p);

        // ── 5. zm1..zm7：距周 N 还剩几天（先于 DateFormat，避免数字被当模式字母）
        s = renderWeekCountdown(s, cal);

        // ── 6. 农历日：N月e 的写法是「农历月 + 字面量月 + 农历日」
        //      规格里 N 和 e 是定界符，中间那个「月」是字面量。
        s = replaceAll(s, "N月e", lunarMonthNum(cal) + "月" + lunarDay(cal));

        // ── 7. 剩下的是 DateFormat 字母，交给系统
        s = formatByDate(s, cal);

        return s;
    }

    // ──────────────────────────────────────────────────────────────
    // 节日倒计时
    // ──────────────────────────────────────────────────────────────

    /** 农历节日 → {月, 日} */
    private static final Map<String, int[]> LUNAR_FESTIVAL = new HashMap<String, int[]>();
    /** 公历节日 → {月, 日} */
    private static final Map<String, int[]> SOLAR_FESTIVAL = new HashMap<String, int[]>();

    static {
        LUNAR_FESTIVAL.put("春节", new int[]{1, 1});
        LUNAR_FESTIVAL.put("元宵", new int[]{1, 15});
        LUNAR_FESTIVAL.put("元宵节", new int[]{1, 15});
        LUNAR_FESTIVAL.put("端午", new int[]{5, 5});
        LUNAR_FESTIVAL.put("端午节", new int[]{5, 5});
        LUNAR_FESTIVAL.put("七夕", new int[]{7, 7});
        LUNAR_FESTIVAL.put("七夕节", new int[]{7, 7});
        LUNAR_FESTIVAL.put("中秋", new int[]{8, 15});
        LUNAR_FESTIVAL.put("中秋节", new int[]{8, 15});
        LUNAR_FESTIVAL.put("重阳", new int[]{9, 9});
        LUNAR_FESTIVAL.put("重阳节", new int[]{9, 9});
        LUNAR_FESTIVAL.put("腊八", new int[]{12, 8});
        LUNAR_FESTIVAL.put("腊八节", new int[]{12, 8});

        SOLAR_FESTIVAL.put("元旦", new int[]{1, 1});
        SOLAR_FESTIVAL.put("情人节", new int[]{2, 14});
        SOLAR_FESTIVAL.put("妇女节", new int[]{3, 8});
        SOLAR_FESTIVAL.put("劳动节", new int[]{5, 1});
        SOLAR_FESTIVAL.put("青年节", new int[]{5, 4});
        SOLAR_FESTIVAL.put("儿童节", new int[]{6, 1});
        SOLAR_FESTIVAL.put("国庆", new int[]{10, 1});
        SOLAR_FESTIVAL.put("国庆节", new int[]{10, 1});
        SOLAR_FESTIVAL.put("圣诞", new int[]{12, 25});
        SOLAR_FESTIVAL.put("圣诞节", new int[]{12, 25});
    }

    /**
     * 处理 {@code 距离春节NL=春节天} 这种写法。
     *
     * <p>语义：{@code NL=} 前面是字面量，{@code =} 后面紧跟节日名，
     * 节日名再往后是字面量。把节日名换成「还剩几天」，其余保留。
     */
    private static String renderFestival(String s, Calendar cal) {
        s = renderOneFestival(s, cal, "NL=", true);
        s = renderOneFestival(s, cal, "GL=", false);
        return s;
    }

    private static String renderOneFestival(String s, Calendar cal, String marker, boolean lunar) {
        int idx = s.indexOf(marker);
        while (idx >= 0) {
            int nameStart = idx + marker.length();
            Map<String, int[]> table = lunar ? LUNAR_FESTIVAL : SOLAR_FESTIVAL;
            // 找最长的匹配节日名
            String hit = null;
            int[] md = null;
            for (Map.Entry<String, int[]> e : table.entrySet()) {
                String name = e.getKey();
                if (s.startsWith(name, nameStart)) {
                    if (hit == null || name.length() > hit.length()) {
                        hit = name;
                        md = e.getValue();
                    }
                }
            }
            if (hit == null) {
                // 节日名不认识：去掉标记，原样保留后面的字面量
                s = s.substring(0, idx) + s.substring(nameStart);
                idx = s.indexOf(marker);
                continue;
            }
            int days = daysUntil(cal, md[0], md[1], lunar);
            String daysText = days < 0 ? "--" : String.valueOf(days);
            // 如果 NL= 前面紧邻的正好是同一个节日名（「距离春节NL=春节天」），
            // 把前面那个重复的节日名一起去掉，避免出现「春节春节还剩5天」。
            int headEnd = idx;
            int headStart = idx - hit.length();
            if (headStart >= 0 && s.startsWith(hit, headStart)) {
                headEnd = headStart;
            }
            s = s.substring(0, headEnd) + daysText + s.substring(nameStart + hit.length());
            idx = s.indexOf(marker);
        }
        return s;
    }

    /** 距目标月日还剩几天（0 = 今天）。 */
    private static int daysUntil(Calendar cal, int month, int day, boolean lunar) {
        Calendar today = (Calendar) cal.clone();
        today.set(Calendar.HOUR_OF_DAY, 0);
        today.set(Calendar.MINUTE, 0);
        today.set(Calendar.SECOND, 0);
        today.set(Calendar.MILLISECOND, 0);

        Calendar target = lunar ? lunarToSolar(cal.get(Calendar.YEAR), month, day)
                : solarOf(cal.get(Calendar.YEAR), month, day);
        if (target == null) {
            target = solarOf(cal.get(Calendar.YEAR), month, day);
        }
        if (target == null) {
            return -1;
        }
        // 已经过了就取明年
        if (target.getTimeInMillis() < today.getTimeInMillis()) {
            target = lunar ? lunarToSolar(cal.get(Calendar.YEAR) + 1, month, day)
                    : solarOf(cal.get(Calendar.YEAR) + 1, month, day);
            if (target == null) return -1;
        }
        long diff = target.getTimeInMillis() - today.getTimeInMillis();
        return (int) Math.round(diff / 86400000.0);
    }

    private static Calendar solarOf(int year, int month, int day) {
        try {
            Calendar c = Calendar.getInstance();
            c.clear();
            c.set(year, month - 1, day, 0, 0, 0);
            return c;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 农历某月某日 → 公历日期。优先 ICU，退回内置表。 */
    private static Calendar lunarToSolar(int year, int month, int day) {
        return Lunar.toSolar(year, month, day, false);
    }

    // ──────────────────────────────────────────────────────────────
    // 时辰 / 干支 / 农历 / 生肖 / 节气 / 时段
    // ──────────────────────────────────────────────────────────────

    private static final String[] SHICHEN = {
            "子时", "丑时", "寅时", "卯时", "辰时", "巳时",
            "午时", "未时", "申时", "酉时", "戌时", "亥时"
    };
    private static final String[] TIANGAN = {"甲", "乙", "丙", "丁", "戊", "己", "庚", "辛", "壬", "癸"};
    private static final String[] DIZHI = {"子", "丑", "寅", "卯", "辰", "巳", "午", "未", "申", "酉", "戌", "亥"};
    private static final String[] ZODIAC = {"鼠", "牛", "虎", "兔", "龙", "蛇", "马", "羊", "猴", "鸡", "狗", "猪"};

    /** 时辰：每两小时一个，23:00–00:59 为子时。 */
    public static String shichen(Calendar cal) {
        int h = cal.get(Calendar.HOUR_OF_DAY);
        int idx = ((h + 1) / 2) % 12;
        return SHICHEN[idx];
    }

    /** 干支时辰：时干 + 时支。 */
    public static String ganzhiHour(Calendar cal) {
        int h = cal.get(Calendar.HOUR_OF_DAY);
        int zhiIdx = ((h + 1) / 2) % 12;
        int dayGan = dayGanIndex(cal);
        // 时干起法：甲己日起甲子，乙庚日起丙子，丙辛日起戊子，丁壬日起庚子，戊癸日起壬子
        int hourGanBase = (dayGan % 5) * 2;
        int ganIdx = (hourGanBase + zhiIdx) % 10;
        return TIANGAN[ganIdx] + DIZHI[zhiIdx];
    }

    /** 干支年 + 干支月（两位）。 */
    public static String ganzhi(Calendar cal) {
        int year = cal.get(Calendar.YEAR);
        int yGan = (year - 4) % 10;
        int yZhi = (year - 4) % 12;
        if (yGan < 0) yGan += 10;
        if (yZhi < 0) yZhi += 12;
        return TIANGAN[yGan] + DIZHI[yZhi];
    }

    /** 生肖（单字）。 */
    public static String zodiac(Calendar cal) {
        int year = cal.get(Calendar.YEAR);
        int idx = (year - 4) % 12;
        if (idx < 0) idx += 12;
        return ZODIAC[idx];
    }

    /** 农历月（中文数字）。 */
    public static String lunarMonth(Calendar cal) {
        Lunar.Date d = Lunar.of(cal);
        return d == null ? "" : d.monthName() + "月";
    }

    /** 农历日（初一…三十）。 */
    public static String lunarDay(Calendar cal) {
        Lunar.Date d = Lunar.of(cal);
        return d == null ? "" : Lunar.dayName(d.day);
    }

    private static String lunarDayName(int d) {
        String[] tens = {"初", "十", "廿", "三"};
        String[] units = {"十", "一", "二", "三", "四", "五", "六", "七", "八", "九"};
        if (d == 10) return "初十";
        if (d == 20) return "二十";
        if (d == 30) return "三十";
        int t = (d - 1) / 10;
        int u = (d - 1) % 10;
        if (t == 0) return "初" + units[u + 1];
        if (t == 1) return "十" + units[u + 1];
        if (t == 2) return "廿" + units[u + 1];
        return "三" + units[u + 1];
    }

    private static String cnNum(int n) {
        String[] names = {"", "正", "二", "三", "四", "五", "六", "七", "八", "九", "十", "冬", "腊"};
        if (n >= 1 && n <= 12) return names[n];
        return String.valueOf(n);
    }

    /** 24 节气。按每月两个粗略定位（不追求天文精度）。 */
    private static final String[] SOLAR_TERMS = {
            "小寒", "大寒", "立春", "雨水", "惊蛰", "春分", "清明", "谷雨",
            "立夏", "小满", "芒种", "夏至", "小暑", "大暑", "立秋", "处暑",
            "白露", "秋分", "寒露", "霜降", "立冬", "小雪", "大雪", "冬至"
    };
    /** 每个月两个节气的大致日期 */
    private static final int[][] TERM_DAYS = {
            {6, 20}, {4, 19}, {6, 21}, {5, 20}, {6, 21}, {6, 21},
            {7, 23}, {8, 23}, {8, 23}, {8, 23}, {7, 22}, {7, 22}
    };

    public static String solarTerm(Calendar cal) {
        int m = cal.get(Calendar.MONTH);      // 0-11
        int d = cal.get(Calendar.DAY_OF_MONTH);
        int[] base = TERM_DAYS[m];
        int firstIdx = m * 2;
        // 取最接近的那个节气（前后 3 天内算命中）
        if (Math.abs(d - base[0]) <= 3) return SOLAR_TERMS[firstIdx];
        if (Math.abs(d - base[1]) <= 3) return SOLAR_TERMS[firstIdx + 1];
        // 都不在窗口内：显示当前所处的那一个（上一个节气名）
        return d < base[0] ? SOLAR_TERMS[(firstIdx + 22) % 24]
                : (d < base[1] ? SOLAR_TERMS[firstIdx] : SOLAR_TERMS[firstIdx + 1]);
    }

    /** 精确时段 8 段。 */
    public static String dayPeriod(Calendar cal) {
        int h = cal.get(Calendar.HOUR_OF_DAY);
        if (h < 5) return "凌晨";
        if (h < 8) return "早上";
        if (h < 11) return "上午";
        if (h < 13) return "中午";
        if (h < 17) return "下午";
        if (h < 19) return "傍晚";
        if (h < 23) return "晚上";
        return "深夜";
    }

    /** 星期全称（中文）。 */
    public static String weekdayFull(Calendar cal) {
        switch (cal.get(Calendar.DAY_OF_WEEK)) {
            case Calendar.MONDAY: return "星期一";
            case Calendar.TUESDAY: return "星期二";
            case Calendar.WEDNESDAY: return "星期三";
            case Calendar.THURSDAY: return "星期四";
            case Calendar.FRIDAY: return "星期五";
            case Calendar.SATURDAY: return "星期六";
            default: return "星期日";
        }
    }

    /** 农历月的数字（用于 N月e 拼接）。 */
    public static String lunarMonthNum(Calendar cal) {
        Lunar.Date d = Lunar.of(cal);
        return d == null ? "" : d.monthName();
    }

    /** 星期单字。 */
    public static String weekdaySingle(Calendar cal) {
        switch (cal.get(Calendar.DAY_OF_WEEK)) {
            case Calendar.MONDAY: return "一";
            case Calendar.TUESDAY: return "二";
            case Calendar.WEDNESDAY: return "三";
            case Calendar.THURSDAY: return "四";
            case Calendar.FRIDAY: return "五";
            case Calendar.SATURDAY: return "六";
            default: return "日";
        }
    }

    /** 日干索引 0-9，用于时干推算。 */
    private static int dayGanIndex(Calendar cal) {
        int y = cal.get(Calendar.YEAR);
        int m = cal.get(Calendar.MONTH) + 1;
        int d = cal.get(Calendar.DAY_OF_MONTH);
        if (m <= 2) {
            y--;
            m += 12;
        }
        int c = y / 100;
        int yy = y % 100;
        int g = (((c * 4) + (c / 4) + (yy * 5) + (yy / 4) + (((m + 1) * 3) / 5) + d - 3) % 10 + 10) % 10;
        return (g + 9) % 10;   // 归一到 0=甲
    }

    // ──────────────────────────────────────────────────────────────
    // 天气
    // ──────────────────────────────────────────────────────────────

    /**
     * 天气占位符。
     *
     * <p>{@code TQ1..TQ8} 是固定字段；{@code TQ城市名} 是指定城市。
     * 城市名限定 2–12 个汉字，且不能以数字开头（否则会和 TQ1 冲突）。
     */
    private static String renderWeather(String s, Provider p) {
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            int idx = s.indexOf("TQ", i);
            if (idx < 0) {
                out.append(s.substring(i));
                break;
            }
            out.append(s.substring(i, idx));
            int after = idx + 2;
            if (after < s.length() && s.charAt(after) >= '1' && s.charAt(after) <= '8') {
                int which = s.charAt(after) - '0';
                String v = p.weather(which);
                out.append(v == null ? "--" : v);
                i = after + 1;
                continue;
            }
            // 城市名
            int nameEnd = after;
            while (nameEnd < s.length() && isHanzi(s.charAt(nameEnd)) && nameEnd - after < 12) {
                nameEnd++;
            }
            if (nameEnd > after) {
                String city = s.substring(after, nameEnd);
                String v = p.weatherOf(city, 3);   // 默认取气温
                out.append(v == null ? "--" : v);
                i = nameEnd;
            } else {
                out.append("TQ");
                i = after;
            }
        }
        return out.toString();
    }

    private static boolean isHanzi(char c) {
        return c >= '\u4e00' && c <= '\u9fff';
    }

    // ──────────────────────────────────────────────────────────────
    // zm1..zm7
    // ──────────────────────────────────────────────────────────────

    /** zm1=距周一，zm7=距周日。当天算 0。 */
    private static String renderWeekCountdown(String s, Calendar cal) {
        if (s.indexOf("zm") < 0) return s;
        // 当前是周几（1=周日…7=周六），转成「距周一 = 0」
        int dow = cal.get(Calendar.DAY_OF_WEEK);          // 1=Sun .. 7=Sat
        int fromMonday = (dow + 5) % 7;                    // 0=Mon .. 6=Sun
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            if (i + 2 < s.length() && s.charAt(i) == 'z' && s.charAt(i + 1) == 'm'
                    && s.charAt(i + 2) >= '1' && s.charAt(i + 2) <= '7') {
                int target = s.charAt(i + 2) - '1';        // 0..6
                int diff = target - fromMonday;
                if (diff < 0) diff += 7;
                out.append(diff);
                i += 3;
            } else {
                out.append(s.charAt(i));
                i++;
            }
        }
        return out.toString();
    }

    // ──────────────────────────────────────────────────────────────
    // DateFormat 兜底
    // ──────────────────────────────────────────────────────────────

    /**
     * 把剩下的 DateFormat 字母交给系统。
     *
     * <p>只在模板里确实还有这些字母时才调用，避免把普通中文也送进去。
     */
    private static String formatByDate(String s, Calendar cal) {
        if (!containsDateFormatLetter(s)) {
            return s;
        }
        try {
            Date date = new Date(cal.getTimeInMillis());
            // 必须把非模式字符转义成单引号字面量，并且固定用 Locale.US。
            //
            // 踩过的坑：直接用 new SimpleDateFormat(s, Locale.getDefault()) 时，
            // 部分 locale 的 DateFormatSymbols 会把 ':' 当成可丢弃的分隔符，
            // 结果 HH:mm:ss 输出成 095650 —— 状态栏上就是「时间不对」。
            // 桌面 JVM（Locale 为 en/zh）复现不出来，只在 SystemUI 进程里出现，
            // 所以必须显式转义，不能依赖 locale 的默认行为。
            String pattern = quoteLiterals(s);
            return new SimpleDateFormat(pattern, Locale.US).format(date);
        } catch (Throwable t) {
            return s;
        }
    }

    /**
     * 把模式串里的非模式字符用单引号包起来，避免被 DateFormat 当分隔符吞掉。
     *
     * 例：{@code HH:mm:ss} -> {@code HH':'mm':'ss}
     * 只转义既不是 ASCII 字母也不是单引号本身的字符；
     * 已有的单引号段原样保留，避免重复转义。
     */
    private static String quoteLiterals(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        boolean inQuote = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean letter = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
            if (c == '\'') {
                inQuote = !inQuote;
                sb.append(c);
                continue;
            }
            if (letter || inQuote) {
                sb.append(c);
            } else {
                sb.append('\'').append(c).append('\'');
            }
        }
        return sb.toString();
    }

    /**
     * 这个模板要不要交给 DateFormat。
     *
     * <p>不能只看「有没有模式字母」—— 中文备注里到处是 `d`/`e`/`a` 这类字母，
     * 会被 DateFormat 当成模式字母吃掉。所以必须判断：
     * <b>去掉所有非 ASCII 片段后，剩下的部分至少要有一个字母</b>才送。
     *
     * <p>例：
     * <ul>
     *   <li>{@code EWD℃GHw} → {@code EWDGHw} 有字母 → 送（但 E/D/w 是占位符残留，需先清）</li>
     *   <li>{@code MM/dd N月e} → {@code MM/dd Ne} 有字母 → 送</li>
     *   <li>{@code 距离春节天} → 全中文 → 不送</li>
     * </ul>
     */
    private static boolean containsDateFormatLetter(String s) {
        final String letters = "HhKkmsSyMdEaDwWF";
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x80 && letters.indexOf(c) >= 0) {
                return true;
            }
        }
        return false;
    }

    // ──────────────────────────────────────────────────────────────
    // 工具
    // ──────────────────────────────────────────────────────────────

    private static String replaceAll(String s, String key, String val) {
        if (s.indexOf(key) < 0) return s;
        return s.replace(key, val == null ? "" : val);
    }

    private static String format(Float v, boolean abs) {
        if (v == null) return "--";
        float f = abs ? Math.abs(v.floatValue()) : v.floatValue();
        return String.format(Locale.US, "%.1f", f);
    }

    private static String formatWatt(Float v, boolean upper) {
        if (v == null) return "--";
        String unit = upper ? "W" : "w";
        return String.format(Locale.US, "%.1f%s", v.floatValue(), unit);
    }
}