# CrushWord — Android 桌面小组件刷单词 App 设计方案

> 目标：在安卓桌面小组件上刷单词，支持四个方向的语义操作（左滑 -1 / 右滑 +1 / 上滑完全掌握 / 下滑完全陌生）、快速复制单词，词库来自开源项目并经处理后托管到 GitHub / Gitee，App 内可按用户网络环境自动择优下载与配置。
> 参考项目：`D:\Project\garpulse`（Kotlin + Jetpack Compose + Glance + WorkManager + DataStore，minSdk 28 / targetSdk 36，GitHub/Gitee 双镜像择优）。
> 文档日期：2026-11-29

---

## 1. 先说清楚一个硬约束

**安卓桌面小组件不能原生接收滑动手势。**

- 小组件由 Launcher 进程渲染，内容必须是 `RemoteViews`；系统不允许自定义 View 子类，也不允许把 `GestureDetector` 放进小组件里。
- 查过 Android 官方 API：`RemoteViews` 公开能力只有 `setOnClickPendingIntent` / `setOnClickResponse`（API 29）/ `setOnCheckedChangeResponse`（API 31）/ 触控笔手写委托（API 35）等，**没有 `setOnTouchPendingIntent` 这类公开的 MotionEvent 接口**。网上用自定义 framework 或反射 hook 做手势的做法需要改系统/-root，无法常规上架或分发。
- Jetpack Glance 是 `RemoteViews` 的封装，同样只有 `Modifier.clickable`（底层 `ActionCallback` + `PendingIntent`），没有 `pointerInput` / `draggable` / `detectSwipe` 这类真正的手势 API。

因此"在桌面小组件上左滑/右滑/上滑/下滑"只有通过下面几种路径实现，方案差异也主要在这里。复制按钮同样要注意：从 Android 10 起后台应用访问剪贴板受限，稳妥做法是把复制动作落到由小组件点击启动的前台 Activity 中执行；文本 Toast 在后台仍可用。

---

## 2. 统一的交互语义与复习模型

四种手势/方向动作在所有方案中保持同一套语义：

| 操作 | 语义 | 对熟悉度/状态的影响 | 复习队列行为 |
|---|---|---|---|
| 左滑 / 点左区 | 熟悉度 -1 | `familiarity = max(0, f-1)` | 间隔缩短，插队提前复习 |
| 右滑 / 点右区 | 熟悉度 +1 | `familiarity = min(5, f+1)` | 按新等级重排下次复习时间 |
| 上滑 / 点上区 | 完全掌握 | `status = MASTERED` | 移出日常复习队列（默认不再复习） |
| 下滑 / 点下区 | 完全陌生 | `f = 0, status = LEARNING` | 不插绝对队首；设 `cooldownUntil = now+3min`，冷却结束后按 dueAt 参与抽取 |
| 复制按钮 | 复制当前单词 | 不改状态 | 模板可配置：`{word}` / `{word}\n{ph}\n{def}` |
| 🔊 发音按钮 | 系统 TTS 朗读当前词 | 不改状态 | 前台透明页调用系统 TextToSpeech，播完即 finish |

推荐的简化复习模型（足够小组件场景，后续可换 FSRS）：

- 熟悉度 `f ∈ [0,5]`，对应间隔表：`0→10 分钟，1→1 天，2→3 天，3→7 天，4→15 天，5→30 天`。
- 状态：`LEARNING / REVIEW / MASTERED`。上滑置 `MASTERED` 后默认移出队列；**不是删除数据**，完整 `review_log` 仍在，设置里可从"已掌握"列表恢复。可在设置里打开"掌握后 30 天保持性复测"。
- **进度按全局 `wordId`（ECDICT `word.lowercase()`，仅大小写归一化，不做词缀还原）存储，`deckId` 只作词书筛选维度**：`word_progress` 主键为 `wordId`，词书与词条的关联放在 `deck_word(deckId, wordId)` 关联表。这样 CET4 → CET6/IELTS 切换时重合的上千个基础词不会退回 f=0。重新下载/升级词库用 upsert，不清空进度。
- **防队首死循环**：仅把 `dueAt = now+3min` 不够——如果其他词 dueAt 都是几天后，它仍然排在队首。抽取查询必须同时过滤 `cooldownUntil <= now` 与"最近 N 张已出现过的 wordId"（小环形缓冲，DataStore 或内存），保证连续标"完全陌生"时中间穿插 2–3 个其他词，形成间隔提取效应。
- **当次短期记忆队列（Session Queue）**：`f=0 → 10 分钟`是**跨会话**的默认间隔，对"解锁看一眼刷 3–5 词"的碎片场景偏长——用户刷完锁屏，几小时后再看，生词才刚进长期间隔。补充规则：某个 `f==0` 的词只要 `cooldownUntil` 已过、**且中间已出现过 ≥3 张其他卡片**，即使 `dueAt` 未到也允许在当前会话再次浮出（`recentIds` 环形缓冲取 N=4 正好实现"隔 3 张"）；直到用户给它点过一次 `+1` 升到 `f=1`，才真正进入"1 天后复习"的长间隔。会话边界定义为"30 分钟无点击或进程重启"，会话结束后回到标准间隔表。仍受两级兜底与防撞词约束，不会变成死循环。
- **统一成一条抽取查询，不要拼两套分支**：`WordProgress` 增字段 `lastSeenSessionAt`（每次展示/打分时更新），会话起点 `sessionStart` 存 DataStore。**关键点：`ORDER BY CASE` 之前必须先在 WHERE 里放宽 dueAt**，否则未到期错题根本进不了结果集，排序写得再对也无效：

  ```sql
  WHERE deckId = :deckId AND status != 'MASTERED'
    AND cooldownUntil <= :now
    AND wordId NOT IN (:recentIds)          -- 合并了所有活跃 widget 的 currentWordId
    AND (dueAt <= :now OR (familiarity = 0 AND lastSeenSessionAt >= :sessionStart))
  ORDER BY CASE
             WHEN familiarity = 0 AND lastSeenSessionAt >= :sessionStart THEN 0
             ELSE 1
           END ASC,
           dueAt ASC
  LIMIT 5..10
  ```

  `cooldownUntil` 与 `NOT IN` 已在 WHERE 里保证"冷却结束 + 隔 3 张"，不必在 CASE 里重复判断。方案 A 每次只取 1 条，错题不会连排；方案 C/E 批量取词时须给 priority=0 组设上限（每批 1–2 条），否则多个 f=0 词会挤掉全部新词。两级兜底仍保留：严格查询为空 → 去掉 `cooldownUntil`/`recentIds`/session 条件取 `dueAt` 最小的一批 → 仍为空走空状态 UI。
