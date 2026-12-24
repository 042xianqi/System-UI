package com.battstat;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.ReplacementSpan;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 排版渲染器 —— 把解析出的块列表排版成 {@link SpannableString}。
 *
 * <p>自研实现。思路：每个块生成一段文本 + 若干 span；
 * 有背景的块包一个 {@link BoxSpan}（ReplacementSpan，自己在 draw() 里画圆角矩形，
 * 并把文字一起画出去），无背景的块只设字体颜色/字号/字距。
 *
 * <p>为什么用 ReplacementSpan 而不是普通 BackgroundColorSpan：
 * 需要「背景矩形相对文字四边独立外扩」「任意圆角半径」「圆角只圆两个角」，
 * 这些普通 span 都做不到。
 */
public final class RichText {

    private RichText() { }

    /**
     * 排版。
     *
     * @param spec  已解析的格式
     * @param cal   时间
     * @param p     数据源
     * @param basePx 基础字号（px），用于「大小」为相对值时换算；为 0 时用块内绝对值
     * @return SpannableString
     */
    public static SpannableString build(FormatSpec.Spec spec, java.util.Calendar cal,
                                        Placeholders.Provider p, float basePx) {
        StringBuilder sb = new StringBuilder();
        List<Pending> pending = new ArrayList<Pending>();

        for (FormatSpec.Block b : spec.blocks) {
            if (b.text.isEmpty()) {
                // 纯背景块：没有文字可附着，必须占一个不可见字符承载背景
                sb.append('\u200B');   // 零宽空格
                pending.add(new Pending(sb.length() - 1, sb.length(), b, true));
            } else {
                String text = Placeholders.render(b.text, cal, p);
                int start = sb.length();
                sb.append(text);
                pending.add(new Pending(start, sb.length(), b, false));
            }
            if (b.newline) {
                sb.append('\n');
            }
        }

        SpannableString out = new SpannableString(sb.toString());
        for (Pending q : pending) {
            if (q.start >= q.end) continue;
            q.attach(out, basePx);
        }
        return out;
    }

    /** 一个待挂载的块。 */
    private static final class Pending {
        final int start;
        final int end;
        final FormatSpec.Block block;
        /** 是否只是承载背景（文字是占位空格） */
        final boolean backgroundOnly;

        Pending(int start, int end, FormatSpec.Block block, boolean backgroundOnly) {
            this.start = start;
            this.end = end;
            this.block = block;
            this.backgroundOnly = backgroundOnly;
        }

