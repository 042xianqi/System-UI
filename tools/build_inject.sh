#!/usr/bin/env bash
# 开洋宝宝 增量升级构建（保留手工 smali 改动）
#
# 用法：./build_inject.sh [versionCode] [versionName]
#
# 关键点（都是踩过坑之后固定下来的，别改）：
#   1. 底座用「当前已装的 1.6.2」——含 ClockPresets/FormatSpec/RichText 等新类
#   2. smali 树取 _build2/apktool_out（保留了手工注入的 sc.smali / o4.smali）
#   3. 打包用 python zipfile 原样写，**不要**自己算 extra 偏移；
#      4 字节对齐交给 zipalign 做（自己算的那版会 BAD - 8）
#   4. 顺序必须是 zipalign → apksigner（反过来签名会被 zipalign 丢掉）
#   5. dex 保持 DEFLATED（1.6.2/1.6.6 能跑的包就是这个状态）

set -eu

WS="/data/user/0/app.operit.yang/files/workspaces/identities/identity-1795840495501-62eac769/状态栏功能"
TC="/data/user/0/app.operit.yang/files/workspaces/identities/identity-1795840495501-62eac769/kong项目/_toolchain"
ATK="$WS/归档/工具链/ATK"
KS="$WS/keystore/debug.keystore"
JAVA="sh $TC/java17"
AJ="$TC/opt/android-sdk/platforms/android-36/android.jar"
D8JAR="$TC/opt/android-sdk/build-tools/36.0.0/lib/d8.jar"
XP="$WS/归档/上游资源/_xposed_lib/api-82.jar"
BT="$TC/opt/android-sdk/build-tools/36.0.0"

BASE_APK="$WS/_build2/out/开洋宝宝_1.6.2.apk"
VC="${1:-122}"
VN="${2:-1.7.2}"

B="$WS/_build3"
APK_OUT="$WS/产物/开洋宝宝_${VN}.apk"

say() { printf '\n== %s ==\n' "$*"; }
die() { echo "ERR: $*" >&2; exit 1; }

[ -f "$BASE_APK" ] || die "底座不存在"
[ -f "$WS/_build2/apktool_out/smali/sc.smali" ] || die "缺 sc.smali"
grep -q 'MenuInjector' "$WS/_build2/apktool_out/smali/sc.smali" || die "sc.smali 缺注入"
grep -q 'ConfigSink' "$WS/_build2/apktool_out/smali/rc.smali" || die "rc.smali 缺注入"

rm -rf "$B"
mkdir -p "$B/cls" "$B/dex" "$B/newout" "$(dirname "$APK_OUT")"

say "1/8 编译 Java"
$JAVA javac -nowarn -encoding UTF-8 -cp "$AJ:$XP" -d "$B/cls" \
  $(find "$WS/module/src" -name '*.java') 2>&1 | grep -v '^Note:' || true
[ -f "$B/cls/com/battstat/MenuInjector.class" ] || die "缺 MenuInjector.class"
[ -f "$B/cls/com/battstat/ConfigSink.class" ] || die "缺 ConfigSink.class"
echo "    $(find "$B/cls" -name '*.class' | wc -l) class"

say "2/8 d8 转新 dex"
$JAVA java -Xmx1024m -cp "$D8JAR" com.android.tools.r8.D8 --min-api 24 --lib "$AJ" \
  --output "$B/dex" $(find "$B/cls" -name '*.class') 2>&1 | tail -2 || true
[ -f "$B/dex/classes.dex" ] || die "d8 无产出"
echo "    $(stat -c %s "$B/dex/classes.dex") 字节"

say "3/8 复制 smali 树"
ROOT="$B/apktree/smali"
mkdir -p "$ROOT"
cp -a "$WS/_build2/apktool_out/smali/." "$ROOT/"
find "$ROOT" -name '*.smali.orig' -delete 2>/dev/null || true
echo "    $(find "$ROOT" -name '*.smali' | wc -l) 个 smali"

say "4/8 新 dex 转 smali，覆盖 com/battstat（保留 MainActivity）"
python3 - "$B/dex/classes.dex" "$B/tmp.apk" <<'PY'
import sys, zipfile
dex, apk = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, 'w') as z:
    z.write(dex, 'classes.dex')
PY
$JAVA java -jar "$ATK/lib/apktool.jar" d -f "$B/tmp.apk" -o "$B/newout" 2>&1 | tail -1

