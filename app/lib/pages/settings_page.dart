import 'package:flutter/material.dart';

import '../widgets/setting_card.dart';

/// 第 2 页「设置」：运行状态、存储权限、日志、关于。
///
/// 视觉与「功能」页保持一致：同一套 GlassSurface 玻璃卡、
/// 同一套 36×36 圆角图标块、同样的行高与字号。
///
/// 数据只来自已有接口：getEngineInfo / getDiagnostics，
/// 不编造配置路径之类的假信息。
class SettingsPage extends StatelessWidget {
  final String engineInfo;
  final String diagnostics;

  /// 点「所有文件访问权限」时触发授权页
  final Future<void> Function()? onRequestAllFiles;

  const SettingsPage({
    super.key,
    this.engineInfo = '',
    this.diagnostics = '',
    this.onRequestAllFiles,
  });

  @override
  Widget build(BuildContext context) {
    final uiLog = _pick(diagnostics, 'uiLog=');
    final rustLog = _pick(diagnostics, 'rustLog=');
    final rustVer = _pick(diagnostics, 'rustVer=');
    final prefs = _pick(diagnostics, 'prefs=');
    final shared = _pick(diagnostics, 'shared=') == 'true';
    final allFiles = _pick(diagnostics, 'allFiles=') == 'true';

    return ListView(
      // 与功能页一致的底部留白，给悬浮导航胶囊让位
      padding: const EdgeInsets.fromLTRB(12, 8, 12, 96),
      children: [
        const SectionTitle('运行状态'),
        EntryCard(
          icon: Icons.memory_rounded,
          title: '引擎',
          summary: engineInfo.isEmpty ? '未知' : engineInfo,
        ),
        EntryCard(
          icon: Icons.article_outlined,
          title: 'Rust 版本',
          summary: rustVer.isEmpty ? '未知' : rustVer,
        ),

        // 这两条是「改了设置不生效」的根因所在，必须显式暴露：
        //   shared  = 配置是否落在跨进程共享路径上
        //   allFiles= 前端是否拿到「所有文件访问权限」
        // 任一为 false，界面改的值就传不到状态栏。
        const SectionTitle('配置同步'),
        EntryCard(
          icon: shared ? Icons.check_circle_outline : Icons.error_outline,
          title: '配置路径',
          summary: prefs.isEmpty
              ? '未知'
              : '$prefs${shared ? '' : '（非共享，改设置不会生效）'}',
        ),
        EntryCard(
          icon: allFiles ? Icons.folder_shared_outlined : Icons.lock_outline,
          title: '所有文件访问权限',
          summary: allFiles
              ? '已授权，配置可写入共享路径'
              : '未授权，前端写不了共享路径，请点击授予',
          onTap: allFiles ? null : onRequestAllFiles,
        ),

        const SectionTitle('日志'),
        EntryCard(
          icon: Icons.folder_outlined,
          title: '状态栏日志',
          summary: rustLog.isEmpty ? '未知' : rustLog,
        ),
        EntryCard(
          icon: Icons.phone_android_rounded,
          title: '界面日志',
          summary: uiLog.isEmpty ? '未知' : uiLog,
        ),

        const SectionTitle('诊断'),
        CardGroup(
          children: [
            Padding(
              padding: const EdgeInsets.all(14),
              child: SelectableText(
                diagnostics.isEmpty ? '（无诊断信息）' : diagnostics,
                style: TextStyle(
                  fontSize: 11,
                  height: 1.6,
                  color: Colors.grey.shade600,
                  fontFamily: 'monospace',
                ),
              ),
            ),
          ],
        ),

        const SectionTitle('说明'),
        CardGroup(
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 14, 16, 14),
              child: Text(
                '状态栏功能需要 LSPosed 启用本模块，并在作用域里勾选'
                '「系统界面」。改完设置后状态栏即时生效。',
                style: TextStyle(
                  fontSize: 13,
                  height: 1.5,
                  color: Colors.grey.shade600,
                ),
              ),
            ),
          ],
        ),
      ],
    );
  }

  /// 从诊断文本里挑一行。取不到返回空串，由调用方显示「未知」。
  static String _pick(String text, String prefix) {
    for (final line in text.split('\n')) {
      if (line.startsWith(prefix)) {
        final v = line.substring(prefix.length).trim();
        return v.isEmpty ? '' : v;
      }
    }
    return '';
  }}
