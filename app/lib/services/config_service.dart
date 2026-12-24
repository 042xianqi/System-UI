import 'package:flutter/services.dart';

import '../models/menu_data.dart';

/// 与原生（Kotlin → Rust）通信。
///
/// 所有业务逻辑在 Rust，这里只做三件事：
///   1. 取菜单（含每个配置项的当前值）
///   2. 写单个配置
///   3. 取引擎状态
///
/// 不做本地缓存：缓存会让「改了没生效」查不出来。
/// 界面上的值一律来自 Rust 每次的返回。
class ConfigService {
  ConfigService._();
  static final ConfigService instance = ConfigService._();

  static const MethodChannel _ch = MethodChannel('com.battstat/config');

  /// 拉取完整菜单。
  ///
  /// 返回的 MenuData.error 非空时，界面必须显示错误而不是空列表，
  /// 否则「Rust 没接上」会被误认为「本来就没有配置项」。
  Future<MenuData> loadMenu() async {
    try {
      final json = await _ch.invokeMethod<String>('getMenuJson');
      return MenuData.parse(json);
    } on PlatformException catch (e) {
      return MenuData(pages: const [], error: '原生调用失败：${e.message}');
    } catch (e) {
      return MenuData(pages: const [], error: '原生调用异常：$e');
    }
  }

  /// 引擎状态，显示在首页底部。
  Future<String> engineInfo() async {
    try {
      final s = await _ch.invokeMethod<String>('getEngineInfo');
      return s ?? '';
    } catch (e) {
      return '原生模块未连接：$e';
    }
  }

  /// 诊断信息（引擎状态、日志路径、Rust 版本）。
  ///
  /// 出问题时把这段贴出来就能定位环境，不用再猜。
  Future<String> diagnostics() async {
    try {
      final s = await _ch.invokeMethod<String>('getDiagnostics');
      return s ?? '';
    } catch (e) {
      return '诊断不可用：$e';
    }
  }

  /// 写配置。
  ///
  /// 值统一转字符串传，由 Rust 按 key 定义的类型落盘。
  /// 返回 false 表示没写成功，界面应回滚显示值。
  Future<bool> set(String key, Object? value) async {
    try {
      final ok = await _ch.invokeMethod<bool>('setConfig', {
        'key': key,
        'value': ConfigItem.encode(value),
      });
      return ok ?? false;
    } catch (_) {
      return false;
    }
  }
}
