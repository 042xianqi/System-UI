package com.battstat;

import android.content.ContentResolver;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.widget.TextView;

/**
 * 字重（粗细），滑条范围 1~100。
 *
 * 关键实测结论一：Typeface.create("mipro-bold", style) 这类「字族名」在本 ROM
 * 上解析不到，会全部静默回退成同一默认字体，所以拖字族名完全没反应。
 *
 * 关键实测结论二：默认文字样式 DEF_TEXT_STYLE = BOLD(1)。
 * 在已经是粗体的基础上再 | BOLD，等于没变化——这就是「拖了没反应」的真正原因。
 *
 * 所以这里不复用「文字样式」的 style 位，而是按百分比独立决定：
 *   1~49   → 细（取消加粗，并把描边设为负值让它更细）
 *   50     → 常规（中间值，去掉加粗）
 *   51~100 → 粗（叠加 BOLD，>75 再叠 setFakeBoldText 增强）
 *
 * 斜体由「文字样式」单独控制，两者互不覆盖。
 */
public final class FontWeight {

    /** 滑条范围 1~100，50 = 常规 */
    public static final int MIN = 1;
    public static final int MAX = 100;
    public static final int DEF = 50;

    /**
     * 描边量占字号的比例。w=100 时为 STROKE_K * textSize；
     * 21px 字号下约 0.95px，视觉明显变粗且不糊。
     */
    private static final float STROKE_K = 0.045f;

    /** 变细档：负描边占字号的比例（负值侵蚀填充，让笔画变细） */
    private static final float THIN_K = 0.022f;

    private FontWeight() { }

    /** 读配置里的粗细值（1~100） */
    public static int get(ContentResolver cr) {
        return Prefs.getInt(cr, Prefs.KEY_FONT_WEIGHT, DEF);
    }

    /** 是否斜体（从「文字样式」的 style 位里取，与粗细解耦） */
    private static boolean isItalic(int textStyle) {
        return (textStyle & Typeface.ITALIC) != 0;
    }

    /**
     * 生成 Typeface。
     *
     * @param baseFont  用户选的家族名，解析不到会自动回退默认字体
     * @param weight    1~100，50 = 常规
     * @param textStyle 「文字样式」的值，只取其中的 ITALIC 位
     */
    public static Typeface build(String baseFont, int weight, int textStyle) {
        int st = isItalic(textStyle) ? Typeface.ITALIC : Typeface.NORMAL;
        if (weight > 50) st |= Typeface.BOLD;      // 比常规粗
        try {
            Typeface base = Typeface.create(baseFont, 0);
            return Typeface.create(base, st);
        } catch (Throwable t) {
            try {
                return Typeface.create(Typeface.DEFAULT, st);
            } catch (Throwable t2) {
                return Typeface.DEFAULT;
            }
        }
    }

    /**
     * 应用到 TextView。
     *
     * 粗细分两级手段：
     *   >50  → Paint.Style.FILL_AND_STROKE + 正描边，真正把笔画加宽
     *   <50  → 负描边侵蚀填充，让笔画变细
     *
     * 注意：必须用 FILL_AND_STROKE。Paint 默认 Style 是 FILL，
     * 在 FILL 模式下 setStrokeWidth() 完全无效——这是之前
     * 「日志 stroke=0.5 但画面不变」的根因。
     */
    public static void apply(TextView tv, String baseFont, int weight, int textStyle) {
        if (tv == null) return;
        try {
            tv.setTypeface(build(baseFont, weight, textStyle));
            applyStroke(tv, weight);
            Paint p = tv.getPaint();
            // 只在参数真正变化时记录一次。
            // 这个方法被时钟每分钟、功率每秒调用，全量打日志实测一两条就把
            // 512KB 日志填满，把进程启动头（handleLoadPackage / step）挤掉，
            // 我因此两次误判「模块没注入」。诊断价值在「值变了」，
            // 相同参数重复 N 次不提供任何新信息。
            String sig = weight + "|" + baseFont + "|" + textStyle
                    + "|" + tv.getTextSize() + "|" + p.getStyle()
                    + "|" + p.getStrokeWidth();
            if (!sig.equals(sLastWeightSig)) {
                sLastWeightSig = sig;
                SelfCheck.log("weight applied: w=" + weight
                        + " font=" + baseFont + " style=" + textStyle
                        + " px=" + tv.getTextSize()
                        + " paintStyle=" + p.getStyle()
                        + " stroke=" + p.getStrokeWidth()
                        + " isBold=" + (tv.getTypeface() != null && tv.getTypeface().isBold()));
            }
        } catch (Throwable t) {
            SelfCheck.log("FontWeight.apply failed: " + t);
        }
    }

    /** 上次记录过的参数指纹，避免重复日志刷屏 */
    private static volatile String sLastWeightSig = "";

    /**
     * 按粗细值设置 Paint 的描边状态。这是唯一真正能画出粗细差异的手段。
     *
     * 必须在 setTextSize / setTypeface / setText 之后调用，
     * 因为这些调用会重建 TextPaint，覆盖掉之前设的描边状态。
     */
    public static void applyStroke(TextView tv, int weight) {
        if (tv == null) return;
        try {
            Paint p = tv.getPaint();
            float px = tv.getTextSize();
            if (weight > 50) {
                // 50→100 正比增长，100 最粗
                float k = (weight - 50) / 50f;
                p.setStyle(Paint.Style.FILL_AND_STROKE);
                p.setStrokeWidth(px * STROKE_K * k);
                p.setFakeBoldText(false);   // 已用真实描边，再叠 fakeBold 会糊
            } else if (weight < 50) {
                float k = (50 - weight) / 49f;
                p.setStyle(Paint.Style.FILL_AND_STROKE);
                p.setStrokeWidth(-px * THIN_K * k);
                p.setFakeBoldText(false);
            } else {
                p.setStyle(Paint.Style.FILL);
                p.setStrokeWidth(0f);
                p.setFakeBoldText(false);
            }
            tv.invalidate();
        } catch (Throwable t) {
            SelfCheck.log("FontWeight.applyStroke failed: " + t);
        }
    }
}
