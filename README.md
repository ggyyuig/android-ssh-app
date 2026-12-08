# android-ssh-app

纯 Java 编写的 Android SSH 客户端。没有 Kotlin、没有 AndroidX、没有 Gradle——整个应用由 `app/` 下的 Java 源码和手写构建脚本直接编译成 APK。

目标是把服务器管理从「终端里敲命令」变成「看得懂的图形界面」：监控用磁贴、命令结果用图形化二级页、文件用 SFTP 管理器，同时保留一个随时可用的终端。

## 功能

- **服务器列表**：密码 / 私钥两种认证方式，首字头像、认证徽章、编辑与删除。
- **图形化命令中心**
  - 监控磁贴：内存、磁盘、负载、CPU、网络（↓ 下载 / ↑ 上传实时速度）、系统信息。
  - 磁贴可长按编辑、拖动排序、删除，也可新建内置监控或自定义命令监控。
  - 命令磁贴按「服务器概况 / 存储空间 / 运行状态 / 网络」分组，点击进入二级界面，结果以磁盘条、内存条、进程列表、端口列表等形式展示。
- **文件管理**：基于 SFTP，浏览目录、查看文本文件、上传、下载、重命名、删除、新建文件夹。
- **内嵌终端**：xterm.js 终端默认融合在命令中心底部的输出框里，可拖动调整高度；顶部「终端 / 图形化」按钮可切换到全屏终端，全屏时同样带 Esc / Tab / Ctrl / 方向键和命令输入栏。图形化 / 终端的最后选择会被记住。
- **亮色 / 暗色主题**：主页和终端共用同一份偏好，切换后保存；Android 12 及以上使用应用级夜间模式，状态栏、导航栏同步。
- **返回键分层**：弹层 → 命令结果 / 文件管理 → 全屏终端 → 退出会话，不会一按返回就直接掉回服务器列表。

## 技术栈

| 部分 | 方案 |
| --- | --- |
| 语言 | Java 8（纯 Java，无 Kotlin / 无 AndroidX） |
| 终端前端 | WebView + [xterm.js 5.5.0](https://xtermjs.org/) + addon-fit |
| SSH / SFTP | [JSch 0.2.20](https://github.com/mwiede/jsch)（mwiede 维护分支） |
| 加密 Provider | [BouncyCastle 1.70](https://www.bouncycastle.org/) |
| 构建 | aapt2 + javac + d8（失败时回退 r8）+ zipalign + apksigner |
| 版本 | minSdk 26（Android 8.0）/ targetSdk 34 |

## 目录结构

```
android-ssh-app/
├─ app/
│  ├─ AndroidManifest.xml
│  ├─ assets/            # terminal.html、xterm.js、xterm.css、addon-fit.js
│  ├─ res/               # 布局、颜色（含 values-night）、字符串、图标
│  └─ src/com/sshclient/app/
│     ├─ MainActivity.java        # 服务器列表
│     ├─ EditServerActivity.java  # 添加 / 编辑服务器
│     ├─ TerminalActivity.java    # WebView 容器与 JS Bridge
│     ├─ SshManager.java          # SSH / exec / SFTP
│     ├─ ServerStore.java         # 服务器配置持久化
│     ├─ ServerProfile.java
│     ├─ ThemeHelper.java         # 亮暗主题偏好
│     └─ App.java
├─ vendor/
│  ├─ xterm/              # xterm.js 资源
│  ├─ jsch-0.2.20.jar
│  └─ bcprov-jdk15on-1.70.jar
├─ build.sh               # 手动构建脚本（Windows Git Bash）
└─ BUILD_NOTES.md         # 更详细的构建说明
```

## 构建

构建脚本面向 **Windows Git Bash**，不依赖 Gradle / Android Studio。

1. 准备 JDK 17，放到项目根目录 `jdk/`（`jdk/bin/java.exe`、`javac.exe`、`keytool.exe`、`jar.exe`）。
2. 准备 Android SDK：
   - `sdk/build-tools/34.0.0/`（含 `aapt2.exe`、`zipalign.exe`、`lib/d8.jar`、`lib/apksigner.jar`）
   - `sdk/cmdline-tools/latest/lib/r8.jar`（build-tools 34.0.0 的 d8 处理 JSch 0.2.20 会失败，构建会自动回退到它）
   - `sdk/platforms/android-34/android.jar`
3. 确认 `vendor/xterm/`、`vendor/jsch-0.2.20.jar`、`vendor/bcprov-jdk15on-1.70.jar` 存在。
4. 执行：

```bash
bash build.sh
```

产物：`out/sshclient.apk`（使用项目内 `build/debug.keystore` 自动生成调试签名）。

`jdk/`、`sdk/`、`build/`、`out/` 都不纳入仓库。更细的依赖说明见 [BUILD_NOTES.md](BUILD_NOTES.md)。

## 使用

1. 安装 `out/sshclient.apk`。
2. 点「＋ 添加服务器」，填写地址、端口、用户名，选择密码或私钥认证。
3. 点击服务器卡片连接。
4. 命令中心底部就是当前 shell：在输入框输入命令回车即可执行；点上方命令卡片会打开图形化结果页。
5. 右上角「终端 / 图形化」切换全屏终端；顶部 ☀️ / 🌙 切换亮暗主题。

## 安全说明

- 应用只申请 `INTERNET` 权限。
- 服务器地址、用户名、密码 / 私钥文本保存在应用私有的 `SharedPreferences`（`servers.xml`）中，**未做额外加密**；请不要随意备份、分享该文件或包含服务器信息的截图。
- 本项目是 SSH 客户端，请只连接你有权限管理的服务器。

## 第三方组件

- xterm.js 5.5.0 — MIT License
- JSch 0.2.20 — BSD-style License
- BouncyCastle 1.70 — MIT-style License

各组件的完整说明见 [vendor/README.md](vendor/README.md)。

## 已知限制

- `build.sh` 目前只适配 Windows Git Bash。
- Android 12 以下没有应用级夜间模式 API，主页亮暗切换的完整效果需要 Android 12+；终端网页部分不受影响。
- 文件管理依赖服务器开启 SFTP 子系统。
- 监控数据每 15 秒采样一次，网络速度为两次采样的差值。
