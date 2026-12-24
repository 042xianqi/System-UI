package com.battstat;

/**
 * 菜单注入器：在 Flutter 拿到菜单 JSON 之前改写它。
 *
 * ── 为什么需要这一层 ─────────────────────────────────────────
 * 界面（Flutter）的菜单结构由 Rust 的 menu.rs 决定，而 Rust 源码
 * 不在本工程内。要在界面上加「时钟样式预设」，又不重新编译
 * libapp.so，唯一可行的地方就是 Java 侧把 menuJson 的结果改掉。
 *
 * ── 为什么用 toggle 而不是 choice ────────────────────────────
 * 实测：Flutter 的 ChoiceRow / InputRow 都要弹 showModalBottomSheet
 * 或 AlertDialog —— 那是独立窗口，副屏（Agent-VScreen）的无障碍看不到
 * 它的控件树（accessibility_sees_display=false），点击注入落不进去，
 * 弹层关不掉、值也写不进。
 *
 * SwitchRow 不一样：它就是一个内联的 Switch 控件，点击直接回调
 * onChanged，全程在当前窗口里，没有弹层，一定能被点到。
 *
 * 所以「时钟格式」这一项被展开成：
 *   - 12 个 toggle，key = preset:<序号>，label 是预设名 + 说明
 *   - 1 个 input，key 仍是 system_statusbar_clock_format，供手填
 * 点某个 toggle 时由 ConfigSink 把对应格式串写进真正的 key。
 *
 * ── 写法约束 ─────────────────────────────────────────────────
 * 不引入 org.json（不同 ROM 的 org.json 实现细节有差异）。用字符串
 * 精确定位替换：找到目标 key 所在的那个 JSON 对象片段，整段替换成
 * 我们拼好的新片段。任何一步对不上都原样返回，绝不让菜单坏掉。
 */
public final class MenuInjector {

    private MenuInjector() { }

    /** 状态栏时钟的格式串 key（与 ClockLocation.STATUS_BAR 前缀一致） */
    private static final String CLOCK_FORMAT_KEY = "system_statusbar_clock_format";

    /** toggle key 前缀；后面跟预设序号 */
    public static final String PRESET_KEY_PREFIX = "clock_preset_";

    /**
     * 改写菜单 JSON。
     *
     * @param json Rust menuJson() 的原样输出，可为 null
     * @return 改写后的 JSON；无法改写时返回入参本身
     */
    public static String inject(String json) {
        if (json == null || json.length() == 0) return json;
        dump("in", json);
        try {
            String out = rewriteClockFormat(json);
            if (out == null) {
                UiLog.d("MenuInjector", "clock format item not found, keep original");
                dump("miss", json);
                return json;
            }
            UiLog.i("MenuInjector", "clock format -> "
                    + ClockPresets.count() + " preset toggles");
            dump("out", out);
            return out;
        } catch (Throwable t) {
            UiLog.e("MenuInjector", "inject failed, keep original", t);
            dump("err", json);
            return json;
        }
    }

    /**
     * 定位 CLOCK_FORMAT_KEY 所属的对象，整段替换成预设开关组。
     * 返回 null 表示没找到或结构不认识。
     */
    private static String rewriteClockFormat(String json) {
        int keyAt = json.indexOf("\"" + CLOCK_FORMAT_KEY + "\"");
        if (keyAt < 0) {
            keyAt = json.indexOf("\"clock_format\"");
            if (keyAt < 0) return null;
        }

        // 从 key 往前找这个对象的起始 '{'
        int objStart = -1;
        int depth = 0;
        for (int i = keyAt - 1; i >= 0; i--) {
            char c = json.charAt(i);
            if (c == '}') depth++;
            else if (c == '{') {
                if (depth == 0) { objStart = i; break; }
                depth--;
            }
        }
        if (objStart < 0) return null;

        // 从 objStart 往后找配对的 '}'（跳过字符串内的括号）
        int objEnd = -1;
        depth = 0;
        boolean inStr = false;
        boolean esc = false;
        for (int i = objStart; i < json.length(); i++) {
            char c = json.charAt(i);
            if (inStr) {
                if (esc) { esc = false; }
                else if (c == '\\') { esc = true; }
                else if (c == '"') { inStr = false; }
                continue;
            }
            if (c == '"') { inStr = true; }
            else if (c == '{') { depth++; }
            else if (c == '}') {
                depth--;
                if (depth == 0) { objEnd = i; break; }
            }
        }
        if (objEnd < 0 || objEnd <= objStart) return null;

        // 这个对象里必须有 "type":"input"，否则不是我们认识的那一项
        String obj = json.substring(objStart, objEnd + 1);
        if (obj.indexOf("\"type\":\"input\"") < 0
                && obj.indexOf("\"type\": \"input\"") < 0) {
            return null;
        }

        // 当前值：优先从 Settings.Global 读（那是我们实际写入的地方），
        // 读不到再退回 Rust 下发的 value 字段。
        String cur = SettingsGlobalWriter.get(CLOCK_FORMAT_KEY);
        if (cur == null || cur.length() == 0) {
            cur = extractString(obj, "value");
        }
        if (cur == null) cur = "";

        StringBuilder sb = new StringBuilder(4096);
        sb.append(buildPresetToggles(cur));
        sb.append(',');
        sb.append(buildManualInput(obj, cur));

        return json.substring(0, objStart) + sb + json.substring(objEnd + 1);
    }

