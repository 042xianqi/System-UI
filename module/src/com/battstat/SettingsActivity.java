package com.battstat;

import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
* 独立运行的自绘设置界面（B 方案）。
*
* 与系统设置里注入的那一页（A 方案）功能完全对齐，都是同一批 key：
*   · 温度与功率  6 项
*   · 状态栏时钟  8 项（开关 + 样式 7）
*   · 通知栏时钟  8 项
*   · 双卡信号    3 项
*   · 说明        1 项
*
* 好处：不需要 LSPosed 作用域、不需要系统设置进程，装完点开就能用。
* 界面用 MiuiRow 自绘，规格与 MIUI 系统设置一致。
*/
public class SettingsActivity extends android.app.Activity {

   private MiuiTheme t;
   private LinearLayout content;
   private ContentResolver cr;

   // 与 SettingsPage 完全一致的选项表
   private static final String[] FONTS = {
           "mipro-normal", "mipro-regular", "mipro-medium", "mipro-bold",
           "miclock-time", "miclock-time-thin", "miclock-thin-tibetan"
   };
   private static final String[] FONT_LABELS = {
           "MiSans 常规", "MiSans 标准", "MiSans 中等", "MiSans 粗体",
           "MIUI 时钟", "MIUI 时钟 细", "MIUI 藏文 细"
   };
   private static final String[] TEXT_STYLE_LABELS = {"正常", "粗体", "斜体", "斜体加粗"};
   private static final String[] TEXT_STYLE_VALUES = {"0", "1", "2", "3"};
   private static final String[] GRAVITY_LABELS = {"居左", "居中", "居右"};
   private static final String[] GRAVITY_VALUES = {"19", "17", "21"};
   private static final String[] PERIOD_LABELS = {"不显示", "中文时段", "英文时段"};
   private static final String[] PERIOD_VALUES = {"0", "1", "2"};
   private static final String[] PERIOD_POS_LABELS = {"时间前", "时间后"};
   private static final String[] PERIOD_POS_VALUES = {"0", "1"};

   private static final String HELP_TEXT =
           "时间字段（区分大小写）：\n"
           + "H/HH = 24小时（H 不补零）\n"
           + "h/hh = 12小时\n"
           + "m/mm = 分钟\n"
           + "s/ss = 秒（只有秒字段才每秒刷新）\n"
           + "a = AM/PM，aa = 细分时段\n\n"
           + "日期：\n"
           + "y/yy/yyyy = 年；M/MM = 数字月\n"
           + "MMM = 短月；MMMM = 完整月\n"
           + "d/dd = 日；E/EEE = 短星期；EEEE = 完整星期\n\n"
           + "占位符：\n"
           + "T = 当前温度；TT = 当日温度范围\n"
           + "W = 天气描述；C = 城市\n"
           + "双竖线 = 换行；单引号包住 = 原样显示\n\n"
           + "注意 M 是月、m 是分；H 是24小时、h 是12小时。\n"
           + "建议用页面里的时段显示与时段位置，不要在格式里再写 a/aa，\n"
           + "否则时段会重复。\n\n"
           + "示例：\n"
           + "HH:mm → 14:30\n"
           + "MM-dd EEE HH:mm → 08-05 周三 14:30";

