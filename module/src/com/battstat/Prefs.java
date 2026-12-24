package com.battstat;

import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Properties;

/**
 * 设置存储。v17 起照抄原包架构：
 *
 *   主存储 = Settings.System
 *   写入方 = 模块 Activity（SettingsActivity）。实测普通应用写自定义键会被拦，
 *   读取方 = SystemUI（只读，无需权限）
 *
 * 文件 /sdcard/Download/battstat_prefs.txt 降为兜底：
 * com.battstat 自己的 Activity 写 Settings.System 会失败（HyperOS 拦普通应用），
 * 失败时写文件，SystemUI 仍能读到。
 *
 * 读取顺序：Settings.System 优先，文件兜底——
 * 保证面板（写 Settings.System）的修改总是生效，
 * 旧文件值只在 Settings.System 没有该键时被采用。
 */
public final class Prefs {

    public static final String KEY_POWER_ENABLE =
            "system_statusbar_power_indicator_enable";
    public static final String KEY_ONLY_CHARGE =
            "system_statusbar_power_indicator_only_charge_show";
    public static final String KEY_FONT_STYLE =
            "system_statusbar_power_indicator_fontstyle";
    public static final String KEY_TEXT_STYLE =
            "system_statusbar_power_indicator_textstyle";
    public static final String KEY_TEXT_SIZE =
            "system_statusbar_power_indicator_textsize";
    public static final String KEY_LINE_SPACING =
            "system_statusbar_power_indicator_line_spacing";
    /** 字重百分比 100~900，对应字体家族 normal/medium/bold 等，100 视为跟随字体下拉 */
    public static final String KEY_FONT_WEIGHT =
            "system_statusbar_power_indicator_font_weight";

    public static final boolean DEF_ENABLE = false;
    public static final boolean DEF_ONLY_CHARGE = false;
    /** 默认字体：必须与时钟状态栏默认（mipro-medium）一致，
     *  否则 weight=50 时两者字族不同，视觉粗细就对不上。 */
    public static final String DEF_FONT_STYLE = "mipro-medium";
    public static final int DEF_TEXT_STYLE = 0;
    /** 字体大小 1~100，50 = 默认字号（PowerView 里按 20px 计） */
    public static final int DEF_TEXT_SIZE = 50;
    public static final int DEF_LINE_SPACING_PCT = 100;

    /**
     * 配置文件路径。
     *
     * ── 这条路径踩过两次坑，别再用「按进程取目录」的思路 ──
     *
     * 坑 1（v73 及更早）：前端用 getFilesDir()、
     *   SystemUI 用默认的 /sdcard/Download/ —— 两个不同文件。
     *
     * 坑 2（v74/v75）：改用 getExternalFilesDir()。
     *   但这个方法返回的是**调用进程自己**的目录：
     *     前端进程     → /storage/emulated/0/Android/data/com.battstat.battstat/files/
     *     SystemUI 进程 → /storage/emulated/0/Android/data/com.android.systemui/files/
     *   看起来"统一了"，实际仍然是两个文件，而且更隐蔽——
     *   实测两份文件并存，前端那份 enable=1、SystemUI 那份 enable=0。
     *
     * 所以必须用**与进程身份无关**的固定路径。
     *
     * 选 /sdcard/Download/battstat_prefs.txt 的理由：
     *   - 前端 targetSdk 34 受 scoped storage 限制写不进 → 已通过
     *     MANAGE_EXTERNAL_STORAGE 权限解决（见 AndroidManifest）
     *   - SystemUI 有存储权限，一直能读写这里
     *   - 用户在文件管理器里能直接看到，出问题好排查
     */
    public static final String SHARED_STORE = "/sdcard/Download/battstat_prefs.txt";

    /** 兜底路径：/sdcard 不可写时退到 app 私有目录（仅同进程内可读） */
    private static volatile String sStore = SHARED_STORE;

