#!/system/bin/sh
# 编译 BattStat 18 个有效源文件（排除 3 个死代码）
# 用法: sh build.sh [输出目录]
set -e
D=$(cd "$(dirname "$0")" && pwd)
OUT=${1:-/tmp/battstat-classes}
TC=/data/data/app.operit.yang/files/workspaces/identities/identity-1795840495501-62eac769/kong项目/_toolchain
AJ=$TC/opt/android-sdk/platforms/android-36/android.jar
XP=/sdcard/Download/_xposed_lib/api-82.jar

[ -f "$XP" ] || { echo "缺少 Xposed API: $XP" >&2; exit 1; }
mkdir -p "$OUT"
cd "$D/module/src"
FILES=$(ls com/battstat/*.java | grep -vE 'MiuiRow|MiuiTheme|NativeSettingsActivity')
echo "编译 $(echo $FILES | wc -w) 个文件 → $OUT"
sh $TC/java17 javac -source 17 -target 17 -encoding UTF-8 -nowarn \
    -cp "$AJ:$XP" -d "$OUT" $FILES
echo "OK: $(find $OUT -name '*.class' | wc -l) 个 class"
