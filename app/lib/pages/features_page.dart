import 'package:flutter/material.dart';

import '../models/menu_data.dart';
import '../widgets/setting_card.dart';
import 'page_detail.dart';

/// 第 1 页「功能」：按分类列出全部功能入口。
///
/// 分类不在这里硬编码——按 Rust `menu.rs` 给的 MenuPage 顺序，
/// 每个 page 就是一张入口卡。加一个功能只改 menu.rs，本页不动。
class FeaturesPage extends StatelessWidget {
  final List<MenuPage> pages;

  /// 加载/解析错误。非空时只显示错误卡，不显示任何功能项——
  /// 否则「Rust 没接上」会被误认成「本来就这么几个功能」。
  final String? error;
  final String diagnostics;

  const FeaturesPage({
    super.key,
    required this.pages,
    this.error,
    this.diagnostics = '',
  });

  @override
  Widget build(BuildContext context) {
    return ListView(
      // 底部 96 给悬浮导航胶囊让位，否则最后一张卡会被压在胶囊下
      padding: const EdgeInsets.fromLTRB(12, 8, 12, 96),
      children: [
        if (error != null) ...[
          _ErrorCard(message: error!),
          if (diagnostics.isNotEmpty) _DiagnosticsCard(text: diagnostics),
        ] else ...[
          const SectionTitle('功能'),
          for (final p in pages)
            EntryCard(
              icon: _iconFor(p.id),
              title: p.title,
              summary: p.summary,
              onTap: () => _open(context, p),
            ),
          Padding(
            padding: const EdgeInsets.fromLTRB(8, 12, 8, 0),
            child: Text(
              '所有修改立即生效，无需重启',
              style: TextStyle(fontSize: 12, color: Colors.grey.shade600),
            ),
          ),
        ],
      ],
    );
  }

  Future<void> _open(BuildContext context, MenuPage page) async {
    await Navigator.of(context).push(
      MaterialPageRoute(builder: (_) => DetailPage(page: page)),
    );
  }

  /// 图标按页面 id 决定。id 来自 Rust menu.rs，与业务解耦。
  static IconData _iconFor(String id) {
    switch (id) {
      case 'clock':
        return Icons.schedule_rounded;
      case 'power':
        return Icons.battery_charging_full_rounded;
      case 'signal':
        return Icons.signal_cellular_alt_rounded;
      default:
        return Icons.tune_rounded;
    }
  }
}

/// 加载失败提示卡。显示具体原因，方便一眼看出是 Rust 没加载
/// 还是 .so 没打进包。
class _ErrorCard extends StatelessWidget {
  final String message;
  const _ErrorCard({required this.message});

  @override
  Widget build(BuildContext context) {
    return CardGroup(
      children: [
        Padding(
          padding: const EdgeInsets.all(16),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Icon(Icons.error_outline_rounded,
                      size: 20, color: Colors.red.shade400),
                  const SizedBox(width: 8),
                  const Text(
                    '引擎未就绪',
                    style: TextStyle(
                      fontSize: 16,
                      color: Color(0xFF1A1A1A),
                      fontWeight: FontWeight.w500,
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 8),
              Text(
                message,
                style: TextStyle(fontSize: 13, color: Colors.grey.shade700),
              ),
            ],
          ),
        ),
      ],
    );
  }
}

/// 诊断信息卡：只在出错时出现，正常时不占地方。
class _DiagnosticsCard extends StatelessWidget {
  final String text;
  const _DiagnosticsCard({required this.text});

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(top: 12),
      child: CardGroup(
        children: [
          Padding(
            padding: const EdgeInsets.all(14),
            child: SelectableText(
              text,
              style: TextStyle(
                fontSize: 11,
                height: 1.5,
                color: Colors.grey.shade600,
                fontFamily: 'monospace',
              ),
            ),
          ),
        ],
      ),
    );
  }
}
