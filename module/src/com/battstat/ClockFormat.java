package com.battstat;

/**
 * 时钟格式纯逻辑，逐行照搬原包 MiuiSystemUiModule 的实现。
 * 这部分不依赖 Android，可以直接单测。
 */
public final class ClockFormat {

    private ClockFormat() { }

    /**
     * 时段标签。照搬 clockPeriodLabel(int,int)（原包 :708）。
     * style: 0=不显示, 1=中文细分, 2=AM/PM
     */
    public static String periodLabel(int hour, int style) {
        int h = ((hour % 24) + 24) % 24;   // 负数也归一到 0~23

        if (style == 2) {
            return h < 12 ? "AM" : "PM";
        }
        if (style != 1) {
            return "";
        }
        if (h == 0) return "半夜";
        if (h <= 5) return "凌晨";
        if (h <= 11) return "上午";
        if (h == 12) return "中午";
        if (h <= 17) return "下午";
        if (h == 18) return "傍晚";
        return "晚上";
    }

    /**
     * 把时段插进格式串。照搬 decorateClockFormatWithPeriod（原包 :1011）。
     * pos: 0=时间前, 1=时间后
     */
    public static String decorate(String fmt, String period, int pos) {
        if (fmt == null) fmt = "HH:mm";
        if (period == null || period.isEmpty()) return fmt;

        // 单引号转义，避免被当成格式字符
        String quoted = "'" + period.replace("'", "''") + "'";

        int hourIdx = findFirstHourField(fmt);
        if (hourIdx < 0) {
            return pos == 0 ? quoted + " " + fmt : fmt + " " + quoted;
        }
        if (pos == 0) {
            return fmt.substring(0, hourIdx) + quoted + " " + fmt.substring(hourIdx);
        }
        int end = findTimeFieldEnd(fmt, hourIdx);
        return fmt.substring(0, end) + " " + quoted + fmt.substring(end);
    }

    /** 找第一个小时字段（H/h/K/k），跳过引号区 */
    static int findFirstHourField(String fmt) {
        boolean inQuote = false;
        for (int i = 0; i < fmt.length(); i++) {
            char c = fmt.charAt(i);
            if (c == '\'') {
                if (i + 1 < fmt.length() && fmt.charAt(i + 1) == '\'') { i++; }
                else { inQuote = !inQuote; }
                continue;
            }
            if (!inQuote && (c == 'H' || c == 'h' || c == 'K' || c == 'k')) return i;
        }
        return -1;
    }

    /** 从 hourIdx 起，跳过连续的时间字段（含 : 分隔符），返回时间字段结束位置 */
    static int findTimeFieldEnd(String fmt, int hourIdx) {
        boolean inQuote = false;
        int i = hourIdx;
        int lastField = hourIdx;
        for (; i < fmt.length(); i++) {
            char c = fmt.charAt(i);
            if (c == '\'') {
                if (i + 1 < fmt.length() && fmt.charAt(i + 1) == '\'') { i++; continue; }
                inQuote = !inQuote;
                continue;
            }
            if (inQuote) continue;
            if (isTimeField(c) || c == ':' || c == '.') {
                lastField = i;
            } else {
                break;
            }
        }
        return lastField + 1;
    }

    private static boolean isTimeField(char c) {
        return c == 'H' || c == 'h' || c == 'K' || c == 'k'
                || c == 'm' || c == 's' || c == 'S' || c == 'a';
    }

    /** 格式串是否需要秒级刷新。照搬 clockFormatNeedsSecondTicks（原包 :535） */
    public static boolean needsSecondTicks(String fmt) {
        if (fmt == null) return false;
        boolean inQuote = false;
        for (int i = 0; i < fmt.length(); i++) {
            char c = fmt.charAt(i);
            if (c == '\'') {
                if (i + 1 < fmt.length() && fmt.charAt(i + 1) == '\'') { i++; }
                else { inQuote = !inQuote; }
                continue;
            }
            if (!inQuote && (c == 's' || c == 'S')) return true;
        }
        return false;
    }

    /** 刷新间隔。照搬 clockRefreshDelayMillis（原包 :810） */
    public static long refreshDelayMillis(String fmt, long now) {
        long unit = needsSecondTicks(fmt) ? 1000L : 60000L;
        long rem = now % unit;
        if (rem < 0) rem += unit;
        return unit + 1 - rem;   // +1ms 防抖
    }

    /** 把原包的 || 换行符换成真换行 */
    public static String applyLineBreaks(String s) {
        return s == null ? null : s.replace("||", "\r\n");
    }
}

