import 'package:flutter/material.dart';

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
