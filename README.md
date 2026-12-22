# CrushWord

Android 桌面小组件刷单词 App。在小组件上「一眼看词、一键打分」（没记住 / 熟悉+1 / 已掌握），点卡片进全屏页深刷。词库来自 ECDICT(MIT) 等多源，含 41 本词书（英语领域 / 多语种 / 日语），GitHub/Gitee 双镜像择优下载，内置 mini 词库离线兜底。App 内还含速览、默写测试、AI 造句诊断、按熟悉度导出等功能。

> 设计方案见 [CrushWord-桌面小组件刷单词设计方案.md](./CrushWord-桌面小组件刷单词设计方案.md)

## 技术栈

Kotlin + Jetpack Compose（Material3）+ 经典 RemoteViews（小组件，已弃用 Glance）+ Room + WorkManager + DataStore + KSP，JDK 17，minSdk 28 / targetSdk 36。

## 项目结构

```
app/src/main/java/com/crushword/
  CrushWordApp.kt              Application：单例初始化、TTS 预热、内置词库导入、每日 WorkManager
  MainActivity.kt              主页面：刷词/速览/造句/词库/已掌握/重点/陌生/默写/小组件/统计/设置
  data/
    Entities.kt                Room 表：词条/关联/进度/占位/流水/词书元数据/撤销快照/佳句
    WordDao.kt                 抽取查询（统一 SQL + 两级兜底）、进度读写、导出/打卡统计
    WordDatabase.kt            Room 数据库（v6，含 v1→v6 安全迁移）
    ProgressRepository.kt      三向打分、撤销、Mutex 事务、防撞词、自适应间隔（核心）
    Preferences.kt             DataStore：词库/镜像/模板/会话/目标/开关
    DeckRepository.kt          JSONL.GZ 解析导入
    DeckDownloader.kt          双镜像探测、劫持预检、sha256 校验
  widget/
    ScoreWidgetProvider.kt     打分小组件（RemoteViews 三按钮 + 切词自动发音）
    CrushWordWidgetReceiver.kt 小组件刷新入口
    browse/StackBrowseProvider.kt 速览小组件（只读网格）
    WidgetActionCallback.kt    复制/发音/标重点桥接
    WidgetUpdateWorker.kt      每日兜底刷新
  study/
    SpeakActivity.kt           前台透明页 TTS 朗读（多语言，单例预热 + 超时）
    CopyBridgeActivity.kt      前台透明页写剪贴板
  ui/
    study/StudyCardScreen.kt   首页刷词卡（三按钮 + 打卡进度）
    study/RecallScreen.kt      默写测试（主动回忆）
    sentence/SentenceScreen.kt AI 造句诊断 + 佳句本
    settings/StatsScreen.kt    统计 + 打卡 + 按熟悉度导出
    settings/Widget*Screen.kt  小组件管理 / 外观
tools/build_deck/              ECDICT 等多源 -> JSONL.GZ + manifest 处理流水线
decks/                         词库产物（gitignore，由 CI 生成）
app/src/main/assets/decks/     内置 mini 词库（mini.deck）
```

> ⚠️ 内置词库必须用 `.deck` 后缀而不是 `.jsonl.gz`：aapt2 打包 assets 时会自动解压 `.gz`
> 并去掉后缀，导致 `assets.open("decks/xxx.gz")` 找不到文件、启动即闪退。`make_deck.py`
> 已按此约定输出 `mini.deck`。

## 构建

```bash
# 本机系统代理 7890 是死端口，务必直连
unset HTTPS_PROXY HTTP_PROXY http_proxy https_proxy ALL_PROXY

./gradlew :app:assembleDebug
# 产物：app/build/outputs/apk/debug/crushword-app-debug.apk
adb install -r app/build/outputs/apk/debug/crushword-app-debug.apk
```

首次编译会下载 Gradle 8.13 与依赖，需要几分钟。

## 生成词库

```bash
# 1. 下载 ECDICT（约 40MB）
python tools/build_deck/fetch_sources.py

# 2. 生成各分册 + manifest + 内置 mini
python tools/build_deck/make_deck.py tools/build_deck/ecdict.csv

# 3. 把 decks/*.jsonl.gz 和 manifest.json 发布到两个 Release（见设计方案 9.4）
```

词库是纯静态数据，可用 CI 自动发布；App 安装包 release 仍手动签名。

### 已发布镜像（2026-11-29）

- 代码仓库：https://gitee.com/addycloud/CrushWord
- 词库仓库：https://gitee.com/addycloud/CrushWord-Decks
- 词库 Release（固定 tag `decks-20261129`）：含 6 本 ECDICT 词书 + manifest

⚠️ **Gitee 两个坑**（发布时踩过）：
1. 用 API 创建仓库即使传 `private=false`，默认仍是**私有** → 下载直链 403。
   必须再 `PATCH /api/v5/repos/{owner}/{repo}` 传 `private=false` 改公开，并回读确认。
2. Gitee **不支持** `releases/latest/download/manifest.json` 别名（404）。
   App 内已写死固定 tag 路径（`DeckDownloader.DECK_TAG`），重新生成词库时要同步更新该常量。

## 落地进度

- [x] MVP：RemoteViews 打分组件 + 复制/发音 + 内置 mini + 多尺寸裁剪 + 全局 wordId 进度表
- [x] V1：词库预处理脚本 + 双镜像下载 + 词库管理 + 已掌握恢复
- [x] V2：全屏刷词卡（变形词展示）、复习间隔可配置、保持性复测、统计图表、自定义 JSONL 导入
- [x] V2+：App 内小组件管理页（实例 / 分类 / 外观 / 刷新 / 删除）+ 设置页
- [x] V3：只读速览小组件（按不熟/未学习/待复习/已掌握分类）
- [x] v0.5：AI 造句诊断（DeepSeek，双协议 / 连通性测试 / Key 脱敏）
- [x] v0.6：41 本多语言词库（英语领域 / 25 语种 / 日语）+ 多语言 TTS + 切词自动发音
- [x] v0.7：三按钮打分（没记住 / 熟悉+1 / 已掌握）+ 负面点数 + 陌生词 + 速览勾选掌握
- [x] v0.8：今日打卡目标 + 连续天数、词库进度、默写测试（主动回忆）、佳句沉淀、自适应间隔、按熟悉度导出 txt

## AI 工作流约定

项目根目录的 [AGENTS.md](./AGENTS.md) 是给 AI 编码助手的规则文件：**功能变动后必须同步更新本 README 与 AGENTS.md 的落地进度**，并遵守版本规则、数据库迁移铁律、构建/发布要点。改动前请先读它。

## 许可

词库数据来自 [ECDICT (MIT)](https://github.com/skywind3000/ECDICT)，保留上游 LICENSE。详见 [tools/build_deck/LICENSES.md](./tools/build_deck/LICENSES.md)。
