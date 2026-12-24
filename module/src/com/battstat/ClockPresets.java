package com.battstat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 内置时钟样式预设。
 *
 * <p>每条是一段完整的块式格式串。选中后原样写进 formatKey，
 * 由 {@link FormatSpec} + {@link RichText} 解析渲染。
 *
 * <p>这些样式按公开的格式规格自己写，不来自任何第三方代码。
 */
public final class ClockPresets {

    private ClockPresets() { }

    public static final class Preset {
        public final String name;
        public final String desc;
        public final String format;

        Preset(String name, String desc, String format) {
            this.name = name;
            this.desc = desc;
            this.format = format;
        }
    }

    private static final List<Preset> ALL = new ArrayList<Preset>();

    static {
        // 1 基础
        ALL.add(new Preset("时间显秒", "单行 HH:mm:ss，只显示时间",
                "{全局参数:整体宽度=130}\n{格式=HH:mm:ss}"));

        // 2
        ALL.add(new Preset("时间+日期", "上行时间，下行月日与星期",
                "{全局参数:整体行距=-2,整体宽度=135}\n"
                        + "{格式=HH:mm,大小=100}\n"
                        + "{换行=1}\n"
                        + "{格式=MM/dd E,大小=55,偏移=0,-2}"));

        // 3
        ALL.add(new Preset("素时温耗", "上行时间显秒，下行星期+温度+功耗",
                "{全局参数:整体行距=0,整体宽度=128}\n"
                        + "{格式=HH:mm:ss,偏移=0,0}\n"
                        + "{换行=1}\n"
                        + "{格式=EWD℃GHw,大小=75,偏移=1,-9}"));

        // 4 胶囊
        ALL.add(new Preset("胶囊日历", "双层圆角胶囊，黑字",
                "{全局参数:整体宽度=95}\n"
                        + "{格式=,背景上=0,背景左=-1,背景右=95,背景下=-2,背景颜色=E0F8FC,圆角弧度=25,圆角方向=全部}\n"
                        + "{格式=,大小=150,背景上=-3,背景左=-4,背景右=92,背景下=-5,背景颜色=B6E6EF,圆角弧度=25,圆角方向=全部}\n"
                        + "{格式=HH:mm,颜色=黑,大小=145,偏移=7,2}"));

        // 5
        ALL.add(new Preset("双色辰牌", "橙黑四层错位立体感",
                "{全局参数:整体宽度=110,整体位置=-3,-13,整体高度=65}\n"
                        + "{格式=,背景颜色=橙,背景左=-7,背景右=98,背景上=1,背景下=13,圆角弧度=5}\n"
                        + "{格式=,背景颜色=橙,背景左=-2,背景右=103,背景上=-4,背景下=8,圆角弧度=5}\n"
                        + "{格式=,背景颜色=黑,背景左=-9,背景右=96,背景上=-1,背景下=11,圆角弧度=5}\n"
                        + "{格式=,背景颜色=黑,背景左=-4,背景右=101,背景上=-6,背景下=6,圆角弧度=5}\n"
                        + "{格式=SC,颜色=橙,大小=100,偏移=5,-2}\n"
                        + "{格式=HH:mm,颜色=橙,大小=100,偏移=0,-2}"));

        // 6
        ALL.add(new Preset("轻简气泡", "白底 + 黑条 + 橙条",
                "{全局参数:整体行距=-4,整体高度=59,整体宽度=125}\n"
                        + "{格式=,背景颜色=白,背景下=37,背景上=2,背景左=-2,背景右=118,圆角弧度=6,圆角方向=全部}\n"
                        + "{格式=,背景颜色=黑,背景左=-4,背景右=116,背景上=0,背景下=9,圆角弧度=5,圆角方向=上}\n"
                        + "{格式=,背景颜色=橙,背景左=-4,背景右=116,背景上=-27,背景下=35,圆角弧度=5,圆角方向=下}\n"
                        + "{格式=M/d,大小=80,颜色=白,偏移=9,10}\n"
                        + "{格式=N月e,大小=80,换行=1,颜色=白,偏移=1,10}\n"
                        + "{格式=SC,大小=85,颜色=黑,偏移=7,-10}\n"
                        + "{格式=HH:mm:ss,大小=85,颜色=黑,偏移=2,-10}"));

        // 7
        ALL.add(new Preset("时辰历笺", "灰底胶囊嵌两个黑块，左星期右时间",
                "{全局参数:整体宽度=150,整体高度=58}\n"
                        + "{格式=,背景颜色=灰,背景上=5,背景下=5,背景右=145,圆角弧度=25,圆角方向=全部}\n"
                        + "{格式=,背景颜色=黑,背景左=-5,背景右=67,圆角弧度=20,圆角方向=全部}\n"
                        + "{格式=E,大小=110,颜色=白,偏移=13,2}\n"
                        + "{格式=,背景颜色=黑,背景左=-15,背景右=85,圆角弧度=20,圆角方向=全部}\n"
                        + "{格式=HH:mm,大小=110,颜色=白,偏移=20,2}"));

        // 8
        ALL.add(new Preset("双格简时", "浅灰圆角底，左大时间右下日期",
                "{全局参数:整体行距=0,整体位置=0,0,整体宽度=130,整体高度=52}\n"
                        + "{格式=,背景上=1,背景下=25,背景左=1,背景右=120,背景颜色=浅灰,圆角弧度=18}\n"
                        + "{格式=HH:mm,颜色=黑,偏移=6,0}\n"
                        + "{格式=MM/dd,大小=50,颜色=黑,偏移=0,10,换行=1}\n"
                        + "{格式=E,大小=50,颜色=黑,偏移=88,-1}"));

        // 9
        ALL.add(new Preset("留白时序", "三段竖排，红绿蓝三色块",
                "{全局参数:整体行距=-4,整体高度=60,整体宽度=110,整体位置=0,-10}\n"
                        + "{格式=,背景颜色=#d71345,圆角方向=全部,圆角弧度=5,背景右=32,背景上=-3,背景下=3}\n"
                        + "{格式=SC,大小=75,文字颜色=白,偏移=15}\n"
                        + "{格式=HH:mm,大小=100,偏移=2,13}\n"
                        + "{换行=1}\n"
                        + "{格式=,背景颜色=绿,圆角弧度=3,背景左=-71,背景右=101,背景上=-4,背景下=5}\n"
                        + "{格式=MM/dd N月e,大小=75,字距=-0.4,偏移=0,10}\n"
                        + "{换行=1}\n"
                        + "{格式=E,大小=55,偏移=0,-3}\n"
                        + "{格式=,大小=45,背景颜色=蓝,圆角方向=全部,圆角弧度=3,背景左=-10,背景右=30,背景上=-5,背景下=-1}\n"
                        + "{格式=距离春节NL=春节天,大小=50,偏移=5,-4}"));

        // 10
        ALL.add(new Preset("极简双行", "上行时间，下行日期，无装饰",
                "{全局参数:整体行距=0.7}\n"
                        + "{格式=HH:mm:ss,大小=120,换行=1}\n"
                        + "{格式=M月d日,大小=120,偏移=3,0}"));

        // 11
        // 单行按位上色：前 5 位一份大小/颜色，秒位单独。
        // 格式串必须写 HH:mm:ss。写成 HH:mmss 时 DateFormat 会把
        // mmss 连读成「分分秒秒」，输出 095204 这种缺冒号的串（实测过）。
        ALL.add(new Preset("异色极简", "单行按位上色，秒位红字",
                "{全局参数:整体宽度=130}\n"
                        + "{格式=HH:mm:ss,颜色=1红,大小=//////////90/90/90}"));

        // 12
        ALL.add(new Preset("辰灯小笺", "两行：星期+时间 / 日期+温耗",
                "{全局参数:整体行距=0,整体宽度=135}\n"
                        + "{格式=E,大小=75}\n"
                        + "{格式=HH:mm,偏移=3,0}\n"
                        + "{换行=1}\n"
                        + "{格式=MM/dd,大小=75,偏移=0,-9}\n"
                        + "{格式=WD℃GHw,大小=75,偏移=0,-9}"));
    }