    /**
     * 跨进程共享的配置文件路径。**与调用进程无关**，两个进程得到同一个值。
     *
     * 先试 SHARED_STORE 是否可写，不可写才退到进程私有目录
     * （退到私有目录意味着跨进程同步失效，但至少本进程能跑）。
     */
    public static String sharedStorePath(Context ctx) {
        File shared = new File(SHARED_STORE);
        try {
            File parent = shared.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();

            // 判据必须是「能读」，不是「能写」。
            //
            // 踩过的坑：这里原本用 RandomAccessFile(shared,"rw") 探测可写性。
            // SystemUI 是 system uid，对 /sdcard/Download 下的文件只有读权限
            //（该目录权限 drwxrws---，文件 -rw-rw----，other 无任何权限），
            // "rw" 必然抛异常 → 退到自己的私有目录 →
            // 前端 App 写的是共享路径，SystemUI 读的是另一份 →
            // SettingsObserver 的 fileStamp() 恒为 0、last 永远 -1，
            // 于是「只有 Settings 进程自己能看到配置变化」。
            // 这就是「App/设置界面里多数开关不起作用」的物理原因。
            //
            // 实际上跨进程共享只需要「SystemUI 能读」：
            //   前端 App 有全部文件访问权限 → 负责写
            //   SystemUI 有 sdcard_r 组权限 → 负责读
            // 所以按可读性判断即可，写不进去不影响功能。
            boolean readable = false;
            try {
                java.io.FileInputStream in = new java.io.FileInputStream(shared);
                try { readable = in.read() >= -1; } finally { in.close(); }
            } catch (Throwable t) {
                // 文件还不存在时也会到这里，属正常首次启动
                readable = !shared.exists() && parent != null && parent.canRead();
            }
            if (readable) {
                SelfCheck.log("sharedStore OK: " + SHARED_STORE
                        + " (pkg=" + pkgOf(ctx) + ")");
                return SHARED_STORE;
            }
            SelfCheck.log("sharedStore NOT readable: " + SHARED_STORE
                    + " | pkg=" + pkgOf(ctx)
                    + " | allFilesAccess=" + hasAllFilesAccess(ctx));
        } catch (Throwable t) {
            SelfCheck.log("sharedStore probe failed: " + t
                    + " | pkg=" + pkgOf(ctx));
        }
        try {
            File dir = ctx.getExternalFilesDir(null);
            if (dir == null) dir = ctx.getFilesDir();
            if (dir != null) {
                String p = new File(dir, "battstat_prefs.txt").getAbsolutePath();
                SelfCheck.log("sharedStore FALLBACK to private: " + p
                        + " —— 跨进程同步将失效");
                return p;
            }
        } catch (Throwable ignored) { }
        return SHARED_STORE;
    }

    private static String pkgOf(Context ctx) {
        try {
            return ctx == null ? "null" : ctx.getPackageName();
        } catch (Throwable t) {
            return "?";
        }
    }