- **绝不白屏（两级兜底）**：严格查询可能返回 0 条（例如刚导入只刷了 2 个词，两个都在冷却期且都在 `recentIds`；或剩余词数 ≤ `recentIds` 长度）。① 新词导入时用 `INSERT OR IGNORE` 预置 `word_progress(dueAt = baseNow + 错峰, f = 0, status = LEARNING)`，已有进度不动，这样新词天然可查，不必在抽取时做 LEFT JOIN；② 严格查询为空时自动放宽 `cooldownUntil` 与 `recentIds`，取 `status != MASTERED` 中 `dueAt` 最小的一条；③ 连非掌握词都没有时显示"全部掌握 / 去下载词库"空状态，而不是空白卡片。
- **新词出场顺序按词频，不按字母序**：`make_deck.py` 先把词条按词频排名**升序**排序（ECDICT 的 `frq`/`bnc` 是排名值，**数值越小越常用**；缺失时取另一字段，两者都缺则排末尾）再赋递增 `i`。App 导入时以**本次导入统一的 `baseNow`** 计算 `dueAt = baseNow + i * stepMs`，`stepMs = min(100L, 30 分钟 / 词数)`——3677 词时约 6 分钟铺开，几十万词时也不会拖成一天。这样刚导入词书先出高频核心词，而不是从 abandon 开始。`INSERT OR IGNORE` 保证老词进度不被新基准时间覆盖。
- 多个桌面实例共用同一份进度，每个实例有自己的 `currentWordId`。**防撞词**：抽取时的排除集合 = `recentIds ∪ 所有活跃实例的 currentWordId`；活跃 ID 取 `AppWidgetManager.getAppWidgetIds()`，历史会话按 TTL（24h）清理，`onDeleted` 时删行，否则残留占位会永久屏蔽某些词。权威占位放 Room `widget_session(widgetId, wordId, updatedAt)`，Glance state 只是渲染镜像；`claimNextWord()` 必须在 Room 事务 + 应用内互斥锁里"先占位再返回"，否则两个实例并发算出的排除集合相同、仍会撞到同一个词。进程内单例 `Mutex` 够用（`WordActionCallback` 与 `WidgetUpdateWorker` 同进程）。**锁粒度铁律**：严格按"加锁 → 查库算新词 → 更新 `widget_session` → 释放锁 → 触发 Glance 刷新"执行，**绝不在 `Mutex.withLock` 内调用 `widget.update()`**——Glance `update()` 涉及跨进程 Binder IPC，耗时不可控，锁内调用会阻塞后续点击、表现为"点不动"。

---

## 3. 五套方案总览

| 方案 | 手势真实性 | 实现复杂度 | 机型兼容 | 桌面内动效 | 适合场景 |
|---|---|---|---|---|---|
| A. 纯 Glance 四 Pill 点击（伪滑动） | 低：点底部 Pill 模拟滑动 | 低 | 最好，所有 Launcher | 只能闪反馈文字 | 追求稳定、快速上线 |
| B. 透明手势桥接 Activity | 中：真手势，但发生在全屏透明浮层 | 中 | 较好，需处理过渡动画/OEM | 浮层内可做卡片动画 | 用户坚持"要真的滑"且接受浮层 |
| C. 小组件 + 全屏刷题 Activity（**推荐**） | 高：全屏页是真滑动；桌面提供方向快捷点按 | 中高 | 好 | 全屏页完整动画 | 产品体验完整、长期维护 |
| D. 系统级/Launcher 定制 | 高：真正的小组件手势 | 极高 | 极差，需 root/改 framework | 完整 | 仅定制 ROM/内部分发，不建议 |
| E. StackView 垂直叠卡（只读速览） | 中：上下滑是原生真手势，不写状态；左右状态由 A 承担 | 中高 | 好，但需传统 RemoteViewsService | 真 3D 叠卡 | 快速翻看"不熟/陌生"等分类，不计入进度 |

---

## 4. 方案 A：纯 Glance 四 Pill 点击（伪滑动）

### 4.1 桌面布局

```
┌──────────────────────────────┐
│  abandon  /əˈbændən/   [🔊][复制]│ ← 主卡片 clickable → StudyActivity
│  v. 放弃；抛弃                │
│  n. 放任；狂热                │
│  ●●●○○                      │
├──────────────────────────────┤
│ [↓ 陌生][← 生疏][→ 熟悉][↑ 掌握] │ ← 底部四个等宽 Pill，各 ≥48dp
└──────────────────────────────┘
```

**为什么改成底部 Pill 而非上下左右四区**：4×3 只有约 180dp 高，若把 ↑/↓ 各占一条通栏，中间主卡会被压成扁条，多词性释义或长词直接截断；而且"点中间进全屏"与紧邻的上下热区会互相误触。改成"中上部大面积主卡片 + 底部四个 Pill"后，文本区拿到最多高度，拇指点左右不会蹭到"掌握"，仍保留 ↑↓←→ 的方向心智。Pill 高度 ≥48dp、间距 ≥8dp，等宽排布；右上角 🔊/复制为小图标。

**Pill 文字换行风险必须显式处理**：240–300dp 宽度扣掉内边距和 3 个 8dp 间距后，单 Pill 仅约 50–65dp；中文"↓ 陌生"勉强够，英文标签或系统字体放大到 1.15× 就会折成两行甚至截断。实现时 Pill 内 `Text` 固定 `maxLines = 1`、`softWrap = false`、`overflow = TextOverflow.Ellipsis`，字号在 11–12.sp 之间按 `LocalSize` 自适应；英文 strings 用短标签 `↓ New / ← Hard / → Good / ↑ Done`（中文仍用"陌生/生疏/熟悉/掌握"），`values` 与 `values-zh-rCN` 两份同步。真机需在 1.3× 字体缩放下再验一遍。

箭头用 Unicode 文本 `↑ ↓ ← →`，不要直接引 material-icons（garpulse 踩过坑：`material-icons-core` 不含很多图标）。建议 `targetCellWidth=4 / targetCellHeight=3`，`minWidth≈240dp / minHeight≈168dp`，`resizeMode="horizontal|vertical"`，`updatePeriodMillis=0`，用 WorkManager 做定时刷新。用 `LocalSize` 做字号自适应（参考 garpulse 的 `WidgetLayoutPlanner`），保证 2×3 到 4×5 都能读。

