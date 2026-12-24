import 'package:flutter/material.dart';

import '../models/menu_data.dart';
import '../widgets/glass.dart';
import '../widgets/setting_card.dart';
import 'page_detail.dart';

/// 首页：三张入口卡。
///
/// 视觉规格取自实际截图：
///   页面底色 #F2F3F5，卡片白底圆角 14，间距 10
///   卡片内边距 (16,16,12,16)，图标 36×36 圆角 10 强调色 10%
///   标题 16sp #1A1A1A，说明 12sp 灰，右箭头 22 灰
///   底部两行说明 12sp / 11sp 灰
class HomePage extends StatelessWidget {
  final List<MenuPage> pages;
  final String engineInfo;

  /// 诊断信息（日志路径、Rust 版本、初始化状态）
  final String diagnostics;
  final String? error;

  const HomePage({
    super.key,
    required this.pages,
    this.engineInfo = '',
    this.diagnostics = '',
    this.error,
  });

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('开洋宝宝')),
      // GlassBackground：给纯色底加渐变 + 色斑层次，
      // 让卡片的 BackdropFilter「有东西可糊」。列表滚过色斑时
      // 玻璃明暗变化可见，玻璃感才成立。
      body: GlassBackground(
        child: ListView(
        padding: const EdgeInsets.fromLTRB(12, 8, 12, 24),
        children: [
          if (error != null)
            _ErrorCard(message: error!)
          else
            for (final p in pages)
              EntryCard(
                icon: _iconFor(p.id),
                title: p.title,
                summary: p.summary,
                onTap: () => _open(context, p),
              ),
          const SizedBox(height: 8),
          if (error == null)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 8),
              child: Text(
                '所有修改立即生效，无需重启',
                style: TextStyle(fontSize: 12, color: Colors.grey.shade600),
              ),
            ),
          if (engineInfo.isNotEmpty)
            Padding(
              padding: const EdgeInsets.fromLTRB(8, 6, 8, 0),
              child: Text(
                engineInfo,
                style: TextStyle(fontSize: 11, color: Colors.grey.shade500),
              ),
            ),
          // 诊断信息：只在出错时显示，正常时不占地方。
          // 内容含日志路径，方便直接把文件导出来排查。
          if (error != null && diagnostics.isNotEmpty)
            Padding(
              padding: const EdgeInsets.fromLTRB(8, 10, 8, 0),
              child: Container(
                padding: const EdgeInsets.all(10),
                decoration: BoxDecoration(
                  color: Colors.white,
                  borderRadius: BorderRadius.circular(10),
                ),
                child: SelectableText(
                  diagnostics,
                  style: TextStyle(
                    fontSize: 11,
                    height: 1.5,
                    color: Colors.grey.shade600,
                    fontFamily: 'monospace',
                  ),
                ),
              ),
            ),
        ],
        ),
      ),
    );
  }

  /// 进入二级页。回来后重新拉一次菜单，保证值是最新的。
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

/// 加载失败时的提示卡。显示具体原因，方便一眼看出是 Rust 没加载
/// 还是 .so 没打进包。
class _ErrorCard extends StatelessWidget {
  final String message;

  const _ErrorCard({required this.message});

  @override
  Widget build(BuildContext context) {
    return Container(
      margin: const EdgeInsets.only(bottom: 10),
      padding: const EdgeInsets.all(16),
      decoration: BoxDecoration(
        color: Colors.white,
        borderRadius: BorderRadius.circular(14),
      ),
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
    );
  }
}
