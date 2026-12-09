# BUILD_NOTES —— android-ssh-app 手动构建说明

本文档对应项目根目录的 `build.sh`。脚本在 Git Bash（Windows）中把 `app/` 源码与 `vendor/` 依赖
直接构建成已签名的 APK `out/sshclient.apk`，不依赖 Gradle、Android Studio，也不修改系统 PATH
或环境变量。

- 脚本路径：`android-ssh-app/build.sh`
- 产物路径：`android-ssh-app/out/sshclient.apk`
- 目标平台：minSdk 26、targetSdk 34、versionCode 3、versionName V1.1.0
- 文件编码：UTF-8（无 BOM），LF 换行

## 1. 前置条件

脚本开头会逐个检查以下固定路径，缺失时打印具体缺项后 `exit 1`；`vendor/jsch-*.jar` 与
`vendor/bcprov-*.jar` 在步骤 2 动态匹配版本号，缺失时同样会退出：

| 路径 | 作用 |
|---|---|
| `jdk/bin/java.exe` | 运行 d8、apksigner |
| `jdk/bin/javac.exe` | 编译 Java 源码 |
| `jdk/bin/keytool.exe` | 生成调试签名密钥 |
| `jdk/bin/jar.exe` | 无 `zip` 时向 APK 写入 dex 的后备工具 |
| `sdk/build-tools/34.0.0/aapt2.exe` | 编译、链接 Android 资源 |
| `sdk/build-tools/34.0.0/zipalign.exe` | APK 4 字节对齐 |
| `sdk/build-tools/34.0.0/lib/d8.jar` | class → dex（首选） |
| `sdk/build-tools/34.0.0/lib/apksigner.jar` | APK 签名与验签 |
| `sdk/platforms/android-34/android.jar` | Android 引导类库 / 链接资源 |
| `app/AndroidManifest.xml`、`app/res/`、`app/src/` | 应用清单、资源、源码 |
| `vendor/xterm/xterm.js`、`xterm.css`、`addon-fit.js` | WebView 终端前端资源 |
| `vendor/jsch-*.jar` | SSH 库（动态匹配版本号） |
| `vendor/bcprov-*.jar` | BouncyCastle 加密 Provider（动态匹配） |

其他要求：

- 必须使用 Git Bash（依赖 `cygpath` 做 `/c/...` → `C:/...` 路径转换）。
- 必须能调用 `unzip`（Git Bash 自带）做产物检查。
- `zip` 不是必需：当前 Git Bash 默认没有 `zip.exe`，脚本会自动改用 JDK 的 `jar.exe`。
- build-tools 34.0.0 的 d8 处理 JSch 0.2.20 会抛 NPE，脚本会自动改用
  `sdk/cmdline-tools/latest/lib/r8.jar` 里的 D8，请确保该文件存在。
- 项目路径建议不含空格和中文；脚本本身已对路径加引号，但第三方工具对特殊路径兼容性不一。

## 2. 快速开始

```bash
# 任意目录执行（路径换成你的项目位置）
bash /path/to/android-ssh-app/build.sh

# 或进入项目目录
cd /path/to/android-ssh-app
bash build.sh
```

只做语法检查、不执行构建：

```bash
bash -n build.sh
```

重新构建：

- 每次构建都会清空 `build/gen`、`build/classes`、`build/dex` 以及 `build/res.zip`、
  `build/base.apk`、`build/aligned.apk`，保证不会带入过期产物。
- `build/debug.keystore` 会保留；删掉它相当于更换签名密钥（调试包可随意更换）。
- 想彻底重来：`rm -rf build out`，密钥会重新生成。

## 3. 脚本逐步说明

### 步骤 1：准备目录

`set -euo pipefail` 保证任何一步失败都会中止；`ROOT` 由脚本所在目录推导，因此从任何工作目录
调用都能找到 `jdk/`、`sdk/`、`vendor/`。创建：

- `build/gen`：放 aapt2 生成的 `R.java`
- `build/classes`：放 javac 生成的 `.class`
- `build/dex`：放 d8 生成的 `classes*.dex`
- `out`：放最终 APK