### 4.2 实现要点

- 复用 garpulse 的 `ConfigurableWidget` 骨架：`provideGlance()` → `refreshData()` → `provideContent { GlanceTheme { ... } }`。
- 底部四个 Pill 各自 `.clickable(actionRunCallback<WordActionCallback>(actionParametersOf(KEY_ACTION to "left")))`；`ActionCallback.onAction()` 在协程里做 Room 写入，然后 `updateAppWidgetState()` + `widget.update()`。
- 方向参数只传动作字符串，不把当前单词写死进 PendingIntent；当前卡片从 Glance state / Room 读取，避免旧 Intent 打到新单词上。
- 反馈：写入 `FEEDBACK` 状态键显示"已 -1 / 已 +1 / 已掌握 / 已重置"短暂文字，或 `Toast.makeText(...).show()`（文本 Toast 后台可用，自定义视图 Toast 在 Android 11+ 会被屏蔽）。
- **10 秒缓存只能缓存静态数据**：garpulse 的 `REUSE_DATA_MS = 10_000L` 是为每分钟刷新的监控数据设计的，刷词组件不能照抄到 DataRepo 层。`manifest`、`deck 元数据`、`设置项`可缓存 10s（避免 `provideGlance` 重跑时反复 IO）；但 `currentWordId`、`lastActionSnapshot`、`WordProgress`、`recentIds` **必须每次实时读 Room / Glance State，绝不走时间缓存**，否则点完"熟悉 →"后 `provideGlance()` 重跑读到 10 秒内的旧快照，表现为"点击后单词没切走"。"第一次点击没反应"应通过动作幂等 + 写库后立即 `update()` 解决，不是靠缓存整个数据层。
- **刷新时机**：所有状态变更都在 `ActionCallback` 协程内同步写库并立即 `CrushWordWidget().update()`，日常点按完全不依赖后台调度。OriginOS / HyperOS 会把非白名单应用的 WorkManager 周期任务延迟合并，所以 `WidgetUpdateWorker` 只做**跨天状态重置与队列清理兜底**，每天一次即可；不要为了刷新去折腾保活或常驻服务。

```kotlin
// 关键骨架（示意）
object WordActionCallback : ActionCallback {
    val KEY_ACTION = ActionParameters.Key<String>("action")
    override suspend fun onAction(context: Context, glanceId: GlanceId, p: ActionParameters) {
        when (p[KEY_ACTION]) {
            "left"  -> ProgressRepo.step(context, glanceId, -1)
            "right" -> ProgressRepo.step(context, glanceId, +1)
            "up"    -> ProgressRepo.markMastered(context, glanceId)
            "down"  -> ProgressRepo.markUnknown(context, glanceId)
            "copy"  -> CopyBridgeActivity.start(context, glanceId) // 前台复制
        }
        CrushWordWidget().update(context, glanceId)
    }
}
```

### 4.3 优缺点

- 优点：最稳；所有 Launcher 都支持；不需要启动 Activity；开发量最小；电量友好。
- 缺点：不是真滑动，用户要"点方向"；小组件面积有限，长释义要截断或跳转查看；反馈只能靠文字/颜色闪一下。
- 结论：作为 **MVP 和保底交互**，与方案 C 共存最划算。

### 4.4 防误触、多尺寸与 TTS（方案 A 细节打磨）

**误触防线（尤其"↑ 掌握"）**：改为底部 Pill 后，中间主卡片与四个动作已物理分离，但四个按钮彼此仍紧邻，"掌握 = 出队"代价最高。三层防护：

1. **撤销优先（推荐）**：点 ↑ 先写库，同时在该 widget 的 Glance state 写 `lastActionSnapshot(wordId, prevF, prevStatus, prevDueAt, prevCooldownUntil, at)`，widget 顶部/原位出现 [撤销]，保留 **5 秒**（3 秒偏短，Glance 刷新与点击本身有延迟）；点撤销在 Room 事务里回滚并清快照。快照按 widgetId 隔离，下一次状态动作覆盖它；渲染时按 `at` 判断过期，避免 WorkManager 刷新提前抹掉按钮。±1 / 陌生也统一写快照，成本很低。
   - **撤销必须同步队列视图，否则看起来像没生效**：动作提交后当前卡通常已切到 Word B。撤销时除了恢复 Word A 的 `WordProgress`，还要把**该 widget 实例** Glance state 的 `currentWordId` 强制指回 Word A，`widget_session` 里的占位同步改回 Word A，并把 Word A 从 `recentIds` 环形缓冲中移除（否则刚恢复的词又被过滤掉）。撤销、进度回滚、session 与 currentWordId 回指放在同一事务/同一 `ActionCallback` 里完成，最后刷新该实例。其他已放置的小组件只刷新数据、不强制跳卡，避免互相打断。
2. **二阶确认（备选设置项）**：第一次点 ↑ 只置 `pendingMaster=true`，widget 变成"再点一次确认掌握"，3 秒内第二次点才提交。可靠但连续打分时更啰嗦，不建议默认。
3. **语义降级**：明确"掌握"=移出复习队列、不是删除；`review_log` 保留，可从"已掌握"列表恢复。这样就不存在真正不可逆的操作。

**多尺寸动态裁剪（`SizeMode.Exact` + `LocalSize`）**：按实测 dp 分档，别按格数硬编码（阈值需真机标定）：

| 档位 | 保留内容 | 收敛/隐藏 |
|---|---|---|
| 完整（≥约 300×180dp，4×3+） | 单词 + 音标 + 核心释义 + 熟悉度圆点 + 底部四 Pill + 复制 + 发音 | 无 |
| 精简（约 220–300×120–180dp，4×2） | 单词 + 释义 + ←/→ 两个 Pill | 音标、圆点隐藏；↑/↓ 收敛为角落小图标（仍带撤销） |
| 极简（<约 220×120dp，2×2） | 单词 + 复制 + 发音 + "打开刷题" | 四向动作全部移出，点卡片进全屏页 C |

2×2 里同时塞四个按钮 + 释义 + 图标必然误触，不如诚实降级。字号和两行截断照 garpulse `WidgetLayoutPlanner` 思路按 `LocalSize` 算。

