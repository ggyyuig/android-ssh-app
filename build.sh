#!/usr/bin/env bash
# ============================================================================
# android-ssh-app 构建脚本（Git Bash / Windows）
#
# 将 app/ 源码与 vendor/ 依赖构建成已签名的 APK：
#   out/sshclient.apk
#
# 用法（Git Bash）：
#   bash android-ssh-app/build.sh        # 可在任意目录执行
#   cd android-ssh-app && bash build.sh  # 或在项目目录内执行
#
# 依赖（由安装任务准备，脚本开头会检查）：
#   jdk/                        项目内 JDK 17（java/javac/keytool/jar）
#   sdk/build-tools/34.0.0/     aapt2.exe、zipalign.exe、lib/d8.jar、lib/apksigner.jar
#   sdk/platforms/android-34/   android.jar
#   vendor/xterm/               xterm.js、xterm.css、addon-fit.js
#   vendor/jsch-*.jar           JSch
#   vendor/bcprov-*.jar         BouncyCastle Provider
#
# 本脚本不修改系统 PATH，也不依赖 Gradle / Android Studio。
# ============================================================================

set -euo pipefail

# ---------- 基础路径与工具函数 ----------
# ROOT 用脚本所在目录推导，保证从任意工作目录调用都正确
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

JDK="$ROOT/jdk"
SDK="$ROOT/sdk"
BT="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"

# Git Bash 的 /c/... 路径转成 Windows 程序可识别的 C:/... 形式
win_path() { cygpath -m -- "$1"; }

info() { printf '[build] %s\n' "$*"; }
warn() { printf '[警告] %s\n' "$*" >&2; }
fail() { printf '[错误] %s\n' "$*" >&2; exit 1; }

# ---------- 前置检查：工具链与输入文件 ----------
MISSING=0
check_required() { # $1=说明，$2=路径
    if [ ! -e "$2" ]; then
        printf '[错误] 缺少%s：%s\n' "$1" "$2" >&2
        MISSING=1
    fi
}

check_required "项目 JDK（java）"    "$JDK/bin/java.exe"
check_required "项目 JDK（javac）"   "$JDK/bin/javac.exe"
check_required "项目 JDK（keytool）" "$JDK/bin/keytool.exe"
check_required "项目 JDK（jar）"     "$JDK/bin/jar.exe"
check_required "aapt2"               "$BT/aapt2.exe"
check_required "zipalign"            "$BT/zipalign.exe"
check_required "d8.jar"              "$BT/lib/d8.jar"
check_required "apksigner.jar"       "$BT/lib/apksigner.jar"
check_required "android.jar"         "$PLATFORM"
check_required "应用清单"            "$ROOT/app/AndroidManifest.xml"
check_required "资源目录 app/res"    "$ROOT/app/res"
check_required "源码目录 app/src"    "$ROOT/app/src"
check_required "xterm.js"            "$ROOT/vendor/xterm/xterm.js"
check_required "xterm.css"           "$ROOT/vendor/xterm/xterm.css"
check_required "addon-fit.js"        "$ROOT/vendor/xterm/addon-fit.js"

if [ "$MISSING" -ne 0 ]; then
    cat >&2 <<'EOF'

请先准备工具链与输入文件（build.sh 不负责下载安装）：
  jdk/                        JDK 17，含 bin/java.exe、javac.exe、keytool.exe、jar.exe
  sdk/build-tools/34.0.0/     含 aapt2.exe、zipalign.exe、lib/d8.jar、lib/apksigner.jar
  sdk/platforms/android-34/   含 android.jar
  app/                        AndroidManifest.xml、res/、src/
  vendor/xterm/               xterm.js、xterm.css、addon-fit.js
  vendor/jsch-*.jar           JSch
  vendor/bcprov-*.jar         BouncyCastle Provider
EOF
    exit 1
fi

JAVA="$JDK/bin/java.exe"
JAVAC="$JDK/bin/javac.exe"
KEYTOOL="$JDK/bin/keytool.exe"
JAR="$JDK/bin/jar.exe"
AAPT2="$BT/aapt2.exe"
ZIPALIGN="$BT/zipalign.exe"
PLATFORM_WIN="$(win_path "$PLATFORM")"
D8_JAR_WIN="$(win_path "$BT/lib/d8.jar")"
APKSIGNER_JAR_WIN="$(win_path "$BT/lib/apksigner.jar")"

info "项目根目录：$ROOT"