    public static List<Preset> all() {
        return Collections.unmodifiableList(ALL);
    }

    public static String[] names() {
        String[] out = new String[ALL.size()];
        for (int i = 0; i < ALL.size(); i++) {
            out[i] = ALL.get(i).name;
        }
        return out;
    }

    /** 列表里显示用：名字 + 说明 */
    public static String[] labels() {
        String[] out = new String[ALL.size()];
        for (int i = 0; i < ALL.size(); i++) {
            Preset p = ALL.get(i);
            out[i] = p.name + "  ·  " + p.desc;
        }
        return out;
    }

    /** 按名字找第几条，找不到返回 -1 */
    public static int indexOfFormat(String format) {
        if (format == null) return -1;
        for (int i = 0; i < ALL.size(); i++) {
            if (ALL.get(i).format.equals(format)) return i;
        }
        return -1;
    }

    public static int count() {
        return ALL.size();
    }

    /**
     * 生成菜单 JSON 里的 options 数组。
     *
     * 结构必须与 Rust menu.rs 下发的 choice 选项一致：
     * [{"label":"显示文字","value":"回写值"}, ...]
     *
     * label 用「名字 · 说明」，value 是完整格式串。
     * 末尾追加一条「自定义…」，它的 value 是空串，选中时把当前
     * 自由输入框的行为保留下来（界面会当作空值，用户仍可手输）。
     */
    public static String optionsJson() {
        StringBuilder sb = new StringBuilder(1024);
        sb.append('[');
        for (int i = 0; i < ALL.size(); i++) {
            Preset p = ALL.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"label\":\"");
            appendEscaped(sb, p.name + " · " + p.desc);
            sb.append("\",\"value\":\"");
            appendEscaped(sb, p.format);
            sb.append("\"}");
        }
        sb.append(']');
        return sb.toString();
    }

    /** 按 JSON 字符串规则转义 */
    private static void appendEscaped(StringBuilder sb, String s) {
        if (s == null) return;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
    }
}