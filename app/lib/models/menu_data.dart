import 'dart:convert';

/// 配置项类型。与 Rust `menu.rs` 的 Kind 一一对应。
enum ItemType { toggle, slider, input, choice, color, link, note }

/// 单个配置项。
///
/// 所有字段（含默认值、范围、选项文案）都由 Rust 的 menu.rs 给出，
/// 本文件只负责反序列化，不做任何业务默认值兜底——
/// 兜底会让「Rust 没接上」这件事被掩盖掉。
class ConfigItem {
  final String key;
  final String title;
  final String summary;
  final ItemType type;

  /// 值类型：'int' 或 'string'。决定回写时的格式。
  final String vtype;

  /// 当前值：int 或 String
  final Object? value;

  final int min;
  final int max;
  final int step;

  /// 单位后缀，如 'px'、'%'，空串表示无
  final String unit;

  /// choice 的选项：{'label': ..., 'value': ...}
  final List<Map<String, Object>> options;

  /// link 点击后弹出的正文
  final String body;

  const ConfigItem({
    required this.key,
    required this.title,
    this.summary = '',
    required this.type,
    this.vtype = 'int',
    this.value,
    this.min = 0,
    this.max = 100,
    this.step = 1,
    this.unit = '',
    this.options = const [],
    this.body = '',
  });

  factory ConfigItem.fromJson(Map<String, dynamic> j) {
    return ConfigItem(
      key: (j['key'] as String?) ?? '',
      title: (j['title'] as String?) ?? '',
      summary: (j['summary'] as String?) ?? '',
      type: _parseType(j['type'] as String?),
      vtype: (j['vtype'] as String?) ?? 'int',
      value: j['value'],
      min: (j['min'] as num?)?.toInt() ?? 0,
      max: (j['max'] as num?)?.toInt() ?? 100,
      step: (j['step'] as num?)?.toInt() ?? 1,
      unit: (j['unit'] as String?) ?? '',
      options: (j['options'] as List?)
              ?.map((e) => Map<String, Object>.from(e as Map))
              .toList() ??
          const [],
      body: (j['body'] as String?) ?? '',
    );
  }

  static ItemType _parseType(String? t) {
    switch (t) {
      case 'slider':
        return ItemType.slider;
      case 'input':
        return ItemType.input;
      case 'choice':
        return ItemType.choice;
      case 'color':
        return ItemType.color;
      case 'link':
        return ItemType.link;
      case 'note':
        return ItemType.note;
      default:
        return ItemType.toggle;
    }
  }

  /// 转成回写用的字符串。Rust 侧按 key 的类型决定最终落盘格式。
  static String encode(Object? v) {
    if (v == null) return '';
    if (v is bool) return v ? '1' : '0';
    return '$v';
  }

  /// 当前值显示文本
  String get displayValue {
    switch (type) {
      case ItemType.slider:
        return unit.isEmpty ? '$value' : '$value$unit';
      case ItemType.choice:
        for (final o in options) {
          if ('${o['value']}' == '$value') return '${o['label']}';
        }
        return '${value ?? ''}';
      case ItemType.color:
        final v = (value is int) ? value as int : -1;
        if (v == -1) return '跟随系统';
        return '#${v.toRadixString(16).padLeft(8, '0').toUpperCase()}';
      case ItemType.input:
        final s = '${value ?? ''}';
        return s.isEmpty ? '未设置' : s;
      case ItemType.toggle:
        return (value == 1 || value == true) ? '已开启' : '已关闭';
      case ItemType.link:
      case ItemType.note:
        return '';
    }
  }

  /// 开关是否打开。Rust 用 int 表示 bool。
  bool get boolValue => value == 1 || value == true;

  int get intValue {
    if (value is int) return value as int;
    if (value is num) return (value as num).toInt();
    final p = int.tryParse('${value ?? ''}');
    return p ?? min;
  }
}

/// 一个分组（对应 miuix 的一个 PreferenceCategory）
class MenuSection {
  /// null 表示这个分组没有标题（界面里表现为「顶部分组」）
  final String? title;
  final List<ConfigItem> items;

  const MenuSection({this.title, required this.items});

  factory MenuSection.fromJson(Map<String, dynamic> j) {
    return MenuSection(
      title: j['title'] as String?,
      items: (j['items'] as List? ?? [])
          .map((e) => ConfigItem.fromJson(e as Map<String, dynamic>))
          .toList(),
    );
  }
}

/// 一个功能页（首页一张卡 → 二级页）
class MenuPage {
  final String id;
  final String title;
  final String summary;
  final List<MenuSection> sections;

  const MenuPage({
    required this.id,
    required this.title,
    required this.summary,
    required this.sections,
  });

  factory MenuPage.fromJson(Map<String, dynamic> j) {
    return MenuPage(
      id: (j['id'] as String?) ?? '',
      title: (j['title'] as String?) ?? '',
      summary: (j['summary'] as String?) ?? '',
      sections: (j['sections'] as List? ?? [])
          .map((e) => MenuSection.fromJson(e as Map<String, dynamic>))
          .toList(),
    );
  }

  /// 本页所有配置项（用于查找与刷新）
  Iterable<ConfigItem> get allItems =>
      sections.expand((s) => s.items);
}

/// Rust menuJson() 的解析结果。
///
/// 解析失败时 pages 为空且 error 非空——界面据此显示错误，
/// 而不是拿一份编出来的默认菜单冒充「Rust 正常工作」。
class MenuData {
  final List<MenuPage> pages;
  final String engine;
  final String? error;

  const MenuData({
    required this.pages,
    this.engine = '',
    this.error,
  });

  static MenuData parse(String? json) {
    if (json == null || json.isEmpty) {
      return const MenuData(
        pages: [],
        error: 'Rust 没有返回菜单数据。可能是 .so 未加载或初始化失败。',
      );
    }
    try {
      final m = jsonDecode(json) as Map<String, dynamic>;
      final list = (m['pages'] as List? ?? [])
          .map((e) => MenuPage.fromJson(e as Map<String, dynamic>))
          .toList();
      if (list.isEmpty) {
        return const MenuData(
          pages: [],
          error: 'Rust 返回的菜单为空。',
        );
      }
      return MenuData(
        pages: list,
        engine: (m['engine'] as String?) ?? '',
      );
    } catch (e) {
      return MenuData(
        pages: const [],
        error: '解析菜单 JSON 失败：$e',
      );
    }
  }
}
