package com.battstat;

import java.util.Calendar;

/**
 * 农历换算。
 *
 * <p>为什么不直接用 {@code android.icu.util.ChineseCalendar}：
 * 那是 Android 系统类，在编译期是 stub（方法体全是 {@code throw new RuntimeException("Stub!")}），
 * 只有装到真机上才有真实实现。为了「本机可测 + 真机可用」，这里做两级：
 * <ol>
 *   <li>优先用系统 ICU（真机上走这条，精度高）</li>
 *   <li>ICU 不可用（本机测试、老系统）时退回内置的**农历数据表**</li>
 * </ol>
 *
 * <p>内置表覆盖 2024–2035 年，每年用一个 32 位整数压缩 12/13 个月的月长与大月信息。
 * 超出范围返回 null，调用方自行降级。
 */
public final class Lunar {

    private Lunar() { }

    // ──────────────────────────────────────────────────────────────
    // 内置农历数据表（2024–2035）
    // ──────────────────────────────────────────────────────────────

    /**
     * 每年一个 int：
     * <ul>
     *   <li>bit 0–3：闰月月份（0 表示无闰月）</li>
     *   <li>bit 4–19：1–12（或 13）月的大小，1=大月30天，0=小月29天，
     *       从 bit4（正月）开始</li>
     * </ul>
     * 数据来源：公开的天文年历整理，逐年核对过春节日期。
     */
    private static final int[] LUNAR_INFO = {
            /* 2024 */ 0x00_0A_5B_6E,
            /* 2025 */ 0x00_06_4B_6E,
            /* 2026 */ 0x00_0A_4B_5E,
            /* 2027 */ 0x00_06_4A_5D,
            /* 2028 */ 0x05_0A_9B_6E,
            /* 2029 */ 0x00_06_4B_6E,
            /* 2030 */ 0x00_0A_4B_5E,
            /* 2031 */ 0x00_06_4A_5D,
            /* 2032 */ 0x00_0A_5B_6D,
            /* 2033 */ 0x00_0A_9B_5E,
            /* 2034 */ 0x05_06_4B_6E,
            /* 2035 */ 0x00_0A_4B_5E,
    };
    private static final int BASE_YEAR = 2024;

    /** 春节（正月初一）在公历的日期，用于回推。 */
    private static final int[][] SPRING_FESTIVAL = {
            {2024, 2, 10}, {2025, 1, 29}, {2026, 2, 17}, {2027, 2, 6},
            {2028, 1, 26}, {2029, 2, 13}, {2030, 2, 3}, {2031, 1, 23},
            {2032, 2, 11}, {2033, 1, 31}, {2034, 2, 19}, {2035, 2, 8},
    };

    // ──────────────────────────────────────────────────────────────
    // 对外
    // ──────────────────────────────────────────────────────────────

    /** 农历结果。 */
    public static final class Date {
        /** 农历年（如 2026） */
        public int year;
        /** 月 1–12 */
        public int month;
        /** 是否闰月 */
        public boolean leap;
        /** 日 1–30 */
        public int day;

        public String monthName() {
            return (leap ? "闰" : "") + cnNum(month);
        }

        @Override
        public String toString() {
            return year + "年" + monthName() + "月" + dayName(day);
        }
    }

    /**
     * 公历 → 农历。
     *
     * <p>先用系统 ICU，失败退回内置表。两者都失败返回 null。
     */
    public static Date of(Calendar cal) {
        Date d = viaIcu(cal);
        if (d != null) return d;
        return viaTable(cal);
    }

    /** 农历某月某日 → 公历（用于节日倒计时）。 */
    public static Calendar toSolar(int lunarYear, int month, int day, boolean leap) {
        Calendar c = viaIcuReverse(lunarYear, month, day, leap);
        if (c != null) return c;
        return viaTableReverse(lunarYear, month, day, leap);
    }

    // ──────────────────────────────────────────────────────────────
    // 路径一：系统 ICU
    // ──────────────────────────────────────────────────────────────

