package com.battstat;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

/**
* 自绘的行控件。全部按 MIUI 系统设置规格实现：
*   最小行高 56dp，左右 16dp，标题 16sp，summary 12sp。
*
* 不用 XML layout，纯代码构建——这样加新配置项只要一行调用。
*/
final class MiuiRow {

   /** 行内容器：竖排 标题 + summary，可选右侧控件 */
   static LinearLayout container(Context c, MiuiTheme t, boolean hasRight) {
       LinearLayout row = new LinearLayout(c);
       row.setOrientation(LinearLayout.HORIZONTAL);
       row.setGravity(Gravity.CENTER_VERTICAL);
       row.setMinimumHeight(MiuiTheme.dp(c, 56));
       int p = MiuiTheme.dp(c, 16);
       row.setPadding(p, MiuiTheme.dp(c, 10), p, MiuiTheme.dp(c, 10));
       row.setBackgroundColor(0x00000000);
       row.setClickable(true);
       // MIUI 的无边界水波：按下时整行变淡
       android.util.TypedValue tv = new android.util.TypedValue();
       c.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
       if (tv.resourceId != 0) row.setBackgroundResource(tv.resourceId);
       return row;
   }

   /** 左侧文本列 */
   static LinearLayout textColumn(Context c, MiuiTheme t, String title, String summary) {
       LinearLayout col = new LinearLayout(c);
       col.setOrientation(LinearLayout.VERTICAL);
       col.setLayoutParams(new LinearLayout.LayoutParams(
               0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
       col.addView(t.title(c, title));
       if (summary != null && !summary.isEmpty()) {
           TextView s = t.summary(c, summary);
           LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                   ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
           lp.topMargin = MiuiTheme.dp(c, 2);
           col.addView(s, lp);
       }
       return col;
   }

   /** 开关行 */
   static View switchRow(Context c, MiuiTheme t, String title, String summary,
                         boolean value, final Runnable onToggle) {
       LinearLayout row = container(c, t, true);
       row.addView(textColumn(c, t, title, summary));

       final Switch sw = new Switch(c);
       sw.setChecked(value);
       sw.setShowText(false);
       // 关键：不要抢行的点击，整个行都能点
       sw.setClickable(false);
       sw.setFocusable(false);
       LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
               ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
       lp.leftMargin = MiuiTheme.dp(c, 12);
       row.addView(sw, lp);

       row.setOnClickListener(new View.OnClickListener() {
           @Override public void onClick(View v) {
               boolean next = !sw.isChecked();
               sw.setChecked(next);
               if (onToggle != null) onToggle.run();
           }
       });
       return row;
   }

   /**
    * 滑条行：MIUI 样式——标题显示「标题 · 值」，下方细轨道，
    * 右侧不再重复数值（原包 mShowSeekBarValue = false）。
    */
   static View sliderRow(Context c, MiuiTheme t, String title, String summary,
                         final int value, final int min, final int max, final int step,
                         final ValueSink sink) {
       LinearLayout outer = new LinearLayout(c);
       outer.setOrientation(LinearLayout.VERTICAL);
       int p = MiuiTheme.dp(c, 16);
       outer.setPadding(p, MiuiTheme.dp(c, 10), p, MiuiTheme.dp(c, 6));

       final TextView titleView = t.title(c, title + " · " + value);
       outer.addView(titleView);

       if (summary != null && !summary.isEmpty()) {
           TextView s = t.summary(c, summary);
           LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                   ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
           lp.topMargin = MiuiTheme.dp(c, 2);
           outer.addView(s, lp);
       }

       final SeekBar bar = new SeekBar(c);
       bar.setMax(Math.max(1, (max - min) / Math.max(1, step)));
       bar.setProgress(Math.max(0, Math.min(bar.getMax(), (value - min) / Math.max(1, step))));
       // 去掉 SeekBar 自带的左右 padding，让它和文字左对齐
       bar.setPadding(0, MiuiTheme.dp(c, 6), 0, 0);
       LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
               ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
       blp.topMargin = MiuiTheme.dp(c, 2);
       outer.addView(bar, blp);

       bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
           @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
               int v = min + progress * step;
               if (v > max) v = max;
               titleView.setText(title + " · " + v);
               if (fromUser && sink != null) sink.onValue(v);
           }
           @Override public void onStartTrackingTouch(SeekBar sb) { }
           @Override public void onStopTrackingTouch(SeekBar sb) { }
       });
       return outer;
   }

   /** 下拉行：点击弹单选 */
   static View choiceRow(Context c, MiuiTheme t, String title, String summary,
                         String currentLabel, final Runnable onClick) {
       LinearLayout row = container(c, t, true);
       row.addView(textColumn(c, t, title, summary));
       TextView v = t.value(c, currentLabel);
       LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
               ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
       lp.leftMargin = MiuiTheme.dp(c, 12);
       row.addView(v, lp);
       row.addView(arrow(c, t), arrowLp(c));
       row.setOnClickListener(new View.OnClickListener() {
           @Override public void onClick(View x) { if (onClick != null) onClick.run(); }
       });
       return row;
   }

   /** 输入行：点击弹输入框 */
   static View inputRow(Context c, MiuiTheme t, String title, String summary,
                        String currentValue, final Runnable onClick) {
       LinearLayout row = container(c, t, true);
       row.addView(textColumn(c, t, title, summary));
       TextView v = t.value(c, currentValue == null || currentValue.isEmpty()
               ? "未设置" : currentValue);
       LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
               ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
       lp.leftMargin = MiuiTheme.dp(c, 12);
       // 右值不能把标题挤没，限制宽度
       v.setMaxWidth(MiuiTheme.dp(c, 180));
       v.setSingleLine(true);
       v.setEllipsize(android.text.TextUtils.TruncateAt.END);
       row.addView(v, lp);
       row.addView(arrow(c, t), arrowLp(c));
       row.setOnClickListener(new View.OnClickListener() {
           @Override public void onClick(View x) { if (onClick != null) onClick.run(); }
       });
       return row;
   }

   /** 纯信息行（无点击，summary 可换行） */
   static View infoRow(Context c, MiuiTheme t, String title, String body) {
       LinearLayout outer = new LinearLayout(c);
       outer.setOrientation(LinearLayout.VERTICAL);
       int p = MiuiTheme.dp(c, 16);
       outer.setPadding(p, MiuiTheme.dp(c, 12), p, MiuiTheme.dp(c, 12));
       if (title != null && !title.isEmpty()) outer.addView(t.title(c, title));
       if (body != null && !body.isEmpty()) {
           TextView b = t.summary(c, body);
           b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13);
           LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                   ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
           if (title != null && !title.isEmpty()) lp.topMargin = MiuiTheme.dp(c, 3);
           outer.addView(b, lp);
       }
       outer.setClickable(false);
       return outer;
   }

   /** 分组标题 */
   static TextView sectionHeader(Context c, MiuiTheme t, String text) {
       TextView tv = new TextView(c);
       tv.setText(text);
       tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14);
       tv.setTextColor(t.secondaryText);
       tv.setIncludeFontPadding(false);
       int p = MiuiTheme.dp(c, 16);
       tv.setPadding(p, MiuiTheme.dp(c, 24), p, MiuiTheme.dp(c, 8));
       return tv;
   }

   /** 组内分隔线：0.5dp，左缩进 16dp */
   static View divider(Context c, MiuiTheme t) {
       View v = new View(c);
       v.setBackgroundColor(t.divider);
       LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
               ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, MiuiTheme.dp(c, 0.5f)));
       lp.leftMargin = MiuiTheme.dp(c, 16);
       v.setLayoutParams(lp);
       return v;
   }

   /** 右侧箭头（自绘，避免依赖系统 drawable） */
   static View arrow(Context c, MiuiTheme t) {
       return new ArrowView(c, t.secondaryText);
   }

   static LinearLayout.LayoutParams arrowLp(Context c) {
       LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
               MiuiTheme.dp(c, 8), MiuiTheme.dp(c, 13));
       lp.leftMargin = MiuiTheme.dp(c, 6);
       return lp;
   }

   interface ValueSink { void onValue(int v); }

   /** 一个「>」形状的箭头 */
   private static final class ArrowView extends View {
       private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
       private final float w;
       private final float h;

       ArrowView(Context c, int color) {
           super(c);
           paint.setColor(color);
           paint.setStyle(Paint.Style.STROKE);
           paint.setStrokeWidth(MiuiTheme.dp(c, 1.6f));
           paint.setStrokeCap(Paint.Cap.ROUND);
           paint.setStrokeJoin(Paint.Join.ROUND);
           w = MiuiTheme.dp(c, 8);
           h = MiuiTheme.dp(c, 13);
       }

       @Override protected void onDraw(Canvas canvas) {
           float pad = paint.getStrokeWidth() / 2f;
           android.graphics.Path p = new android.graphics.Path();
           p.moveTo(pad, pad);
           p.lineTo(getWidth() - pad, getHeight() / 2f);
           p.lineTo(pad, getHeight() - pad);
           canvas.drawPath(p, paint);
       }
   }
}
