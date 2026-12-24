package com.battstat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 格式串解析器 —— 把「块式排版 DSL」解析成块列表。
 *
 * <p>本类是自研实现。它按一份**公开的格式规格**写成（规格本身来自对某商业模块
 * 的行为观察与文档整理，不含对方任何源码），接口与数据结构均为本项目自定。
 *
 * <p>语法概览：
 * <pre>
 * {全局参数:整体宽度=130,整体行距=-4,整体位置=0,-10}
 * {格式=HH:mm:ss,大小=20,颜色=白,偏移=2,13}
 * {格式=,背景颜色=#d71345,圆角弧度=5,背景右=32,背景上=-3,背景下=3}
 * {换行=1}
 * </pre>
 *
 * <p>三条容易踩的规则（都在下面的实现里体现）：
 * <ol>
 *   <li>{@code 格式=} 的值只切到**第一个使右侧变成数字**的逗号 —— 因为格式串里
 *       可能含逗号，而后面紧跟的往往就是 {@code 大小=} 这种数值键。</li>
 *   <li>{@code 偏移=x,y} 的逗号不是键值分隔符。按逗号切完后，若某片段不含
 *       {@code =} 且是纯数字，且上一段的键是 {@code 偏移}，要把它拼回去。</li>
 *   <li>{@code 整体位置} 用独立正则匹配两个数，必须独占一个片段。</li>
 * </ol>
 */
public final class FormatSpec {

    private FormatSpec() { }

    // ──────────────────────────────────────────────────────────────
    // 数据结构
    // ──────────────────────────────────────────────────────────────

    /** 一个块（一行里的一段）。字段顺序即语义顺序。 */
    public static final class Block {
        /** 文本模板，可为空串（空 = 纯背景块） */
        public String text = "";
        /** 字号，null 表示用默认 */
        public Float size;
        /** 字号序列（按显示字符逐位上色），null 表示无 */
        public float[] sizeSeq;
        /** 前景色，null 表示不覆盖 */
        public Integer color;
        /** 颜色序列，null 表示无 */
        public int[] colorSeq;
        /** 加粗倍数 0.1~6，0 表示不设 */
        public float bold;
        /** 字距，null 表示不设 */
        public Float letterSpacing;
        /** 文本偏移 X / Y */
        public float offsetX;
        public float offsetY;

        /** 背景色，null 表示不画背景 */
        public Integer bgColor;
        /** 背景透明度 0~1，默认 1 */
        public float bgAlpha = 1f;
        /** 背景矩形相对文字的扩展量，负值=内缩 */
        public float bgTop;
        public float bgBottom;
        public float bgLeft;
        public float bgRight;
        /** 圆角弧度（px） */
        public float cornerRadius;
        /** 圆角方向：全部 / 上 / 下 / 左上左下 / 右上右下；空串按「全部」 */
        public String cornerDir = "";

        /** 边框粗细 */
        public float borderWidth;
        public Integer borderColor;
        public float borderAlpha = 1f;

        /** 此块后是否换行 */
        public boolean newline;

        /** 是否是纯背景块（文本为空，只画背景不写字） */
        public boolean isPlainBackground() {
            return text.isEmpty() && bgColor != null;
        }
    }

    /** 整组参数。 */
    public static final class Group {
        public Float lineSpacing;   // 整体行距，可为负
        public Float offsetX;
        public Float offsetY;
        public Integer alignment;   // 0=左 1=中 2=右
        public Float width;
        public Float height;
    }

    /** 解析结果。 */
    public static final class Spec {
        public final Group group = new Group();
        public final List<Block> blocks = new ArrayList<Block>();
    }

    // ──────────────────────────────────────────────────────────────
    // 对外入口
    // ──────────────────────────────────────────────────────────────

    /**
     * 解析一整段格式串。
     *
     * @param raw 原始格式串，可含换行
     * @return 解析结果；永不为 null（解析不了的块会被跳过）
     */
    public static Spec parse(String raw) {
        Spec out = new Spec();
        if (raw == null || raw.length() == 0) {
            return out;
        }
        int i = 0;
        int n = raw.length();
        while (i < n) {
            int open = raw.indexOf('{', i);
            if (open < 0) {
                break;
            }
            int close = raw.indexOf('}', open + 1);
            if (close < 0) {
                break;
            }
            String inner = raw.substring(open + 1, close);
            i = close + 1;
            if (isGroupHeader(inner)) {
                parseGroup(stripGroupHeader(inner), out.group);
                continue;
            }
            Block b = parseBlock(inner);
            if (b != null) {
                out.blocks.add(b);
            }
        }
        return out;
    }

    // ──────────────────────────────────────────────────────────────
    // 全局参数
    // ──────────────────────────────────────────────────────────────

    private static boolean isGroupHeader(String inner) {
        // 允许「全局参数」后跟中文或英文冒号
        String t = inner.trim();
        if (!t.startsWith("全局参数")) {
            return false;
        }
        String rest = t.substring(4).trim();
        return rest.startsWith(":") || rest.startsWith("：");
    }

    private static String stripGroupHeader(String inner) {
        String t = inner.trim().substring(4).trim();
        return t.substring(1);   // 去掉冒号
    }

    private static void parseGroup(String body, Group g) {
        for (String piece : splitTop(body)) {
            String key = keyOf(piece);
            String val = valueOf(piece);
            if (key == null) {
                continue;
            }
            // 整体位置：x,y 两个数，必须独占
            if ("整体位置".equals(key)) {
                float[] xy = twoFloats(val);
                if (xy != null) {
                    g.offsetX = xy[0];
                    g.offsetY = xy[1];
                }
                continue;
            }
            if ("整体行距".equals(key) || "时间整体行距".equals(key)) {
                Float f = asFloat(val);
                if (f != null) g.lineSpacing = f;
            } else if ("整体宽度".equals(key) || "时间整体宽度".equals(key)) {
                Float f = asFloat(val);
                if (f != null) g.width = f;
            } else if ("整体高度".equals(key) || "时间整体高度".equals(key)) {
                Float f = asFloat(val);
                if (f != null) g.height = f;
            } else if ("时间位置左右".equals(key)) {
                Float f = asFloat(val);
                if (f != null) g.offsetX = f;
            } else if ("时间位置上下".equals(key)) {
                Float f = asFloat(val);
                if (f != null) g.offsetY = f;
            } else if ("对齐方式".equals(key) || "时间对齐方式".equals(key)) {
                Integer v = asInt(val);
                if (v != null) g.alignment = v;
            }
        }
    }

    // ──────────────────────────────────────────────────────────────
    // 单个块
    // ──────────────────────────────────────────────────────────────

    private static Block parseBlock(String inner) {
        Map<String, String> kv = splitBlock(inner);
        if (kv == null || kv.isEmpty()) {
            return null;
        }
        // 只有「换行」没有「格式」：专门用于断行
        if (kv.containsKey("换行") && !kv.containsKey("格式")) {
            Block b = new Block();
            b.newline = truthy(kv.get("换行"));
            return b;
        }
        String text = kv.get("格式");
        if (text == null) {
            return null;   // 没有「格式」键，整块丢弃
        }

        Block b = new Block();
        b.text = text;

        // 前景色：文字颜色 → 文字颜色二 → 颜色
        String fg = kv.get("文字颜色");
        if (fg == null) fg = kv.get("文字颜色二");
        if (fg == null) fg = kv.get("颜色");
        if (fg != null) {
            b.colorSeq = Colors.parseSequence(fg);
            if (b.colorSeq == null) {
                b.color = Colors.parse(fg);
            }
        }

        // 字号：可能是单值也可能是序列
        String sizeRaw = kv.get("大小");
        if (sizeRaw != null) {
            b.sizeSeq = parseSizeSequence(sizeRaw);
            if (b.sizeSeq == null) {
                b.size = asFloat(sizeRaw);
            }
        }

        // 偏移：x,y
        String off = kv.get("偏移");
        if (off != null) {
            float[] xy = twoFloats(off);
            if (xy != null) {
                b.offsetX = xy[0];
                b.offsetY = xy[1];
            } else {
                Float f = asFloat(off);
                if (f != null) b.offsetX = f;
            }
        }

        // 加粗
        Float bold = asFloat(kv.get("加粗"));
        if (bold != null) b.bold = bold;

        // 字距
        b.letterSpacing = asFloat(kv.get("字距"));

        // 背景
        String bg = kv.get("背景颜色");
        if (bg == null) bg = kv.get("背景颜色二");
        if (bg != null) b.bgColor = Colors.parse(bg);
        Float alpha = asFloat(kv.get("背景透明"));
        if (alpha != null) b.bgAlpha = clamp(alpha, 0f, 1f);
        b.bgTop = numOr(kv.get("背景上"), 0f);
        b.bgBottom = numOr(kv.get("背景下"), 0f);
        b.bgLeft = numOr(kv.get("背景左"), 0f);
        b.bgRight = numOr(kv.get("背景右"), 0f);
        b.cornerRadius = numOr(kv.get("圆角弧度"), 0f);
        String dir = kv.get("圆角方向");
        b.cornerDir = dir == null ? "" : dir.trim();

        // 边框：边框大小 与 边框宽度 是别名
        String bw = kv.get("边框大小");
        if (bw == null) bw = kv.get("边框宽度");
        b.borderWidth = numOr(bw, 0f);
        b.borderColor = Colors.parse(kv.get("边框颜色"));
        Float ba = asFloat(kv.get("边框透明"));
        if (ba != null) b.borderAlpha = clamp(ba, 0f, 1f);

        // 换行
        String nl = kv.get("换行");
        b.newline = nl != null && truthy(nl);
        return b;
    }

    /**
     * 把块内容切成键值对。
     *
     * <p>这是最容易出错的一步，三条规则见类注释。
     */
    private static Map<String, String> splitBlock(String inner) {
        LinkedHashMap<String, String> out = new LinkedHashMap<String, String>();
        String s = inner.trim();
        if (s.length() == 0) {
            return out;
        }

        // ① 特判：以「格式=」开头 —— 值只切到第一个使右侧变成数字的逗号
        if (s.startsWith("格式=")) {
            String rest = s.substring(3);
            int cut = findFormatValueEnd(rest);
            out.put("格式", rest.substring(0, cut).trim());
            String tail = rest.substring(cut).trim();
            if (tail.startsWith(",")) {
                tail = tail.substring(1);
            }
            s = tail;
        }

        if (s.length() == 0) {
            return out;
        }

        // ② 按逗号切，过滤空段
        List<String> pieces = splitTop(s);
        List<String> kept = new ArrayList<String>();
        for (String p : pieces) {
            if (p.length() > 0) kept.add(p);
        }

        // ③ 逐段解析；「偏移」后跟孤立数字要拼回去
        for (int i = 0; i < kept.size(); i++) {
            String piece = kept.get(i);
            int eq = indexOfKeyValueSeparator(piece);
            if (eq > 0) {
                String key = piece.substring(0, eq).trim();
                String val = piece.substring(eq + 1).trim();
                if ("偏移".equals(key) && i + 1 < kept.size()) {
                    String next = kept.get(i + 1);
                    if (next.indexOf('=') < 0 && isPureNumber(next.replace("，", "").trim())) {
                        val = val + "," + next.trim();
                        i++;
                    }
                }
                out.put(key, val);
            } else if (piece.contains("换行")) {
                out.put("换行", "1");
            }
        }
        return out;
    }

    /**
     * 找「格式=」值的结束位置。
     *
     * <p>判据：从某个逗号往后看，剩下的部分如果**开头就是一个数值键**
     * （如 {@code 大小=}、{@code 偏移=}、{@code 背景颜色=}），那这个逗号就是值的终点。
     * 找不到这样的逗号就取整段。
     */
    private static int findFormatValueEnd(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) != ',') continue;
            String right = s.substring(i + 1).trim();
            if (right.length() == 0) continue;
            int eq = indexOfKeyValueSeparator(right);
            if (eq <= 0) continue;
            String k = right.substring(0, eq).trim();
            if (isKnownKey(k)) {
                return i;
            }
        }
        return s.length();
    }

    /** 已知的块内键名。用于判断「格式」值的终点。 */
    private static boolean isKnownKey(String k) {
        return "大小".equals(k) || "颜色".equals(k) || "文字颜色".equals(k)
                || "文字颜色二".equals(k) || "加粗".equals(k) || "字距".equals(k)
                || "偏移".equals(k) || "背景颜色".equals(k) || "背景颜色二".equals(k)
                || "背景透明".equals(k) || "背景上".equals(k) || "背景下".equals(k)
                || "背景左".equals(k) || "背景右".equals(k) || "圆角弧度".equals(k)
                || "圆角方向".equals(k) || "边框大小".equals(k) || "边框宽度".equals(k)
                || "边框颜色".equals(k) || "边框透明".equals(k) || "换行".equals(k);
    }

    // ──────────────────────────────────────────────────────────────
    // 工具
    // ──────────────────────────────────────────────────────────────

    /** 按英文或中文逗号切，去掉空段。 */
    private static List<String> splitTop(String s) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ',' || c == '，') {
                out.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString().trim());
        return out;
    }

    /** 返回键值分隔符位置（= 或 中文冒号 或 英文冒号），找不到返回 -1。 */
    private static int indexOfKeyValueSeparator(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '=' || c == '：' || c == ':') return i;
        }
        return -1;
    }

    private static String keyOf(String piece) {
        int i = indexOfKeyValueSeparator(piece);
        return i > 0 ? piece.substring(0, i).trim() : null;
    }

    private static String valueOf(String piece) {
        int i = indexOfKeyValueSeparator(piece);
        return i > 0 ? piece.substring(i + 1).trim() : "";
    }

    private static boolean truthy(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.length() == 0) return true;          // {换行} 也算换行
        return !"0".equals(t) && !"false".equalsIgnoreCase(t);
    }

    private static float numOr(String s, float def) {
        Float f = asFloat(s);
        return f == null ? def : f;
    }

    private static Float asFloat(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.length() == 0) return null;
        try {
            return Float.parseFloat(t);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer asInt(String s) {
        Float f = asFloat(s);
        return f == null ? null : Integer.valueOf(Math.round(f));
    }

    /** 解析 "x,y"，两个都能转成数字才返回。 */
    private static float[] twoFloats(String s) {
        if (s == null) return null;
        int comma = s.indexOf(',');
        if (comma < 0) comma = s.indexOf('，');
        if (comma < 0) return null;
        Float a = asFloat(s.substring(0, comma));
        Float b = asFloat(s.substring(comma + 1));
        if (a == null || b == null) return null;
        return new float[]{a.floatValue(), b.floatValue()};
    }

    private static boolean isPureNumber(String s) {
        if (s == null || s.length() == 0) return false;
        int start = s.charAt(0) == '-' ? 1 : 0;
        if (start >= s.length()) return false;
        boolean dot = false;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '.') {
                if (dot) return false;
                dot = true;
            } else if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    // ──────────────────────────────────────────────────────────────
    // 序列解析
    // ──────────────────────────────────────────────────────────────

    /**
     * 字号序列：{@code /15/15/////8/8}。
     *
     * <p>以 {@code /} 开头时，第一个斜杠只是引导符，不计位次。
     * 其余每个斜杠后跟一个数字（可为空）。返回的下标 0 对应第 1 个字。
     *
     * @return 序列数组；不含 {@code /} 时返回 null（说明是单值）
     */
    public static float[] parseSizeSequence(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.indexOf('/') < 0) return null;
        // 去掉引导斜杠
        if (t.startsWith("/")) {
            t = t.substring(1);
        }
        String[] parts = t.split("/", -1);
        float[] out = new float[parts.length];
        boolean any = false;
        for (int i = 0; i < parts.length; i++) {
            Float f = asFloat(parts[i]);
            if (f == null) {
                out[i] = 0f;    // 0 = 保持默认
            } else {
                out[i] = f.floatValue();
                any = true;
            }
        }
        return any ? out : null;
    }
}