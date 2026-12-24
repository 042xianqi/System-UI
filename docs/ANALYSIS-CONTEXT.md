# 反编译分析 — 共享上下文

> 这份文件给子代理读。第 0 节是必须知道的环境事实，第 1 节是已有产物，
> 第 2 节是怎么用插件，第 3 节是分析对象的背景。

---

## 0. 环境事实（都是实测出来的，不要重新踩）

### 0.1 三个终端，别搞混

| profileId | 发行版 | 有 node | 有 python3 | 说明 |
|---|---|---|---|---|
| `builtin_0`（默认） | **Alpine 3.23.8** | ✅ v24.22.3 | ✅ 3.12.16 | 跑插件验证台用这个 |
| `builtin_1` | Android shell | ❌ | ❌ | 真 root，`u:r:ksu:s0` |
| `rootfs_7b86…` | Ubuntu 24.04.1 | ❌ | ✅ 3.12.3 | 要 apt 才用 |

**要跑 node 就在默认终端（Alpine）。**

### 0.2 Java 必须经包装器

这套 JDK 是 glibc 构建，Android 的 bionic linker 拉不起来。所有 java 命令都走：

```
归档/工具链/ATK/bin/java.sh   ← 已封装 ld-linux + headless，直接当 java 用
归档/工具链/ATK/bin/jadx      ← jadx 1.5.7
归档/工具链/ATK/bin/apktool   ← apktool 2.9.3
归档/工具链/ATK/bin/dex2jar
```

用法：`sh 归档/工具链/ATK/bin/jadx --version` → `1.5.7`

### 0.3 BusyBox 的坑

`grep` 是 **BusyBox v1.37**，**不支持 `--include`**（报 `unrecognized option` 后直接退出，结果静默为空）。

要按后缀过滤，必须：

```sh
find <dir> -type f \( -name '*.java' -o -name '*.smali' \) -print0 | xargs -0 grep -H -nE '<pat>'
```

`-H` 必加（单文件时 grep 默认不打文件名）。
BusyBox 支持：`-E -o -c -l -h -n -r -i -F -q`。

`grep -c` 对未命中文件也会输出 `file:0`，过滤零命中用 `awk -F: '$NF+0 > 0'`，
不要用正则匹配 `:0$`（路径里可能带冒号）。

### 0.4 路径映射

- VFS 路径 `/operitapp/workspaces/状态栏功能` → 终端真实路径
  `/data/user/0/app.operit.yang/files/workspaces/identities/identity-1795840495501-62eac769/状态栏功能`
- 用 `/data/user/0/...` 而不是 `/data/data/...`，前者是后者的 bind，两个终端都能读。

---

## 1. 已有产物（不用重新反编译，直接用）

### 1.1 jadx 的 Java 输出（**看逻辑优先用这个**）

```
research/flux_dec/java/sources/
├── flux/decor/          131 个 java，业务代码全在这
│   ├── hook/            65 个（hook 逻辑主体）
│   └── ui/              设置界面
├── androidx/ net/bytebuddy/ com/google/ 等    三方库，忽略
```

共 3428 个 java 文件。**`flux/decor/` 才是目标**，其余是依赖库。

jadx 报了 65 处反编译错误，个别方法体会缺失（表现为 `// JADX WARN`），
遇到要看原始字节码就回退到 smali。

### 1.2 apktool 的 smali + 资源（**看资源键名、看被 jadx 漏掉的方法用这个**）

```
research/flux_dec/dec/
├── AndroidManifest.xml   文本格式，已解码
├── res/values*/strings.xml
├── smali/                主 dex
├── smali_classes2/       第二 dex（lsparanoid 在这）
└── apktool.yml
```

### 1.3 已有的分析文档（**先读，别重复劳动**）

- `docs/flux-decor-spec.md` — 功能规格（从 strings.xml 整理的，6 个时间子域）
- `docs/flux-time-presets.md` — 12 个时间预设的真实定义（已解密）
- `research/flux/` — module.prop / scope.list / java_init.list

**这些文档只有「有哪些功能」，没有「怎么实现的」。这正是本轮要补的。**

---

## 2. 怎么用插件跑检索

插件在 `plugins/reverse_toolkit/`，**已经能工作**。用 Node 验证台直接调：

```sh
cd /data/user/0/app.operit.yang/files/workspaces/identities/identity-1795840495501-62eac769/状态栏功能
node plugins/reverse_toolkit/verify/harness.js plugins/reverse_toolkit <工具名> '<JSON参数>'
```

（验证台会打桩 `Tools.System.terminal.hiddenExec` 等，跑的就是插件自己的代码路径。）