**TTS 发音**：小组件上放微型 🔊 按钮，点击启动前台透明 `SpeakActivity`（小组件点击属于系统 PendingIntent，允许启动 Activity），调用应用级 `TextToSpeech` 单例，`setLanguage(Locale.US / Locale.UK)` 后 `speak()`。必须在 `UtteranceProgressListener.onDone/onError` 里再 `finish()`，**不能 speak 后立刻关页**，否则音频未播完页就没了。零包体增量成立；但要用 `isLanguageAvailable` 检查，未装英语语音包时给 Toast 提示。不需要常驻前台 Service 和通知；只在"枚举引擎"时才需要 `queries` 声明。

**TTS 预热（否则首播明显卡顿）**：厂商定制引擎/Google TTS 首次 `TextToSpeech(context, listener)` 初始化通常要 300–800ms。在 `CrushWordApp` 启动后或首次小组件更新时用协程**后台预热单例**（用 `applicationContext`，避免持有 Activity），并缓存 `isLanguageAvailable` 结果；SpeakActivity 只负责 `speak()`。3.5 秒超时计时**必须在 `onInit(SUCCESS)` 回调之后才开始**，从 `onCreate` 就开始计时会把冷启动时间算进去；`onInit(ERROR)` 直接 Toast 并 `finish()`，不要干等。预热失败的单例要在下次点击时重建一次。

**OriginOS 透明页体验（Vivo 真机重点）**：`CopyBridgeActivity` 与 `SpeakActivity` 都用 `Theme.Translucent.NoTitleBar` + `excludeFromRecents="true"`；并在 **`onCreate()` 里显式取消窗口过渡**：API 34+ 调 `overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)`（配合 `OVERRIDE_TRANSITION_CLOSE, 0, 0`），低版本调 `overridePendingTransition(0, 0)`。不关动画时，桌面点击复制/发音会闪一下系统缩放的黑色残影。两个 Activity 都 `exported=false`、只由本应用 PendingIntent 拉起，别从 WorkManager 后台直接拉透明页（OriginOS 会拦）。SpeakActivity 再加 `FLAG_NOT_TOUCHABLE`。

**SpeakActivity 边界处理**（否则透明页会挡住桌面）：
- Window 加 `FLAG_NOT_TOUCHABLE`，透明页不拦截用户后续点击；Manifest 里 `android:excludeFromRecents="true"`（可加 `noHistory="true"`），不在最近任务留白屏卡片。
- 加 **3.5 秒超时保底 `finish()`**（Handler/协程都行，**从 `onInit(SUCCESS)` 起算**，onDone/onError 时取消）：TTS 引擎卡死、静音、用户按 Home/锁屏导致回调延迟或丢失时，页面也能自动销毁。
- 连点防护：Activity 用 `launchMode="singleTop"`，重入时先 `tts.stop()` 再播当前词；或在 `WordActionCallback` 里做 800ms 防抖，避免栈里堆多个透明页。
- 静音/媒体音量 0 时 TTS 仍会正常回调，但用户听不到；可检查 `AudioManager.STREAM_MUSIC` 音量并 Toast 提示。

---

## 5. 方案 B：透明手势桥接 Activity（真滑动浮层）

### 5.1 流程

```
桌面小组件（显示当前单词）
      │ 点任意区域
      ▼
启动 GestureBridgeActivity（Theme.Translucent.NoTitleBar，全屏透明）
      │ 浮层内画一张与小组件同款的卡片（Compose 真手势）
      │ GestureDetector：左/右/上/下滑 → 调用同一套 ProgressRepo
      ▼
震动/Toast 反馈 → finish() → 刷新小组件
```

Android 从 API 29 起限制后台启动 Activity，但**由系统发送的 PendingIntent（如通知、小组件点击）触发属于明确例外**，所以小组件点击拉起这个 Activity 是允许的。复制动作也顺理成章地在这个前台 Activity 里完成，规避剪贴板限制。

### 5.2 实现要点

- `GestureBridgeActivity` 生命周期要极短：进来即识别、立即写库、`finish()`，不要留驻；主题透明、无动画或极短动画，降低"闪一下"的违和感。
- 必须在浮层里**画出可见卡片**并支持左右上下四向 `detectHorizontalDragGestures` / `pointerInput`，否则全屏透明拦截触摸会被系统当作"轻触劫持"，也会被用户认为应用卡死。
- 手势阈值按 dp（如 48dp）判断方向，同时提供界面上的四个按钮作为无障碍/低灵敏度兜底。
- 官方没有 RemoteViews 触摸事件接口，所以浮层里的卡片动画只作用于浮层本身；**桌面小组件本体无法跟着手指滑动**，这点要在产品说明里讲清楚。

### 5.3 优缺点

- 优点：用户真的做了滑动动作；复制、反馈、动画都在前台 Activity 里，限制最少；复用方案 A 的进度仓库。
- 缺点：一次操作要起 Activity，部分 OEM 有过渡动画/闪屏；桌面原卡片不跟随手指，视觉上有"断层"；需要真机多品牌验证。
- 结论：如果用户最在意"滑"这个动作本身、且能接受浮层，可作为方案 C 的替代实现；否则不建议作为主方案。

---

## 6. 方案 C：小组件 + 全屏刷题 Activity（推荐）

### 6.1 产品形态

- **桌面小组件**：显示当前单词 / 音标 / 中文释义 / 熟悉度圆点 / 复制按钮 + 底部四 Pill（即方案 A 的点击交互）。目标是"一眼看词、一键标记"，无需打开 App。
- **点中间卡片** → 打开全屏 `StudyActivity`（Compose + `pointerInput` 真手势，或 ViewPager2）：真正左滑 -1、右滑 +1、上滑掌握、下滑陌生，带卡片飞出动画、震动、触摸反馈；也支持键盘方向键、按钮操作和无障碍。
- 两条入口写同一个 `ProgressRepo`，小组件状态和全屏页状态通过 Room + 一个 `StateFlow`/广播同步；任何一端操作后都刷新所有已放置的小组件。

### 6.2 为什么推荐

- 真滑动放在它该在的地方（全屏页），不受 RemoteViews 限制，动画和手势完整。
- 桌面端保留四向快速点按，满足"不用打开 App 就能刷"的核心诉求，且在 GestureBridge 方案里遇到的 OEM 闪屏问题不存在。
- 复制按钮一律走前台 Activity（可做成 `Theme.Translucent.NoTitleBar` 的极短 Activity，只写剪贴板 + Toast 后 finish），体验稳定。
- 后续加统计、词库管理、复习计划都有自然的承载页面。

