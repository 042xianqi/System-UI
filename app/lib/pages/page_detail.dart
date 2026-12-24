import 'package:flutter/material.dart';

import '../models/clock_presets.dart';
import '../models/menu_data.dart';
import '../services/config_service.dart';
import '../widgets/glass.dart';
import '../widgets/setting_card.dart';
import '../widgets/setting_items.dart';

/// 二级页：一个功能页的全部配置项。
///
/// 分组、顺序、标题全部来自 Rust menu.rs，本页只负责把
/// sections 依次画出来。这样「界面效果」由 Rust 的菜单定义决定，
/// 加一项配置不需要改这里。
class DetailPage extends StatefulWidget {
  final MenuPage page;

  const DetailPage({super.key, required this.page});

  @override
  State<DetailPage> createState() => _DetailPageState();
}

class _DetailPageState extends State<DetailPage> {
  /// key → 当前值。写入成功后用新值覆盖，写入失败则回滚。
  final Map<String, Object?> _values = {};

  @override
  void initState() {
    super.initState();
    for (final it in widget.page.allItems) {
      if (it.key.isNotEmpty) _values[it.key] = it.value;
    }
  }

  /// 写配置。先改本地值让界面立刻响应，失败再回滚并提示。
  Future<void> _set(ConfigItem item, Object? v) async {
    final old = _values[item.key];
    setState(() => _values[item.key] = v);

    final ok = await ConfigService.instance.set(item.key, v);
    if (!mounted) return;
    if (!ok) {
      setState(() => _values[item.key] = old);
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text('「${item.title}」保存失败'),
          duration: const Duration(seconds: 2),
        ),
      );
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: Text(widget.page.title)),
      // 与首页同一套玻璃背景层，让 CardGroup 的模糊有内容可糊。
      body: GlassBackground(
        child: ListView(
          padding: const EdgeInsets.fromLTRB(12, 8, 12, 24),
          children: [
            // 时钟页顶部插入「样式预设」区（Rust 菜单里没有这一项，
            // 由 Dart 侧直接写 clock_format key）
            ..._buildClockPresetsSection(),
            for (final sec in widget.page.sections) ..._buildSection(sec),
            const SizedBox(height: 12),
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 8),
              child: Text(
                '修改后立即生效',
                style: TextStyle(fontSize: 12, color: Colors.grey.shade600),
              ),
            ),
          ],
        ),
      ),
    );
  }

  /// 是不是「状态栏时钟」这一页
  bool get _isClockPage {
    final t = widget.page.title;
    return t.contains('时钟') || widget.page.id.contains('clock');
  }

  /// 时钟样式预设区：12 个内置样式，点一下直接套用
  List<Widget> _buildClockPresetsSection() {
    if (!_isClockPage) return const [];

    // 取当前格式串（Rust 下发的菜单里有这个 key 就用它的值）
    Object? curVal;
    for (final it in widget.page.allItems) {
      if (it.key == kClockFormatKey) {
        curVal = _values[it.key] ?? it.value;
        break;
      }
    }
    final curStr = '${curVal ?? ''}';
    final idx = indexOfPreset(curStr);

    return [
      const SectionTitle('样式预设'),
      CardGroup(children: [
        // 自定义（原样，不做替换）
        _PresetTile(
          title: '自定义格式',
          subtitle: curStr.isEmpty || idx >= 0
              ? '当前未使用自定义格式串'
              : _previewOf(curStr),
          selected: curStr.isNotEmpty && idx < 0,
          onTap: null,
        ),
        for (int i = 0; i < kClockPresets.length; i++) ...[
          const ItemDivider(),
          _PresetTile(
            title: kClockPresets[i].name,
            subtitle: kClockPresets[i].desc,
            selected: idx == i,
            onTap: () async {
              final ok =
                  await ConfigService.instance.set(kClockFormatKey, kClockPresets[i].format);
              if (!mounted) return;
              if (!ok) {
                ScaffoldMessenger.of(context).showSnackBar(
                  SnackBar(
                    content: Text('套用「${kClockPresets[i].name}」失败'),
                    duration: const Duration(seconds: 2),
                  ),
                );
                return;
              }
              setState(() => _values[kClockFormatKey] = kClockPresets[i].format);
              ScaffoldMessenger.of(context).showSnackBar(
                SnackBar(
                  content: Text('已套用「${kClockPresets[i].name}」'),
                  duration: const Duration(seconds: 1),
                ),
              );
            },
          ),
        ],
        const ItemDivider(),
        _PresetTile(
          title: '恢复默认 HH:mm',
          subtitle: '回到最简单的时分显示',
          selected: curStr == 'HH:mm',
          onTap: () async {
            final ok = await ConfigService.instance.set(kClockFormatKey, 'HH:mm');
            if (!mounted) return;
            if (ok) {
              setState(() => _values[kClockFormatKey] = 'HH:mm');
              ScaffoldMessenger.of(context).showSnackBar(
                const SnackBar(
                    content: Text('已恢复默认'),
                    duration: Duration(seconds: 1)),
              );
            }
          },
        ),
      ]),
    ];
  }

  /// 把多行格式串压成一行预览
  static String _previewOf(String s) {
    final one = s.replaceAll('\n', '  ');
    return one.length > 60 ? '${one.substring(0, 60)}…' : one;
  }

  /// 一个分组 = 可选的分组标题 + 一张白卡 + 组内分隔线
  List<Widget> _buildSection(MenuSection sec) {
    if (sec.items.isEmpty) return const [];

    final children = <Widget>[];
    for (int i = 0; i < sec.items.length; i++) {
      if (i > 0) children.add(const ItemDivider());
      children.add(_buildItem(sec.items[i]));
    }

    return [
      if (sec.title != null && sec.title!.isNotEmpty) SectionTitle(sec.title!),
      CardGroup(children: children),
    ];
  }

  Widget _buildItem(ConfigItem it) {
    final v = _values[it.key] ?? it.value;

    switch (it.type) {
      case ItemType.toggle:
        return SwitchRow(
          title: it.title,
          summary: it.summary,
          value: v == 1 || v == true,
          onChanged: (x) => _set(it, x ? 1 : 0),
        );

      case ItemType.slider:
        return SliderRow(
          title: it.title,
          summary: it.summary,
          value: _asInt(v, it.min),
          min: it.min,
          max: it.max,
          step: it.step,
          unit: it.unit,
          onChanged: (x) => _set(it, x),
        );

      case ItemType.input:
        return InputRow(
          title: it.title,
          summary: it.summary,
          value: '${v ?? ''}',
          multiline: true,
          onChanged: (x) => _set(it, x),
        );

      case ItemType.choice:
        return ChoiceRow(
          title: it.title,
          summary: it.summary,
          options: it.options,
          value: v,
          onChanged: (x) => _set(it, x),
        );

      case ItemType.color:
        return ColorRow(
          title: it.title,
          summary: it.summary,
          value: _asInt(v, -1),
          onChanged: (x) => _set(it, x),
        );

      case ItemType.link:
        return LinkRow(
          title: it.title,
          summary: it.summary,
          body: it.body,
        );

      case ItemType.note:
        return NoteRow(title: it.title, summary: it.summary);
    }
  }

  static int _asInt(Object? v, int fallback) {
    if (v is int) return v;
    if (v is num) return v.toInt();
    return int.tryParse('${v ?? ''}') ?? fallback;
  }
}

/// 预设条目：标题 + 说明 + 选中打勾
class _PresetTile extends StatelessWidget {
  final String title;
  final String subtitle;
  final bool selected;
  final VoidCallback? onTap;

  const _PresetTile({
    required this.title,
    required this.subtitle,
    required this.selected,
    this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: onTap,
        child: Padding(
          padding: const EdgeInsets.fromLTRB(16, 12, 16, 12),
          child: Row(
            children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(
                      title,
                      style: TextStyle(
                        fontSize: 15,
                        color: const Color(0xFF1A1A1A),
                        fontWeight:
                            selected ? FontWeight.w600 : FontWeight.normal,
                      ),
                    ),
                    if (subtitle.isNotEmpty) ...[
                      const SizedBox(height: 3),
                      Text(
                        subtitle,
                        style: TextStyle(
                            fontSize: 12, color: Colors.grey.shade600),
                      ),
                    ],
                  ],
                ),
              ),
              if (selected)
                const Icon(Icons.check, size: 20, color: Color(0xFF3482FF)),
            ],
          ),
        ),
      ),
    );
  }
}