KEEP="$B/keep"
mkdir -p "$KEEP"
cp -a "$ROOT/com/battstat/battstat" "$KEEP/" 2>/dev/null || true
rm -rf "$ROOT/com/battstat"
mkdir -p "$ROOT/com"
cp -a "$B/newout/smali/com/battstat" "$ROOT/com/"
if [ -d "$KEEP/battstat" ]; then
  mkdir -p "$ROOT/com/battstat/battstat"
  cp -a "$KEEP/battstat/." "$ROOT/com/battstat/battstat/"
fi
for c in FormatSpec Colors Placeholders RichText Telemetry Lunar ClockPresets MenuInjector ConfigSink; do
  [ -f "$ROOT/com/battstat/$c.smali" ] || die "缺 $c.smali"
done
[ -f "$ROOT/com/battstat/battstat/MainActivity.smali" ] || die "缺 MainActivity"
grep -q 'MenuInjector' "$ROOT/sc.smali" || die "sc.smali 注入丢失"
grep -q 'ConfigSink' "$ROOT/rc.smali" || die "rc.smali 注入丢失"
echo "    共 $(find "$ROOT" -name '*.smali' | wc -l) 个 smali"

say "5/8 编出完整 dex"
chmod -R 777 "$ROOT"
$JAVA java -Xmx1500m -cp "$WS/tools/sb:$ATK/lib/apktool.jar" SB "$B/apktree" "$B/full.dex" 2>&1 | tail -2 || true
[ -f "$B/full.dex" ] || die "完整 dex 未生成"
echo "    $(stat -c %s "$B/full.dex") 字节"

say "6/8 准备 APK 内容"
MK="$B/mk"
mkdir -p "$MK"
cd "$MK"
unzip -o -q "$BASE_APK" -x 'META-INF/*.SF' 'META-INF/*.RSA' 'META-INF/*.MF'
cp -f "$B/full.dex" classes.dex
cd - >/dev/null
chmod -R 777 "$MK"

say "7/8 改版本号 + 打包 + zipalign + 签名"
python3 "$WS/tools/axml_version.py" "$MK/AndroidManifest.xml" "$VC" "$VN"

# extractNativeLibs 必须保持 false（与原版一致）。
#
# 曾经为了绕开「.so 页对齐」把它改成 true 并把 .so 压成 DEFLATED，
# 结果 LSPosed 完全加载不到模块：SystemUI 里 Hook 不生效，
# battstat_log.txt 都不生成。这条路走不通，已改回。
python3 "$WS/tools/axml_extract_libs.py" "$MK/AndroidManifest.xml" false \
  || die "设 extractNativeLibs=false 失败"

# 对齐：本机 zipalign 是 x86_64 二进制（proot 缺 qemu 跑不了），
# 所以对齐由 tools/apk_zip.py 自己完成。
# 注意 .so 必须 4096 页对齐（等价 zipalign -p），只做 4 字节对齐会导致
#   INSTALL_FAILED_INVALID_APK: Failed to extract native libraries, res=-2
python3 "$WS/tools/apk_zip.py" "$MK" "$B/aligned.apk" || die "打包/对齐失败"
python3 "$WS/tools/apk_zip.py" --check "$B/aligned.apk" || die "对齐校验失败"
rm -f "$APK_OUT"
# 签名：必须带 --alignment-preserved 与 --lib-page-alignment 4096。
#
# 本机 apksigner 默认会重排 zip 条目自己再做一遍对齐（默认 false），
# 它那套算法把我们已经算好的 4096 页对齐改成了 12 字节残差，
# 于是 extractNativeLibs=false 的 .so 装不上：
#   INSTALL_FAILED_INVALID_APK: Failed to extract native libraries, res=-2
# 加上这两个参数后它保留打包阶段的对齐，不再重排。
$JAVA java -jar "$BT/lib/apksigner.jar" sign --ks "$KS" --ks-pass pass:android \
  --ks-key-alias debug --key-pass pass:android \
  --alignment-preserved true --lib-page-alignment 4096 \
  --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true \
  --out "$APK_OUT" "$B/aligned.apk" 2>&1 | tail -2
[ -f "$APK_OUT" ] || die "签名失败"
python3 "$WS/tools/realign_arsc.py" --check-only "$APK_OUT" || die "签名后对齐丢失"

say "8/8 校验"
python3 "$WS/tools/realign_arsc.py" --check-only "$APK_OUT" || die "最终对齐校验失败"
$JAVA java -jar "$BT/lib/apksigner.jar" verify --print-certs "$APK_OUT" 2>&1 | grep -E 'SHA-256|DN'
echo
echo "====== 构建完成 ======"
echo "APK    : $APK_OUT"
echo "大小   : $(stat -c %s "$APK_OUT") 字节"
echo "sha256 : $(sha256sum "$APK_OUT" | cut -d' ' -f1)"