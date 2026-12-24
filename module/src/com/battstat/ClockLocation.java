package com.battstat;

/**
 * 时钟位置配置。照搬原包 ClockLocation 的两个实例（STATUS_BAR / NOTIFICATION_SHADE）。
 *
 * 区分依据是 View 的 id：
 *   R.id.clock            → STATUS_BAR
 *   R.id.big_time         → NOTIFICATION_SHADE
 *   R.id.horizontal_time  → NOTIFICATION_SHADE（横屏）
 */
public final class ClockLocation {

    public final String name;
    public final String enableKey;
    public final String formatKey;
    public final String periodStyleKey;
    public final String periodPositionKey;
    public final String gravityKey;
    public final String textSizeKey;
    public final String fontStyleKey;
    public final String textStyleKey;
    /** 时钟自己的粗细（1~100），与功率的 KEY_FONT_WEIGHT 完全独立 */
    public final String fontWeightKey;
    public final String customColorKey;
    public final String defaultFont;
    public final int defaultTextStyle;
    public final boolean isShade;

    private ClockLocation(String name, String prefix, boolean isShade,
                          String defaultFont, int defaultTextStyle) {
        this.name = name;
        this.isShade = isShade;
        this.enableKey = prefix + "custom_enable";
        this.formatKey = prefix + "format";
        this.periodStyleKey = prefix + "period_style";
        this.periodPositionKey = prefix + "period_position";
        this.gravityKey = prefix + "doubleline_style";
        this.textSizeKey = prefix + "textsize";
        this.fontStyleKey = prefix + "font_style";
        this.textStyleKey = prefix + "text_style";
        this.fontWeightKey = prefix + "font_weight";
        this.customColorKey = prefix + "custom_color";
        this.defaultFont = defaultFont;
        this.defaultTextStyle = defaultTextStyle;
    }

    /** 状态栏时钟（id = clock） */
    public static final ClockLocation STATUS_BAR = new ClockLocation(
            "statusbar",
            "system_statusbar_clock_",
            false,
            "mipro-medium",
            1);

    /** 通知栏时钟（id = big_time / horizontal_time） */
    public static final ClockLocation NOTIFICATION_SHADE = new ClockLocation(
            "shade",
            "system_notification_shade_clock_",
            true,
            "mipro-normal",
            0);

    @Override
    public String toString() {
        return name;
    }
}

