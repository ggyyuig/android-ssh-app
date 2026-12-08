# Vendor 依赖清单

本目录存放 android-ssh-app 的构建依赖，全部于 2026-12-08 下载。所有文件均通过来源 URL 直接获取，JAR 已与 Maven Central 发布的 SHA-1 校验值比对一致。

## 1. JSch（SSH 库）

- 文件：`jsch-0.2.20.jar`
- 来源 URL：https://repo1.maven.org/maven2/com/github/mwiede/jsch/0.2.20/jsch-0.2.20.jar
- 版本：**0.2.20**（首个地址即命中，无需回退）
- 字节数：544,895
- SHA-256：`81a062be1c5a2eb0487a1c7151ef57716f85ff0de68a0852a4441a54b644a41e`
- SHA-1（与 Maven Central 官方 .sha1 一致）：`2f2bff2fa80e34a2ffe03d2161bf3cb1f934f152`
- 校验：`unzip -l` 确认存在 `com/jcraft/jsch/JSch.class`（22174 字节，2024-09-17）。

## 2. BouncyCastle Provider（加密算法提供者）

- 文件：`bcprov-jdk15on-1.70.jar`
- 来源 URL：https://repo1.maven.org/maven2/org/bouncycastle/bcprov-jdk15on/1.70/bcprov-jdk15on-1.70.jar
- 版本：**1.70**
- 字节数：5,867,298
- SHA-256：`8f3c20e3e2d565d26f33e8d4857a37d0d7f8ac39b62a7026496fcab1bdac30d4`
- SHA-1（与 Maven Central 官方 .sha1 一致）：`4636a0d01f74acaf28082fb62b317f1080118371`
- 校验：`unzip -l` 共 4,322 个 `.class` 条目，含 `org/bouncycastle/jce/provider/BouncyCastleProvider.class`（位于 `META-INF/versions/9/` 多版本目录）。

## 3. xterm.js（终端前端）

### xterm 核心

- 原始包：`xterm.tgz`（582,820 字节，SHA-256 `bd954fa721872170188cc5d7e83e88db3c83c9a18a4e8d24c2783d26491f59d2`）
- 来源 URL：https://registry.npmjs.org/@xterm/xterm/-/xterm-5.5.0.tgz
- 版本：**5.5.0**（无回退）
- 解压目录：`xterm-tmp/`（package/ 下含 lib、css、src 等；`package.json` 的 version 字段已核对为 5.5.0）

| 文件 | 来源（tgz 内路径） | 字节数 | SHA-256 |
|---|---|---|---|
| `xterm/xterm.js` | `package/lib/xterm.js` | 289,441 | `1f991ac3b4b283ebf96e60ae23a00a52765dd3a2e46fa6fdda9f1aab032f7495` |
| `xterm/xterm.css` | `package/css/xterm.css` | 5,559 | `ba8e6985669488981ccf40c0cefe3aba80722cb6c92de7ad628b0bd717faf2b6` |

校验：`xterm.js` 前 200 字节为 `!function(e,t){if("object"==typeof exports...` — 标准 UMD JavaScript，符合预期。

### addon-fit 插件

- 原始包：`addon-fit.tgz`（4,300 字节，SHA-256 `917ac44972453d5eed52edc1e50260c76398ce48cf2290c2e60671102bba0b33`）
- 来源 URL：https://registry.npmjs.org/@xterm/addon-fit/-/addon-fit-0.10.0.tgz
- 版本：**0.10.0**（无回退；`package.json` 的 version 字段已核对为 0.10.0）
- 解压目录：`addon-fit-tmp/`

| 文件 | 来源（tgz 内路径） | 字节数 | SHA-256 |
|---|---|---|---|
| `xterm/addon-fit.js` | `package/lib/addon-fit.js` | 1,497 | `bdaefa370b1bfc42ee88d46fe6072400902a4d4b2d45cd93438dda9b23c97089` |

校验：前 200 字节同样为 UMD JavaScript（`!function(e,t){"object"==typeof exports...`）。

## 目录结构

```
vendor/
├── README.md                  # 本文件
├── jsch-0.2.20.jar            # JSch 0.2.20
├── bcprov-jdk15on-1.70.jar    # BouncyCastle 1.70
├── xterm.tgz                  # xterm 5.5.0 原始 npm 包
├── addon-fit.tgz              # addon-fit 0.10.0 原始 npm 包
├── xterm-tmp/                 # xterm.tgz 解压内容（package/…）
├── addon-fit-tmp/             # addon-fit.tgz 解压内容（package/…）
└── xterm/
    ├── xterm.js               # 由 xterm-tmp/package/lib/xterm.js 复制
    ├── xterm.css              # 由 xterm-tmp/package/css/xterm.css 复制
    └── addon-fit.js           # 由 addon-fit-tmp/package/lib/addon-fit.js 复制
```

## 备注

- 全部 5 个构建用文件的字节数与 SHA-256 已在上表记录；两个 JAR 另与 Maven Central 官方 SHA-1 交叉验证一致。
- npm 版本未做回退：xterm 5.5.0 与 addon-fit 0.10.0 均直接命中。
- `xterm-tmp/` 与 `addon-fit-tmp/` 为解压中间产物，可保留备查，也可在确认无误后删除。