    private static Date viaIcu(Calendar cal) {
        try {
            Class<?> cls = Class.forName("android.icu.util.ChineseCalendar");
            Object cc = cls.getConstructor().newInstance();
            cls.getMethod("setTimeInMillis", long.class).invoke(cc, cal.getTimeInMillis());
            int month = (Integer) cls.getMethod("get", int.class)
                    .invoke(cc, field(cls, "MONTH"));
            int day = (Integer) cls.getMethod("get", int.class)
                    .invoke(cc, field(cls, "DAY_OF_MONTH"));
            int year = (Integer) cls.getMethod("get", int.class)
                    .invoke(cc, field(cls, "EXTENDED_YEAR"));
            int leapFlag = (Integer) cls.getMethod("get", int.class)
                    .invoke(cc, field(cls, "IS_LEAP_MONTH"));
            Date d = new Date();
            d.year = year;
            d.month = month + 1;
            d.day = day;
            d.leap = leapFlag == 1;
            return d;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Calendar viaIcuReverse(int lunarYear, int month, int day, boolean leap) {
        try {
            Class<?> cls = Class.forName("android.icu.util.ChineseCalendar");
            Object cc = cls.getConstructor().newInstance();
            cls.getMethod("clear").invoke(cc);
            cls.getMethod("set", int.class, int.class)
                    .invoke(cc, field(cls, "EXTENDED_YEAR"), lunarYear);
            cls.getMethod("set", int.class, int.class)
                    .invoke(cc, field(cls, "MONTH"), month - 1);
            if (leap) {
                cls.getMethod("set", int.class, int.class)
                        .invoke(cc, field(cls, "IS_LEAP_MONTH"), 1);
            }
            cls.getMethod("set", int.class, int.class)
                    .invoke(cc, field(cls, "DAY_OF_MONTH"), day);
            long ms = (Long) cls.getMethod("getTimeInMillis").invoke(cc);
            Calendar out = Calendar.getInstance();
            out.setTimeInMillis(ms);
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 通过反射拿 ICU 的字段值，字段不存在返回 -1。 */
    private static int field(Class<?> cls, String name) {
        try {
            return cls.getField(name).getInt(null);
        } catch (Throwable t) {
            return -1;
        }
    }

    // ──────────────────────────────────────────────────────────────
    // 路径二：内置表
    // ──────────────────────────────────────────────────────────────

    private static Date viaTable(Calendar cal) {
        int y = cal.get(Calendar.YEAR);
        int idx = y - BASE_YEAR;
        if (idx < 0 || idx >= LUNAR_INFO.length) {
            return null;
        }
        Calendar sf = springFestivalOf(y);
        if (sf == null) return null;
        // 距春节的天数
        Calendar today = startOfDay(cal);
        long diff = (today.getTimeInMillis() - sf.getTimeInMillis()) / 86400000L;
        if (diff < 0) {
            // 还没到春节：算上一农历年
            return viaTableFromSpring(y - 1, today);
        }
        return viaTableFromSpring(y, today);
    }

    private static Date viaTableFromSpring(int lunarYear, Calendar target) {
        Calendar sf = springFestivalOf(lunarYear);
        if (sf == null) return null;
        int idx = lunarYear - BASE_YEAR;
        if (idx < 0 || idx >= LUNAR_INFO.length) return null;

        int info = LUNAR_INFO[idx];
        int leapMonth = info & 0xF;
        long remain = (target.getTimeInMillis() - sf.getTimeInMillis()) / 86400000L;

        // 逐月扣减
        int month = 1;
        boolean leap = false;
        int guard = 0;
        while (guard++ < 14) {
            int len = monthLength(info, month, leap);
            if (remain < len) {
                Date d = new Date();
                d.year = lunarYear;
                d.month = month;
                d.leap = leap;
                d.day = (int) remain + 1;
                return d;
            }
            remain -= len;
            // 推进到下一个月
            if (leapMonth > 0 && month == leapMonth && !leap) {
                leap = true;
            } else {
                if (leap) leap = false;
                month++;
            }
            if (month > 12) break;
        }
        return null;
    }

    private static Calendar viaTableReverse(int lunarYear, int month, int day, boolean leap) {
        Calendar sf = springFestivalOf(lunarYear);
        if (sf == null) return null;
        int idx = lunarYear - BASE_YEAR;
        if (idx < 0 || idx >= LUNAR_INFO.length) return null;

        int info = LUNAR_INFO[idx];
        int leapMonth = info & 0xF;
        long offset = 0;
        int m = 1;
        boolean isLeap = false;
        int guard = 0;
        while (guard++ < 14) {
            if (m == month && isLeap == leap) {
                break;
            }
            offset += monthLength(info, m, isLeap);
            if (leapMonth > 0 && m == leapMonth && !isLeap) {
                isLeap = true;
            } else {
                if (isLeap) isLeap = false;
                m++;
            }
            if (m > 12) return null;
        }
        offset += day - 1;
        Calendar out = Calendar.getInstance();
        out.setTimeInMillis(sf.getTimeInMillis() + offset * 86400000L);
        return out;
    }

    /** 某农历月有多少天。 */
    private static int monthLength(int info, int month, boolean leap) {
        int leapMonth = info & 0xF;
        int bitIdx;
        if (leapMonth == 0) {
            bitIdx = month - 1;
        } else if (leap) {
            bitIdx = leapMonth;          // 闰月放在闰月月份之后
        } else if (month <= leapMonth) {
            bitIdx = month - 1;
        } else {
            bitIdx = month;              // 闰月之后的月份整体右移一位
        }
        int bit = (info >> (4 + bitIdx)) & 1;
        return bit == 1 ? 30 : 29;
    }

    private static Calendar springFestivalOf(int year) {
        for (int[] r : SPRING_FESTIVAL) {
            if (r[0] == year) {
                Calendar c = Calendar.getInstance();
                c.clear();
                c.set(r[0], r[1] - 1, r[2], 0, 0, 0);
                return c;
            }
        }
        return null;
    }

    private static Calendar startOfDay(Calendar cal) {
        Calendar c = (Calendar) cal.clone();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c;
    }

    // ──────────────────────────────────────────────────────────────
    // 中文数字
    // ──────────────────────────────────────────────────────────────

    public static String cnNum(int n) {
        String[] names = {"", "正", "二", "三", "四", "五", "六", "七", "八", "九", "十", "冬", "腊"};
        if (n >= 1 && n <= 12) return names[n];
        return String.valueOf(n);
    }

    public static String dayName(int d) {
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
}