    /** MANAGE_EXTERNAL_STORAGE 是否已授予（Android 11+） */
    public static boolean hasAllFilesAccess(Context ctx) {
        try {
            if (android.os.Build.VERSION.SDK_INT < 30) return true;
            return android.os.Environment.isExternalStorageManager();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 一次性迁移 + 切换到共享路径。
     *
     * 历史背景：v73 及更早、v74/v75 都出现过「两个进程读不同文件」，
     * 那时各进程私有目录里可能残留互相矛盾的值。现在统一到 SHARED_STORE。
     *
     * 迁移策略（顺序很重要）：
     *   1. 共享文件已存在 → 直接用，谁也不覆盖（用户的真实值优先）
     *   2. 共享文件不存在 → 依次尝试各历史位置的旧文件，搬过来
     *      （前端私有、SystemUI 私有、/sdcard 旧位）
     *
     * 注意：**不再做「开关归零」**。
     * v75 曾加过一次归零，理由是「旧值不可信」——但那等于把用户
     * 主动打开过的开关强行关掉，用户感知就是「重启后开关自己关了」。
     * 现在路径统一了，旧值就是用户意图，保留即可。
     */
    public static void adoptSharedPath(Context ctx) {
        try {
            String shared = sharedStorePath(ctx);
            if (shared == null) return;

            File dst = new File(shared);
            boolean isShared = shared.equals(SHARED_STORE);

            // 1) 目标已存在：只在它不是共享路径时才搬运（避免自覆盖）
            if (!dst.exists()) {
                // 2) 依次尝试历史位置
                String[] legacy = {
                        // v74/v75：前端/SystemUI 各自的私有目录
                        "/storage/emulated/0/Android/data/com.battstat.battstat/files/battstat_prefs.txt",
                        "/storage/emulated/0/Android/data/com.android.systemui/files/battstat_prefs.txt",
                        // v73：前端内部私有目录
                        "/data/user/0/com.battstat.battstat/files/battstat_prefs.txt",
                };
                for (String p : legacy) {
                    if (p.equals(shared)) continue;
                    File old = new File(p);
                    if (!old.exists() || old.length() <= 0) continue;
                    if (copyInto(old, dst)) {
                        SelfCheck.log("prefs migrated " + p + " -> " + shared);
                        break;
                    }
                }
            }

            if (!shared.equals(sStore)) {
                sStore = shared;
                invalidate();
            }
            SelfCheck.log("prefs store = " + shared
                    + " exists=" + dst.exists()
                    + " shared=" + isShared);
        } catch (Throwable t) {
            SelfCheck.log("adoptSharedPath failed: " + t);
        }
    }

    /** 把 src 的 Properties 复制到 dst（原子写，失败返回 false） */
    private static boolean copyInto(File src, File dst) {
        FileOutputStream out = null;
        try {
            Properties p = new Properties();
            FileInputStream in = new FileInputStream(src);
            try { p.load(in); } finally { in.close(); }

            File parent = dst.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();

            File tmp = new File(dst.getAbsolutePath() + ".tmp");
            out = new FileOutputStream(tmp, false);
            p.store(out, null);
            out.close();
            out = null;
            invalidate();
            if (tmp.renameTo(dst)) return true;

            FileOutputStream o2 = new FileOutputStream(dst, false);
            try { p.store(o2, null); } finally { o2.close(); }
            invalidate();
            return true;
        } catch (Throwable t) {
            SelfCheck.log("copyInto failed (" + src + " -> " + dst + "): " + t);
            return false;
        } finally {
            if (out != null) { try { out.close(); } catch (Throwable ignored) { } }
        }
    }

    /**
     * 由外部覆盖存储路径。
     *
     * 当前实现里不再有人调用它——路径统一由 SHARED_STORE 决定。
     * 保留是因为「/sdcard 不可写时退到私有目录」这条兜底路径需要它，
     * 而且删掉会让历史调用点（若有）编译失败。
     *
     * 注意：这里**不做开关归零**。v75 曾在两处做归零，
     * 结果是用户打开开关后重启又被关掉，是明确的 bug。
     */
    public static void setStorePath(String path) {
        if (path != null && !path.isEmpty()) {
            sStore = path;
            invalidate();
        }
    }

    public static String storePath() {
        return sStore;
    }

    /** 迁移标记键：v31 起功率与时钟的粗细默认统一为 50，且字族统一为 mipro-medium */
    private static final String MIGRATE_FLAG = "battstat_pct_migrated_v31";

    public static volatile String lastWriteError;

    private Prefs() { }

    // ==================== 文件兜底 ====================

    private static Properties sCache;
    private static long sCacheStamp = -1L;
    private static long sCacheLen = -1L;

    /**
     * 读配置文件（带缓存）。
     *
     * 缓存 key 必须是「长度 + 内容校验和」，不能用 lastModified()。
     *
     * 踩过的坑：/sdcard 是 FUSE，mtime 精度只到秒。连续快速改动开关时
     * 两次写的 mtime 相同，于是这里命中旧缓存、继续返回改动前的值，
     * 而 SettingsObserver 的 fileStamp() 已经检测到内容变化并调了 applyAll。
     * 结果就是「配置明明变了、applyAll 也跑了、样式就是不动」。
     *
     * 这就是「App 里改开关没用、系统设置界面里改有用」的真正原因：
     * 系统设置写的是 Settings.Global（getInt 里 Global 优先级最高，
     * 根本走不到文件这条路径），所以那边看起来正常。
     */
    private static Properties load() {
        File f = new File(sStore);
        long len = f.exists() ? f.length() : 0L;

        // ── 瞬时截断保护 ──
        // /sdcard 是 FUSE，某些写入路径无法 rename 时会退化为「原地截断重写」：
        // 那一刻文件长度是 0，读到的是空 Properties，所有 key 都「不存在」，
        // getInt 于是回落到默认值 false。
        //
        // 实测后果：SystemUI 每秒轮询一次，恰好读到空文件就判定「开关关闭」
        // → restoreAll() 拆容器 → 下一轮读到 1 又重建。日志表现为
        // 「开关关闭，已复原」与「开关打开 on=true」每 2 秒交替一次，
        // 新建容器累计 533 次 —— 画面持续抖动，看起来就是「还是重叠」。
        //
        // 判据：之前读到过非空内容（sCacheLen > 0），现在突然变 0，
        // 这不是用户清空配置（本项目从不写空文件），按瞬时状态处理，
        // 直接沿用上次的有效内容。
        if (len == 0L && sCache != null && sCacheLen > 0L) {
            return sCache;
        }

        long sum = 0L;
        if (len > 0) {
            try {
                FileInputStream in = new FileInputStream(f);
                try {
                    byte[] buf = new byte[1024];
                    int n;
                    long acc = len;
                    while ((n = in.read(buf)) > 0) {
                        for (int k = 0; k < n; k++) {
                            acc = acc * 31 + (buf[k] & 0xFF);
                        }
                    }
                    sum = acc;
                } finally {
                    in.close();
                }
            } catch (Throwable ignored) {
                sum = -1L;
            }
        }
        if (sCache != null && len == sCacheLen && sum == sCacheStamp) return sCache;

        Properties p = new Properties();
        if (len > 0) {
            try {
                FileInputStream in = new FileInputStream(f);
                try { p.load(in); } finally { in.close(); }
            } catch (Throwable t) {
                SelfCheck.log("load prefs failed: " + t);
            }
        }

        // 读到了长度但解析出 0 个键 —— 又是一次半写状态。
        // 不要把空结果写进缓存，否则后面会一直返回空。
        if (p.isEmpty() && len > 0 && sCache != null && !sCache.isEmpty()) {
            return sCache;
        }

        sCache = p;
        sCacheLen = len;
        sCacheStamp = sum;
        return p;
    }

    private static void invalidate() {
        sCache = null;
        sCacheStamp = -1L;
        sCacheLen = -1L;
    }

    /**
     * 配置文件「内容指纹」。供 SettingsObserver 判断「设置是否真的变了」。
     *
     * 为什么不用 lastModified：
     *   /sdcard 是 FUSE，时间戳精度只有秒级，而且 rename 之后
     *   不同进程看到的 mtime 可能差一截。实测 App 连续快速开关时，
     *   SystemUI 侧的轮询完全收不到变化（8 次写入、10 秒内完成，
     *   mtime 全落在同一秒，stamp != sLastStamp 永远不成立）。
     *
     * 改成「长度 + 简单校验和」，只要内容变了一定能发现，
     * 与文件系统时间精度、rename 时序都无关。
     * 文件不存在返回 0。
     */
    public static long fileStamp() {
        try {
            File f = new File(sStore);
            if (!f.exists()) return 0L;
            long len = f.length();
            long sum = len;
            FileInputStream in = new FileInputStream(f);
            try {
                byte[] buf = new byte[1024];
                int n;
                int i = 0;
                boolean lineStart = true;
                while ((n = in.read(buf)) > 0) {
                    for (int k = 0; k < n; k++) {
                        byte b = buf[k];
                        // 跳过行首 '#' 注释行。
                        //
                        // Properties.store() 每次写都会刷新文件首行的时间戳：
                        //   #Thu Nov 26 11:08:07 GMT+08:00 2026
                        // 只要那个时间戳进了指纹，任何一次写文件都会让指纹变化，
                        // 即使所有键值一个都没改。
                        //
                        // 实测后果是自激循环：
                        //   写文件 → 指纹变 → SettingsObserver 触发 applyAll
                        //   → 重绘 → 又写文件 → ……每 1~2 秒一轮，永不停止，
                        //   期间 SystemUI 反复拆建堆叠容器（533 次），画面抖动。
                        //
                        // 注释行不承载任何配置，跳过它不会漏掉真实变更。
                        if (lineStart && b == '#') {
                            // 吃到行尾
                            while (k < n && buf[k] != '\n') { k++; }
                            lineStart = true;
                            continue;
                        }
                        lineStart = (b == '\n');
                        // 加权累加，避免「改了一个字符总和不便」的碰撞
                        sum = sum * 31 + (b & 0xFF) + (i++ & 0xFF);
                    }
                }
            } finally {
                in.close();
            }
            return sum;
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static String readFromFile(String key) {
        String raw = load().getProperty(key);
        if (raw == null) return null;
        // ── 值的编码约定 ─────────────────────────────────────────────
        // 新值一律以 "b64:" 开头，内容为 UTF-8 的 Base64。
        //
        // 为什么必须编码：java.util.Properties.store() 会把中文转成
        // \u00E6\u00A0\u00BC… 这种转义，而且**不转义换行**——
        // 块式时钟格式串（"{全局参数:...}\n{格式=HH:mm:ss}"）写进去
        // 就成了两行，读回来只剩第一行且满是转义残渣。
        // 于是 FormatSpec.parse 得到的是坏串 → blocks 为空 →
        // 状态栏直接显示格式串原文，用户看到的就是乱码。
        // Base64 只含 [A-Za-z0-9+/=]，Properties 不会动它。
        if (raw.startsWith(B64_PREFIX)) {
            try {
                byte[] bin = android.util.Base64.decode(
                        raw.substring(B64_PREFIX.length()), android.util.Base64.NO_WRAP);
                return new String(bin, "UTF-8");
            } catch (Throwable t) {
                SelfCheck.log("prefs b64 decode failed " + key + ": " + t);
                return null;
            }
        }
        // 兼容旧格式（无前缀的明文）
        return raw;
    }

    /** 文件里存值的编码前缀，见 readFromFile 的说明 */
    private static final String B64_PREFIX = "b64:";

    /**
     * 把值编码成适合存进 Properties 的形态。
     *
     * 只有「含有会被 Properties 破坏的字符」时才编码：
     *  · 非 ASCII（中文等）
     *  · 换行 / 回车 / 制表符
     *  · 首尾空格、前导 '#'
     * 纯数字、纯 ASCII 短串（开关值 0/1、字体名、颜色 #RRGGBB）保持明文，
     * 这样 battstat_prefs.txt 仍然可读，也便于人工排查。
     */
    private static String encodeForFile(String value) {
        boolean need = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c > 0x7e) { need = true; break; }
        }
        if (need) {
            try {
                byte[] bin = value.getBytes("UTF-8");
                // 用 URL_SAFE 而不是 NO_WRAP：
                // java.util.Properties.store() 会转义 '='（写成 '\='）和 '+' 之类，
                // 普通 Base64 的尾部 '==' 与内部的 '+'/'/' 都会被改写，
                // 读回来解码必然失败（实测 battstat_prefs.txt 里出现 b64...\=\=）。
                // URL-safe 的字符集是 [A-Za-z0-9-_]，Properties 不会动它。
                // 尾部 '=' 填充也要去掉，同样是为了避开 store() 的转义。
                String enc = android.util.Base64.encodeToString(
                        bin, android.util.Base64.URL_SAFE
                                | android.util.Base64.NO_WRAP
                                | android.util.Base64.NO_PADDING);
                return B64_PREFIX + enc;
            } catch (Throwable t) {
                return value;
            }
        }
        return value;
    }

    /** 与 encodeForFile 对称的解码，供 readFromFile / readFromGlobal 共用 */
    private static String decodeB64(String enc) {
        try {
            byte[] bin = android.util.Base64.decode(enc,
                    android.util.Base64.URL_SAFE
                            | android.util.Base64.NO_WRAP
                            | android.util.Base64.NO_PADDING);
            return new String(bin, "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 从 Settings.Global 读。
     *
     * 为什么试 Global 而不是 System：本 ROM 明确拦截向 Settings.System 写
     * 自定义键（"You cannot keep your settings in the secure settings"），
     * 而 Settings.Global 是公开 API，实测可读写，且两个进程都无需文件权限。
     * 这比依赖「所有文件访问权限」可靠得多——用户忘了授权也不会失效。
     */
    private static String readFromGlobal(ContentResolver cr, String key) {
        try {
            String raw = Settings.Global.getString(cr, GLOBAL_PREFIX + key);
            if (raw == null) return null;
            // 与文件同一套编码约定（见 readFromFile）。
            // Settings.Global 里存多行中文同样会被写库层破坏，必须编码。
            if (raw.startsWith(B64_PREFIX)) {
                try {
                    byte[] bin = android.util.Base64.decode(
                            raw.substring(B64_PREFIX.length()), android.util.Base64.NO_WRAP);
                    return new String(bin, "UTF-8");
                } catch (Throwable t) {
                    return null;
                }
            }
            return raw;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean writeToGlobal(ContentResolver cr, String key, String value) {
        try {
            return Settings.Global.putString(cr, GLOBAL_PREFIX + key,
                    value == null ? null : encodeForFile(value));
        } catch (Throwable t) {
            // 限流：前端 App 是普通 uid，没有 WRITE_SECURE_SETTINGS（签名权限），
            // 每次改配置都必然失败并抛 SecurityException。
            // 之前每次都打一行，实测把日志刷满、掩盖真正的注入信息。
            // 同 key 每 60 秒最多记一条，并直接标明是权限问题，
            // 避免下次又把「App 改配置写不进 Global」误判成「监听没装上」。
            String reason = (t instanceof SecurityException) ? "no WRITE_SECURE_SETTINGS" : String.valueOf(t);
            SelfCheck.logThrottled("globalWrite", "writeToGlobal " + key
                    + " failed (" + reason + ")，已回退到文件通道");
            return false;
        }
    }

    private static void removeFromGlobal(ContentResolver cr, String key) {
        try {
            Settings.Global.putString(cr, GLOBAL_PREFIX + key, null);
        } catch (Throwable ignored) { }
    }

    /** Settings.Global 键前缀，避免和系统自己的键冲突 */
    public static final String GLOBAL_PREFIX = "battstat_";

    private static void writeToFile(String key, String value) {
        Properties p = load();

        // ── 值没变就直接返回，绝不重写文件 ──
        //
        // 这是自激循环的闸门。Properties.store() 每次都会刷新文件头的时间戳
        // 注释行（#Thu Nov 26 11:08:07 GMT+08:00 2026），所以即使键值完全没变，
        // 整文件指纹也会变。而 SettingsObserver 每 500ms 比对指纹，一变就
        // applyAll() → 各 Hook 重绘 → 某些路径又调 putInt → 再写文件……
        //
        // 日志实测：applyAll 每 1~2 秒触发一次，从未停止；
        // 两个 stamp 值（1353766… 与 6516354…）交替出现，即两个进程互相覆盖。
        // 这个循环同时导致 SystemUI 每秒重建一次堆叠容器（533 次）。
        String cur = p.getProperty(key);
        // 比较用的是「编码后的形态」，所以这里先把新值编码。
        // 编码规则必须与 readFromFile 完全一致，否则会出现
        // 「每次都判定为变了」→ 反复写文件 → SettingsObserver 自激刷新。
        String stored = value == null ? null : encodeForFile(value);
        if (value == null) {
            if (cur == null) return;
        } else if (stored.equals(cur)) {
            return;
        }

        if (value == null) p.remove(key); else p.setProperty(key, stored);
        File dst = new File(sStore);
        File tmp = new File(sStore + ".tmp");
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(tmp, false);
            p.store(out, null);
            out.close();
            out = null;
            invalidate();
            if (!tmp.renameTo(dst)) {
                // rename 在 /sdcard(FUSE) 上可能失败。退化为原地重写时，
                // 中间有一瞬文件长度为 0 —— 读取方会读到空 Properties，
                // 于是把开关误判为默认 false。Prefs.load() 里已加瞬时截断
                // 保护（长度突然变 0 时沿用上次有效内容），这里不再重复处理。
                FileOutputStream o2 = new FileOutputStream(dst, false);
                try { p.store(o2, null); } finally { o2.close(); }
                invalidate();
            }
        } catch (Throwable t) {
            // Settings 进程对 /sdcard 可能无权，属预期；SystemUI 能读就行
        } finally {
            if (out != null) { try { out.close(); } catch (Throwable ignored) { } }
        }
    }

    private static void removeFromFile(String key) {
        Properties p = load();
        if (p.containsKey(key)) {
            p.remove(key);
            writeToFile(key, null);
        }
    }

    // ==================== 读取 ====================

    /**
     * 一次性迁移旧语义的值。
     *
     * v31 起：功率与时钟的粗细默认都统一为 50，且默认字族统一为 mipro-medium。
     * 这样 weight=50 时两者视觉粗细完全一致。
     *
     * 旧配置里 font_weight 可能是 100（粗）或 56 等任意值，字族可能是 mipro-bold，
     * 都会导致「功率比时钟粗」，所以一并归位到默认。
     */
    public static void migrateIfNeeded(ContentResolver cr) {
        try {
            if (getInt(cr, MIGRATE_FLAG, 0) != 0) return;

            // 字体大小保持 1~100（旧 px/百分比换算）
            int oldSize = getInt(cr, KEY_TEXT_SIZE, 0);
            if (oldSize > 0 && oldSize != 50) {
                int v;
                if (oldSize <= 60) {
                    v = Math.round(oldSize * 50f / 20f);      // 旧 px：20px 视为 50
                } else {
                    v = Math.round(oldSize * 50f / 100f);     // 旧百分比：100% 视为 50
                }
                v = Math.max(1, Math.min(100, v));
                putInt(cr, KEY_TEXT_SIZE, v);
                SelfCheck.log("migrate textsize " + oldSize + " -> " + v);
            }

            // 功率与时钟的粗细：统一归位到 50（默认值）
            int pw = getInt(cr, KEY_FONT_WEIGHT, 0);
            if (pw != 50) {
                putInt(cr, KEY_FONT_WEIGHT, 50);
                SelfCheck.log("migrate power font_weight " + pw + " -> 50");
            }
            String[] clockWeightKeys = {
                    "system_statusbar_clock_font_weight",
                    "system_notification_shade_clock_font_weight",
            };
            for (String k : clockWeightKeys) {
                int cw = getInt(cr, k, 0);
                if (cw != 50) {
                    putInt(cr, k, 50);
                    SelfCheck.log("migrate clock font_weight " + cw + " -> 50");
                }
            }

            // 字族：旧的 mipro-bold 会让功率天然比时钟粗，统一改成 mipro-medium
            String fs = getString(cr, KEY_FONT_STYLE, null);
            if (fs != null && !"mipro-medium".equals(fs)) {
                putString(cr, KEY_FONT_STYLE, "mipro-medium");
                SelfCheck.log("migrate fontstyle " + fs + " -> mipro-medium");
            }

            putInt(cr, MIGRATE_FLAG, 1);
        } catch (Throwable t) {
            SelfCheck.log("migrate failed: " + t);
        }
    }

    /**
     * 读取。顺序：文件 → Settings.Global → Settings.System。
     *
     * 为什么文件优先（这是 v93 之前的致命错误）：
     *   前端 App 是普通 uid，没有 WRITE_SECURE_SETTINGS（签名级权限），
     *   Settings.Global.putString 必然抛 SecurityException，
     *   所以 App 改配置只能写进文件，Global 里永远是历史残留值。
     *
     *   旧顺序是「Global 优先」，于是实测出现：
     *     Global: battstat_...stacked_mobile_signal = 1  （很久以前写的）
     *     文件:   symphony_systemui_stacked_mobile_signal = 0 （用户刚关的）
     *   读到的是 Global 的 1，用户在 App 里怎么关都没反应。
     *   而恰好 Global 与文件一致的那两项就"看起来正常"，
     *   这就是"只有两个开关有用"的确切机制。
     *
     * 现在的顺序保证「用户最后一次操作」生效：
     *   文件（App 可写 + SystemUI 可读）= 唯一事实来源
     *   Global 仅作兜底（文件缺失或该进程读不到文件时）
     */
    public static int getInt(ContentResolver cr, String key, int def) {
        String f = readFromFile(key);
        if (f != null && !f.isEmpty()) {
            try { return Integer.parseInt(f.trim()); } catch (Throwable ignored) { }
        }
        String g = readFromGlobal(cr, key);
        if (g != null && !g.isEmpty()) {
            try { return Integer.parseInt(g.trim()); } catch (Throwable ignored) { }
        }
        try {
            int v = Settings.System.getInt(cr, key, Integer.MIN_VALUE);
            if (v != Integer.MIN_VALUE) return v;
        } catch (Throwable ignored) { }
        return def;
    }

    public static String getString(ContentResolver cr, String key, String def) {
        String f = readFromFile(key);
        if (isUsableValue(f)) return f;
        String g = readFromGlobal(cr, key);
        if (isUsableValue(g)) return g;
        try {
            String v = Settings.System.getString(cr, key);
            if (isUsableValue(v)) return v;
        } catch (Throwable ignored) { }
        return def;
    }

    /**
     * 判断读到的值能不能用。
     *
     * 除了 null/空串，还要挡掉一种历史垃圾：早期版本用 Properties.store()
     * 直接把中文和多行格式串写进 battstat_prefs.txt，存成了
     * "\\u00E6\\u00A0\\u00BC..." 这种转义残渣（还丢了换行）。
     * 这种值 FormatSpec 解析不出块，渲染层只能显示原始字符 → 状态栏乱码。
     *
     * 判据：含字面量反斜杠加 u00 且不含 '{'，几乎只可能是这种残渣。
     * 真正合法的值里不会出现这种组合，块式格式串一定含 '{'。
     */
    private static boolean isUsableValue(String v) {
        if (v == null || v.length() == 0) return false;
        if (v.indexOf("\\u00") >= 0 && v.indexOf('{') < 0) {
            SelfCheck.log("prefs skip escaped garbage value, len=" + v.length());
            return false;
        }
        return true;
    }

    public static boolean getBool(ContentResolver cr, String key, boolean def) {
        return getInt(cr, key, def ? 1 : 0) != 0;
    }

    // ==================== 写入 ====================

    /**
     * 写配置。三路都写，任一成功即算成功。
     *
     * 为什么不全靠 Global：少数 ROM 会拦 Global 写入；
     * 为什么不全靠文件：前端可能没有外部存储权限。
     * 三路冗余，任何一个通道可用就能生效，这是可靠性优先的选择。
     */
    public static boolean putInt(ContentResolver cr, String key, int value) {
        String s = String.valueOf(value);
        boolean g = writeToGlobal(cr, key, s);
        writeToFile(key, s);
        boolean sys = false;
        try {
            sys = Settings.System.putInt(cr, key, value);
        } catch (Throwable t) {
            lastWriteError = String.valueOf(t);
        }
        if (!g) {
            // 只在「文件也没写成」时才值得记一条：文件通道成功即代表配置已落盘，
            // SystemUI 能从同一路径读到，功能不受影响。
            SelfCheck.logThrottled("putInt", "putInt " + key + " Global failed"
                    + " (file=ok System=" + sys + ")，走文件通道");
        }
        return true;
    }

    public static boolean putString(ContentResolver cr, String key, String value) {
        boolean g = writeToGlobal(cr, key, value);
        writeToFile(key, value);
        boolean sys = false;
        try {
            sys = Settings.System.putString(cr, key, value);
        } catch (Throwable t) {
            lastWriteError = String.valueOf(t);
        }
        if (!g) {
            SelfCheck.logThrottled("putString", "putString " + key + " Global failed"
                    + " (file=ok System=" + sys + ")，走文件通道");
        }
        return true;
    }

    /**
     * 写布尔值。
     *
     * 为什么不单独开一条存储通道：getBool 的实现就是 getInt != 0，
     * 所以布尔必须存成 int 才能两边一致。直接转给 putInt，
     * 避免两条路径的默认值与钳制逻辑出现差异。
     */
    public static boolean putBool(ContentResolver cr, String key, boolean value) {
        return putInt(cr, key, value ? 1 : 0);
    }

    public static void remove(ContentResolver cr, String key) {
        removeFromGlobal(cr, key);
        try { Settings.System.putString(cr, key, null); } catch (Throwable ignored) { }
        removeFromFile(key);
    }

    // ==================== 权限/诊断 ====================

    public static boolean canWrite(Context ctx) {
        try {
            return Settings.System.canWrite(ctx);
        } catch (Throwable t) {
            return false;
        }
    }

    public static String diagnose(ContentResolver cr) {
        StringBuilder sb = new StringBuilder();
        try {
            File f = new File(sStore);
            sb.append("file exists=").append(f.exists());
            if (f.exists()) sb.append(" len=").append(f.length());
            sb.append(" sysEnable=");
            try {
                sb.append(Settings.System.getInt(cr, KEY_POWER_ENABLE, -99));
            } catch (Throwable t) {
                sb.append("err");
            }
            sb.append(" fileEnable=").append(load().getProperty(KEY_POWER_ENABLE));
        } catch (Throwable t) {
            sb.append(" failed: ").append(t);
        }
        return sb.toString();
    }

    // ==================== 功率便捷 ====================

    public static boolean powerEnabled(ContentResolver cr) {
        return getBool(cr, KEY_POWER_ENABLE, DEF_ENABLE);
    }

    public static boolean onlyChargeShow(ContentResolver cr) {
        return getBool(cr, KEY_ONLY_CHARGE, DEF_ONLY_CHARGE);
    }

    public static float lineSpacing(ContentResolver cr) {
        int raw = getInt(cr, KEY_LINE_SPACING, DEF_LINE_SPACING_PCT);
        float v = raw;
        if (Float.isNaN(v) || Float.isInfinite(v) || v <= 0f) return 1.0f;
        if (v > 10f) return v / 100f;
        return v;
    }

    // ==================== 双卡信号堆叠 ====================

    /** 双卡信号堆叠开关 */
    public static final String KEY_STACKED_SIGNAL = "symphony_systemui_stacked_mobile_signal";
    /** 堆叠图标缩放百分比，100 = 原始大小 */
    public static final String KEY_STACKED_SCALE = "symphony_systemui_stacked_mobile_scale";

    public static boolean stackedSignal(ContentResolver cr) {
        return getBool(cr, KEY_STACKED_SIGNAL, false);
    }

    /** 缩放系数。配置存百分比（50~150），这里换算成浮点。 */
    public static float stackedSignalScale(ContentResolver cr) {
        int pct = getInt(cr, KEY_STACKED_SCALE, 100);
        if (pct < 50) pct = 50;
        if (pct > 150) pct = 150;
        return pct / 100f;
    }


    // ==================== 时钟 ====================

    public static boolean clockEnabled(ContentResolver cr, ClockLocation loc) {
        return getBool(cr, loc.enableKey, false);
    }

    public static String clockFormat(ContentResolver cr, ClockLocation loc) {
        return getString(cr, loc.formatKey, "HH:mm");
    }

    public static int clockPeriodStyle(ContentResolver cr, ClockLocation loc) {
        return getInt(cr, loc.periodStyleKey, 0);
    }

    public static int clockPeriodPosition(ContentResolver cr, ClockLocation loc) {
        return getInt(cr, loc.periodPositionKey, 1);
    }

    public static int clockGravity(ContentResolver cr, ClockLocation loc) {
        return getInt(cr, loc.gravityKey, 0x13);
    }

    public static int clockTextSize(ContentResolver cr, ClockLocation loc) {
        return getInt(cr, loc.textSizeKey, 0);
    }

    public static String clockFontStyle(ContentResolver cr, ClockLocation loc) {
        return getString(cr, loc.fontStyleKey, loc.defaultFont);
    }

    public static int clockTextStyle(ContentResolver cr, ClockLocation loc) {
        return getInt(cr, loc.textStyleKey, loc.defaultTextStyle);
    }

    public static int clockCustomColor(ContentResolver cr, ClockLocation loc) {
        return getInt(cr, loc.customColorKey, -1);
    }
}