        void attach(SpannableString target, float basePx) {
            FormatSpec.Block b = block;

            // 有背景 → 用 BoxSpan 全包（它负责画矩形 + 文字）
            if (b.bgColor != null || b.borderColor != null) {
                target.setSpan(new BoxSpan(b, basePx),
                        start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                return;
            }

            // 无背景 → 普通属性
            if (b.size != null) {
                target.setSpan(new android.text.style.AbsoluteSizeSpan(
                                Math.round(b.size.floatValue() * basePx / 100f)),
                        start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (b.letterSpacing != null) {
                target.setSpan(new LetterSpaceSpan(b.letterSpacing.floatValue()),
                        start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (b.bold > 0f) {
                target.setSpan(new android.text.style.StyleSpan(
                                b.bold >= 2f ? android.graphics.Typeface.BOLD
                                        : android.graphics.Typeface.NORMAL),
                        start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            // 逐字上色/逐字字号
            applyPerChar(target, start, end, b, basePx);
        }
    }

    /** 逐字符应用颜色序列与字号序列。 */
    private static void applyPerChar(SpannableString target, int start, int end,
                                     FormatSpec.Block b, float basePx) {
        int len = end - start;
        if (b.colorSeq != null) {
            for (int i = 0; i < len; i++) {
                int ci = i;
                int c = (ci < b.colorSeq.length) ? b.colorSeq[ci] : 0;
                if (c != 0) {
                    target.setSpan(new android.text.style.ForegroundColorSpan(c),
                            start + i, start + i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
        } else if (b.color != null) {
            target.setSpan(new android.text.style.ForegroundColorSpan(b.color.intValue()),
                    start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (b.sizeSeq != null) {
            for (int i = 0; i < len; i++) {
                float sz = (i < b.sizeSeq.length) ? b.sizeSeq[i] : 0f;
                if (sz > 0f) {
                    target.setSpan(new android.text.style.AbsoluteSizeSpan(
                                    Math.round(sz * basePx / 100f)),
                            start + i, start + i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
        }
    }

    /**
     * 带背景的块。
     *
     * <p>{@link ReplacementSpan} 的约定：{@link #getSize} 返回占位宽度，
     * {@link #draw} 在给定 x 位置把内容画出来。
     **/
    static final class BoxSpan extends ReplacementSpan {
        private final FormatSpec.Block b;
        private final float basePx;
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        BoxSpan(FormatSpec.Block b, float basePx) {
            this.b = b;
            this.basePx = basePx;
            bgPaint.setStyle(Paint.Style.FILL);
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end,
                           Paint.FontMetricsInt fm) {
            apply(paint);
            float w = paint.measureText(text, start, end);
            w += b.bgLeft + b.bgRight;
            if (w < 1f) w = 1f;
            return (int) Math.ceil(w);
        }

        @Override
        public void draw(Canvas canvas, CharSequence text, int start, int end,
                         float x, int top, int y, int bottom, Paint paint) {
            apply(paint);

            float textW = paint.measureText(text, start, end);
            Paint.FontMetricsInt fm = paint.getFontMetricsInt();

            // 背景矩形：以文字基线 y 为基准，四边按块参数外扩
            float left = x + b.bgLeft;
            float right = x + textW + b.bgRight;
            float topY = y + fm.ascent - b.bgTop;
            float bottomY = y + fm.descent + b.bgBottom;
            rect.set(left, topY, right, bottomY);

            if (b.bgColor != null) {
                bgPaint.setColor(b.bgColor.intValue());
                bgPaint.setAlpha(Math.round(255 * b.bgAlpha));
                drawStyled(canvas, rect);
            }
            if (b.borderColor != null && b.borderWidth > 0f) {
                Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeWidth(b.borderWidth);
                stroke.setColor(b.borderColor.intValue());
                stroke.setAlpha(Math.round(255 * b.borderAlpha));
                drawStyled(canvas, rect, stroke);
            }

            // 文字：按偏移画
            canvas.drawText(text, start, end,
                    x + b.offsetX + b.bgLeft, y + b.offsetY, paint);
        }

        private void drawStyled(Canvas canvas, RectF r) {
            drawStyled(canvas, r, bgPaint);
        }

        private void drawStyled(Canvas canvas, RectF r, Paint p) {
            float rad = b.cornerRadius;
            String dir = b.cornerDir == null ? "" : b.cornerDir;
            if (rad <= 0f || "全部".equals(dir) || dir.length() == 0) {
                if (rad <= 0f) {
                    canvas.drawRect(r, p);
                } else {
                    canvas.drawRoundRect(r, rad, rad, p);
                }
                return;
            }
            // 只圆某几个角：用 Path
            android.graphics.Path path = new android.graphics.Path();
            float[] radii = new float[8];   // 左上x,左上y,右上x,右上y,右下x,右下y,左下x,左下y
            if (dir.contains("上")) {
                radii[0] = rad; radii[1] = rad;
                radii[2] = rad; radii[3] = rad;
            }
            if (dir.contains("下")) {
                radii[4] = rad; radii[5] = rad;
                radii[6] = rad; radii[7] = rad;
            }
            if (dir.contains("左上")) {
                radii[0] = rad; radii[1] = rad;
            }
            if (dir.contains("右上")) {
                radii[2] = rad; radii[3] = rad;
            }
            if (dir.contains("左下")) {
                radii[6] = rad; radii[7] = rad;
            }
            if (dir.contains("右下")) {
                radii[4] = rad; radii[5] = rad;
            }
            path.addRoundRect(r, radii, android.graphics.Path.Direction.CW);
            canvas.drawPath(path, p);
        }

        /** 把块的字号 / 颜色 / 字距 / 加粗应用到 Paint。 */
        private void apply(Paint paint) {
            if (b.size != null && basePx > 0f) {
                paint.setTextSize(b.size.floatValue() * basePx / 100f);
            }
            if (b.color != null) {
                paint.setColor(b.color.intValue());
            }
            if (b.letterSpacing != null) {
                paint.setLetterSpacing(b.letterSpacing.floatValue() / Math.max(1f, paint.getTextSize()));
            }
            if (b.bold > 0f) {
                paint.setFakeBoldText(b.bold >= 2f);
            }
        }
    }

    /** 字距 span（Android 21+ 才有 setLetterSpacing，这里退化为空实现以保证兼容）。 */
    static final class LetterSpaceSpan extends android.text.style.MetricAffectingSpan {
        private final float spacing;

        LetterSpaceSpan(float spacing) {
            this.spacing = spacing;
        }

        @Override
        public void updateMeasureState(TextPaint p) {
            apply(p);
        }

        @Override
        public void updateDrawState(TextPaint p) {
            apply(p);
        }

        private void apply(TextPaint p) {
            try {
                p.setLetterSpacing(spacing / Math.max(1f, p.getTextSize()));
            } catch (Throwable ignored) {
                // 老系统没有这个 API，忽略
            }
        }
    }

    /** 调试用：把排版结果转成可读字符串。 */
    public static String describe(FormatSpec.Spec spec) {
        StringBuilder sb = new StringBuilder();
        FormatSpec.Group g = spec.group;
        sb.append(String.format(Locale.US,
                "group: spacing=%s offset=(%s,%s) align=%s w=%s h=%s\n",
                g.lineSpacing, g.offsetX, g.offsetY, g.alignment, g.width, g.height));
        int i = 0;
        for (FormatSpec.Block b : spec.blocks) {
            sb.append(String.format(Locale.US,
                    "  #%d text=%s size=%s color=%s bg=%s corner=%s nl=%s\n",
                    i++, quote(b.text), b.size, b.color, b.bgColor,
                    b.cornerRadius, b.newline));
        }
        return sb.toString();
    }

    private static String quote(String s) {
        if (s == null) return "null";
        return "\"" + s.replace("\n", "\\n") + "\"";
    }
}