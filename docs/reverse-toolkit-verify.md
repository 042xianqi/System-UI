# reverse_toolkit 验证报告

验证时间：2026-11-29
验证方式：Node 验证台（`verify/harness.js`）直接调插件导出的函数，
把 `Tools.System.terminal.hiddenExec` 等宿主 API 打桩成真实 shell 执行。
**跑的是插件自己的代码路径，不是另写的脚本。**

---

## 一、11 个工具实测结果

| # | 工具 | 状态 | 实测命令 | 结果 |
|---|---|---|---|---|
| 1 | `check_env` | ✅ | `node verify/harness.js . check_env` | 8 项全 `[ok]`；jadx 1.5.7 / apktool 2.9.3 / JDK 17.0.21.1 |
| 2 | `decompile_java` | ✅ | 小包 `signed.apk` | 18 个 java，1977ms |
| 2b | `decompile_java`（大包） | ✅ | `Flux_Decor_OS4-4.3.1.apk.1`（17.3 MB） | **3428 个 java / 43.6 MB / 28s / 0 OOM**；jadx 报 65 处单类错误（不影响整体） |
| 3 | `decode` | ✅ | `signed.apk`，`no_res=true` | 52 个 smali，1072ms，897 KB |
| 4 | `dex2jar` | ✅ | `signed.apk` → `signed.jar` | **91 588 字节**，590ms |
| 5 | `classes` | ✅ | `flux.decor` 前缀，limit 15 | `java=3428 smali=0`；包分布前 25；`flux.decor.hook` 65 个 |
| 6 | `search` | ✅ | `clock\|time`，limit 8 | 命中行 + 按次数排序的文件（`q.java:133`、`ui/k.java:73`…） |
| 7 | `find_ref` | ✅ | `MiuiSeekBar` | 1 个文件 4 次命中 + 命中行样例 |
| 8 | `callers` | ✅ | `onCreate`，limit 6 | 定义处 6 条 + 调用者 5 条 + 文件列表 |
| 9 | `deobf` | ✅ | `e2.smali` 扫 28 key | **28/28 成功**；`a.java` 扫 155 key 也全成功 |
| 10 | `manifest` | ✅ | `_flux/decoded` | 包名/组件数/权限/xposed 三件套/入口 Activity |
| 11 | `config` | ✅ | 读 + 改 `jvm` | 读出 7 项；改后返回新值（验证台 IPC 是内存打桩，重启即失，属预期） |

**11 / 11 全部有实测结论。**

---

## 二、本轮修掉的 3 个 bug

### Bug 1：BusyBox 的 `grep` 不支持 `--include`（静默失败，最危险）

**现象**：`search`、`find_ref`、`callers` 三个工具返回空结果，但 `success=true`、`exitCode=0`
——**不报错，只给空**。

**根因**：宿主 android-shell 与 proot Alpine 里都是 **BusyBox v1.37** 的 `grep`，
它不认识 `--include`：

```
grep: unrecognized option: include=*.java
BusyBox v1.37.0 multi-call binary.
```

### 修法

新增 `grepPrefix(dir, exts)`，改为：

```sh
find <dir> -type f \( -name '*.java' -o -name '*.smali' \) -print0 \
  | xargs -0 grep -H ...
```

`-H` 必加：单文件时 grep 默认不打文件名。

### Bug 2：零命中过滤写错

**现象**：`search` 的「命中文件」小节把 `file:0`（零命中）也列出来了。

**根因**：原来是 `grep -v ":[0-9]*:0$"`，但 BusyBox 的 `grep -c` 对未命中文件
输出格式是 `path:0`，路径里可能带冒号，正则误匹配。

**修法**：改成 `awk -F: '$NF+0 > 0'`，取最后一列判断。

### Bug 3：`-Xmx` 被当成 apktool 子命令

**现象**：`decode` 打印 apktool 的 usage 后退出，`exit=5`。

**根因**：插件把 `cfg.jvm`（`-Xmx1200m`）作为位置参数传给包装脚本，
apktool 把它当子命令（`d`/`b`/`if`）解析。

**修法**：包装脚本识别 `-X*` 前缀单独取出：

```sh
JVM="-Xmx1200m"
case "$1" in
  -X*) JVM="$1"; shift ;;
esac
```

---

## 三、新发现并规避的一个 jadx 行为

**`--deobf` 会改包名。**

实测对 Flux Decor 开 `--deobf` 后：