### 步骤 2：复制 xterm 资源，定位 jar

WebView 终端页面 `app/assets/terminal.html` 引用 `xterm.css`、`xterm.js`、`addon-fit.js`。
脚本把 `vendor/xterm/` 下的这三个文件复制到 `app/assets/`（每次覆盖），供 aapt2 打进 APK 的
`assets/` 目录。

同时用 `ls vendor/jsch-*.jar`、`ls vendor/bcprov-*.jar` 动态取得实际文件名，避免把版本号写死；
未找到时打印明确错误。

### 步骤 3：aapt2 compile

```bash
aapt2 compile --dir app/res -o build/res.zip
```

把 `app/res/` 下所有资源（layout、values、drawable、mipmap 等）编译成扁平化中间文件，
打包为 `build/res.zip`。这一步只编译单个资源，不做链接，因此还不能发现跨资源引用错误。

### 步骤 4：aapt2 link

```bash
aapt2 link -o build/base.apk -I sdk/platforms/android-34/android.jar \
  --manifest app/AndroidManifest.xml --auto-add-overlay build/res.zip \
  -A app/assets --java build/gen --min-sdk-version 26 --target-sdk-version 34 \
  --version-code 3 --version-name V1.1.0
```

说明：`build/res.zip` 作为位置参数传入（aapt2 link 的标准资源输入方式）；aapt2 的 `-R`
参数是 overlay 语义，不适合作为唯一的基础资源输入。`--auto-add-overlay` 允许以叠加方式
加入资源，单包构建下无副作用。

作用：

- 把编译后的资源与 `AndroidManifest.xml` 链接成二进制格式，生成 `resources.arsc`；
- 把 `app/assets/` 原样打进 APK 的 `assets/`；
- 在 `build/gen/` 生成 `R.java`（包名 `com.sshclient.app`），供 javac 使用；
- 清单已声明 minSdk/targetSdk 与版本号，命令行参数保持一致；最终产物以清单值为准；
- 输出不含 dex 的基础 APK：`build/base.apk`。

### 步骤 5：javac 编译 Java 源码

- 输入：`app/src/` 与 `build/gen/` 下所有 `.java`（用 `find ... -print0` 收集，路径经
  `cygpath -m` 转成 `C:/...` 形式传给 Windows 版 javac）。
- `-encoding UTF-8`：源码按 UTF-8 读取。
- `-source 8 -target 8`：生成 Java 8 字节码，兼顾旧工具链。
- `-bootclasspath sdk/platforms/android-34/android.jar`：用 Android 34 的 API 作为引导类库，
  避免误用桌面 JDK 的类。
- `-classpath "<jsch.jar>;<bcprov.jar>"`：Windows 下 classpath 用分号分隔。
- `-d build/classes`：输出 `.class`。

JDK 17 对 `-source 8` 会打印 "source value 8 is obsolete" 之类的 warning，这是预期现象，
不影响退出码，脚本不会将其视为错误。

### 步骤 6：d8 转换为 dex

```bash
java -cp sdk/build-tools/34.0.0/lib/d8.jar com.android.tools.r8.D8 \
  --min-api 26 --lib sdk/platforms/android-34/android.jar \
  --output build/dex <所有 .class> <jsch.jar> <bcprov.jar>
```

- `--min-api 26`：按 Android 8.0 做 API 兼容处理（脱糖等）。
- `--lib`：提供 android.jar，供 d8 解析 Android 类引用。
- 输出 `build/dex/classes.dex`。当前应用 + JSch + BouncyCastle 约 2.5 万个方法引用，
  单个 dex 足够；脚本也兼容 d8 生成 `classes2.dex` 等多 dex 的情况。

已知问题与自动回退（重要）：

- `sdk/build-tools/34.0.0/lib/d8.jar` 是 D8 8.2.2-dev，处理 `jsch-0.2.20.jar` 中
  `com/jcraft/jsch/Channel$1.class` 时会抛 `NullPointerException`（该类的 `MethodParameters`
  属性存在无名字参数 `<no name>`，属于旧版 D8 的缺陷）。