### 6.3 需要注意

- 小组件和全屏页并发操作同一张卡：用 `Mutex` + Room 事务保证"先到先处理"，后到者重新读取当前卡，不能基于旧快照再算一次。
- 小组件刷新不要高频轮询：每次操作后主动 `update()`；定时维护（清理到期队列、重排）用 WorkManager 每日一次即可，`updatePeriodMillis=0`。
- 全屏页可支持连续刷 10/20 张后回到桌面，小组件自动显示下一个待复习词。

---

## 7. 方案 D：系统级/Launcher 定制（不推荐）

改 framework 给 `RemoteViews` 增加 `setOnTouchPendingIntent`，或做系统 Launcher 插件、Xposed/root hook，才能真正让桌面小组件本体收到 MotionEvent。代价：不能常规分发、每个 ROM 都要适配、升级系统即失效、应用商店无法上架。除非是定制设备/内部 ROM 项目，否则直接排除。

---

## 8. 方案 E：StackView 只读分类速览小组件（与 A 并存）

最终采用形态：**两个独立小组件**。A 负责"打分"，E 负责"浏览"，互不干扰。E 只做某个分类（不熟 / 陌生 / 待复习 / 已掌握）的 3D 叠卡速览，**滑动不写任何状态**——这样"App 收不到 swipe 回调"就不再是缺陷，而是只读浏览的天然边界。

### 8.1 事实核对（为什么 E 适合做只读浏览）

- 官方文档明确：`StackView` 的"上下甩动顶部卡片显示上一张/下一张"是**内置行为**（`StackWidget` 示例即如此），`AdapterViewFlipper` 则主要是定时自动轮播（配合 `autoAdvanceViewId`），**不是手势驱动**。所以想要"上下滑"必须用 `StackView`，`AdapterViewFlipper` 只能做自动播放。
- App 进程**收不到滑动事件**。`RemoteViewsFactory` 的公开回调只有 `onCreate / onDataSetChanged / getViewAt / getCount / getItemId / getViewTypeCount / hasStableIds / onDestroy`，没有任何 `onSwipe` / `onDismiss` / "当前卡变了"的回调。翻卡动画完全发生在 Launcher 进程里。
- 能收到的只有**点击**：集合控件上 `setPendingIntentTemplate()`（因为 fillInIntent 要改 extras，targetSdk 31+ 必须用 `FLAG_MUTABLE`），卡片在 `getViewAt()` 里 `setOnClickFillInIntent()` 注入动作与词条 id。

**结论**：E 不能承诺"滑一下就改熟悉度"，但它完全不需要这个功能。状态写入交给 A / 全屏 StudyActivity；E 的价值是无压力浏览，职责分离后这个限制变成合理设计。

### 8.2 两个小组件的职责划分

| | 小组件 A（打分） | 小组件 E（速览） |
|---|---|---|
| 实现栈 | Glance（沿用 garpulse 架构） | 传统 `AppWidgetProvider` + `RemoteViewsService`（StackView） |
| 操作 | 底部四 Pill 点按：← −1 / → +1 / ↑ 掌握 / ↓ 陌生；右上角复制/发音 | 原生上下甩卡翻页；点卡片 = 复制或打开详情 |
| 是否写状态 | 是，Room 事务 | **否，纯只读** |
| 数据源 | 当前待复习词（队首 1 张） | 某分类的 5–10 张小窗口 |
| 配置 | 词库与显示设置 | 分类筛选 + 词库，configure Activity 按 widgetId 保存 |
| 刷新 | 操作后主动 `update()` | 分类数据变化时 `notifyAppWidgetViewDataChanged()` |

E 的分类建议：不熟（`f <= 1`）、完全陌生（`f == 0` 或 `status = LEARNING`）、今日待复习（`dueAt <= now`）、已掌握（`MASTERED`）。卡片上固定显示"浏览模式 · 不计入进度"角标，避免误以为滑动已经打分。

### 8.3 E 的实现要点

- Manifest 注册第二个 receiver（`stack_browse_widget_info.xml`），`android:configure` 指向分类配置 Activity；`RemoteViewsService` 声明 `android.permission.BIND_REMOTEVIEWS`。
- `setRemoteAdapter(R.id.stack_view, Intent(...).putExtra(EXTRA_APPWIDGET_ID, appWidgetId))`；`setPendingIntentTemplate()` 用 `FLAG_MUTABLE`；`getViewAt()` 里给卡片/复制按钮 `setOnClickFillInIntent(wordId + action)`。
- 分类查询走 Room 索引 `(deckId, status, familiarity, dueAt)`，只取 5–10 行；`getViewAt()` 会被 Launcher 频繁调用，必须极快，不要在里面做网络或大计算。
- 数据联动：A 打分 / StudyActivity 刷题 / 切换词库后，遍历 E 的 appWidgetIds 调用 `notifyAppWidgetViewDataChanged(id, R.id.stack_view)`，让 `onDataSetChanged()` 重排；否则 E 会显示旧分类。重排后会回到队首，把最该看的词放在索引 0。
- 不设置 `android:autoAdvanceViewId`（除非用户主动打开自动播放），避免卡片自己滚。
- `minSdk 28` 走 `RemoteViewsService`；API 31+ 可用 `setRemoteAdapter(viewId, RemoteCollectionItems)` 省掉 Service，但两套实现维护成本高，首版建议只走 Service。Glance 公开 API 主要是 `LazyColumn → ListView`，没有公开 StackView 组合项，E 与传统 RemoteViews 分叉是预期内的。
- 复制走前台 `CopyBridgeActivity`；点卡片打开 StudyActivity 详情时同样不改状态。

### 8.4 定位

E 适合"低压力翻看某一类词"：早上花 30 秒把"陌生"那叠卡片上下翻一遍，不污染进度；要打分时切到 A 或全屏页。代价是两个小组件两套渲染栈（Glance + RemoteViewsService），调试与多 Launcher 验证成本增加，分类刷新处理不好会跳回队首。整体收益大于成本，建议作为 V1/V2 的第二个小组件。

---

## 9. 词库：开源来源、格式与双镜像分发

### 9.1 候选开源词库

