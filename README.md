# android-ssh-app

纯 Java 编写的 Android SSH 客户端。没有 Kotlin、没有 AndroidX、没有 Gradle——整个应用由 `app/` 下的 Java 源码和手写构建脚本直接编译成 APK。

当前版本：**V1.1.2**。本版更新和安装包见 [GitHub Releases](https://github.com/ggyyuig/android-ssh-app/releases/latest)，本次改动见 [CHANGELOG.md](CHANGELOG.md)，此前累计更新见 [UPDATE_REPORT_R10.md](UPDATE_REPORT_R10.md)。

目标是把服务器管理从「终端里敲命令」变成「看得懂的图形界面」：首页直接显示多台服务器状态，详情页用磁贴、图形化结果和 SFTP 管理器，同时保留随时可用的终端。

## 功能

- **首页实时监控列表**：打开应用后自动尝试连接已核对指纹、未暂停的服务器；每台连接成功后显示 CPU、内存和上下行速度。列表顶部下拉可一次刷新多台，没有新数据时不会把缓存标成实时数据。
- **图形化命令中心**
  - 监控磁贴：内存、磁盘、负载、CPU、网络（↓ 下载 / ↑ 上传实时速度）、系统信息。
  - 磁贴可长按编辑、拖动排序、删除，也可新建内置监控或自定义命令监控。
  - 命令磁贴按「服务器概况 / 存储空间 / 运行状态 / 网络」分组，点击进入二级界面，结果以磁盘条、内存条、进程列表、端口列表等形式展示。
- **可调工作区**：监控与常用命令之间的分隔线可拖动；空间不足时六个监控磁贴自动切换为两行三列，再变成可左右滑动的一行。每台服务器分别记忆页签、布局、分屏比例和小终端 / 命令区的开合状态。
- **文件管理**：基于 SFTP，浏览目录、查看文本文件、上传、下载、重命名、删除、新建文件夹。
- **监控 / 全屏终端 / 小终端**：小终端收起时显示大监控，展开后监控收进顶栏，为终端让出空间。快捷键单行横滑，保留 Esc、Tab、Ctrl、方向键、Ctrl+C、Ctrl+D 和回车；终端字体与字号可调。
- **后台会话**：按 Home 或锁屏时由前台服务继续托管连接；意外网络中断时有限重连，且不重发之前的输入；主动划掉应用会停止会话并结束重试。
- **亮色 / 暗色主题**：主页和终端共用同一份偏好，切换后保存；Android 12 及以上使用应用级夜间模式，状态栏、导航栏同步。
- **返回键分层**：监控和全屏终端返回服务器列表；文件管理、命令结果和弹层按层级返回，不会一按返回就直接掉回列表。

## 技术栈

| 部分 | 方案 |
| --- | --- |
| 语言 | Java 8（纯 Java，无 Kotlin / 无 AndroidX） |
| 终端前端 | WebView + [xterm.js 5.5.0](https://xtermjs.org/) + addon-fit |
| SSH / SFTP | [JSch 0.2.20](https://github.com/mwiede/jsch)（mwiede 维护分支） |
| 加密 Provider | [BouncyCastle 1.70](https://www.bouncycastle.org/) |
| 后台会话 | `TerminalService` 前台服务（specialUse） |
| 构建 | aapt2 + javac + d8（失败时回退 r8）+ zipalign + apksigner |
| 版本 | V1.1.2（versionCode 6），minSdk 26（Android 8.0）/ targetSdk 34 |

## 目录结构

```
android-ssh-app/
├─ app/
│  ├─ AndroidManifest.xml
│  ├─ assets/            # terminal.html、xterm.js、xterm.css、addon-fit.js
│  ├─ res/               # 布局、颜色（含 values-night）、字符串、图标
│  └─ src/com/sshclient/app/
│     ├─ MainActivity.java        # 首页实时监控与服务器列表
│     ├─ HomeMetrics.java         # 首页 CPU / 内存 / 网速采样
│     ├─ HomePullGesture.java     # 首页下拉刷新手势
│     ├─ EditServerActivity.java  # 添加 / 编辑服务器
│     ├─ TerminalActivity.java    # WebView 容器与 JS Bridge
│     ├─ TerminalService.java     # 前台服务与有限重连
│     ├─ SshManager.java          # SSH / exec / SFTP
│     ├─ ServerTrust.java         # 主机指纹核对
│     ├─ ServerStore.java         # 服务器配置持久化
│     ├─ ServerProfile.java
│     ├─ ThemeHelper.java         # 亮暗主题偏好
│     └─ App.java
├─ release/               # 发布用安装包与校验值
├─ vendor/
│  ├─ xterm/              # xterm.js 资源
│  ├─ jsch-0.2.20.jar
│  └─ bcprov-jdk15on-1.70.jar
├─ build.sh               # 手动构建脚本（Windows Git Bash）
├─ UPDATE_REPORT_R10.md   # 1.1.0 / R10 更新报告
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

1. 从 [GitHub Releases](https://github.com/ggyyuig/android-ssh-app/releases/latest) 下载安装包，或自行构建 `out/sshclient.apk`。
2. 点「＋ 添加服务器」，填写地址、端口、用户名，选择密码或私钥认证；首次连接需要核对主机指纹。
3. 回到首页，应用会自动尝试连接已核对指纹、未暂停的服务器；下拉可一次刷新多台。
4. 点击服务器卡片进入详情：监控磁贴、命令结果、SFTP 文件管理、小终端和全屏终端都在这里。
5. 拖动监控与常用命令之间的分隔线调整空间；右上角「终端 / 图形化」切换全屏终端，顶部 ☀️ / 🌙 切换亮暗主题。

## 安全说明

- 应用申请 `INTERNET`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE` 权限。前台服务只用于维持用户主动建立的 SSH 会话，不用于后台上传、推送或统计。
- 服务器地址、用户名、密码 / 私钥文本保存在应用私有的 `SharedPreferences`（`servers.xml`）中，**未做额外加密**；请不要随意备份、分享该文件或包含服务器信息的截图。
- 新服务器或主机指纹变更需要核对身份；不要忽略不明的指纹变更提示。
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
- 首页监控在连接成功和下拉刷新时采样，25 秒内视为新鲜；网络速度为两次采样的差值。长时间锁屏、换网或厂商省电策略下的稳定性仍需真机验证。
- 发布安装包使用调试签名；不同签名不能覆盖安装，卸载重装会清除应用内保存的服务器配置。
- R10 报告尚未验证真机同时刷新四台服务器，以及长时间锁屏 / 换网 / 厂商省电策略下的连接稳定性。
