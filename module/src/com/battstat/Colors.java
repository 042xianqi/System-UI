package com.battstat;

import android.graphics.Color;

/**
 * 颜色解析 —— 支持十六进制与中文色名，以及「按位序列」写法。
 *
 * <p>自研实现。色名表按常见中文色词整理，序列语法见 {@link #parseSequence(String)}。
 */
public final class Colors {

    private Colors() { }

    /** 中文色名 → ARGB。找不到返回 null。 */
    public static Integer parse(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.length() == 0) return null;

        // 十六进制：#RRGGBB / RRGGBB / #AARRGGBB / AARRGGBB
        String hex = t.startsWith("#") ? t.substring(1) : t;
        if (isHex(hex)) {
            try {
                long v = Long.parseLong(hex, 16);
                if (hex.length() == 6) {
                    return Integer.valueOf(0xFF000000 | (int) v);
                } else if (hex.length() == 8) {
                    return Integer.valueOf((int) v);
                } else if (hex.length() == 3) {
                    int r = (int) ((v >> 8) & 0xF);
                    int g = (int) ((v >> 4) & 0xF);
                    int b = (int) (v & 0xF);
                    return Integer.valueOf(0xFF000000 | (r * 17) << 16 | (g * 17) << 8 | (b * 17));
                }
            } catch (NumberFormatException ignored) {
                // 落到色名表
            }
        }

        return nameOf(t);
    }

    /**
     * 色名表。
     *
     * <p>按需补充；这里放的是该类格式串里实际出现的色词，
     * 以及常见的中文颜色。不做「相似色匹配」，只做精确名匹配。
     */
    public static Integer nameOf(String name) {
        if (name == null) return null;
        String n = name.trim();
        if (n.length() == 0) return null;

        if ("黑".equals(n) || "黑色".equals(n)) return Integer.valueOf(Color.BLACK);
        if ("白".equals(n) || "白色".equals(n)) return Integer.valueOf(Color.WHITE);
        if ("红".equals(n) || "红色".equals(n)) return Integer.valueOf(0xFFFF0000);
        if ("绿".equals(n) || "绿色".equals(n)) return Integer.valueOf(0xFF00CC00);
        if ("蓝".equals(n) || "蓝色".equals(n)) return Integer.valueOf(0xFF0066FF);
        if ("橙".equals(n) || "橙色".equals(n)) return Integer.valueOf(0xFFFF8800);
        if ("黄".equals(n) || "黄色".equals(n)) return Integer.valueOf(0xFFFFD400);
        if ("紫".equals(n) || "紫色".equals(n)) return Integer.valueOf(0xFF9900CC);
        if ("青".equals(n) || "青色".equals(n)) return Integer.valueOf(0xFF00CCCC);
        if ("粉".equals(n) || "粉色".equals(n)) return Integer.valueOf(0xFFFF88BB);
        if ("棕".equals(n) || "棕色".equals(n)) return Integer.valueOf(0xFF8B5A2B);
        if ("灰".equals(n) || "灰色".equals(n)) return Integer.valueOf(0xFF888888);
        if ("浅灰".equals(n)) return Integer.valueOf(0xFFCCCCCC);
        if ("深灰".equals(n)) return Integer.valueOf(0xFF555555);
        if ("浅绿".equals(n)) return Integer.valueOf(0xFF99DD99);
        if ("深绿".equals(n)) return Integer.valueOf(0xFF006600);
        if ("浅蓝".equals(n)) return Integer.valueOf(0xFF99CCFF);
        if ("深蓝".equals(n)) return Integer.valueOf(0xFF003366);
        if ("浅红".equals(n)) return Integer.valueOf(0xFFFF9999);
        if ("透明".equals(n)) return Integer.valueOf(0x00000000);
        return null;
    }

    /**
     * 颜色序列：{@code 1红2绿3紫5蓝}。
     *
     * <p>语义：按显示出来的**第 N 个字**上色，N 从 1 开始。
     * 没写的号位保持原色，多写的号位不处理。
     *
     * @return 下标 0 对应第 1 个字的颜色数组；不含号位写法时返回 null
     */
    public static int[] parseSequence(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.length() == 0) return null;
        if (!startsWithDigit(t)) return null;

        // 先扫一遍最大号位
        int maxPos = 0;
        int i = 0;
        List0 acc = new List0();
        while (i < t.length()) {
            int start = i;
            while (i < t.length() && t.charAt(i) >= '0' && t.charAt(i) <= '9') {
                i++;
            }
            if (i == start) {
                // 没有号位，视为颜色名的一部分（理论上不会到这里）
                break;
            }
            int pos;
            try {
                pos = Integer.parseInt(t.substring(start, i));
            } catch (NumberFormatException e) {
                break;
            }
            int nameStart = i;
            // 颜色名取到下一个数字之前
            while (i < t.length() && !(t.charAt(i) >= '0' && t.charAt(i) <= '9')) {
                i++;
            }
            String name = t.substring(nameStart, i).trim();
            Integer c = parse(name);
            if (c == null) continue;
            acc.add(pos, c.intValue());
            if (pos > maxPos) maxPos = pos;
        }
        if (maxPos == 0) return null;

        int[] out = new int[maxPos];
        // 0 表示该位不覆盖
        for (int k = 0; k < acc.size; k++) {
            int pos = acc.pos[k];
            if (pos >= 1 && pos <= maxPos) {
                out[pos - 1] = acc.color[k];
            }
        }
        return out;
    }

    private static boolean startsWithDigit(String s) {
        if (s.length() == 0) return false;
        char c = s.charAt(0);
        return c >= '0' && c <= '9';
    }

    private static boolean isHex(String s) {
        if (s.length() != 3 && s.length() != 6 && s.length() != 8) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!ok) return false;
        }
        return true;
    }

    /** 极简的动态数组，避免引入 ArrayList<Integer> 的装箱开销。 */
    private static final class List0 {
        int[] pos = new int[8];
        int[] color = new int[8];
        int size;

        void add(int p, int c) {
            if (size == pos.length) {
                int[] np = new int[size * 2];
                int[] nc = new int[size * 2];
                System.arraycopy(pos, 0, np, 0, size);
                System.arraycopy(color, 0, nc, 0, size);
                pos = np;
                color = nc;
            }
            pos[size] = p;
            color[size] = c;
            size++;
        }
    }
}