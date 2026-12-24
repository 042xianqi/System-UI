package com.battstat;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
* 前端进程（com.battstat.battstat）专用日志。
*
* ── 为什么不复用 SelfCheck ────────────────────────────────────
* SelfCheck 的候选路径是 /data/local/tmp 和 /sdcard/Download，
* 那是给被注入进程（SystemUI / 系统设置）用的——它们有存储权限。
* 前端进程 targetSdk 34，受 scoped storage 限制，这些路径都写不进去，
* 于是前端发生的一切都查不到（之前「日志一片空白」就是这个原因）。
*
* ── 本类的做法 ────────────────────────────────────────────────
*   1. 路径由 init(ctx) 传入，优先 getExternalFilesDir（文件管理器可见），
*      退回 getFilesDir（一定可写）。
*   2. 同时写 logcat，tag = BattStatUI，可用
*      `logcat -s BattStatUI BattStat` 一起看。
*   3. 任何异常都吞掉——日志本身绝不能影响主流程。
*
* ── 格式 ──────────────────────────────────────────────────────
*   `11-25 16:08:48.279 [I][MainActivity] onCreate`
*   级别 I/W/E/D，模块名在方括号里，方便 grep。
*/
public final class UiLog {

   private static final String TAG = "BattStatUI";
   private static final long MAX_BYTES = 512 * 1024;
   private static final SimpleDateFormat TS =
           new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT);

   private static volatile File sFile;
   private static volatile boolean sDead;

   private UiLog() { }

   /** 指定日志文件。在 Application/Activity 启动时调用一次。 */
   public static void init(Context ctx) {
       if (ctx == null) return;
       try {
           File dir = ctx.getExternalFilesDir(null);
           if (dir == null) dir = ctx.getFilesDir();
           if (dir != null) {
               File f = new File(dir, "battstat_ui_log.txt");
               sFile = f;
               sDead = false;
               i("UiLog", "log file = " + f.getAbsolutePath());
           }
       } catch (Throwable t) {
           sDead = true;
       }
   }

   public static File logFile() {
       return sFile;
   }

   public static String logPath() {
       File f = sFile;
       return f == null ? "" : f.getAbsolutePath();
   }

   private static void write(String level, String module, String msg) {
       String line = TS.format(new Date())
               + " [" + level + "][" + module + "] " + msg;

       // 1) logcat：文件写不了也一定能看到
       int prio = "E".equals(level) ? Log.ERROR
               : "W".equals(level) ? Log.WARN
               : "D".equals(level) ? Log.DEBUG
               : Log.INFO;
       Log.println(prio, TAG, "[" + module + "] " + msg);

       // 2) 文件
       if (sDead) return;
       File f = sFile;
       if (f == null) return;
       try {
           File parent = f.getParentFile();
           if (parent != null && !parent.exists()) parent.mkdirs();
           if (f.exists() && f.length() > MAX_BYTES) {
               //noinspection ResultOfMethodCallIgnored
               f.delete();
           }
           boolean isNew = !f.exists();
           FileWriter w = new FileWriter(f, true);
           try {
               if (isNew) w.write("=== BattStat UI log ===\n");
               w.write(line);
               w.write('\n');
           } finally {
               w.close();
           }
       } catch (Throwable t) {
           // 写不了就只走 logcat，不要抛
           sDead = true;
       }
   }

   public static void i(String module, String msg) { write("I", module, msg); }
   public static void w(String module, String msg) { write("W", module, msg); }
   public static void e(String module, String msg) { write("E", module, msg); }
   public static void d(String module, String msg) { write("D", module, msg); }

   /** 异常便捷方法：带上类型与消息，避免只看到 null */
   public static void e(String module, String msg, Throwable t) {
       write("E", module, msg + " | " + t.getClass().getSimpleName()
               + ": " + t.getMessage());
   }
}
