import 'package:flutter/material.dart';


/// 主题色，与 setting_card.dart 保持一致
const _kAccent = Color(0xFF3482FF);
const _kTitleColor = Color(0xFF1A1A1A);

/// 行内通用布局：左侧标题+说明，右侧控件
class _RowShell extends StatelessWidget {
  final String title;
  final String summary;
  final Widget? trailing;

  const _RowShell({
    required this.title,
    this.summary = '',
    this.trailing,
  });

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 12, 16, 12),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.center,
        children: [
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              mainAxisSize: MainAxisSize.min,
              children: [
                Text(
                  title,
                  style: const TextStyle(fontSize: 15, color: _kTitleColor),
                ),
                if (summary.isNotEmpty) ...[
                  const SizedBox(height: 3),
                  Text(
                    summary,
                    style: TextStyle(fontSize: 12, color: Colors.grey.shade600),
                  ),
                ],
              ],
            ),
          ),
          if (trailing != null) ...[
            const SizedBox(width: 12),
            trailing!,
          ],
        ],
      ),
    );
  }
}

/// 开关行
class SwitchRow extends StatelessWidget {
  final String title;
  final String summary;
  final bool value;
  final ValueChanged<bool>? onChanged;

  const SwitchRow({
    super.key,
    required this.title,
    this.summary = '',
    required this.value,
    this.onChanged,
  });

  @override
  Widget build(BuildContext context) {
    return _RowShell(
      title: title,
      summary: summary,
      trailing: Switch(
        value: value,
        activeThumbColor: _kAccent,
        onChanged: onChanged,
      ),
    );
  }
}

/// 滑块行：标题 / 当前值 / 滑块 三段
class SliderRow extends StatefulWidget {
  final String title;
  final String summary;
  final int value;
  final int min;
  final int max;
  final int step;
  final String unit;
  final ValueChanged<int>? onChanged;

  const SliderRow({
    super.key,
    required this.title,
    this.summary = '',
    required this.value,
    this.min = 0,
    this.max = 100,
    this.step = 1,
    this.unit = '',
    this.onChanged,
  });

  @override
  State<SliderRow> createState() => _SliderRowState();
}

class _SliderRowState extends State<SliderRow> {
  late double _v;

  @override
  void initState() {
    super.initState();
    _v = widget.value.toDouble();
  }

  @override
  void didUpdateWidget(covariant SliderRow old) {
    super.didUpdateWidget(old);
    // 外部值变化时同步（例如保存失败回滚）
    if (old.value != widget.value && widget.value.toDouble() != _v) {
      _v = widget.value.toDouble();
    }
  }

  @override
  Widget build(BuildContext context) {
    final divisions = widget.step > 0
        ? ((widget.max - widget.min) / widget.step).round()
        : null;
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 10, 16, 6),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(
                      widget.title,
                      style: const TextStyle(
                          fontSize: 15, color: _kTitleColor),
                    ),
                    if (widget.summary.isNotEmpty) ...[
                      const SizedBox(height: 3),
                      Text(
                        widget.summary,
                        style: TextStyle(
                            fontSize: 12, color: Colors.grey.shade600),
                      ),
                    ],
                  ],
                ),
              ),
              Text(
                '${_v.round()}${widget.unit}',
                style: const TextStyle(
                  fontSize: 14,
                  color: _kAccent,
                  fontFeatures: [FontFeature.tabularFigures()],
                ),
              ),
            ],
          ),
          Slider(
            value: _v.clamp(widget.min.toDouble(), widget.max.toDouble()),
            min: widget.min.toDouble(),
            max: widget.max.toDouble(),
            divisions: (divisions == null || divisions <= 0) ? null : divisions,
            activeColor: _kAccent,
            onChanged: (x) {
              setState(() => _v = x);
            },
            onChangeEnd: (x) {
              widget.onChanged?.call(x.round());
            },
          ),
        ],
      ),
    );
  }
}

