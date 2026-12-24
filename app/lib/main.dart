import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'models/menu_data.dart';
import 'pages/home_page.dart';
import 'services/config_service.dart';

void main() {
  // 状态栏透明 + 深色图标，避免系统沿用默认的黑底白图标
  // （浅色主题下会出现「一条黑边」）
  SystemChrome.setSystemUIOverlayStyle(
    const SystemUiOverlayStyle(
      statusBarColor: Colors.transparent,
      statusBarIconBrightness: Brightness.dark,
      statusBarBrightness: Brightness.light,
      systemNavigationBarColor: Color(0xFFF2F3F5),
      systemNavigationBarIconBrightness: Brightness.dark,
    ),
  );
  SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
  runApp(const BattStatApp());
}

class BattStatApp extends StatelessWidget {
  const BattStatApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: '开洋宝宝',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(
        useMaterial3: true,
        colorScheme: ColorScheme.fromSeed(
          seedColor: const Color(0xFF3482FF),
          brightness: Brightness.light,
        ),
        scaffoldBackgroundColor: const Color(0xFFF2F3F5),
        appBarTheme: const AppBarTheme(
          backgroundColor: Color(0xFFF2F3F5),
          elevation: 0,
          centerTitle: true,
          // 关键：让 AppBar 自己管状态栏样式，
          // 否则 edgeToEdge 下顶栏会被系统画成黑底
          systemOverlayStyle: SystemUiOverlayStyle(
            statusBarColor: Colors.transparent,
            statusBarIconBrightness: Brightness.dark,
            statusBarBrightness: Brightness.light,
          ),
          titleTextStyle: TextStyle(
            color: Color(0xFF1A1A1A),
            fontSize: 19,
            fontWeight: FontWeight.w500,
          ),
        ),
      ),
      home: const RootPage(),
    );
  }
}

/// 根页面：从 Rust 取菜单后进首页。
///
/// 没有「本地兜底菜单」。原因：兜底会让「Rust 没接上」变成
/// 「界面正常但改配置没反应」，那种问题排查成本极高。
/// 现在失败就明确报错，一眼能看出是引擎问题。
class RootPage extends StatefulWidget {
  const RootPage({super.key});

  @override
  State<RootPage> createState() => _RootPageState();
}

class _RootPageState extends State<RootPage> {
  bool _loading = true;
  String _engineInfo = '';
  String _diagnostics = '';
  String? _error;
  List<MenuPage> _pages = const [];

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    final svc = ConfigService.instance;

    // 先菜单后引擎：三者都走同一个单线程 Rust worker，
    // 并发 await 不会有并行收益，串行写法更直白。
    final menu = await svc.loadMenu();
    final info = await svc.engineInfo();
    // 只有出错时才取诊断，正常路径不做多余调用
    final diag = menu.error != null ? await svc.diagnostics() : '';
    if (!mounted) return;

    setState(() {
      _loading = false;
      _pages = menu.pages;
      _error = menu.error;
      _engineInfo = info;
      _diagnostics = diag;
    });
  }

  @override
  Widget build(BuildContext context) {
    if (_loading) {
      return const Scaffold(
        body: Center(child: CircularProgressIndicator()),
      );
    }
    return HomePage(
      pages: _pages,
      engineInfo: _engineInfo,
      diagnostics: _diagnostics,
      error: _error,
    );
  }
}
