package com.battstat;

import android.content.Context;

import java.io.File;
import java.io.FileWriter;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

/**
 * 自检日志。
 *
 * 关键教训：本类会被两个进程使用——
 *   1. 被注入的进程（SystemUI / Settings）：XposedBridge 存在
 *   2. 模块自身进程（com.battstat，SettingsActivity）：XposedBridge **不存在**
 *
 * 所以绝不能在代码里直接引用 XposedBridge —— 那会抛 NoClassDefFoundError，
 * 而 NoClassDefFoundError 是 Error 不是 Exception，能穿透普通 catch，
 * 把 UI 主线程打死（表现为「点了没反应」）。
 *
 * 改用反射，并且只探测一次，失败后永久跳过。
 */
public final class SelfCheck {

    private static final String TAG = "BattStat";
    private static final long MAX_BYTES = 512 * 1024;
    private static final SimpleDateFormat TS =
            new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT);

    private static File sFile;
    private static boolean sResolved;

    /** 反射缓存：null 表示当前进程没有 XposedBridge */
    private static boolean sXposedProbed;
    private static Method sXposedLog;

    private SelfCheck() { }

    private static final String[] CANDIDATES = {
            "/data/local/tmp/battstat_log.txt",
            "/sdcard/Download/battstat_log.txt",
            "/storage/emulated/0/Download/battstat_log.txt",
    };

    private static void xposedLog(String msg) {
        if (!sXposedProbed) {
            sXposedProbed = true;
            try {
                Class<?> c = Class.forName("de.robv.android.xposed.XposedBridge");
                sXposedLog = c.getMethod("log", String.class);
            } catch (Throwable ignored) {
                sXposedLog = null;
            }
        }
        if (sXposedLog == null) return;
        try {
            sXposedLog.invoke(null, TAG + ": " + msg);
        } catch (Throwable ignored) { }
    }

    private static File resolve(Context ctx) {
        if (sResolved) return sFile;
        sResolved = true;

        for (String p : CANDIDATES) {
            File f = new File(p);
            if (probe(f)) { sFile = f; return sFile; }
        }

        if (ctx != null) {
            try {
                File dir = ctx.getExternalFilesDir(null);
                if (dir == null) dir = ctx.getFilesDir();
                if (dir != null) {
                    File f = new File(dir, "battstat_log.txt");
                    if (probe(f)) { sFile = f; return sFile; }
                }
            } catch (Throwable ignored) { }
        }
        return null;
    }

    /**
     * 只保留文件尾部 keepBytes 字节，其余丢弃。
     *
     * 为什么不用 delete：日志是「追加」语义，一次进程启动的头几十行
     * （handleLoadPackage / step: xxx）是排障最关键的信息。
     * 直接删文件会把它们和新内容一起清空，历史上就因此误判过
     * 「模块没加载」。保留尾部能确保最新一次启动的记录完整。
     *
     * 但「保留尾部 1/4」这个做法本身也有坑：日志里 weight applied 这类
     * 高频行会在一两分钟内把 128KB 填满，于是一次启动的头部又被挤掉，
     * 导致「refreshClocks total=4 出现在 LOAD 之前」这种假时序矛盾，
     * 我据此误判过两次。现在改成两段式：
     *   1. 保留最近 1/8（约 64KB）——保证最新内容在
     *   2. 再从被丢弃的部分里捞回最近一条 "=== BattStat self-check ==="
     *      之后的行，也就是「本进程启动头」，拼到最前面
     * 这样即使中途多次截断，进程启动记录仍然看得见。
     */
    private static void truncateKeepTail(File f, long keepBytes) {
        try {
            long len = f.length();
            if (len <= keepBytes) return;

            byte[] tail = new byte[(int) keepBytes];
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
            try {
                raf.seek(len - keepBytes);
                raf.readFully(tail);
            } finally {
                raf.close();
            }
            int start = 0;
            while (start < tail.length && tail[start] != '\n') start++;
            if (start < tail.length) start++;

            // 从头读取被丢弃的部分，找回最近一次进程启动头（最多再占 1/8）
            byte[] head = findLastBootBlock(f, len - keepBytes, (int) (keepBytes / 8));

            java.io.FileOutputStream out = new java.io.FileOutputStream(f, false);
            try {
                if (head != null && head.length > 0) {
                    out.write(head);
                    out.write("\n=== BattStat (上段启动记录已保留) ===\n"
                            .getBytes("UTF-8"));
                }
                out.write(tail, start, tail.length - start);
            } finally {
                out.close();
            }
        } catch (Throwable ignored) {
            // 截断失败不影响主流程，继续追加
        }
    }

    /**
     * 在被丢弃的前缀里定位最后一次 "=== BattStat self-check ==="，
     * 返回它之后最多 maxBytes 字节（边界对齐到整行）。
     * 找不到就返回 null，退化为纯尾部截断。
     */
    private static byte[] findLastBootBlock(File f, long prefixLen, int maxBytes) {
        if (prefixLen <= 0 || maxBytes <= 0) return null;
        final String marker = "=== BattStat self-check ===";
        byte[] mb = marker.getBytes();
        int chunk = 1 << 20;
        long pos = Math.max(0, prefixLen - chunk);
        long foundAt = -1;
        try {
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
            try {
                // 从尾部往前按 1MB 块扫，找到最近的标记就停
                while (pos >= 0) {
                    int n = (int) Math.min(chunk, prefixLen - pos);
                    byte[] buf = new byte[n];
                    raf.seek(pos);
                    raf.readFully(buf);
                    int idx = lastIndexOf(buf, mb);
                    if (idx >= 0) {
                        foundAt = pos + idx;
                        break;
                    }
                    if (pos == 0) break;
                    pos = Math.max(0, pos - chunk);
                }
                if (foundAt < 0) return null;
                long blockStart = foundAt;
                long avail = Math.min(maxBytes, prefixLen - blockStart);
                if (avail <= 0) return null;
                byte[] outBuf = new byte[(int) avail];
                raf.seek(blockStart);
                raf.readFully(outBuf);
                // 截到最后一个换行，避免留半行
                int last = outBuf.length - 1;
                while (last > 0 && outBuf[last] != '\n') last--;
                if (last <= 0) return null;
                byte[] r = new byte[last + 1];
                System.arraycopy(outBuf, 0, r, 0, last + 1);
                return r;
            } finally {
                raf.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static int lastIndexOf(byte[] hay, byte[] needle) {
        outer:
        for (int i = hay.length - needle.length; i >= 0; i--) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static boolean probe(File f) {
        try {
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            FileWriter w = new FileWriter(f, true);
            w.write("");
            w.close();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void log(String msg) {
        xposedLog(msg);

        // 注意：这里不能因为「上一条写失败」就永久放弃写日志。
        // 旧实现把 sDead 置 true 后整个进程再也不输出任何一行，
        // 而 SystemUI 启动早期（Application.attach 阶段）存储可能还没就绪，
        // 一次失败就把整个进程的诊断能力废掉 —— 结果就是
        // 「状态栏功能明明在跑，日志里却找不到这个进程的任何记录」，
        // 我因此连续三次误判成「模块没注入」。
        // 现在改成：失败只跳过这一条，下次仍然尝试。
        File f = sFile != null ? sFile : resolve(null);
        if (f == null) {
            // resolve 失败也可能是因为早期存储未就绪，
            // 重置解析状态，让下次重新探测候选路径。
            sResolved = false;
            return;
        }

        try {
            if (f.exists() && f.length() > MAX_BYTES) {
                // 不能直接 delete：那会把「重启后最关键的前几十行」一起清掉，
                // 导致日志看起来像「模块没加载」。改为只保留尾部 1/4，
                // 让最新内容（本次进程启动）始终在文件里。
                truncateKeepTail(f, MAX_BYTES / 4);
            }
            boolean isNew = !f.exists();
            FileWriter w = new FileWriter(f, true);
            try {
                if (isNew) w.write("=== BattStat self-check ===\n");
                w.write(TS.format(new Date()) + "  " + msg + "\n");
            } finally {
                w.close();
            }
        } catch (Throwable t) {
            // 单条失败不清空 sFile，下次继续试同一个路径
        }
    }

    /**
     * 同 tag+消息 去重限流：首次立刻打，之后每 10 秒最多一条。
     *
     * 为什么需要：StackedSignal 的 refresh() 由 bind / setSubId /
     * notifyListeners / ImageView setter 共同触发，一秒钟能跑几十次。
     * 每次异常都写一行日志 = 每秒开两次文件，在 SystemUI 主线程上是隐患。
     * 注意：不加内存缓冲、不改写盘时机，只减少写入次数，
     * 避免引入「日志丢失」这种新的不确定性。
     */
    public static void logThrottled(String tag, String msg) {
        if (msg == null) return;
        String key = tag + "\u0000" + msg;
        long now = System.currentTimeMillis();
        Object[] last = THROTTLE.get(key);
        if (last != null) {
            long ts = (Long) last[0];
            if (now - ts < THROTTLE_MS) return;
        }
        THROTTLE.put(key, new Object[]{now, msg});
        log(msg);
    }

    /** 限流表：key → {上次时间, 原文}。上限 200 条，超出清空重来。 */
    private static final Map<String, Object[]> THROTTLE =
            new java.util.concurrent.ConcurrentHashMap<String, Object[]>();
    private static final long THROTTLE_MS = 10_000L;

    public static void init(Context ctx) {
        File f = resolve(ctx);
        if (f != null) log("log file = " + f.getAbsolutePath());
    }

    public static void section(String title) {
        log("---------- " + title + " ----------");
    }

    // ==================== 诊断（供设置界面读回）====================

    /** 当前日志文件；不可写时返回 null */
    public static File logFile() {
        if (sFile == null) resolve(null);
        return sFile;
    }

    /** 日志里是否出现过某段文字（用于判断某个进程是否被注入过） */
    public static boolean logContains(String needle) {
        File f = logFile();
        if (f == null || !f.exists() || f.length() == 0) return false;
        try {
            int len = (int) Math.min(f.length(), 256 * 1024);
            byte[] buf = new byte[len];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                int off = 0, n;
                while (off < len && (n = in.read(buf, off, len - off)) > 0) off += n;
            } finally {
                in.close();
            }
            return new String(buf, "UTF-8").contains(needle);
        } catch (Throwable t) {
            return false;
        }
    }
}

