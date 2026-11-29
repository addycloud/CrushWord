# CrushWord 本地打包指南

## 环境依赖

- JDK 17（Temurin 已装，`java -version` 确认）
- Android SDK：`D:\DevTools\android-sdk`（`local.properties` 里 `sdk.dir` 指向它）
- Gradle 8.13（wrapper 自动下载，无需单独装）
- 真机或模拟器（minSdk 28 / Android 9+）

## 关键前提：本机代理是死端口

系统环境变量里 `HTTPS_PROXY=http://127.0.0.1:7890`，但 7890 没有进程监听（FlClash 核心空转时会复现）。**所有 Gradle / 下载命令必须先直连**：

```bash
unset HTTPS_PROXY HTTP_PROXY http_proxy https_proxy ALL_PROXY all_proxy
export NO_PROXY='*'
```

## Debug 包（侧载测试用）

```bash
cd D:/Project/CrushWord
./gradlew :app:assembleDebug
# 产物：app/build/outputs/apk/debug/crushword-app-debug.apk
adb install -r app/build/outputs/apk/debug/crushword-app-debug.apk
```

Debug 包 applicationId 带 `.debug` 后缀，可与正式版共存。

## Release 包（正式分发）

### 1. 生成签名密钥（一次性）

```bash
keytool -genkeypair -v -keystore crushword.jks \
  -keyalg RSA -keysize 2048 -validity 10000 -alias crushword
```

### 2. 配置签名（两种方式二选一）

**方式 A：本地文件**（不要提交到 git，已在 .gitignore）

在项目根目录建 `keystore.properties`：

```properties
storeFile=crushword.jks
storePassword=你的库密码
keyAlias=crushword
keyPassword=你的密钥密码
```

**方式 B：环境变量**（CI 用）

```bash
export CRUSHWORD_STORE_FILE=crushword.jks
export CRUSHWORD_STORE_PASSWORD=...
export CRUSHWORD_KEY_ALIAS=crushword
export CRUSHWORD_KEY_PASSWORD=...
```

### 3. 打包

```bash
./gradlew :app:assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk（已签名）
```

### 4. 手动 zipalign + apksigner（如需精细控制）

设计方案特别提醒：`apksigner --min-sdk-version 24` 不能省，否则 vivo/三星报 -103。

```bash
# 1. 对齐
zipalign -v -p 4 app-release-unsigned.apk app-aligned.apk

# 2. 签名
apksigner sign --ks crushword.jks --ks-key-alias crushword \
  --min-sdk-version 24 --out crushword-release.apk app-aligned.apk

# 3. 校验
apksigner verify --verbose crushword-release.apk
```

## 真机安装测试

```bash
adb devices                       # 确认设备已连接、已开 USB 调试
adb install -r crushword-release.apk
```

测试清单（来自设计方案的踩坑点）：
1. 不同 Launcher（系统桌面 / OriginOS / HyperOS）添加小组件，四 Pill 点击是否可靠
2. 字体缩放到 1.3× 时 Pill 文字是否换行/截断
3. 2×2 / 4×2 / 4×3 三种尺寸裁剪是否正确
4. 点「掌握」后 5 秒内「撤销」是否恢复进度且跳回原词
5. 复制/发音点击是否有黑色残影（透明页过渡动画是否关掉）
6. 连续快速点击是否卡住（Mutex 锁粒度、锁内不调 widget.update）

## 高频报错排查

| 报错 | 原因 | 解决 |
|---|---|---|
| `Directory does not exist` (sdk.dir) | local.properties 路径没写对 | 用 `sdk.dir=D:\\DevTools\\android-sdk`（properties 文件反斜杠要双写） |
| `No resources.properties file found` | `generateLocaleConfig=true` 但缺文件 | 建 `app/src/main/res/resources.properties` 写 `unqualifiedResLocale=en-US` |
| `cmdline-tools not found` | 未装 Android SDK Command-line Tools | SDK Manager 安装 |
| Gradle 卡在下载 | 走了死代理 7890 | 命令前 `unset HTTPS_PROXY HTTP_PROXY; export NO_PROXY='*'` |
| `CocoaPods not installed` | iOS 才需要，本项目是 Android | 忽略 |
| `Gradle build failed` 莫名失败 | 增量缓存脏 | `./gradlew clean` 后重编 |
| 签名 `keystore 密码错误` | 环境变量/文件密码不一致 | 核对 keystore.properties |
| 安装 `-103` | 未 zipalign 或签名 min-sdk 不对 | 按上面步骤 4 重签，加 `--min-sdk-version 24` |
| 中文字符串运行时崩 | `values` 与 `values-zh-rCN` 不同步 | 两个文件 key 完全一致，文件统一 LF |
| APK 体积翻倍 | 增量打包残留旧 apk | 删除旧 apk 再 assemble，`unzip -l` 核对条目 |

## 说明

- 正式发布版必须手动签名打包；词库是纯静态数据，可以走 CI 自动发布（`.github/workflows/build-decks.yml`）。
- 本指南只覆盖本地打包，不涉及应用商店上架与资质审核。