常用：

```sh
# 类清单
node plugins/reverse_toolkit/verify/harness.js plugins/reverse_toolkit classes \
  '{"dir":"research/flux_dec/java/sources","package_prefix":"flux.decor.hook","limit":80}'

# 检索（返回命中行 + 按次数排序的文件 + 命中的字符串字面量）
node plugins/reverse_toolkit/verify/harness.js plugins/reverse_toolkit search \
  '{"dir":"research/flux_dec/java/sources/flux","pattern":"Clock|Time|Format","limit":40}'

# 反查引用（某个类名/资源 ID 被谁用）
node plugins/reverse_toolkit/verify/harness.js plugins/reverse_toolkit find_ref \
  '{"dir":"research/flux_dec/java/sources/flux","needle":"MiuiClock","limit":20}'

# 调用关系（谁调用了它 / 它调用了谁）
node plugins/reverse_toolkit/verify/harness.js plugins/reverse_toolkit callers \
  '{"dir":"research/flux_dec/java/sources/flux","symbol":"updateClock","limit":20}'

# 解密 lsparanoid 字符串（纯 JS，不需要 python）
node plugins/reverse_toolkit/verify/harness.js plugins/reverse_toolkit deobf \
  '{"decoded_dir":"research/flux_dec/dec","target":"smali/flux/decor/hook/e2.smali","limit":50}'
```

### 2.1 关于字符串加密（**这条最关键，不知道会白干**）

Flux Decor 全部字符串被 **lsparanoid** 加密。所以在 jadx 输出里你会看到：

```java
Deobfuscator$Flux_Decor$app.getString(-6439827739158299247L)
```

**这些长整数就是解密 key。** 想还原成明文：

1. 从 java 里抄下那个 long（如 `-6439827739158299247L`），转成无符号十六进制
2. 调 `deobf` 的 `keys` 参数，或者直接给 `target` 让它扫

`deobf` 工具已经能正确解密（与 Python 版逐条一致，实测 12/12 成功）。
chunks 数组在 `smali_classes2/org/lsposed/lsparanoid/Deobfuscator$Flux_Decor$app.smali`。

**所以：看到 `getString(-1234L)` 就说明这里的信息必须解密才能读懂。
把关键的几处 key 解出来，比读混淆代码有效得多。**

### 2.2 已知类名映射（从已解密结果里得到）

| 类 | 实际职责 |
|---|---|
| `flux.decor.hook.MainHook` | 模块入口，`onPackageLoaded` 里按包名分派 |
| `flux.decor.hook.e2` | SystemUI 主控，负责 hook 安装 |
| `flux.decor.hook.j2` | 日志器 |

MainHook 的分派逻辑（已解密，原文）：

```java
if (pkg.equals(<本模块包名>))        → a(param)          // 模块自身探活
else if (pkg.equals("com.android.systemui"))  → e2.u(param)   // 主战场
else if (pkg.equals("miui.systemui.plugin"))  → e2.I(param)   // MIUI 插件进程
```

---

## 3. 分析对象背景

**Flux Decor 4.3.1**（`io.github.prinon001.fluxdecor`，versionCode 1117）

- 闭源商业 LSPosed 模块，17.3 MB，10878 个 smali
- 目标 ROM：HyperOS 4，scope 是 `com.android.systemui`
- 用 `io.github.libxposed.api` **API 101**（不是传统 XposedBridge）
- 入口 `flux.decor.hook.MainHook extends io.github.libxposed.api.XposedModule`
- 全部类名/字段名被 R8 混淆成 `a`~`y`、`a1`、`b2` 这种

### 3.1 本项目的对照物

我们在做的是 **开洋宝宝 / System-UI**（`src/com/battstat/`，源码已恢复，
和 Flux Decor 功能重叠：状态栏时钟、电池温度、双卡信号）。

**分析 Flux Decor 的目的：学它的做法，改进我们自己的实现。不是抄代码。**

### 3.2 版权红线（必须遵守）

Flux Decor 是有赞助体系的闭源商业软件。**只提取设计思路和实现方法，
不得把 smali/java 代码片段搬进本项目仓库。** 写文档时用自然语言描述机制，
可以引用类名和方法名，但不要贴大段代码。

---

## 4. 输出要求

- 写进 `docs/` 下，文件名自拟但要在开头注明作者与结论可信度
- 每条结论标**证据来源**（哪个文件的哪一行 / 哪次解密得到的字符串）
- 区分「已验证」和「推测」。推测必须写明依据和验证方法
- 不要贴超过 10 行的代码。机制用自然语言讲清楚
