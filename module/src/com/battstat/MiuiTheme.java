package com.battstat;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

/**
* 自绘设置界面：复刻 MIUI 系统设置 Preference 的视觉规格。
*
* 为什么不用 androidx.preference：独立 App 里没有系统设置的 miuix 主题，
* androidx 会渲染成 Material3 外观，和系统设置不一样。
* 所以这里完全自绘，尺寸与颜色按 MIUI 系统设置实测规格写死。
*
* 规格来源（对照 SettingsPage.java 注入到系统设置里的那些项反推）：
*   · 行高         最小 56dp，两行文本时自适应
*   · 左右内边距   16dp
*   · 标题         16sp，primaryText
*   · summary      12sp，secondaryText
*   · 分组标题     14sp，secondaryText，左 16dp，上 24dp 下 8dp
*   · 分隔线       0.5dp，左缩进 16dp，divider
*   · SeekBar      MIUI 样式：细轨道 + 圆点 thumb，右无重复数值
*   · Switch       MIUI 样式：轨道 40x22dp，thumb 18dp
*/
final class MiuiTheme {

   // ---------- 颜色：跟随系统深色/浅色 ----------
   final int bg;              // 页面底色
   final int cardBg;          // 分组卡片底色
   final int primaryText;     // 主文本
   final int secondaryText;   // 次要文本
   final int divider;         // 分隔线
   final int accent;          // 强调色（开关开启、滑条已滑过）
   final int accentInactive;  // 滑条未滑过部分
   final boolean dark;

   private MiuiTheme(boolean dark) {
       this.dark = dark;
       if (dark) {
           bg = 0xFF000000;
           cardBg = 0xFF1C1C1E;
           primaryText = 0xFFFFFFFF;
           secondaryText = 0x99FFFFFF;
           divider = 0x1FFFFFFF;
           accent = 0xFF3482FF;
           accentInactive = 0x33FFFFFF;
       } else {
           bg = 0xFFF2F3F5;
           cardBg = 0xFFFFFFFF;
           primaryText = 0xFF1A1A1A;
           secondaryText = 0x99000000;
           divider = 0x0D000000;
           accent = 0xFF3482FF;
           accentInactive = 0x1F000000;
       }
   }

   static MiuiTheme of(Context ctx) {
       int mode = ctx.getResources().getConfiguration().uiMode
               & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
       return new MiuiTheme(mode == android.content.res.Configuration.UI_MODE_NIGHT_YES);
   }

   // ---------- 尺寸 ----------
   static int dp(Context c, float v) {
       return Math.round(TypedValue.applyDimension(
               TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
   }

   static float sp(Context c, float v) {
       return TypedValue.applyDimension(
               TypedValue.COMPLEX_UNIT_SP, v, c.getResources().getDisplayMetrics());
   }

   // ---------- 复用的绘制工具 ----------

   /** 圆角矩形背景 */
   static GradientDrawable roundRect(int color, float radiusPx) {
       GradientDrawable d = new GradientDrawable();
       d.setShape(GradientDrawable.RECTANGLE);
       d.setColor(color);
       d.setCornerRadius(radiusPx);
       return d;
   }

   /** 分组卡片：首项圆上角，末项圆下角 */
   static GradientDrawable cardSegment(int color, float radiusPx,
                                       boolean top, boolean bottom) {
       GradientDrawable d = new GradientDrawable();
       d.setShape(GradientDrawable.RECTANGLE);
       d.setColor(color);
       d.setCornerRadii(new float[]{
               top ? radiusPx : 0, top ? radiusPx : 0,
               top ? radiusPx : 0, top ? radiusPx : 0,
               bottom ? radiusPx : 0, bottom ? radiusPx : 0,
               bottom ? radiusPx : 0, bottom ? radiusPx : 0
       });
       return d;
   }

   /** 标题文本 */
   TextView title(Context c, String text) {
       TextView t = new TextView(c);
       t.setText(text);
       t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
       t.setTextColor(primaryText);
       t.setIncludeFontPadding(false);
       return t;
   }

   /** summary 文本 */
   TextView summary(Context c, String text) {
       TextView t = new TextView(c);
       t.setText(text);
       t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
       t.setTextColor(secondaryText);
       t.setIncludeFontPadding(false);
       t.setVisibility(text == null || text.isEmpty() ? View.GONE : View.VISIBLE);
       return t;
   }

   /** 右值文本（下拉/输入项的当前值） */
   TextView value(Context c, String text) {
       TextView t = new TextView(c);
       t.setText(text);
       t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
       t.setTextColor(secondaryText);
       t.setIncludeFontPadding(false);
       t.setGravity(Gravity.END);
       return t;
   }
}
