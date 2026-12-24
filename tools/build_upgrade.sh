#!/usr/bin/env bash
# 开洋宝宝 增量升级构建脚本
#
# 用法：
#   ./build_upgrade.sh [版本号] [版本名]
#   例：./build_upgrade.sh 102 1.6.2
#
# 做的事：
#   1. javac 编译 src/
#   2. d8 转新 dex
#   3. 用 apktool 反编译「原版 APK」拿完整 smali 树
#   4. 删掉旧 com/battstat（保留 com/battstat/battstat/MainActivity）
#   5. 新 dex 转 smali，覆盖进去
#   6. SmaliBuilder 编出完整 dex
#   7. 改清单版本号（二进制 AXML）
#   8. 打 APK（so/arsc STORED + 4 字节对齐，替代 zipalign）
#   9. 用固定 keystore 签名
#
# 产物：_build2/out/开洋宝宝_<版本名>.apk
#
# 为什么这么绕：本机没有 aapt2 / zipalign，且必须保留 Flutter 界面资源。
# 详见 进度.md 第十八节的 8 个坑。

set -eu

WS="/data/user/0/app.operit.yang/files/workspaces/identities/identity-1795840495501-62eac769/状态栏功能"
TC="/data/user/0/app.operit.yang/files/workspaces/identities/identity-1795840495501-62eac769/kong项目/_toolchain"
ATK="$WS/归档/工具链/ATK"
KS="$WS/keystore/debug.keystore"
BASE_APK="$WS/归档/旧版_com.kaiyang.ui_1.6.0.apk"
JAVA="sh $TC/java17"
AJ="$TC/opt/android-sdk/platforms/android-36/android.jar"
D8JAR="$TC/opt/android-sdk/build-tools/36.0.0/lib/d8.jar"
ASJAR="$TC/opt/android-sdk/build-tools/36.0.0/lib/apksigner.jar"
XP="$WS/归档/上游资源/_xposed_lib/api-82.jar"

VC="${1:-102}"
VN="${2:-1.6.2}"
PKG="com.kaiyang.ui"

B="$WS/_build2"
OUTDIR="$B/out"
rm -rf "$B"
mkdir -p "$B/cls" "$B/dex" "$B/newsmali" "$B/apktool_out" "$B/full" "$OUTDIR"

say() { printf '\n== %s ==\n' "$*"; }

say "1/9 编译 Java"
$JAVA javac -nowarn -encoding UTF-8 -cp "$AJ:$XP" -d "$B/cls" $(find "$WS/module/src" -name '*.java') 2>&1 | grep -v '^Note:' || true
NC=$(find "$B/cls" -name '*.class' | wc -l)
[ "$NC" -gt 0 ] || { echo "ERR: javac 无产出"; exit 1; }
echo "    $NC class"

say "2/9 d8 转新 dex"
$JAVA java -Xmx1024m -cp "$D8JAR" com.android.tools.r8.D8 --min-api 24 --lib "$AJ" \
  --output "$B/dex" $(find "$B/cls" -name '*.class') 2>&1 | tail -3 || true
[ -f "$B/dex/classes.dex" ] || { echo "ERR: d8 无产出"; exit 1; }
echo "    $(stat -c %s "$B/dex/classes.dex") 字节"

say "3/9 反编译原版 APK"
$JAVA java -jar "$ATK/lib/apktool.jar" d -f "$BASE_APK" -o "$B/apktool_out" 2>&1 | tail -2

say "4/9 换掉 com/battstat（保留 MainActivity）"
# MainActivity 在 com/battstat/battstat/ 下，是 Flutter 壳，dex 里没有源码，必须保留
if [ -f "$B/apktool_out/smali/com/battstat/battstat/MainActivity.smali" ]; then
  mkdir -p "$B/keep"
  cp -a "$B/apktool_out/smali/com/battstat/battstat" "$B/keep/"
fi
rm -rf "$B/apktool_out/smali/com/battstat"
mkdir -p "$B/apktool_out/smali/com"

say "5/9 新 dex 转 smali"
# 造一个最小 apk 只为让 apktool 反编译它
python3 - "$B/dex/classes.dex" "$B/tmp.apk" <<'PY'
import sys, zipfile
dex, apk = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, 'w') as z:
    z.write(dex, 'classes.dex')
PY
$JAVA java -jar "$ATK/lib/apktool.jar" d -f "$B/tmp.apk" -o "$B/newout" 2>&1 | tail -1
cp -a "$B/newout/smali/com/battstat" "$B/apktool_out/smali/com/"
# 补回 MainActivity
if [ -d "$B/keep/battstat" ]; then
  mkdir -p "$B/apktool_out/smali/com/battstat/battstat"
  cp -a "$B/keep/battstat/"* "$B/apktool_out/smali/com/battstat/battstat/"
fi
NS=$(find "$B/apktool_out" -name '*.smali' | wc -l)
echo "    共 $NS 个 smali"
for c in FormatSpec Colors Placeholders RichText Telemetry Lunar ClockPresets; do
  [ -f "$B/apktool_out/smali/com/battstat/$c.smali" ] || { echo "ERR: 缺 $c.smali"; exit 1; }
done
[ -f "$B/apktool_out/smali/com/battstat/battstat/MainActivity.smali" ] || { echo "ERR: 缺 MainActivity"; exit 1; }

say "6/9 编出完整 dex"
chmod -R 777 "$B/apktool_out"
$JAVA java -Xmx1500m -cp "$WS/tools/sb:$ATK/lib/apktool.jar" SB "$B/apktool_out" "$B/full/classes.dex" 2>&1 | grep -E '^ok$' || true
[ -f "$B/full/classes.dex" ] || { echo "ERR: 完整 dex 未生成"; exit 1; }
echo "    $(stat -c %s "$B/full/classes.dex") 字节"

say "7/9 准备 APK 内容"
# 解原包（去掉旧签名），换 dex
mkdir -p "$B/mk"
cd "$B/mk"
unzip -o -q "$BASE_APK" -x 'META-INF/*.SF' 'META-INF/*.RSA' 'META-INF/*.MF'
cp -f "$B/full/classes.dex" classes.dex
cd - >/dev/null
chmod -R 777 "$B/mk"

say "8/9 改版本号 + 打包"
python3 "$WS/tools/axml_version.py" "$B/mk/AndroidManifest.xml" "$VC" "$VN"
python3 "$WS/tools/apk_zip.py" "$B/mk" "$B/final.apk"

say "9/9 签名"
$JAVA java -jar "$ASJAR" sign --ks "$KS" --ks-pass pass:android \
  --ks-key-alias debug --key-pass pass:android \
  --out "$OUTDIR/开洋宝宝_${VN}.apk" "$B/final.apk" 2>&1 | head -3

APK="$OUTDIR/开洋宝宝_${VN}.apk"
[ -f "$APK" ] || { echo "ERR: 签名失败"; exit 1; }
echo
echo "====== 构建完成 ======"
echo "APK    : $APK"
echo "大小   : $(stat -c %s "$APK") 字节"
echo "sha256 : $(sha256sum "$APK" | cut -d' ' -f1)"
echo
echo "验签："
$JAVA java -jar "$ASJAR" verify --print-certs "$APK" 2>&1 | grep -E 'SHA-256|DN' | head -2
echo
echo "安装：pm install -r \"$APK\""
echo "（签名固定为 21b311cc，覆盖安装不会要求卸载）"