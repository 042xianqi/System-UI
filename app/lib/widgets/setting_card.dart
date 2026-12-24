import 'package:flutter/material.dart';

import 'glass.dart';

/// 首页入口卡片：图标 + 标题 + 说明 + 右箭头
class EntryCard extends StatelessWidget {
  final IconData icon;
  final String title;
  final String summary;
  final VoidCallback? onTap;

  const EntryCard({
    super.key,
    required this.icon,
    required this.title,
    this.summary = '',
    this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    // 玻璃卡：原「纯白底 + 极轻阴影」换成 GlassSurface 的
    // 「半透明白 + 背景模糊 + 高光描边」。圆角 14、阴影、内边距、
    // 字号、颜色语义全部沿用原参数，只叠加玻璃层。
    return Container(
      margin: const EdgeInsets.only(bottom: 10),
      child: GlassSurface(
        child: Material(
          color: Colors.transparent,
          child: InkWell(
            borderRadius: BorderRadius.circular(14),
            onTap: onTap,
            child: Padding(
              padding: const EdgeInsets.fromLTRB(16, 16, 12, 16),
              child: Row(
                children: [
                  Container(
                    width: 36,
                    height: 36,
                    decoration: BoxDecoration(
                      color: const Color(0xFF3482FF).withValues(alpha: 0.10),
                      borderRadius: BorderRadius.circular(10),
                    ),
                    child:
                        Icon(icon, size: 20, color: const Color(0xFF3482FF)),
                  ),
                  const SizedBox(width: 12),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          title,
                          style: const TextStyle(
                            fontSize: 16,
                            color: Color(0xFF1A1A1A),
                          ),
                        ),
                        if (summary.isNotEmpty) ...[
                          const SizedBox(height: 3),
                          Text(
                            summary,
                            style: TextStyle(
                              fontSize: 12,
                              color: Colors.grey.shade600,
                            ),
                          ),
                        ],
                      ],
                    ),
                  ),
                  Icon(Icons.chevron_right,
                      size: 22, color: Colors.grey.shade400),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}

/// 分组标题
///
/// 上边距 18、下边距 6：之前 14/8 会让标题贴着卡片，
/// 视觉上像卡片的一部分。加大上边距后分组层次更清晰。
class SectionTitle extends StatelessWidget {
  final String text;
  const SectionTitle(this.text, {super.key});

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.fromLTRB(8, 18, 8, 6),
      child: Text(
        text,
        style: TextStyle(
          fontSize: 13,
          color: Colors.grey.shade600,
        ),
      ),
    );
  }
}

/// 玻璃圆角容器，用来包一组设置项
class CardGroup extends StatelessWidget {
  final List<Widget> children;
  const CardGroup({super.key, required this.children});

  @override
  Widget build(BuildContext context) {
    // 与首页入口卡同一套 GlassSurface：
    // 半透明白 + 背景模糊 + 高光描边，圆角 14 与轻阴影沿用原参数。
    // 外层 RepaintBoundary 由 GlassSurface 提供，
    // 列表滚动时单卡重绘不牵连其它卡片。
    return GlassSurface(
      child: Column(children: children),
    );
  }
}

/// 组内分隔线（缩进避开左侧）
class ItemDivider extends StatelessWidget {
  const ItemDivider({super.key});

  @override
  Widget build(BuildContext context) {
    return Divider(
      height: 1,
      thickness: 0.5,
      indent: 16,
      endIndent: 16,
      color: Colors.grey.shade200,
    );
  }
}
