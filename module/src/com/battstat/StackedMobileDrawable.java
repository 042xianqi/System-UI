package com.battstat;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/**
 * 双卡信号堆叠图标：一张卡画上半部分、另一张画下半部分。
 *
 * ── 逐参数照抄反编译原包 ──
 *
 * 原包 io.github.symphonyhook.hooks.StackedMobileDrawable 的几何常量：
 *   COLUMN_LEFT  = 0.108    第一根柱子的左边距
 *   COLUMN_GAP   = 0.2126   相邻柱子起点递进
 *   COLUMN_WIDTH = 0.124    柱子宽度
 *   UNLIT_ALPHA  = 0.35     未点亮的柱子透明度系数
 *   上半卡：TOP_ROW_TOPS = {0.4635, 0.3907, 0.288, 0.1987}，底部 0.5985
 *   下半卡：四根柱子顶部统一 0.6661，底部 0.8013
 *   圆角半径 = min(w,h) * 0.027
 *
 * ── 为什么用 ColorProvider 而不是 setTintColor（v79 的错误）──
 *
 * 原包 draw() 每一帧都通过 ColorProvider 重新问「现在图标该是什么颜色」，
 * 而不是在设置时存一个静态色值。原因：MIUI 的状态栏背景会在浅色/深色之间
 * 切换，切换时只会重设原图标的 colorFilter，我们插入的 View 收不到通知。
 * 只有每帧重解析，才能跟着反色走。
 */
final class StackedMobileDrawable extends Drawable {

    /** 取色回调。每一帧 draw 都会调用一次。 */
    interface ColorProvider {
        /** 返回 ARGB。-1 表示白色（跟随深色状态栏）。 */
        int getColor();
    }

    // ==================== 几何常量（原包同名同值）====================

    private static final float COLUMN_LEFT = 0.108f;
    private static final float COLUMN_GAP = 0.2126f;
    private static final float COLUMN_WIDTH = 0.124f;
    private static final float UNLIT_ALPHA = 0.35f;

    /** 上半卡每根柱子的顶部比例（越高越靠上，第 4 根最高） */
    private static final float[] TOP_ROW_TOPS = {0.4635f, 0.3907f, 0.288f, 0.1987f};
    /** 上半卡所有柱子的底部比例 */
    private static final float TOP_ROW_BOTTOM = 0.5985f;

    /** 下半卡四根柱子顶部比例相同（原包是四个 0.6661） */
    private static final float LOWER_ROW_TOP = 0.6661f;
    private static final float LOWER_ROW_BOTTOM = 0.8013f;

    /** 圆角比例：min(宽,高) * 0.027 */
    private static final float CORNER_RATIO = 0.027f;

    private static final int BARS = 4;

    /** 下半卡专用的顶部数组，避免每次 draw 都 new */
    private static final float[] LOWER_ROW_TOPS =
            {LOWER_ROW_TOP, LOWER_ROW_TOP, LOWER_ROW_TOP, LOWER_ROW_TOP};

    // ==================== 状态 ====================

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ColorProvider colorProvider;

    /** 上半卡电平，构造后不变（原包 final）；变化时上层新建实例 */
    private final int upperLevel;
    /** 下半卡电平，构造后不变 */
    private final int lowerLevel;

    private int alpha = 255;
    private ColorFilter colorFilter;

    StackedMobileDrawable(int upperLevel, int lowerLevel, ColorProvider provider) {
        this.upperLevel = Math.max(0, Math.min(BARS, upperLevel));
        this.lowerLevel = Math.max(0, Math.min(BARS, lowerLevel));
        this.colorProvider = provider;
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b == null) return;
        int w = b.width();
        int h = b.height();
        if (w <= 0 || h <= 0) return;

        int color = colorProvider != null ? colorProvider.getColor() : -1;
        // -1 用白色，保证深色背景上可见（与原包一致）
        if (color == -1) color = 0xFFFFFFFF;

        // 原包先用 Color.alpha 取出整体透明度，再取 RGB 作为画笔颜色，
        // colorFilter 另行挂到画笔上（不是直接改颜色）
        int colorAlpha = Color.alpha(color);
        paint.setColor(color & 0xFFFFFF);
        paint.setColorFilter(colorFilter);

        float radius = Math.min(w, h) * CORNER_RATIO;

        drawSignalRow(canvas, upperLevel, TOP_ROW_TOPS, TOP_ROW_BOTTOM, radius, colorAlpha);
        drawSignalRow(canvas, lowerLevel, LOWER_ROW_TOPS, LOWER_ROW_BOTTOM, radius, colorAlpha);
    }

    /**
     * 画一行信号柱。
     *
     * @param level       点亮到第几根（0~4），index &lt; level 为点亮
     * @param tops        每根柱子的顶部比例
     * @param bottomRatio 所有柱子的底部比例
     * @param radius      圆角
     * @param colorAlpha  颜色自带的 alpha（0~255）
     */
    private void drawSignalRow(Canvas canvas, int level, float[] tops,
                               float bottomRatio, float radius, int colorAlpha) {
        Rect b = getBounds();
        int w = b.width();
        int h = b.height();
        int left = b.left;
        int top = b.top;

        for (int i = 0; i < BARS; i++) {
            float x = left + (COLUMN_LEFT + COLUMN_GAP * i) * w;
            float yTop = top + tops[i] * h;
            float right = x + COLUMN_WIDTH * w;
            float yBottom = top + bottomRatio * h;

            boolean lit = i < level;
            // 点亮柱用完整透明度，未点亮柱乘 0.35（原包 smali:104-106）
            float a = colorAlpha * (alpha / 255f);
            if (!lit) a *= UNLIT_ALPHA;
            paint.setAlpha(Math.round(a));

            canvas.drawRoundRect(x, yTop, right, yBottom, radius, radius, paint);
        }
    }

    @Override
    public void setAlpha(int a) {
        this.alpha = a;
        invalidateSelf();
    }

    @Override
    public int getAlpha() {
        return alpha;
    }

    @Override
    public void setColorFilter(ColorFilter cf) {
        this.colorFilter = cf;
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        // 原包返回 -3（TRANSLUCENT）
        return PixelFormat.TRANSLUCENT;
    }

    @Override
    public boolean isStateful() {
        return true;
    }
}
