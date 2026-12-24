package com.battstat;

/**
 * 写配置的 Java 兜底通道 + 预设开关翻译。
 *
 * ── 它解决两个问题 ───────────────────────────────────────────
 *
 * 1) 预设开关
 *    界面上的 12 个预设是 toggle，key 形如 clock_preset_3。
 *    这种 key Rust 不认识，直接交给它会失败。这里把它翻译成
 *    「把第 3 条预设的格式串写进 system_statusbar_clock_format」。
 *    关掉开关时不做任何事（时钟格式总得有一个值），返回成功即可。
 *
 * 2) 自定义格式串
 *    格式串里带 `{`、换行和中文，Rust 的 setConfig 按它自己的 key
 *    类型表处理，对这类值可能判失败。这里直接走 Prefs 写，
 *    写完回读校验。
 *
 * ── 边界 ─────────────────────────────────────────────────────
 * 只处理 clock_preset_N 和两个 clock format key，其它一律返回
 * false 表示「不归我管」，调用方继续走原流程。
 */
public final class ConfigSink {

    private ConfigSink() { }

    /** 状态栏时钟格式串（与 ClockLocation.STATUS_BAR 的 formatKey 一致） */
    public static final String KEY_STATUS_CLOCK_FORMAT = "system_statusbar_clock_format";
    /** 通知栏时钟格式串 */
    public static final String KEY_SHADE_CLOCK_FORMAT = "system_notification_shade_clock_format";

    /**
     * 前置写入：处理我们自己定义的 key。
     *
     * @return true 表示已经处理完（无论开关开还是关），调用方应短路返回成功；
     *         false 表示不归本类管，继续走原流程
     */
    public static boolean committed(String key, String value) {
        if (key == null) return false;

        // ---- 预设开关 ----
        if (key.startsWith(MenuInjector.PRESET_KEY_PREFIX)) {
            int idx;
            try {
                idx = Integer.parseInt(
                        key.substring(MenuInjector.PRESET_KEY_PREFIX.length()));
            } catch (Throwable t) {
                trace("preset.badkey", key);
                return true;   // 认识的 key 但解析失败，也短路，避免落到 Rust 报错
            }
            boolean on = "1".equals(value) || "true".equalsIgnoreCase(value);
            trace("preset.enter", "idx=" + idx + " on=" + on);
            if (!on) {
                // 关掉一个预设不等于清空格式，保持原值即可
                trace("preset.off", "idx=" + idx + " keep current");
                return true;
            }
            java.util.List<ClockPresets.Preset> all = ClockPresets.all();
            if (idx < 0 || idx >= all.size()) {
                trace("preset.outofrange", "idx=" + idx + " size=" + all.size());
                return true;
            }
            String fmt = all.get(idx).format;
            boolean ok = writeClockFormat(KEY_STATUS_CLOCK_FORMAT, fmt);
            trace("preset.write", "idx=" + idx + " ok=" + ok + " len=" + fmt.length());
            return true;
        }

        // ---- 自定义格式串 ----
        if (KEY_STATUS_CLOCK_FORMAT.equals(key)
                || KEY_SHADE_CLOCK_FORMAT.equals(key)) {
            boolean ok = writeClockFormat(key, value == null ? "" : value);
            trace("format.write", key + " ok=" + ok
                    + " len=" + (value == null ? 0 : value.length()));
            return true;
        }

        return false;
    }

    /**
     * 写格式串：走 Settings.Global（SystemUI 能读到），写文件作备份。
     *
     * 为什么不能只靠文件：本 App 的 Flutter 进程受 scoped storage 限制，
     * 对 /sdcard/Download 无写权限，写文件会静默失败（实测 tmp 写得进去、
     * rename 失败，正式文件永远不更新）。而 Settings.Global 对普通应用
     * 是「可读可写自己名下的 key」——本 ROM 允许写，SystemUI 侧也能读到。
     */
    private static boolean writeClockFormat(String key, String fmt) {
        try {
            boolean globalOk = SettingsGlobalWriter.put(key, fmt);
            trace("write.global", key + " ok=" + globalOk);
            // 文件通道尽力而为，失败不影响判定
            try {
                RustBridge.putSettingString(key, fmt);
            } catch (Throwable ignored) { }
            // 用 Global 回读校验
            String back = SettingsGlobalWriter.get(key);
            boolean same = back != null && back.equals(fmt);
            if (!same) {
                trace("write.mismatch", key
                        + " wrote=" + fmt.length()
                        + " back=" + (back == null ? -1 : back.length()));
            }
            return same;
        } catch (Throwable t) {
            trace("write.throw", key + " " + t);
            return false;
        }
    }

    /** 读回格式串（用于校验与选中态判定） */
    private static String readClockFormat(String key) {
        try {
            String g = SettingsGlobalWriter.get(key);
            if (g != null && g.length() > 0) return g;
        } catch (Throwable ignored) { }
        try {
            return RustBridge.getSettingString(key, "");
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 判断某个预设当前是否处于选中态（供菜单注入用）。
     * 读不到就当作未选中。
     */
    public static boolean isPresetActive(String key) {
        if (key == null || !key.startsWith(MenuInjector.PRESET_KEY_PREFIX)) return false;
        try {
            int idx = Integer.parseInt(
                    key.substring(MenuInjector.PRESET_KEY_PREFIX.length()));
            java.util.List<ClockPresets.Preset> all = ClockPresets.all();
            if (idx < 0 || idx >= all.size()) return false;
            String cur = readClockFormat(KEY_STATUS_CLOCK_FORMAT);
            return all.get(idx).format.equals(cur);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 把每一步落到 App 私有目录，便于外部核对 */
    private static void trace(String tag, String detail) {
        // logcat 优先（一定看得到），文件作为补充
        try {
            android.util.Log.i("BattStatSink", tag + " " + detail);
        } catch (Throwable ignored) { }
        try {
            android.content.Context ctx = SettingsGlobalWriter.appContext();
            java.io.File dir = (ctx != null) ? ctx.getFilesDir() : null;
            if (dir == null) return;
            java.io.File f = new java.io.File(dir, "config_sink.txt");
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            try {
                w.write(tag + " " + detail + "\n");
            } finally {
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }
}