- `sdk/cmdline-tools/latest/lib/r8.jar` 内含 D8 8.2.33，已修复该问题。
- 因此脚本先按任务规定使用 `build-tools/34.0.0/lib/d8.jar`；一旦失败且 `r8.jar` 存在，
  会自动清空 `build/dex` 并用 `r8.jar` 中的 D8 重试，终端打印警告，首次失败日志保存在
  `build/d8.log`。
- 如果两个 D8 都失败，脚本 `exit 1`，需检查 `build/d8.log`。

### 步骤 7：把 dex 写入 APK 根目录

ART 只从 APK 根目录加载 `classes.dex`（不是 `assets/`）。脚本进入 `build/dex` 后执行：

```bash
zip -q ../base.apk classes.dex
```

- 若系统有 `zip.exe`：使用上述命令。
- 若没有 `zip.exe`（当前 Git Bash 就是这种情况）：改用
  `jar uf build/base.apk classes.dex`，把条目加到 APK 根，效果相同；`jar` 会保留原有条目的
  压缩方式与目录结构，不会额外添加 `META-INF/MANIFEST.MF`。
- 多 dex 时会把 `classes*.dex` 全部写入。写入后用 `unzip -l` 检查 `classes.dex` 确实存在。

### 步骤 8：zipalign

```bash
zipalign -f 4 build/base.apk build/aligned.apk
```

把 APK 内未压缩条目按 4 字节边界对齐（尤其 `resources.arsc`），便于系统 mmap 读取，也是
Android 11+ 对 targetSdk 30+ 应用的要求。`-f` 表示输出已存在时强制覆盖。

### 步骤 9：生成调试签名密钥

只有当 `build/debug.keystore` 不存在时才执行：

```bash
keytool -genkeypair -keystore build/debug.keystore \
  -storepass android -keypass android -alias androiddebugkey \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=Android Debug,O=Android,C=US"
```

这是 Android 调试包的通用默认口令，仅供本地测试；正式发布必须换成自己的 keystore。
JDK 17 默认生成 PKCS12 格式，`apksigner` 支持。

### 步骤 10：apksigner 签名

```bash
java -jar sdk/build-tools/34.0.0/lib/apksigner.jar sign \
  --ks build/debug.keystore --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias androiddebugkey \
  --out out/sshclient.apk build/aligned.apk
```

对已对齐的 APK 签名（默认按 minSdk 选择 v1/v2/v3 方案），输出最终产物
`out/sshclient.apk`。签名不会改变 dex 内容。

### 步骤 11：验签并打印产物

```bash
java -jar sdk/build-tools/34.0.0/lib/apksigner.jar verify --print-certs out/sshclient.apk
```

失败时脚本 `exit 1`；成功则打印证书信息，并用 `du -h` 输出 APK 大小。

## 4. 产物与中间文件

| 路径 | 说明 |
|---|---|
| `out/sshclient.apk` | **最终产物**：已对齐、已签名，可直接安装 |
| `build/gen/com/sshclient/app/R.java` | aapt2 生成的资源 ID 类 |
| `build/res.zip` | aapt2 compile 的扁平化资源包 |
| `build/base.apk` | aapt2 link 输出（资源 + 清单 + assets，未含 dex） |
| `build/classes/**/*.class` | javac 编译结果 |
| `build/dex/classes*.dex` | d8 输出的 dex |
| `build/aligned.apk` | zipalign 之后的未签名 APK |
| `build/debug.keystore` | 调试签名密钥（保留可保持签名一致） |
| `build/d8.log` | d8 输出日志（首次尝试失败时用于排查） |
| `app/assets/xterm.js` 等 | 构建时从 `vendor/xterm/` 复制而来，勿手改 |

## 5. 常见错误与排查

1. **脚本开头报“缺少 …”并退出**
   工具链或输入未就绪。对照第 1 节的检查清单；脚本使用绝对路径调用工具，
   不需要也不应该修改系统 PATH。

2. **`aapt2 compile` / `aapt2 link` 失败**
   常见为资源引用不存在、XML 语法错误、`@drawable/...` 或 `@color/...` 缺失。
   按 aapt2 报错中的文件与行号检查 `app/res/`；确认 `AndroidManifest.xml` 的 package
   与源码包名均为 `com.sshclient.app`。