    /** 12 个预设开关 */
    private static String buildPresetToggles(String curFormat) {
        StringBuilder sb = new StringBuilder(4096);
        int n = ClockPresets.count();
        for (int i = 0; i < n; i++) {
            ClockPresets.Preset p = ClockPresets.all().get(i);
            boolean on = p.format.equals(curFormat);
            if (i > 0) sb.append(',');
            sb.append("{\"key\":\"").append(PRESET_KEY_PREFIX).append(i).append("\"");
            sb.append(",\"title\":\"");
            appendEscaped(sb, p.name);
            sb.append("\",\"summary\":\"");
            appendEscaped(sb, p.desc);
            sb.append("\",\"type\":\"toggle\",\"vtype\":\"int\",\"value\":");
            sb.append(on ? "1" : "0");
            sb.append('}');
        }
        return sb.toString();
    }

    /** 保留原来那个自由输入项，标题改成「自定义格式」 */
    private static String buildManualInput(String origObj, String cur) {
        String orig = extractString(origObj, "summary");
        if (orig == null) orig = "";
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"key\":\"").append(CLOCK_FORMAT_KEY).append("\"");
        sb.append(",\"title\":\"自定义格式\"");
        sb.append(",\"summary\":\"");
        appendEscaped(sb, orig);
        sb.append("\",\"type\":\"input\",\"vtype\":\"string\",\"value\":\"");
        appendEscaped(sb, cur);
        sb.append("\"}");
        return sb.toString();
    }

    /**
     * 从一段 JSON 对象里取字符串字段的原始值（已做反转义）。
     * 找不到返回 null。
     */
    private static String extractString(String obj, String field) {
        String needle = "\"" + field + "\":\"";
        int i = obj.indexOf(needle);
        if (i < 0) return null;
        i += needle.length();
        StringBuilder sb = new StringBuilder();
        boolean esc = false;
        for (; i < obj.length(); i++) {
            char c = obj.charAt(i);
            if (esc) {
                switch (c) {
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case 'u':
                        if (i + 4 < obj.length()) {
                            try {
                                sb.append((char) Integer.parseInt(
                                        obj.substring(i + 1, i + 5), 16));
                                i += 4;
                            } catch (Exception ignored) { }
                        }
                        break;
                    default: sb.append(c);
                }
                esc = false;
                continue;
            }
            if (c == '\\') { esc = true; continue; }
            if (c == '"') break;
            sb.append(c);
        }
        return sb.toString();
    }

    /** 按 JSON 字符串规则转义 */
    static void appendEscaped(StringBuilder sb, String s) {
        if (s == null) return;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
    }

    /**
     * 把 JSON 落到 /sdcard/Download/menu_dump_<tag>.txt，供外部核对。
     * 出问题时这是唯一能确认「Rust 到底下发了什么、我们改成了什么」的办法。
     */
    private static void dump(String tag, String body) {
        try {
            java.io.File f = new java.io.File("/sdcard/Download/menu_dump_" + tag + ".txt");
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            try {
                w.write(body);
            } finally {
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }
}