```
flux/decor/ui   →  flux/decor/p008ui
d0              →  p026d0
y5              →  p184y5
```

它「猜」原名时给短标识符加了 `pNNN` 前缀，而引用方不一定同步改，
**跨文件引用对不上，检索准确率反而下降**。

**决策**：`decompile_java` 的 `deobf` 参数**默认改为 false**，
并在描述里写明原因。要解字符串加密请用 `deobf` 工具（lsparanoid 解密器），
那个是确定性的，不猜。

---

## 四、工具链最终形态

```
归档/工具链/ATK/
├── lib/
│   ├── jadx-all.jar      80 716 359 B   jadx 1.5.7
│   ├── apktool.jar       23 254 968 B   apktool 2.9.3
│   ├── dex-tools/        19.9 MB        dex2jar 2.4
│   ├── api-82.jar            25 478 B   Xposed API
│   └── deobf.py               8 334 B   lsparanoid 解密（Python 参考实现）
├── bin/
│   ├── java.sh           统一 JDK 启动器
│   ├── jadx              1.5.7
│   ├── apktool           2.9.3
│   ├── dex2jar           2.4
│   ├── d2j-smali / d2j-baksmali
└── out/                  默认产物目录
```

### 为什么必须包一层 `java.sh`

这套 JDK 是 glibc 构建，Android 的 bionic linker 拉不起来。必须：

```sh
exec <sysroot>/ld-linux-aarch64.so.1 \
     --library-path <jdk>/lib:<jdk>/lib/server:<sysroot>/lib \
     <jdk>/bin/java -Djava.awt.headless=true "$@"
```

`-Djava.awt.headless=true` 不能省：jadx 的 GUI 类会 static init 字体，
无字体环境直接抛 `IOException: Problem reading font data`。

---

## 五、已知限制（如实记录）

1. **`zipalign` 不可用**：`build-tools/36.0.0/zipalign` 是个 shell 包装
   `qemu-x86_64-static`，本机没有该二进制。本插件不依赖它（不做重建）。

2. **`aapt` / `aapt2` 不可用**：`aapt` 是 x86-64 ELF，
   `aapt2` 缺 `libaapt2.so.0`。所以本插件**不做 APK 回编译**，
   需要重建清单请用 `tools/axml.py`（已在真机验证）。

3. **`deobf` 依赖 apktool 的 smali 输出**：因为 lsparanoid 的 chunks 数组
   在 smali 里。只跑 `decompile_java` 拿不到 chunks，必须先 `decode`。

4. **`callers` 是静态文本匹配**：不是真正的调用图。它给的是
   「谁写了 `.方法名(`」，会包含 `super.xxx()`、以及同名但不同类的方法。
   用作线索可以，不能当精确调用关系。

5. **jadx 对 17.3 MB 的包报 65 处单类反编译错误**，
   对应的类会缺失或只有骨架。需要看那些类请回退到 smali。

---

## 六、复现全部验证的命令

```sh
cd /data/user/0/app.operit.yang/files/workspaces/identities/identity-1795840495501-62eac769/状态栏功能
H=plugins/reverse_toolkit/verify/harness.js
P=plugins/reverse_toolkit

node $H $P check_env
node $H $P classes      '{"dir":"research/flux_dec/java/sources","package_prefix":"flux.decor","limit":15}'
node $H $P search       '{"dir":"research/flux_dec/java/sources/flux","pattern":"clock|time","limit":8}'
node $H $P find_ref     '{"dir":"research/flux_dec/java/sources/flux","needle":"MiuiSeekBar","limit":6}'
node $H $P callers      '{"dir":"research/flux_dec/java/sources/flux","symbol":"onCreate","limit":6}'
node $H $P deobf        '{"decoded_dir":"research/flux_dec/dec","target":"smali/flux/decor/hook/e2.smali","limit":50}'
node $H $P manifest     '{"decoded_dir":"research/flux_dec/dec"}'
node $H $P dex2jar      '{"apk_path":"/sdcard/Download/_abtest/signed.apk","out_jar":"归档/工具链/ATK/out/signed.jar"}'
node $H $P config
```

大包反编译（约 30 秒）：

```sh
node $H $P decompile_java '{"apk_path":"归档/Download快照/QQ/Flux_Decor_OS4-4.3.1.apk.1","out_dir":"归档/工具链/ATK/out/flux_big"}'
```