# ---------- 步骤 1：准备目录 ----------
info "步骤 1/11：准备 build/ 与 out/ 目录"
rm -rf build/gen build/classes build/dex
mkdir -p build/gen build/classes build/dex out
rm -f build/res.zip build/base.apk build/aligned.apk
# 说明：不删除 build/debug.keystore，保证多次构建签名一致

# ---------- 步骤 2：复制前端资源，定位依赖 jar ----------
info "步骤 2/11：复制 xterm 资源到 app/assets，并定位依赖 jar"
mkdir -p app/assets
cp -f vendor/xterm/xterm.js vendor/xterm/xterm.css vendor/xterm/addon-fit.js app/assets/ \
    || fail "复制 xterm 资源失败，请检查 vendor/xterm/"

# 用 ls 动态确定 jar 文件名，避免写死版本号
JSCH="$(ls vendor/jsch-*.jar 2>/dev/null | head -n 1 || true)"
[ -n "$JSCH" ] || fail "未找到 vendor/jsch-*.jar"
BC="$(ls vendor/bcprov-*.jar 2>/dev/null | head -n 1 || true)"
if [ -z "$BC" ]; then
    BC="$(ls vendor/bc*.jar 2>/dev/null | head -n 1 || true)"
fi
[ -n "$BC" ] || fail "未找到 vendor/bcprov-*.jar（BouncyCastle Provider）"

JSCH_WIN="$(win_path "$ROOT/$JSCH")"
BC_WIN="$(win_path "$ROOT/$BC")"
info "JSch：$JSCH"
info "BC：  $BC"

# ---------- 步骤 3：编译资源 ----------
info "步骤 3/11：aapt2 compile 编译资源"
"$AAPT2" compile --dir "$(win_path "$ROOT/app/res")" -o "$(win_path "$ROOT/build/res.zip")" \
    || fail "aapt2 compile 失败"

# ---------- 步骤 4：链接资源，生成基础 APK 与 R.java ----------
info "步骤 4/11：aapt2 link 生成基础 APK 与 R.java"
"$AAPT2" link \
    -o "$(win_path "$ROOT/build/base.apk")" \
    -I "$PLATFORM_WIN" \
    --manifest "$(win_path "$ROOT/app/AndroidManifest.xml")" \
    --auto-add-overlay \
    "$(win_path "$ROOT/build/res.zip")" \
    -A "$(win_path "$ROOT/app/assets")" \
    --java "$(win_path "$ROOT/build/gen")" \
    --min-sdk-version 26 \
    --target-sdk-version 34 \
    --version-code 3 \
    --version-name V1.1.0 \
    || fail "aapt2 link 失败"

# ---------- 步骤 5：编译 Java 源码 ----------
info "步骤 5/11：javac 编译 Java 源码（-source 8 的 warning 属正常现象，不影响构建）"
SOURCES=()
while IFS= read -r -d '' f; do
    SOURCES+=("$(win_path "$f")")
done < <(find "$ROOT/app/src" "$ROOT/build/gen" -type f -name '*.java' -print0)

[ "${#SOURCES[@]}" -gt 0 ] || fail "app/src 与 build/gen 下没有 .java 文件"

if ! "$JAVAC" \
        -encoding UTF-8 \
        -source 8 -target 8 \
        -bootclasspath "$PLATFORM_WIN" \
        -classpath "$JSCH_WIN;$BC_WIN" \
        -d "$(win_path "$ROOT/build/classes")" \
        "${SOURCES[@]}"; then
    fail "javac 编译失败（见上方错误信息）"
fi

# ---------- 步骤 6：转换为 dex ----------
info "步骤 6/11：d8 把 class 与依赖 jar 转成 dex"
CLASS_FILES=()
while IFS= read -r -d '' f; do
    CLASS_FILES+=("$(win_path "$f")")
done < <(find "$ROOT/build/classes" -type f -name '*.class' -print0)

[ "${#CLASS_FILES[@]}" -gt 0 ] || fail "build/classes 下没有 .class 文件，javac 可能未成功"

# $1 为 d8.jar 的 Windows 路径
run_d8() {
    "$JAVA" -cp "$1" com.android.tools.r8.D8 \
        --min-api 26 \
        --lib "$PLATFORM_WIN" \
        --output "$(win_path "$ROOT/build/dex")" \
        "${CLASS_FILES[@]}" "$JSCH_WIN" "$BC_WIN"
}