/// 文本输入行：点击展开对话框编辑
class InputRow extends StatelessWidget {
  final String title;
  final String summary;
  final String value;
  final bool multiline;
  final ValueChanged<String>? onChanged;

  const InputRow({
    super.key,
    required this.title,
    this.summary = '',
    required this.value,
    this.multiline = false,
    this.onChanged,
  });

  Future<void> _edit(BuildContext context) async {
    final ctrl = TextEditingController(text: value);
    final result = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Text(title),
        content: SizedBox(
          width: double.maxFinite,
          child: TextField(
            controller: ctrl,
            maxLines: multiline ? 8 : 1,
            autofocus: true,
            decoration: InputDecoration(
              border: const OutlineInputBorder(),
              hintText: summary.isNotEmpty ? summary : null,
            ),
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: const Text('取消'),
          ),
          TextButton(
            onPressed: () => Navigator.pop(ctx, ctrl.text),
            child: const Text('确定'),
          ),
        ],
      ),
    );
    if (result != null && result != value) {
      onChanged?.call(result);
    }
  }

  @override
  Widget build(BuildContext context) {
    final shown = value.isEmpty ? '未设置' : value;
    final preview = multiline && shown.length > 40
        ? '${shown.substring(0, 40)}…'
        : shown;
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: () => _edit(context),
        child: _RowShell(
          title: title,
          summary: summary.isNotEmpty ? summary : preview,
          trailing: Icon(Icons.edit_outlined,
              size: 18, color: Colors.grey.shade400),
        ),
      ),
    );
  }
}

/// 单选行：点击弹出选项列表
class ChoiceRow extends StatelessWidget {
  final String title;
  final String summary;
  final List<Map<String, Object>> options;
  final Object? value;
  final ValueChanged<Object?>? onChanged;

  const ChoiceRow({
    super.key,
    required this.title,
    this.summary = '',
    required this.options,
    this.value,
    this.onChanged,
  });

  String get _currentLabel {
    for (final o in options) {
      if ('${o['value']}' == '$value') {
        return '${o['label'] ?? o['value']}';
      }
    }
    return value == null ? '未设置' : '$value';
  }

  Future<void> _pick(BuildContext context) async {
    final picked = await showModalBottomSheet<Object?>(
      context: context,
      // 选项可能多到超过半屏（12 个预设就是这样），
      // 必须允许弹层超过默认的 50% 高度，否则下半部分会被裁掉、点不到。
      isScrollControlled: true,
      builder: (ctx) => SafeArea(
        child: ConstrainedBox(
          constraints: BoxConstraints(
            maxHeight: MediaQuery.of(ctx).size.height * 0.75,
          ),
          child: ListView(
            shrinkWrap: true,
            children: [
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 16, 16, 8),
                child: Text(
                  title,
                  style: const TextStyle(
                      fontSize: 16, fontWeight: FontWeight.w500),
                ),
              ),
              for (final o in options)
                ListTile(
                  title: Text('${o['label'] ?? o['value']}'),
                  trailing: '${o['value']}' == '$value'
                      ? const Icon(Icons.check, color: _kAccent, size: 20)
                      : null,
                  onTap: () => Navigator.pop(ctx, o['value']),
                ),
            ],
          ),
        ),
      ),
    );
    if (picked != null) onChanged?.call(picked);
  }

  @override
  Widget build(BuildContext context) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: () => _pick(context),
        child: _RowShell(
          title: title,
          summary: summary,
          trailing: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              Text(
                _currentLabel,
                style: TextStyle(fontSize: 13, color: Colors.grey.shade600),
              ),
              const SizedBox(width: 4),
              Icon(Icons.chevron_right,
                  size: 20, color: Colors.grey.shade400),
            ],
          ),
        ),
      ),
    );
  }
}