| 来源 | 许可 | 数据特点 | 用途 |
|---|---|---|---|
| `skywind3000/ECDICT` | **MIT** | 77 万+ 词条；字段 `word, phonetic, pos, definition, translation, collins, oxford, tag, bnc, frq, exchange`；`tag` 含 zk(中考)/gk(高考)/cet4/cet6/ielts/toefl/gre/oxford 等 | 主词库，中文释义/音标/考试标签/词频 |
| `LinXueyuanStdio/DictionaryData` | **Apache-2.0** | 教材元数据 + 词表 + 译文 + 单元关系；人教/仁爱/沪教牛津 | 需要"按教材分单元"的副词库 |
| WordNet / 其他英文释义库 | 各自许可（WordNet 有自己的授权） | 英文释义、同义词 | 可选，做英文释义增强 |

**合规底线**：保留上游 LICENSE/NOTICE，在 App 的"关于/词库来源"里列出来源、许可和链接；不要使用从商业背单词 App 爬取、无 License 或明确禁止商用的词库作为分发底座。ECDICT 的 `detail/audio` 字段官方标注待完善，不要依赖其覆盖率。

### 9.2 处理流水线（仓库 `tools/build_deck/`）

```
tools/build_deck/
  fetch_sources.py     # 拉取/更新上游快照（默认只取 ECDICT CSV）
  normalize.py         # 过滤 tag、大小写归一化去重、清洗释义、统一字段
  make_deck.py         # 输出 decks/<id>.jsonl.gz + 逐行 sha256
  write_manifest.py    # 生成 manifest.json（含双镜像地址、校验和、词条数）
  LICENSES.md          # 汇总上游许可
decks/                 # 产物：jsonl.gz，提交进仓库
manifest.json          # App 启动时请求的索引
app/assets/decks/mini.jsonl.gz  # 内置 500 词兜底包（与主词书同 deckId 的精简变体），离线可用
```

处理步骤建议：

1. 从 `ecdict.csv` 按 `tag` 或 `frq` 过滤出预设词书：中考 1603 / 高考 3677 / CET4 / CET6 / IELTS / GRE / Oxford3000 / 当代词频 Top 5000。
2. 字段映射：`word→w`、`phonetic→ph`、`translation→d`、`pos→pos`、`tag/frq/bnc→tags/f`、`collins/oxford→stars`、`exchange→ex`（可选）、`i`（**按词频排名升序赋值**的 deck 内数字索引，既用于随机抽词/分页定位，也决定新词导入时的 dueAt 错峰顺序）。`translation` 里存的是**字面量 `\n` 两个字符**，必须先 `.replace("\\n", "\n")` 再切行；取 1–3 行、每行 ≤ 40 字，超长截断并保留省略号。
3. **只做大小写归一化，不做词形归并**：`wordId = word.lowercase()`。`glasses / customs / works` 在 ECDICT 里是独立考纲词，用后缀规则硬还原成 `glass / custom / work` 会丢释义；只合并 `Abandon / abandon` 这类纯大小写变体。`March`（月份）与 `march`（行军）也不跨大小写合并。词书归属写入 `deck_word(deckId, wordId)`，不把进度绑在词书上；`exchange` 中的变形只用于展示，不参与 `wordId` 归并。
4. **多词性合并的权重**：同一 `wordId` 合并释义时，按 `frq` **升序**（数值越小越常用）或 `collins` 星级**降序**选主词条，取其音标与主义项放第一行——注意两个字段方向相反，别都写成降序。音标统一用 ECDICT 默认的英音，缺 `frq` 的冷门专有名词不要靠字母序抢首位。
5. `d` 为空时降级取 `definition` 首行（同样按字面量 `\n` 清洗并截断）；两者都空则跳过该词条，避免小组件出现"有词无释义"的空卡。
6. `exchange` 简化：把 ECDICT 的 `p/d/i/3/s/r/t` 等代码展开为紧凑对象，如 `"ex":{"p":"was","d":"been","i":"being","3":"is"}`；只有不规则词有值，体积影响很小。方案 C 全屏页/详情展示变形词，记词效率收益明显。
7. 输出 UTF-8、LF 的 JSONL，每行一个词条；gzip 压缩。3500 词约 300–600 KB，压缩后通常 100–250 KB，适合手机下载；**不要把 77 万全量词库塞进包里**。
8. `manifest.json` 记录每个词书的 `id / name / source / license / licenseUrl / words / sha256 / size / variant`（可选，区分同 `deckId` 的 mini/full）/ `files{github, gitee}`，`files` 指向 Release 资产直链（见 9.4）。数字索引在 App 端配合复合索引 `(deckId, dueAt)` 使用，导入时按第 2 节的 `baseNow + i*stepMs` 预置 dueAt；真正要"随机抽词"时用预生成索引抽样，别在运行时对大表 `ORDER BY RANDOM()`。

词条示例：

```json
{"i":42,"w":"abandon","ph":"/əˈbændən/","pos":"v","d":"v. 放弃；抛弃","tags":["gk","cet6"],"f":890,"ox":1,"ex":{"p":"abandoned","d":"abandoned","i":"abandoning","3":"abandons"}}
```

manifest 示例：

```json
{
  "schema": 1,
  "generatedAt": "2026-11-29T10:00:00Z",
  "decks": [{
    "id": "ecdict_gk_3677",
    "name": "高考核心 3677",
    "source": "ECDICT",
    "sourceUrl": "https://github.com/skywind3000/ECDICT",
    "license": "MIT",
    "licenseUrl": "https://github.com/skywind3000/ECDICT/blob/master/LICENSE",
    "words": 3677,
    "sha256": "…",
    "size": 312844,
    "files": {
      "github": "https://github.com/<owner>/crushword-decks/releases/download/decks-20261129/ecdict_gk_3677.jsonl.gz",
      "gitee":  "https://gitee.com/<owner>/crushword-decks/releases/download/decks-20261129/ecdict_gk_3677.jsonl.gz"
    }
  }]
}
```

`files` 必须是**版本化 Release 资产直链**（与 9.4 一致），不是 raw 分支链接；`write_manifest.py` 直接照此模板生成，tag 中的日期就是本次构建的不可变版本号。

### 9.3 App 内下载与配置