3. **javac 报 `package android.app does not exist` 等**
   说明 `-bootclasspath` 没指到 `android.jar`，或路径被写成了 `/c/...` 形式导致 Windows
   版 javac 找不到。脚本已统一用 `cygpath -m` 转成 `C:/...`。

4. **javac 打印 `source value 8 is obsolete` / `target value 8 is obsolete`**
   预期 warning，不是错误，构建继续。

5. **javac 报找不到 `com.jcraft.jsch.*`**
   检查 `vendor/jsch-*.jar` 是否存在、classpath 是否用分号分隔（Windows 规则）。

6. **d8 报 `NullPointerException ... Channel$1.class`**
   build-tools 34.0.0 自带 D8 8.2.2-dev 处理 JSch 0.2.20 的已知缺陷；脚本会自动改用
   `sdk/cmdline-tools/latest/lib/r8.jar` 重试。若该文件不存在，请保留/安装 cmdline-tools，
   或换用更新版本的 build-tools。

7. **d8 报 `Missing class ...` / `Invalid output: ...`**
   `--lib` 缺 android.jar，或 `--output` 目录不存在。脚本会在步骤 1 创建 `build/dex`。

8. **写 dex 时提示 `zip: command not found`**
   当前 Git Bash 未安装 zip；脚本自动用 JDK 的 `jar.exe` 完成，属正常回退。

9. **`zipalign` 报 `Unable to open ... as zip file`**
   上一步没有成功把 `classes.dex` 写入 `build/base.apk`，回看步骤 6/7 的报错。

10. **keytool 报 `keystore password was incorrect` / `keystore was tampered with`**
    机器上已有口令不同的旧 `build/debug.keystore`。调试密钥无保留价值，删除后重跑：
    `rm -f build/debug.keystore`。

11. **apksigner 报 `Failed to load signer` / `No key with alias androiddebugkey`**
    同上，keystore 与口令/别名不匹配；删除 `build/debug.keystore` 重建。

12. **apksigner verify 报 `DOES NOT VERIFY`**
    APK 被改动过或签名步骤失败；`out/sshclient.apk` 应由步骤 10 重新生成，不要手动改包。

13. **控制台中文乱码（GBK 显示）**
    只是 Windows 控制台代码页问题；脚本与产物按 UTF-8 处理，不影响构建结果。

14. **`bash: $'\r': command not found`**
    脚本被改成 CRLF 换行。用编辑器改回 LF，或执行 `sed -i 's/\r$//' build.sh`。

## 6. 设计说明与注意事项

- 调试签名（口令 `android`）仅供测试安装；对外分发请替换 keystore，并妥善保管私钥。
- `app/assets/xterm*.js/css` 是构建时复制产物；需要升级前端库请改 `vendor/xterm/` 后重跑。
- `build/` 可随时删除；若想后续构建沿用同一签名，保留 `build/debug.keystore`。
- 版本号、minSdk/targetSdk 实际以 `app/AndroidManifest.xml` 为准；`build.sh` 的 aapt2 link
  参数需与清单保持一致（minSdk 26 也是 d8 `--min-api 26` 的依据）。
- 脚本只使用项目内 JDK 与 SDK，不依赖系统安装的 Java，也不修改 PATH/环境变量。
- 当前组合（应用 + JSch + BouncyCastle）生成单个 `classes.dex`；如未来依赖膨胀触发多 dex，
  脚本会把 `classes*.dex` 全部写入 APK 根目录。
- `bash -n build.sh` 语法检查通过。当前工作区的 `out/sshclient.apk` 已由构建流程生成，
  并通过 `apksigner verify --print-certs`（v2/v3 签名）与 `zipalign -c 4` 检查。
  构建后的自检命令：

```bash
unzip -l out/sshclient.apk | head
sdk/build-tools/34.0.0/aapt2.exe dump badging out/sshclient.apk
sdk/platform-tools/adb.exe install -r out/sshclient.apk   # 手机已开启 USB 调试时
```
