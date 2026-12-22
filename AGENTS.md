# CrushWord — AI 工作流规则

本文件是给 AI 编码助手（WorkBuddy / Claude Code / Cursor / Codex 等）的项目约定。
**每次在此项目做任何改动前，先完整读本文件。** 违反下列铁律曾导致线上闪退或发布失败。

---

## 1. 项目定位

Android 桌面小组件刷单词 App。Kotlin + Jetpack Compose（Material3）+ 经典 RemoteViews 小组件 +
Room + DataStore + WorkManager + KSP。主页面共 11 个 Tab：
刷词 / 速览 / 造句 / 词库 / 已掌握 / 重点 / 陌生 / 默写 / 小组件 / 统计 / 设置。

设计方案见 `CrushWord-桌面小组件刷单词设计方案.md`，实际功能以代码与 README 为准。

---

## 2. 必须遵守的规则

### 2.1 版本规则（用户 2026-12-01 指定）
- **小更新**（修 bug、小优化、小调整）只升末位：`0.7.0 → 0.7.1`
- **大功能变更**升第二位：`0.7.0 → 0.8.0`，末位归零
- 版本号在 `app/build.gradle.kts` 的 `versionName` / `versionCode`（两者同步 +1）
- 用户说"不升版本"时，**绝不改** versionName/versionCode，直接覆盖同名 release 资产

### 2.2 功能变动后同步文档（强制）
- 任何功能增删/改语义 → 更新 `README.md`（技术栈、项目结构、落地进度）
- 涉及架构/规则变化 → 同步更新本 `AGENTS.md`
- 记录当天工作到 `.workbuddy/memory/YYYY-MM-DD.md`（append-only，不覆盖历史）

### 2.3 数据库迁移铁律（血泪教训）
- Room 当前版本见 `WordDatabase.kt`（v6）。**只增列/增表，绝不重建已有表**
- v4 曾因多建一个索引导致 schema 校验失败、启动闪退；新增表只 `CREATE TABLE IF NOT EXISTS`
- 新表的实体字段与 DDL 必须完全一致（含 NOT NULL / DEFAULT），否则 Room 校验崩溃
- 加列用 `ALTER TABLE ... ADD COLUMN ... NOT NULL DEFAULT 0`
- 迁移链必须连续（1→2→3→4→5→6），每步都注册进 `addMigrations(...)`

### 2.4 熟悉度语义（三按钮，内部 action key 不变）
- `down` = 没记住：`familiarity -1`（下限 -5）+ `missCount + 1`，累计 ≥3 进陌生词列表
- `right` = 熟悉+1：`familiarity +1`（上限 5）
- `up` = 已掌握：`status = MASTERED`，清零 `missCount`
- 内部 key 保持 `down/right/up`（旧 PendingIntent 与 review_log 统计口径依赖它）
- 熟悉度可能为负：所有 `"●".repeat(f)` 前必须 `.coerceIn(0, 5)`，否则崩溃

### 2.5 小组件（RemoteViews，不是 Glance）
- Glance 已弃用（曾空白）；速览的 StackView / RemoteViewsService 也已弃用（卡在"正在加载"）
- 打分组件是固定布局的 RemoteViews 三按钮；速览组件是固定格子的 RemoteViews
- 后台 Toast 被系统拦截，反馈文字写在组件内；复制/发音走前台透明 Activity 桥接
- 切词自动发音由设置开关控制（默认关）
- 刷新统一走 `CrushWordWidgetReceiver.refreshAll()` / `StackBrowseProvider.refreshAll()`

### 2.6 词库与镜像
- assets 下二进制资源**禁止 `.gz` 后缀**：aapt2 会解压并去掉后缀导致找不到文件、启动闪退。
  内置词库用 `.deck`
- 词库 wordId 优先用 JSONL 的 `id` 字段，缺失时回退 `w.lowercase()`；多语种带 `es:` 等前缀
- 进度按全局 wordId 存储，切词书不丢失；Gitee 不支持 `releases/latest/download` 别名，
  必须写固定 tag（`DeckDownloader.DECK_TAG`），重新生成词库时同步更新常量
- Gitee 创建 release 必须传 `target_commitish`；附件同名上传是追加不覆盖，需删 release 重建

### 2.7 UI 约定
- 深色主题；反馈/提示类元素做成覆盖层，不参与 Column 排布，避免显示/消失引起位移
- 页面内容多时必须 `verticalScroll`（设置页、统计页都曾因缺滚动显示不全）
- 涨=红/跌=绿不适用本项目；熟悉度色：掌握紫、熟悉绿、没记住红、未学习灰

---

## 3. 构建与发布

```bash
# 本机系统代理是死端口，所有联网命令必须直连
unset HTTPS_PROXY HTTP_PROXY; export NO_PROXY='*'

./gradlew :app:assembleRelease            # 正式包（有 keystore.properties 时自动签名）
./gradlew compileDebugKotlin              # 快速编译验证
```

- 签名校验：`apksigner verify --print-certs app/build/outputs/apk/release/crushword-app-release.apk`
- 代码推 GitHub（SSH：`git@github.com:addycloud/CrushWord.git`）与 Gitee（HTTPS + token）
- 发布资产：GitHub 删旧 asset 重传同名；Gitee 删 release 重建（无附件删除 API）
- 凭据位置：`~/.workbuddy/github-pat-full.txt`、`~/.workbuddy/gitee-token.txt`（不入库）

---

## 4. 统计与导出口径

- 今日打卡 = `review_log` 中今天零点了后的动作条数；连续天数从今天（或昨天）往前数
- 熟悉度档位（`FamiliarityBand`）：没记住 f<0 / 未学习 f=0 / 不熟 0<f≤1 / 熟悉 f≥2 / 已掌握 status=MASTERED
- 导出 txt：一行一个单词（仅 `w`），无释义，用 SAF `ACTION_CREATE_DOCUMENT` 写文件