- **镜像择优**：完全照搬 garpulse `AppUpdateChecker` 的思路——并发对 GitHub/Gitee 的 manifest 地址发 HEAD 请求（4s 超时），记录延迟，优先用可达且更快的源，失败自动回退另一个。设置页提供"自动 / 仅 GitHub / 仅 Gitee / 自定义 URL"，自定义 URL 便于用户自建词库服务。
- **下载链路**：manifest → 选镜像 → 下载 `.jsonl.gz` 到 app 私有目录 → **响应合法性预检** → 校验 sha256 → 原子重命名 → 流式解析写入 Room → 刷新小组件。下载动作由用户点击设置页按钮触发（前台），可用协程 + `HttpURLConnection`；大词书建议 WorkManager 前台服务或系统 DownloadManager 并显示进度通知。
- **镜像劫持预检（必须放在 sha256 之前）**：Gitee 对 Release 附件在未登录、频繁请求或大文件时偶发重定向到登录页——HTTP 200 却返回 HTML，等 sha256 报错再切源既慢又难诊断。每个响应先做三查：① `response.code == 200`，且 `getURL()` 的最终地址不是 `passport.gitee.com` 或含 `/login`（跟随重定向后检查）；② `Content-Type` 不以 `text/` 开头（重点排除 `text/html`），**但不要反过来要求必须是 `application/gzip`**，服务端也可能给 `application/octet-stream`；③ 用 `BufferedInputStream.mark(2)` 读前 2 字节验证 gzip 魔数 `0x1F 0x8B`，再 `reset()` 交给 `GZIPInputStream`。manifest.json 同理：首个非空白字符必须是 `{`。任一检查失败即删 `.part`、把该镜像标记为本轮不可用、立刻切另一镜像重试，并在 UI 上区分"镜像返回了登录页"与"文件损坏"。若改用 OkHttp，注意它可能已透明解压 gzip，魔数检查要针对原始响应体，或改为解压后校验 JSONL 首字符 `{`。
- **断点/失败**：临时文件 `.part`，预检或校验失败丢弃并尝试另一镜像；解析失败保留旧词书，不破坏现有进度。
- **版本与进度**：`manifest.schema` + `deck.id` + `generatedAt` 作为版本；重导入用 upsert，按全局 `wordId` 保留 `WordProgress`，不因换词书重置。
- **内置兜底与完整版必须同 `deckId`**：assets 里的 `mini.jsonl.gz` 直接标为默认主词书 ID（如 `ecdict_gk_3677`）的精简变体（`variant=builtin-500`），**不要另造 `mini_500`**——否则用户联网下载完整词书后，词书列表会多出一个永远残缺的"内置 500 词"占位。mini 必须由同一 `make_deck.py` 流水线按 `frq` 取前 500 生成，保证是完整版的**真子集**；联网下载完整版后用相同 `deckId` 执行增量 `INSERT OR IGNORE` 补齐剩余 3177 词，UI 显示"已内置 500 / 共 3677，点击补全"，`word_progress` 完全不受影响。首次启动或完全无网络时 mini 正常工作。
- **CI 纪律区分**：**App 安装包 release 仍必须手动**（沿用 garpulse 发布纪律）；**词库是纯静态数据，可以自动发布**，不需要人工守着。见 9.4。

### 9.4 词库双镜像自动化同步

- **触发**：`build-decks.yml` 用 `workflow_dispatch` 手动触发，叠加每周定时检查上游 `ecdict.csv` 的 hash，变了才生成，避免无意义发布。
- **产物**：`decks/*.jsonl.gz` + `manifest.json`，每项带 sha256；先上传 Actions artifact 留档。
- **发布到两端**：优先把数据文件挂到**版本化 Release 资产**（如 tag `decks-20261129`），GitHub 用 `gh release upload` / API，Gitee 用仓库 token 调 Release 资产接口；manifest.json 很小，可同时放在两端仓库根目录供探测。Gitee raw 对大文件偶发防盗链/验证码，Release 资产 CDN 更稳。
- **仓库镜像备选**：若坚持用 git 同步，可用 `wearerequired/git-mirror-action` 或 SSH Deploy Key 执行 push；**不要 `git push --force` 覆盖 Gitee main**，推到专用 `decks` 分支并用 `--force-with-lease`，避免与人工提交冲突。密钥放 GitHub Secrets（`GITEE_TOKEN` / `GITEE_SSH_KEY`）。
- **缓存问题**：garpulse 踩过 `browser_download_url` 的 CDN 缓存坑；词库这里用**每次带日期/版本的不可变 URL**，manifest 里 sha256 固定，缓存不会造成"拿到旧文件还以为是新版"。

---

## 10. 工程结构与关键设计（沿用 garpulse 约定）

```
app/src/main/java/<package>/crushword/
  MainActivity.kt                 # Compose 主界面：词库管理/设置/统计
  CrushWordApp.kt                 # Application：Room/Repo 单例、WorkManager 初始化
  data/
    WordDatabase.kt               # Room
    DeckRepository.kt             # 词书导入/切换/列表
    ProgressRepository.kt         # 四向动作、复习队列、事务与 Mutex
    DeckDownloader.kt             # manifest、双镜像探测、校验、解压导入
    Preferences.kt                # DataStore：镜像策略、复制模板、显示设置
  widget/
    CrushWordWidget.kt            # 小组件 A：GlanceAppWidget（SizeMode.Exact）
    CrushWordWidgetReceiver.kt
    WordActionCallback.kt         # 四向动作 + 复制桥接
    WidgetState.kt                # Glance Preferences keys / codec
    WidgetUpdateWorker.kt         # WorkManager 定时重排与刷新（非高频）
    browse/                       # 小组件 E：StackView 只读速览
      StackBrowseProvider.kt      # AppWidgetProvider（第二个 receiver）
      StackBrowseService.kt       # RemoteViewsService + Factory（BIND_REMOTEVIEWS）
      StackBrowseConfigActivity.kt# 按 widgetId 选分类/词库
      StackBrowseRefresh.kt       # 数据变更后 notifyAppWidgetViewDataChanged
  study/
    StudyActivity.kt              # 全屏真滑动刷题（方案 C）
    GestureBridgeActivity.kt      # 透明浮层手势（方案 B，可选）
    CopyBridgeActivity.kt         # 前台写剪贴板 + Toast
    SpeakActivity.kt              # 前台透明页：系统 TTS 播报，onDone 后 finish
  ui/settings/…                   # 词库下载、镜像选择、复习参数
```

**Room 核心表（示意）**：