/// 颜色行：点击弹出调色盘
class ColorRow extends StatelessWidget {
  final String title;
  final String summary;
  /// ARGB 整数，-1 表示未设置（跟随系统）
  final int value;
  final ValueChanged<int>? onChanged;

  const ColorRow({
    super.key,
    required this.title,
    this.summary = '',
    required this.value,
    this.onChanged,
  });

  static const _palette = <int>[
    0xFFFF0000, 0xFFFF8800, 0xFFFFD400, 0xFF00CC00,
    0xFF00CCCC, 0xFF3482FF, 0xFF9900CC, 0xFFFF88BB,
    0xFFFFFFFF, 0xFFCCCCCC, 0xFF888888, 0xFF000000,
  ];

  Future<void> _pick(BuildContext context) async {
    final picked = await showModalBottomSheet<int>(
      context: context,
      builder: (ctx) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.all(16),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(title,
                  style: const TextStyle(
                      fontSize: 16, fontWeight: FontWeight.w500)),
              if (summary.isNotEmpty) ...[
                const SizedBox(height: 4),
                Text(summary,
                    style: TextStyle(
                        fontSize: 12, color: Colors.grey.shade600)),
              ],
              const SizedBox(height: 16),
              Wrap(
                spacing: 12,
                runSpacing: 12,
                children: [
                  for (final c in _palette)
                    GestureDetector(
                      onTap: () => Navigator.pop(ctx, c),
                      child: Container(
                        width: 44,
                        height: 44,
                        decoration: BoxDecoration(
                          color: Color(c),
                          shape: BoxShape.circle,
                          border: Border.all(
                            color: c == value
                                ? _kAccent
                                : Colors.grey.shade300,
                            width: c == value ? 3 : 1,
                          ),
                        ),
                      ),
                    ),
                ],
              ),
              const SizedBox(height: 12),
              TextButton(
                onPressed: () => Navigator.pop(ctx, -1),
                child: const Text('跟随系统'),
              ),
            ],
          ),
        ),
      ),
    );
    if (picked != null) onChanged?.call(picked);
  }

  @override
  Widget build(BuildContext context) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: () => _pick(context),
        child: _RowShell(
          title: title,
          summary: summary,
          trailing: Container(
            width: 28,
            height: 28,
            decoration: BoxDecoration(
              color: value == -1 ? Colors.transparent : Color(value),
              borderRadius: BorderRadius.circular(8),
              border: Border.all(color: Colors.grey.shade300),
            ),
            child: value == -1
                ? Icon(Icons.block, size: 16, color: Colors.grey.shade400)
                : null,
          ),
        ),
      ),
    );
  }
}

/// 链接行：点击弹出说明正文
class LinkRow extends StatelessWidget {
  final String title;
  final String summary;
  final String body;

  const LinkRow({
    super.key,
    required this.title,
    this.summary = '',
    this.body = '',
  });

  Future<void> _show(BuildContext context) async {
    await showDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Text(title),
        content: body.isEmpty
            ? const Text('（无说明）')
            : SingleChildScrollView(
                child: Text(body, style: const TextStyle(fontSize: 14, height: 1.5)),
              ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: const Text('知道了'),
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: () => _show(context),
        child: _RowShell(
          title: title,
          summary: summary,
          trailing: Icon(Icons.info_outline,
              size: 18, color: Colors.grey.shade400),
        ),
      ),
    );
  }
}

/// 纯说明行：无可点控件
class NoteRow extends StatelessWidget {
  final String title;
  final String summary;

  const NoteRow({
    super.key,
    required this.title,
    this.summary = '',
  });

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 10, 16, 10),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(title,
              style: const TextStyle(fontSize: 13, color: _kTitleColor)),
          if (summary.isNotEmpty) ...[
            const SizedBox(height: 4),
            Text(summary,
                style: TextStyle(
                    fontSize: 12,
                    height: 1.5,
                    color: Colors.grey.shade600)),
          ],
        ],
      ),
    );
  }
}