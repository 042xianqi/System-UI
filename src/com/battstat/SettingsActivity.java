package com.battstat;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/**
* 设置入口。两种形态自适应：
*
* ── 形态 A：单包（模块 + 前端在同一个 APK，包名 com.battstat.battstat）──
* 设置界面在 Flutter 里，这里只负责把用户带回 Flutter 主界面。
*
* ── 形态 B：独立小模块（只有几百 KB，包名 com.battstat）──
* 此时**没有** Flutter 前端，设置界面靠 SettingsPage 注入到系统设置页里。
* 这里必须跳转到系统设置那一页，否则用户点了图标什么也改不了。
*
* 判断依据不是硬编码，而是「本进程里 Flutter 的 MainActivity 是否存在」：
*   - 单包里它存在（同一个 dex）
*   - 小模块里不存在（dex 里没有 Flutter 类和那个 Activity）
* 这样同一份源码可以编出两种产物，不需要条件编译。
*/
public class SettingsActivity extends Activity {

   /** Flutter 前端的主界面（只有单包里才有） */
   private static final String FLUTTER_ACTIVITY =
           "com.battstat.battstat.MainActivity";

   /** 系统设置里被注入的那一页的宿主 Fragment */
   private static final String HOST_FRAGMENT =
           "com.android.settings.IconDisplayCustomizationSettings";

   @Override
   protected void onCreate(Bundle savedInstanceState) {
       super.onCreate(savedInstanceState);
       SelfCheck.init(this);
       SelfCheck.log("SettingsActivity opened, version=" + moduleVersion()
               + ", hasFlutter=" + hasFlutterUi());

       boolean ok;
       if (hasFlutterUi()) {
           ok = openFlutter();
           if (!ok) SelfCheck.log("openFlutter failed");
       } else {
           ok = openSystemSettingsPage();
           if (!ok) SelfCheck.log("openSystemSettingsPage failed");
       }

       if (!ok) {
           Toast.makeText(this,
                   "打不开设置界面。\n"
                           + "请确认 LSPosed 里已给「开洋宝宝」勾选「系统设置」作用域，"
                           + "并重启系统设置。",
                   Toast.LENGTH_LONG).show();
       }
       finish();
   }

   /**
    * 本 APK 里有没有 Flutter 前端。
    *
    * 用 Class.forName 探测而不是查包名：查包名会遇到「另一个包也装着」的歧义，
    * 而我们关心的是「我这份 dex 里能不能直接拉起 Flutter」。
    */
   private boolean hasFlutterUi() {
       try {
           Class.forName(FLUTTER_ACTIVITY);
           return true;
       } catch (Throwable t) {
           return false;
       }
   }

   /** 形态 A：拉起同包的 Flutter 主界面 */
   private boolean openFlutter() {
       try {
           Intent i = new Intent();
           i.setComponent(new ComponentName(getPackageName(), FLUTTER_ACTIVITY));
           i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                   | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
           startActivity(i);
           return true;
       } catch (Throwable t) {
           SelfCheck.log("openFlutter: " + t);

           // 兜底：用包名取 launcher intent
           try {
               Intent i = getPackageManager().getLaunchIntentForPackage(getPackageName());
               if (i != null) {
                   i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                   startActivity(i);
                   return true;
               }
           } catch (Throwable t2) {
               SelfCheck.log("launchIntent: " + t2);
           }
           return false;
       }
   }

   /**
    * 形态 B：打开系统设置里注入的那一页（界面由系统设置渲染）。
    *
    * 关键：页面标记必须写进 :settings:show_fragment_args 这个 Bundle，
    * 不是 Activity 的 extra。SettingsPage.requestedPage() 读的是
    * fragment 的 arguments，写错位置会被守卫拦掉，打开的是系统原生图标页。
    */
   private boolean openSystemSettingsPage() {
       try {
           Bundle fragmentArgs = new Bundle();
           fragmentArgs.putString(SettingsPage.PAGE_KEY_PUBLIC,
                   SettingsPage.PAGE_ID_PUBLIC);

           Intent i = new Intent("android.settings.action.SUB_SETTINGS");
           i.setClassName("com.android.settings", "com.android.settings.SubSettings");
           i.putExtra(":settings:show_fragment", HOST_FRAGMENT);
           i.putExtra(":settings:show_fragment_args", fragmentArgs);
           i.putExtra(":settings:show_fragment_title", SettingsEntry.APP_NAME);
           startActivity(i);
           return true;
       } catch (Throwable t) {
           SelfCheck.log("openSystemSettingsPage: " + t);
       }

       // 兜底：拉起系统设置首页，用户从「我的设备」附近能找到入口
       try {
           startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));
           return true;
       } catch (Throwable t) {
           SelfCheck.log("openSettingsHome: " + t);
           return false;
       }
   }

   /** 模块自身版本，写进日志便于确认装的是哪一版。 */
   private String moduleVersion() {
       try {
           android.content.pm.PackageInfo pi = getPackageManager()
                   .getPackageInfo(getPackageName(), 0);
           return pi.versionName + " (" + pi.versionCode + ")";
       } catch (Throwable t) {
           return "unknown";
       }
   }
}
