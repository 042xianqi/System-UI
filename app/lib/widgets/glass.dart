import 'dart:ui' as ui;

import 'package:flutter/material.dart';

/// HyperOS 4 风格「玻璃」构件。
///
/// 叠加式改造的公共实现：布局尺寸、间距、字号、颜色语义全部沿用原组件，
/// 这里只提供两件事——
///   1. GlassSurface：把原来的「纯白卡片」换成「半透明白 + 背景模糊」玻璃面；
///   2. GlassBackground：给页面底色加极淡的层次，让模糊「有东西可糊」。
///
/// 玻璃参数（取值理由见交付报告）：
///   卡片：模糊 sigma 16，白底 alpha 0.66
///   弹层：模糊 sigma 20，白底 alpha 0.72（弹层下有遮罩压暗，白底需更实保可读性）
///   统一 1px 白色高光描边（alpha 0.55）模拟玻璃边缘反光
///   阴影沿用原卡片的极轻投影（黑 alpha 0.03 blur 6），保持「托起」感

/// 卡片玻璃：模糊半径
const double kGlassBlur = 16;

/// 底部弹层玻璃：模糊半径
const double kGlassSheetBlur = 20;

/// 卡片玻璃：白色底 alpha
const double kGlassTint = 0.66;

/// 底部弹层玻璃：白色底 alpha
const double kGlassSheetTint = 0.72;

/// 玻璃面：ClipRRect + BackdropFilter + 半透明白 + 高光描边。
///
/// 结构顺序是关键：BackdropFilter 必须在 ClipRRect 内，
/// 否则模糊会溢出卡片边界（卡片外一圈也跟着变糊）。
/// 外层 RepaintBoundary：列表滚动时把重绘限制在单卡范围内，
/// 避免一张卡变动导致整屏 BackdropFilter 重算。
class GlassSurface extends StatelessWidget {
  final Widget child;

  /// 圆角。卡片用 14（沿用原值），底部弹层用「仅顶部 16」。
  final BorderRadius borderRadius;

  /// 高斯模糊半径（sigma），12~20 区间内取值。
  final double blur;

  /// 半透明白底的 alpha。可读性优先：宁可玻璃感弱，不能让字发灰。
  final double tint;

  /// 是否保留原卡片的极轻阴影（弹层贴屏幕边缘不需要）。
  final bool shadow;

  /// 高光描边。卡片四边都有；弹层贴屏幕三边，只留顶边。
  final Border border;

  const GlassSurface({
    super.key,
    required this.child,
    this.borderRadius = const BorderRadius.all(Radius.circular(14)),
    this.blur = kGlassBlur,
    this.tint = kGlassTint,
    this.shadow = true,
    this.border = const Border.fromBorderSide(
      BorderSide(color: Color(0x8CFFFFFF), width: 1),
    ),
  });

  @override
  Widget build(BuildContext context) {
    return RepaintBoundary(
      child: Container(
        decoration: BoxDecoration(
          borderRadius: borderRadius,
          boxShadow: [
            if (shadow)
              BoxShadow(
                color: Colors.black.withValues(alpha: 0.03),
                blurRadius: 6,
                offset: const Offset(0, 1),
              ),
          ],
        ),
        child: ClipRRect(
          borderRadius: borderRadius,
          child: BackdropFilter(
            filter: ui.ImageFilter.blur(sigmaX: blur, sigmaY: blur),
            child: DecoratedBox(
              decoration: BoxDecoration(
                color: Colors.white.withValues(alpha: tint),
                borderRadius: borderRadius,
                // 高光描边画在 ClipRRect 内的最上层装饰里：
                // 画在外层会被半透明底盖住，画在内层才像玻璃边缘的反光。
                border: border,
              ),
              child: child,
            ),
          ),
        ),
      ),
    );
  }
}

/// 底部弹层玻璃面板：仅顶部圆角 + 仅顶边高光。
///
/// 配合 showModalBottomSheet(backgroundColor: Colors.transparent) 使用，
/// 弹层下的页面与遮罩会被一起模糊——玻璃压在变暗的内容上，
/// 所以白底用比卡片更高的 alpha（0.72）保证文字对比度。
class GlassSheet extends StatelessWidget {
  final Widget child;

  const GlassSheet({super.key, required this.child});

  @override
  Widget build(BuildContext context) {
    return GlassSurface(
      borderRadius: const BorderRadius.vertical(top: Radius.circular(16)),
      blur: kGlassSheetBlur,
      tint: kGlassSheetTint,
      shadow: false,
      border: const Border(
        top: BorderSide(color: Color(0x8CFFFFFF), width: 1),
      ),
      child: child,
    );
  }
}

/// 页面背景层：#F2F3F5 → #E8EDF5 对角渐变 + 两处大半径低透明度色斑。
///
/// 为什么需要：原页面底色是纯色 #F2F3F5，纯色再怎么模糊还是同一块颜色，
/// 玻璃效果完全看不出来。这里加「极淡」的层次纯粹作为模糊素材：
///   渐变与原底色同族（最浅端就是 #F2F3F5），只深一点点；
///   色斑透明度 0.05~0.06，远低于能影响文字对比度的程度。
/// 背景层固定不随列表滚动，卡片滚过色斑时玻璃的明暗变化才可见。
class GlassBackground extends StatelessWidget {
  final Widget child;

  const GlassBackground({super.key, required this.child});

  @override
  Widget build(BuildContext context) {
    return Stack(
      children: [
        const Positioned.fill(
          child: DecoratedBox(
            decoration: BoxDecoration(
              gradient: LinearGradient(
                begin: Alignment.topLeft,
                end: Alignment.bottomRight,
                colors: [Color(0xFFF2F3F5), Color(0xFFE8EDF5)],
              ),
            ),
          ),
        ),
        const Positioned(
          top: -140,
          right: -120,
          child: _BlurBlob(color: Color(0xFF3482FF), size: 320, alpha: 0.05),
        ),
        const Positioned(
          bottom: -160,
          left: -100,
          child: _BlurBlob(color: Color(0xFF7FA8E8), size: 360, alpha: 0.06),
        ),
        Positioned.fill(child: child),
      ],
    );
  }
}

/// 一个软色斑：径向渐变从低透明度到全透明，给玻璃提供明暗层次。
class _BlurBlob extends StatelessWidget {
  final Color color;
  final double size;
  final double alpha;

  const _BlurBlob({
    required this.color,
    required this.size,
    required this.alpha,
  });

  @override
  Widget build(BuildContext context) {
    return Container(
      width: size,
      height: size,
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        gradient: RadialGradient(
          colors: [
            color.withValues(alpha: alpha),
            color.withValues(alpha: 0),
          ],
        ),
      ),
    );
  }
}