   @Override
   protected void onCreate(Bundle savedInstanceState) {
       super.onCreate(savedInstanceState);
       t = MiuiTheme.of(this);
       cr = getContentResolver();

       // 状态栏透明 + 深色图标，与页面底色一致
       Window w = getWindow();
       w.setStatusBarColor(Color.TRANSPARENT);
       w.setNavigationBarColor(t.bg);
       if (!t.dark) {
           w.getDecorView().setSystemUiVisibility(
                   View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                           | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
       }

       LinearLayout root = new LinearLayout(this);
       root.setOrientation(LinearLayout.VERTICAL);
       root.setBackgroundColor(t.bg);
       root.setFitsSystemWindows(true);
       root.setPadding(0, getStatusBarHeight(), 0, 0);

       root.addView(buildAppBar());

       ScrollView sv = new ScrollView(this);
       sv.setFillViewport(true);
       sv.setClipToPadding(false);
       content = new LinearLayout(this);
       content.setOrientation(LinearLayout.VERTICAL);
       int pad = MiuiTheme.dp(this, 12);
       content.setPadding(pad, 0, pad, MiuiTheme.dp(this, 32));
       sv.addView(content, new ViewGroup.LayoutParams(
               ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
       root.addView(sv, new LinearLayout.LayoutParams(
               ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

       setContentView(root);
       buildAll();
   }

   private int getStatusBarHeight() {
       int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
       return id > 0 ? getResources().getDimensionPixelSize(id) : MiuiTheme.dp(this, 24);
   }

   /** 顶栏：返回箭头 + 居中标题 */
   private View buildAppBar() {
       LinearLayout bar = new LinearLayout(this);
       bar.setOrientation(LinearLayout.HORIZONTAL);
       bar.setGravity(android.view.Gravity.CENTER_VERTICAL);
       int h = MiuiTheme.dp(this, 56);
       bar.setLayoutParams(new LinearLayout.LayoutParams(
               ViewGroup.LayoutParams.MATCH_PARENT, h));
       bar.setBackgroundColor(t.bg);

       // 返回
       View back = new View(this) {
           private final android.graphics.Paint p = new android.graphics.Paint(
                   android.graphics.Paint.ANTI_ALIAS_FLAG);
           @Override protected void onDraw(android.graphics.Canvas canvas) {
               p.setColor(t.primaryText);
               p.setStyle(android.graphics.Paint.Style.STROKE);
               p.setStrokeWidth(MiuiTheme.dp(getContext(), 2f));
               p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
               p.setStrokeJoin(android.graphics.Paint.Join.ROUND);
               float cx = getWidth() / 2f, cy = getHeight() / 2f;
               float s = MiuiTheme.dp(getContext(), 5f);
               android.graphics.Path path = new android.graphics.Path();
               path.moveTo(cx + s * 0.6f, cy - s);
               path.lineTo(cx - s * 0.6f, cy);
               path.lineTo(cx + s * 0.6f, cy + s);
               canvas.drawPath(path, p);
           }
       };
       back.setOnClickListener(new View.OnClickListener() {
           @Override public void onClick(View v) { finish(); }
       });
       LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
               MiuiTheme.dp(this, 48), h);
       bar.addView(back, blp);

       TextView title = new TextView(this);
       title.setText("开洋宝宝");
       title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 19);
       title.setTextColor(t.primaryText);
       title.setGravity(android.view.Gravity.CENTER);
       title.setIncludeFontPadding(false);
       LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
               0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
       title.setLayoutParams(tlp);
       bar.addView(title);

       // 右侧占位，保证标题真正居中
       View spacer = new View(this);
       bar.addView(spacer, new LinearLayout.LayoutParams(MiuiTheme.dp(this, 48), h));

       return bar;
   }

   // ==================== 构建整页 ====================

   private void buildAll() {
       // ---- 温度与功率 ----
       section("温度与功率");
       List<View> g1 = new ArrayList<>();
       g1.add(MiuiRow.switchRow(this, t, "功率指示器", "显示电池温度与实时功率",
               Prefs.getBool(cr, Prefs.KEY_POWER_ENABLE, Prefs.DEF_ENABLE),
               new Runnable() {
                   @Override public void run() {
                       Prefs.putBool(cr, Prefs.KEY_POWER_ENABLE,
                               !Prefs.getBool(cr, Prefs.KEY_POWER_ENABLE, Prefs.DEF_ENABLE));
                   }
               }));
       g1.add(MiuiRow.switchRow(this, t, "仅充电时显示", "不充电时自动隐藏",
               Prefs.getBool(cr, Prefs.KEY_ONLY_CHARGE, Prefs.DEF_ONLY_CHARGE),
               new Runnable() {
                   @Override public void run() {
                       Prefs.putBool(cr, Prefs.KEY_ONLY_CHARGE,
                               !Prefs.getBool(cr, Prefs.KEY_ONLY_CHARGE, Prefs.DEF_ONLY_CHARGE));
                   }
               }));
       group(g1);

       // ---- 显示样式（功率）----
       section("显示样式");
       List<View> g2 = new ArrayList<>();
       g2.add(fontRow(Prefs.KEY_FONT_STYLE, Prefs.DEF_FONT_STYLE));
       g2.add(choiceRow("文字样式", Prefs.KEY_TEXT_STYLE,
               TEXT_STYLE_LABELS, TEXT_STYLE_VALUES, Prefs.DEF_TEXT_STYLE));
       g2.add(sliderRow("字体粗细", Prefs.KEY_FONT_WEIGHT,
               FontWeight.MIN, FontWeight.MAX, 1, FontWeight.get(cr),
               "1~100，50 为常规，越大越粗"));
       g2.add(sliderRow("字体大小", Prefs.KEY_TEXT_SIZE,
               1, 100, 1, Prefs.getInt(cr, Prefs.KEY_TEXT_SIZE, Prefs.DEF_TEXT_SIZE),
               "1~100，50 为默认大小"));
       g2.add(intInputRow("上下间距", Prefs.KEY_LINE_SPACING,
               Prefs.getInt(cr, Prefs.KEY_LINE_SPACING, Prefs.DEF_LINE_SPACING_PCT),
               50, 150, "50~150，100 为默认"));
       group(g2);

       // ---- 状态栏时钟 ----
       section("状态栏时钟");
       List<View> g3 = new ArrayList<>();
       g3.add(switchRowRaw("自定义状态栏时钟", "接管状态栏时钟显示",
               ClockLocation.STATUS_BAR.enableKey, false));
       group(g3);

       section("状态栏时钟样式");
       group(clockStyleRows(ClockLocation.STATUS_BAR));

       // ---- 通知栏时钟 ----
       section("通知栏时钟");
       List<View> g4 = new ArrayList<>();
       g4.add(switchRowRaw("自定义通知栏时钟", "接管通知栏大时钟",
               ClockLocation.NOTIFICATION_SHADE.enableKey, false));
       g4.add(switchRowRaw("格式跟随状态栏", "关闭后使用下方独立格式",
               "system_notification_shade_clock_follow_statusbar", true));
       group(g4);

       section("通知栏时钟样式");
       group(clockStyleRows(ClockLocation.NOTIFICATION_SHADE));

       // ---- 双卡信号 ----
       section("双卡信号");
       List<View> g5 = new ArrayList<>();
       g5.add(switchRowRaw("堆叠显示双卡信号", "两张卡上下堆叠显示",
               Prefs.KEY_STACKED_SIGNAL, false));
       g5.add(MiuiRow.sliderRow(this, t, "图标缩放", "50~150，100 为原始大小",
               Prefs.getInt(cr, Prefs.KEY_STACKED_SCALE, 100), 50, 150, 5,
               new MiuiRow.ValueSink() {
                   @Override public void onValue(int v) {
                       Prefs.putInt(cr, Prefs.KEY_STACKED_SCALE, v);
                   }
               }));
       g5.add(MiuiRow.infoRow(this, t, null,
               "两张卡上下堆叠显示，省一半横向空间。仅双卡时生效。"));
       group(g5);

       // ---- 说明 ----
       section("说明");
       List<View> g6 = new ArrayList<>();
       g6.add(MiuiRow.choiceRow(this, t, "时钟格式说明", "点击查看格式串写法", "",
               new Runnable() {
                   @Override public void run() { showHelp(); }
               }));
       group(g6);
   }

   // ==================== 组件工厂 ====================

   private void section(String text) {
       content.addView(MiuiRow.sectionHeader(this, t, text));
   }

   /** 把一组行装进圆角卡片，行间自动加分隔线 */
   private void group(List<View> rows) {
       LinearLayout card = new LinearLayout(this);
       card.setOrientation(LinearLayout.VERTICAL);
       LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
               ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
       card.setLayoutParams(clp);

       int radius = MiuiTheme.dp(this, 14);
       for (int i = 0; i < rows.size(); i++) {
           View r = rows.get(i);
           boolean top = (i == 0);
           boolean bottom = (i == rows.size() - 1);
           LinearLayout wrap = new LinearLayout(this);
           wrap.setOrientation(LinearLayout.VERTICAL);
           wrap.setBackground(MiuiTheme.cardSegment(t.cardBg, radius, top, bottom));
           wrap.addView(r, new LinearLayout.LayoutParams(
                   ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
           // 分隔线画在行下方（最后一行不加）
           if (!bottom) {
               View d = MiuiRow.divider(this, t);
               wrap.addView(d, new LinearLayout.LayoutParams(
                       ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, MiuiTheme.dp(this, 0.5f))));
           }
           card.addView(wrap);
       }
       content.addView(card);
   }

   private View switchRowRaw(String title, String summary, final String key, boolean def) {
       return MiuiRow.switchRow(this, t, title, summary,
               Prefs.getBool(cr, key, def), new Runnable() {
                   @Override public void run() {
                       // 值已由 Switch 视觉翻转，这里按当前存储取反写回
                       boolean cur = Prefs.getBool(cr, key, false);
                       Prefs.putBool(cr, key, !cur);
                   }
               });
   }

   /** 字体下拉 */
   private View fontRow(final String key, String def) {
       String cur = Prefs.getString(cr, key, def);
       return MiuiRow.choiceRow(this, t, "字体", "字体族名", labelOf(FONTS, FONT_LABELS, cur),
               new Runnable() {
                   @Override public void run() {
                       showList("字体", FONT_LABELS, FONTS,
                               Prefs.getString(cr, key, ""), key, true);
                   }
               });
   }

   /** 字符串下拉（值也是字符串） */
   private View choiceRow(final String title, final String key,
                          final String[] labels, final String[] values, int def) {
       final int cur = Prefs.getInt(cr, key, def);
       return MiuiRow.choiceRow(this, t, title, "", labelOf(values, labels, String.valueOf(cur)),
               new Runnable() {
                   @Override public void run() {
                       showIntList(title, key, labels, values,
                               Prefs.getInt(cr, key, 0));
                   }
               });
   }

   /** 滑条 */
   private View sliderRow(String title, final String key, final int min, final int max,
                          final int step, int def, String summary) {
       int cur = Prefs.getInt(cr, key, def);
       if (cur < min) cur = min;
       if (cur > max) cur = max;
       return MiuiRow.sliderRow(this, t, title, summary, cur, min, max, step,
               new MiuiRow.ValueSink() {
                   @Override public void onValue(int v) { Prefs.putInt(cr, key, v); }
               });
   }

   /** 整数输入行（上下间距那种） */
   private View intInputRow(final String title, final String key, final int def,
                            final int min, final int max, final String summary) {
       final int cur = Prefs.getInt(cr, key, def);
       return MiuiRow.inputRow(this, t, title, summary, String.valueOf(cur),
               new Runnable() {
                   @Override public void run() {
                       showIntInput(title, key, def, min, max,
                               Prefs.getInt(cr, key, def));
                   }
               });
   }

   /** 时钟样式那一整组（8 项） */
   private List<View> clockStyleRows(final ClockLocation loc) {
       List<View> rows = new ArrayList<>();

       // 文字样式
       final int ts = Prefs.getInt(cr, loc.textStyleKey, loc.defaultTextStyle);
       rows.add(MiuiRow.choiceRow(this, t, "文字样式", "", labelOf(TEXT_STYLE_VALUES, TEXT_STYLE_LABELS, String.valueOf(ts)),
               new Runnable() {
                   @Override public void run() {
                       showIntList("文字样式", loc.textStyleKey,
                               TEXT_STYLE_LABELS, TEXT_STYLE_VALUES,
                               Prefs.getInt(cr, loc.textStyleKey, loc.defaultTextStyle));
                   }
               }));

       // 字体
       rows.add(fontRow(loc.fontStyleKey, loc.defaultFont));

       // 粗细
       int fw = Prefs.getInt(cr, loc.fontWeightKey, FontWeight.DEF);
       rows.add(MiuiRow.sliderRow(this, t, "字体粗细", "1~100，50 为常规，越大越粗",
               fw, FontWeight.MIN, FontWeight.MAX, 1, new MiuiRow.ValueSink() {
                   @Override public void onValue(int v) {
                       Prefs.putInt(cr, loc.fontWeightKey, v);
                   }
               }));

       // 双行对齐
       final int gv = Prefs.getInt(cr, loc.gravityKey, 19);
       rows.add(MiuiRow.choiceRow(this, t, "双行对齐", "", labelOf(GRAVITY_VALUES, GRAVITY_LABELS, String.valueOf(gv)),
               new Runnable() {
                   @Override public void run() {
                       showIntList("双行对齐", loc.gravityKey,
                               GRAVITY_LABELS, GRAVITY_VALUES,
                               Prefs.getInt(cr, loc.gravityKey, 19));
                   }
               }));

// 格式
        final String fmt = Prefs.getString(cr, loc.formatKey, "HH:mm");
        rows.add(MiuiRow.inputRow(this, t, loc.isShade ? "独立格式" : "时钟格式",
                "", fmt, new Runnable() {
                    @Override public void run() {
                        showTextInput(loc.isShade ? "独立格式" : "时钟格式",
                                loc.formatKey, "HH:mm",
                                Prefs.getString(cr, loc.formatKey, "HH:mm"));
                    }
                }));

        // 预设选择：点一下切到下一个预设，直接写入 formatKey 并立即刷新。
        //
        // 不用 AlertDialog 单选框：那是独立窗口，在虚拟副屏上无障碍看不到、
        // 点不到，还会把宿主页面顶掉（实测点一下就退回上一页）。
        // 连点几次就能循环到想要的样式，并且每点一次都立刻生效。
        if (!loc.isShade) {
            int curIdx = ClockPresets.indexOfFormat(fmt);
            String summary = curIdx >= 0
                    ? "当前：" + ClockPresets.all().get(curIdx).name
                    : "点一下逐个切换 " + ClockPresets.count() + " 种内置样式";
            rows.add(MiuiRow.inputRow(this, t, "选择预设样式",
                    summary, "", new Runnable() {
                        @Override public void run() {
                            nextPreset(loc);
                        }
                    }));
        }

       // 时段显示
       final int ps = Prefs.getInt(cr, loc.periodStyleKey, 0);
       rows.add(MiuiRow.choiceRow(this, t, "时段显示", "", labelOf(PERIOD_VALUES, PERIOD_LABELS, String.valueOf(ps)),
               new Runnable() {
                   @Override public void run() {
                       showIntList("时段显示", loc.periodStyleKey,
                               PERIOD_LABELS, PERIOD_VALUES,
                               Prefs.getInt(cr, loc.periodStyleKey, 0));
                   }
               }));

       // 时段位置
       final int pp = Prefs.getInt(cr, loc.periodPositionKey, 1);
       rows.add(MiuiRow.choiceRow(this, t, "时段位置", "", labelOf(PERIOD_POS_VALUES, PERIOD_POS_LABELS, String.valueOf(pp)),
               new Runnable() {
                   @Override public void run() {
                       showIntList("时段位置", loc.periodPositionKey,
                               PERIOD_POS_LABELS, PERIOD_POS_VALUES,
                               Prefs.getInt(cr, loc.periodPositionKey, 1));
                   }
               }));

       // 字体大小
       int sizeDef = loc.isShade ? 100 : 0;
       int sizeCur = Prefs.getInt(cr, loc.textSizeKey, sizeDef);
       String sizeSummary = loc.isShade ? "50~200，100% = 原大" : "0 表示跟随原版，单位 px";
       rows.add(MiuiRow.sliderRow(this, t,
               loc.isShade ? "字体大小比例" : "字体大小", sizeSummary,
               loc.isShade ? Math.max(50, Math.min(200, sizeCur)) : Math.max(0, Math.min(66, sizeCur)),
               loc.isShade ? 50 : 0, loc.isShade ? 200 : 66, 1,
               new MiuiRow.ValueSink() {
                   @Override public void onValue(int v) {
                       Prefs.putInt(cr, loc.textSizeKey, v);
                   }
               }));

       // 时钟颜色
       final int color = Prefs.getInt(cr, loc.customColorKey, -1);
       rows.add(MiuiRow.choiceRow(this, t, "时钟颜色", "",
               color == -1 ? "跟随系统" : String.format("#%08X", color),
               new Runnable() {
                   @Override public void run() {
                       showColorDialog(loc.customColorKey,
                               Prefs.getInt(cr, loc.customColorKey, -1));
                   }
               }));
       return rows;
   }

   private static String labelOf(String[] values, String[] labels, String v) {
       for (int i = 0; i < values.length; i++) {
           if (values[i].equals(v)) return labels[i];
       }
       return v == null ? "" : v;
   }

   // ==================== 对话框 ====================

   private AlertDialog.Builder builder() {
       AlertDialog.Builder b = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
       return b;
   }

   /** 整数字典下拉 */
   private void showIntList(final String title, final String key,
                            final String[] labels, final String[] values, int cur) {
       int checked = 0;
       for (int i = 0; i < values.length; i++) {
           if (values[i].equals(String.valueOf(cur))) { checked = i; break; }
       }
       builder().setTitle(title)
               .setSingleChoiceItems(labels, checked, new android.content.DialogInterface.OnClickListener() {
                   @Override public void onClick(android.content.DialogInterface d, int which) {
                       Prefs.putInt(cr, key, Integer.parseInt(values[which]));
                       d.dismiss();
                       rebuild();
                   }
               })
               .setNegativeButton("取消", null)
               .show();
   }

/** 字符串下拉 */
    private void showList(final String title, final String[] labels, final String[] values,
                          String cur, final String key, final boolean isString) {
        int checked = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(cur)) { checked = i; break; }
        }
        builder().setTitle(title)
                .setSingleChoiceItems(labels, checked, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int which) {
                        Prefs.putString(cr, key, values[which]);
                        d.dismiss();
                        rebuild();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 切到下一个时钟样式预设，写入 formatKey 并立即重建界面。
     *
     * 为什么不是弹列表选：AlertDialog 是独立窗口，在虚拟副屏上无障碍
     * 看不见、点不到，还会顶掉宿主页面。逐个切换没有这个问题，
     * 每点一次都真正写配置，状态栏立刻变。
     */
    private void nextPreset(final ClockLocation loc) {
        final java.util.List<ClockPresets.Preset> list = ClockPresets.all();
        String cur = Prefs.getString(cr, loc.formatKey, "HH:mm");
        int idx = ClockPresets.indexOfFormat(cur);
        int next = (idx < 0) ? 0 : (idx + 1) % list.size();
        ClockPresets.Preset p = list.get(next);
        Prefs.putString(cr, loc.formatKey, p.format);
        android.util.Log.i("BattStat", "preset -> " + next + " " + p.name);
        // 通知 SystemUI 重新渲染
        try {
            android.content.Intent i = new android.content.Intent(
                    "com.battstat.SETTINGS_CHANGED");
            i.setPackage("com.battstat.battstat");
            sendBroadcast(i);
        } catch (Throwable ignored) { }
        rebuild();
    }

   /** 文本输入 */
   private void showTextInput(final String title, final String key,
                              final String def, String cur) {
       final EditText et = new EditText(this);
       et.setText(cur);
       et.setSingleLine(true);
       et.setSelection(et.getText().length());
       int p = MiuiTheme.dp(this, 16);
       et.setPadding(p, p, p, p);

       builder().setTitle(title)
               .setView(et)
               .setPositiveButton("确定", new android.content.DialogInterface.OnClickListener() {
                   @Override public void onClick(android.content.DialogInterface d, int w) {
                       Prefs.putString(cr, key, et.getText().toString());
                       rebuild();
                   }
               })
               .setNegativeButton("取消", null)
               .show();
   }

   /** 整数输入 */
   private void showIntInput(final String title, final String key, final int def,
                             final int min, final int max, int cur) {
       final EditText et = new EditText(this);
       et.setText(String.valueOf(cur));
       et.setInputType(InputType.TYPE_CLASS_NUMBER);
       et.setSingleLine(true);
       et.setSelection(et.getText().length());
       int p = MiuiTheme.dp(this, 16);
       et.setPadding(p, p, p, p);

       builder().setTitle(title + "（" + min + "~" + max + "）")
               .setView(et)
               .setPositiveButton("确定", new android.content.DialogInterface.OnClickListener() {
                   @Override public void onClick(android.content.DialogInterface d, int w) {
                       int v;
                       try {
                           v = Integer.parseInt(et.getText().toString().trim());
                       } catch (Throwable e) {
                           v = def;
                       }
                       if (v < min) v = min;
                       if (v > max) v = max;
                       Prefs.putInt(cr, key, v);
                       rebuild();
                   }
               })
               .setNegativeButton("取消", null)
               .show();
   }

   /** 颜色选择 */
   private void showColorDialog(final String key, int cur) {
       final int[] colors = {
               0xFFFFFFFF, 0xFF000000, 0xFFFF3B30, 0xFFFF9500, 0xFFFFCC00,
               0xFF34C759, 0xFF32ADE6, 0xFF5856D6, 0xFFAF52DE, 0xFFFF2D55
       };
       final String[] names = {"白", "黑", "红", "橙", "黄", "绿", "蓝", "靛", "紫", "粉"};
       final String[] items = new String[colors.length + 1];
       System.arraycopy(names, 0, items, 0, names.length);
       items[colors.length] = "恢复跟随系统";

       builder().setTitle("选择颜色")
               .setItems(items, new android.content.DialogInterface.OnClickListener() {
                   @Override public void onClick(android.content.DialogInterface d, int which) {
                       Prefs.putInt(cr, key, which == colors.length ? -1 : colors[which]);
                       rebuild();
                   }
               })
               .setNegativeButton("取消", null)
               .show();
   }

   /** 格式说明 */
   private void showHelp() {
       ScrollView sv = new ScrollView(this);
       TextView tv = new TextView(this);
       tv.setText(HELP_TEXT);
       tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13);
       tv.setTextColor(t.primaryText);
       tv.setLineSpacing(MiuiTheme.dp(this, 4), 1f);
       int p = MiuiTheme.dp(this, 20);
       tv.setPadding(p, p, p, p);
       sv.addView(tv);

       builder().setTitle("时钟格式说明")
               .setView(sv)
               .setPositiveButton("知道了", null)
               .show();
   }

   /** 重建整页（值变了要刷新显示） */
   private void rebuild() {
       content.removeAllViews();
       buildAll();
   }
}