D8_LOG="$ROOT/build/d8.log"
if run_d8 "$D8_JAR_WIN" > "$D8_LOG" 2>&1; then
    info "d8：使用 sdk/build-tools/34.0.0/lib/d8.jar"
else
    # 已知问题：build-tools 34.0.0 的 d8 8.2.2-dev 处理 jsch-0.2.20 中
    # MethodParameters 参数名为空（<no name>）的类时会抛 NullPointerException。
    # cmdline-tools 自带的 r8.jar（D8 8.2.33）已修复，作为后备。
    R8_JAR="$SDK/cmdline-tools/latest/lib/r8.jar"
    if [ -f "$R8_JAR" ]; then
        warn "build-tools 34.0.0 的 d8 执行失败（对 JSch 0.2.20 的已知 NPE 缺陷）"
        warn "改用 $R8_JAR 中的 D8 重试；首次失败日志：build/d8.log"
        rm -rf build/dex
        mkdir -p build/dex
        run_d8 "$(win_path "$R8_JAR")" || fail "d8 转换 dex 失败（d8.jar 与 r8.jar 均未成功）"
        info "d8：使用 sdk/cmdline-tools/latest/lib/r8.jar"
    else
        fail "d8 转换 dex 失败，原因见 build/d8.log"
    fi
fi

# ---------- 步骤 7：把 dex 写入 APK 根目录 ----------
info "步骤 7/11：把 dex 写入 APK 根目录"
DEX_NAMES=()
while IFS= read -r -d '' d; do
    DEX_NAMES+=("$(basename "$d")")
done < <(find build/dex -maxdepth 1 -type f -name 'classes*.dex' -print0 | sort -z)

[ "${#DEX_NAMES[@]}" -gt 0 ] || fail "build/dex 下没有 classes*.dex，d8 可能未成功"

if command -v zip >/dev/null 2>&1; then
    ( cd build/dex && zip -q ../base.apk "${DEX_NAMES[@]}" ) || fail "zip 写入 dex 失败"
else
    # Git Bash 默认不自带 zip.exe；用项目 JDK 的 jar 工具更新 zip，效果相同
    warn "未找到 zip 命令，改用项目 JDK 自带的 jar.exe 更新 APK"
    ( cd build/dex && "$JAR" uf "$(win_path "$ROOT/build/base.apk")" "${DEX_NAMES[@]}" ) \
        || fail "jar 写入 dex 失败"
fi

if ! unzip -l build/base.apk | grep -q 'classes\.dex'; then
    fail "classes.dex 未出现在 build/base.apk 中"
fi

# ---------- 步骤 8：对齐 ----------
info "步骤 8/11：zipalign 4 字节对齐"
"$ZIPALIGN" -f 4 "$(win_path "$ROOT/build/base.apk")" "$(win_path "$ROOT/build/aligned.apk")" \
    || fail "zipalign 失败"

# ---------- 步骤 9：准备调试签名密钥 ----------
info "步骤 9/11：准备调试签名密钥"
if [ ! -f build/debug.keystore ]; then
    "$KEYTOOL" -genkeypair \
        -keystore "$(win_path "$ROOT/build/debug.keystore")" \
        -storepass android \
        -keypass android \
        -alias androiddebugkey \
        -keyalg RSA \
        -keysize 2048 \
        -validity 10000 \
        -dname "CN=Android Debug,O=Android,C=US" \
        || fail "keytool 生成调试密钥失败"
else
    info "build/debug.keystore 已存在，直接复用"
fi

# ---------- 步骤 10：签名 ----------
info "步骤 10/11：apksigner 签名生成 out/sshclient.apk"
"$JAVA" -jar "$APKSIGNER_JAR_WIN" sign \
    --ks "$(win_path "$ROOT/build/debug.keystore")" \
    --ks-pass pass:android \
    --key-pass pass:android \
    --ks-key-alias androiddebugkey \
    --out "$(win_path "$ROOT/out/sshclient.apk")" \
    "$(win_path "$ROOT/build/aligned.apk")" \
    || fail "apksigner 签名失败"

# ---------- 步骤 11：校验签名并打印产物 ----------
info "步骤 11/11：校验签名"
"$JAVA" -jar "$APKSIGNER_JAR_WIN" verify --print-certs "$(win_path "$ROOT/out/sshclient.apk")" \
    || fail "APK 签名校验失败"

SIZE="$(du -h out/sshclient.apk | cut -f 1)"
info "构建完成：$ROOT/out/sshclient.apk（$SIZE）"