```kotlin
// wordId = word.lowercase()（仅大小写归一化，不做词缀还原），跨词书唯一；进度不绑 deckId
@Entity("word_entry", primaryKeys = ["wordId"])
data class WordEntry(val wordId: String, val w: String, val ph: String, val pos: String,
                     val d: String, val tags: String, val f: Int, val ex: String? = null)

@Entity("deck_word", primaryKeys = ["deckId", "wordId"], indices = [Index("deckId")])
data class DeckWord(val deckId: String, val wordId: String, val i: Int) // i = 按词频升序赋值的词书内索引

@Entity("widget_session", primaryKeys = ["widgetId"])
data class WidgetSession(val widgetId: Int, val wordId: String, val updatedAt: Long) // 跨实例防撞词的权威占位

@Entity("word_progress", primaryKeys = ["wordId"],
        indices = [Index("status", "dueAt"), Index("dueAt")])
data class WordProgress(val wordId: String, val familiarity: Int, // 0..5
                        val status: String, val dueAt: Long,
                        val cooldownUntil: Long = 0L, val lastSeenSessionAt: Long = 0L,
                        val updatedAt: Long)

@Entity("review_log", primaryKeys = ["id"])
data class ReviewLog(val id: Long, val wordId: String, val action: String,
                     val at: Long, val deckId: String? = null)
```

**抽取查询（单条统一查询 + 两级兜底）**：`JOIN deck_word + word_progress`，第 2 节给出的那条 `WHERE ... (dueAt<=now OR f==0 且 lastSeenSessionAt>=sessionStart) ORDER BY CASE(...) ASC, dueAt ASC LIMIT 5..10` 是唯一主查询——它同时承担"当次错题优先"和"新词按 dueAt 出场"，**不要再维护另一套分支 SQL**。`recentIds` 用小环形缓冲防止连续"完全陌生"卡在队首，并与所有活跃 widget 的 `currentWordId` 取并集作为排除集合（见第 2 节，占位由 `claimNextWord()` 在事务内原子完成）。若主查询返回空，兜底去掉 `cooldownUntil`/`recentIds`/session 过滤，只保留 `status!='MASTERED' ORDER BY dueAt ASC LIMIT 1..10`，保证永远有词可刷；仍为空则走空状态 UI。新词在导入时 `INSERT OR IGNORE` 预置进度（见第 2 节），所以这里用 INNER JOIN 即可，不需要 LEFT JOIN。随机抽词用预生成的 `i` 抽样，不在运行时对大表 `ORDER BY RANDOM()`。

**构建与发布**：Kotlin + Compose + Glance + Room + WorkManager + DataStore；JDK 17，`minSdk 28 / targetSdk 36`，version catalog + dependency locking；`values` 与 `values-zh-rCN` 字符串双份同步；release 包沿用 garpulse 的签名流程（debug keystore + `zipalign` + `apksigner`，**`--min-sdk-version 24` 不能省，否则 vivo/三星报 -103**），CI 只出 debug artifact，正式 release 等用户明确要求。

**garpulse 踩坑清单，直接规避**：

1. `MutablePreferences.remove(Key<Long>)` 会拆箱 NPE 并回滚整个 edit 事务 → 统一用 `it -= key`。
2. Glance 每次 `update()` 都重跑 `provideGlance` → **仅静态配置/词书元数据**加 10s 快照缓存；`currentWordId` / 撤销快照 / 进度实时读，否则点击后卡片不切换（见 4.2）。
3. `material-icons-core` 缺很多图标 → 方向箭头用文本字符。
4. `painterResource` 不能加载 AdaptiveIconDrawable → 图标预览用"圆底 + vector 前景"组合。
5. 增量打包可能导致 APK 体积翻倍 → 发布前删除旧 apk 再 assemble，并用 `unzip -l` 核对条目。
6. Gitee release 列表顺序不可信 → 按版本号排序，不取第一条。
7. 中文字符串两处都要加，漏一处运行时崩；文件统一 LF；`.workbuddy/` 不删。
8. 本机终端构建需直连：`unset HTTPS_PROXY HTTP_PROXY; export NO_PROXY='*'`（系统 7890 代理是死端口）。

---

## 11. 落地阶段建议

1. **MVP（桌面核心闭环）**：方案 A 的 Glance 四 Pill 点按 + 复制 + 5 秒撤销 + 内置 500 词 + 多尺寸裁剪 + 每日 WorkManager 刷新；**顺手在 MainActivity 设置页放一个"已掌握列表 + 一键恢复"**（哪怕只是简单 `LazyColumn` + 还原按钮），否则真机盲测时不敢放心点"掌握"。**全局 `wordId` 进度表结构和 manifest 版本格式从第一天就定好**，否则后面跨词书迁移成本很高。先真机验证多 Launcher 点击可靠性。
2. **V1（词库自动化与双源下载）**：ECDICT 预处理脚本 + `exchange` 字段 + 自动双镜像发布（Release 资产）；App 内 manifest 探测、sha256 校验、词库管理与切换；跨词书共享进度正式启用；TTS 发音按钮。
3. **V2（全屏深刷）**：方案 C 的全屏真滑动刷题页，展示变形词；复习间隔策略可配置、掌握后保持性复测、统计图表、自定义 JSONL 词库导入、无障碍与键盘操作。
4. **V3（视痛点补充）**：方案 E 的 StackView 只读速览小组件（不熟/陌生/待复习/已掌握分类）。传统 RemoteViewsService 在 OriginOS / HyperOS 上的保活与刷新时机和 Glance 不同，放到最后做，避免初期分散精力；如仍有"桌面真滑"诉求再评估方案 B。

## 12. 结论

**推荐组合：两个桌面小组件 + 一个全屏页——A 打分、E 只读速览、C 真滑动深刷。**

理由：安卓小组件本体没有公开手势接口，追求"桌面里真滑"必然要引入浮层 Activity 或系统级改造（方案 B/D），体验或分发成本都不划算。职责分离是更干净的解法——A 用 Glance 做底部四 Pill 点按与复制，承担全部状态写入；E 用 StackView 做只读分类速览，原生上下甩卡只翻页、不改进度，正好绕开"App 收不到 swipe 回调"的限制；C 的全屏页承接完整真手势与动画。词库走"ECDICT(MIT) 处理 → JSONL.GZ + manifest → GitHub/Gitee 双镜像 → App 探测择优 + sha256 校验"，并内置 mini 包兜底，符合用户在中国网络环境下 GitHub 时快时不通的现实。落地顺序按 MVP(A+撤销+全局进度表) → V1(词库自动化双源) → V2(C) → V3(E)，把不可后补的数据结构决策放在最前面。
