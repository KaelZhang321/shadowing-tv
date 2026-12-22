# 鹦鹉跟读 TV · 原生 Android TV 客户端 + 在线数据服务（v1.4.0）

> 版本 1.4.0（versionCode 5）· 在 v1.3.0 的 UI/UX 改造基础上，完成**全站课程同步**、**整句切分算法**、**布局层优化**与**全新品牌 / Logo**，可在真实 Android TV 上安装运行。
> 设计前提：**客户端不携带任何语料 / 音频 / 字幕本地素材**；语料、词库数据、音频流全部在运行期向在线服务请求，客户端只做内存缓存（APK 内仅 `assets/anki_deck.json` 内置词库与界面资源）。

## 0. v1.4.0 更新要点

### 0.1 全新品牌与 Logo
- 应用名由「影子跟读 TV」改为 **「鹦鹉跟读 TV」**（`res/values/strings.xml`、首页 / 设置 / 页脚 / LLM 提示词 / 词库名 / 服务端文案同步），英文副标 `PARROT SHADOWING TV`。
- `tools/make_brand_assets.py` 用 PIL 4× 超采样生成 `res/drawable/ic_launcher.png`（192×192）与 `banner.png`（320×180 Android TV LEANBACK banner）：墨蓝底 + 鹦鹉侧影 + 声波弧线，配色**直接取自 `Theme.java`**（`#0E1822 / #15212D / #45D6C3 / #FF8B4B / #F6F2EA`），与 10-foot 界面一致。旧「福宝语法修炼 / 福字花朵」视觉全部弃用（竞品规划 §7 的「全新品牌」结论）。

### 0.2 全站课程同步（parroto.app）
| 环节 | 工具 / 数据 | 结果 |
|---|---|---|
| 公开令牌 | `tv/tools/parroto_public_token.mjs`（无头 Chrome CDP 截获页面 JS 生成的短期 Bearer） | 每次运行重新捕获，令牌约 10 分钟有效 |
| 全站目录 | `tv/tools/sync_parroto_catalog.py` → `data/parroto_catalog.json` | **25 主题 / 1712 门课**（YouTube 1068、audio 643、video 1） |
| videoId 解析 | `tv/tools/parroto_resolve_ids.mjs` → `data/parroto_video_ids.json` | 1068 个 YouTube 课程**全部命中**（1042 个唯一 videoId），详情页 iframe 轮询 + 5 并发 |
| 字幕 / 元数据缓存 | `yt-dlp --write-subs --write-auto-subs --sub-format json3 --write-info-json` | 1042 个唯一视频：731 人工 CC、1 仅自动字幕、196 下架/私有、72 无英文字幕、39 字幕接口 429 限流、3 地区/不可用 |
| 语料装配 | `tv/tools/sync_parroto_corpus.py` → `data/youtube_corpus.json` + `data/corpus_ids.json` | **764 门可播课程**（原 32 精选保留在最前 + 731 人工 CC + 1 自动字幕），20,041 句 / 13.9 MB / 274 频道 / 28 主题 |
| 服务端加载 | `tools/fetch_youtube_corpus.py` 读 `data/corpus_ids.json`；`server/app.py` 的 `VIDEO_IDS = F.DEFAULT_VIDEOS` 自动扩展 | `/api/health` → `764/764`、`errors={}`；`/api/catalog` 1.48 MB / 60 ms |

**排除说明（如实）**：audio 643 + video 1 类课程在站点上无 YouTube 源，无法转成可播语料；1068 个 YouTube 课程中 196 个已下架 / 私有、72 个无英文字幕、39 个字幕下载遭遇 YouTube HTTP 429 限流（已做低速单/双并发补跑，仍被限流）、3 个地区限制 / 不可用，因此最终可播 764 门。仅自动字幕的 1 门由 `corpus_fallback()` 取同流水线预装配结果，标注 `captionsKind=自动字幕`。

### 0.3 整句切分算法（保证整句截取）
调研结论：规则式 **SBD**（pySBD / Pragmatic Segmenter，英文 Golden Rules 97.92%）最适合带标点人工 CC；**cue 合并**是必经预处理；ASR json3 的 `segs[].tOffsetMs` 提供词起点（低保真 forced alignment，无需 MFA/WhisperX 的词典与 GPU）；**DP 最优分句**（cjkcue / Milde et al. 的标点+停顿+长度评分）把「整句优先」做成软奖励、长度/时长做成硬约束；`silencedetect` 只认能量不认语音且需音频落地，本在线形态不采用，改用 ASR 词间间隔近似停顿。

`tools/fetch_youtube_corpus.py` 新增 `sentence_end_kind / cue_tokens / global_align / boundary_cost / dp_segment / segment_sentences`，`build_video` 改走新流水线（旧 `build_sentences` 保留为回退）：
1. cue 去音效/credits → 词流（cue 边界 + 字符比例回退时间）；
2. 全局单调带状对齐到 ASR 词时间戳（替代逐句 5 词窗口贪心）；
3. DP 最短路径分句：句末标点 −18、省略号/逗号弱奖励、普通词界 +14，硬约束 3–34 词 / 0.7–22 s；
4. 句窗按「首词 −140 ms、末词 + 词长估计 +220 ms」校准，并保证前句末词至少 180 ms 尾音、无重叠。

`tools/eval_sentence_split.py` 在 120 个真实课程上做 A/B（评测工具与口径一并入库）：

| 指标 | 旧版 | v1.4 | 变化 |
|---|---|---|---|
| 整句率（句末标点结尾） | 76.6% | **76.9%** | +0.3 pp（数据上限：仅 32% 的 cue 自带句末标点） |
| 逗号/半句结尾 | 8.4% | **5.9%** | −2.5 pp |
| <700 ms 碎片句 | 44 | **3** | −41 |
| >15 s 超长句 | 10.1% | **5.9%** | −4.2 pp |
| 相邻句时间重叠 | 25 | **0** | −25 |
| 末词距句尾 | 1299 ms | **599 ms** | −700 ms（截取更贴合整句、不吞尾音） |
| 末词尾音 <120 ms | 4.0% | **0.3%** | −3.7 pp |

另：无标点 ASR 风格字幕无法从文本恢复句界（实测会拉低整句率 76.9%→70.5%），故停顿兜底默认关闭；wpm 裁剪到 40–300 避免极端字幕污染 CEFR 启发式分级。

### 0.4 布局层优化（10-foot / 大语料）
参考 Android TV 官方 10-foot 指南与主流 TV 应用的「侧边导航 + 横向内容行」：语料册改 **左侧 352 px 筛选栏**（档位卡 + 来源/分级/时长/主题单行滑动胶囊条 + 结果摘要：总时长/句数/CEFR 分布）与 **右侧 3 列 16:9 封面网格**（一屏 2 行 6 张）；选项再多也不换行挤压内容区。屏外卡片**只注册焦点节点、不绘制/不加载封面**，焦点索引稳定且帧耗时不随 764 门课程增长；`Shelf.channels` 按频次取 Top 40 高频来源。客户端 `STATE` 协议新增 `nac`（按 action 汇总计数，兼容原 `na` 前 160 项），实机 e2e 的数量断言改为从 `/api/catalog` 动态取规模与 CEFR 分布。

## 1. v1.3.0 UI / UX 改造要点（仅绘制层 · 业务逻辑与日志协议零改动）

| 改造项 | 具体改动 |
|---|---|
| 配色体系 `Theme` | 墨蓝深底（`#0A1017 / #0E1822`）、表面 `#15212D / #1D2C3B / #25374A`、文字 `#F6F2EA / #CFDAE4 / #9AABBA`、强调橙 `#FF8B4B`（主操作）/ 青 `#45D6C3`（信息与进度）/ 紫 `#B39DFF` / 琥珀 `#FFC65C` / 红 `#FF6E6A`；`Theme.levelColor` 统一档位色（A 青 · B1 琥珀 · B2 橙 · C1 紫）；页面背景加左上薄荷 / 右下暖橙氛围光与底部暗角。 |
| 矢量图标 `Kit.icon` | 纯 Canvas Path 绘制 33 个 24px 视觉盒图标：`play pause stop mic replay next prev arrowRight arrowLeft arrowUp arrowDown chevronRight chevronLeft check close plus minus menudots cc speed search spark loop bolt voice library clock headphones signal chart gear book home tv prompt`；**替换全部 emoji 字符图标**（▶ ❚❚ ● ■ ♪ ✓ ‹ › → 等）；按钮、首页快捷卡片、更多菜单 7 项、复习操作、浮层按钮与状态图标全部配图标。 |
| 10-foot 焦点环 `Kit.focusRing` | 外发光 + 深色对比外圈 + 4.5px 橙色主环 + 1.6px 内侧亮线；在亮色封面上依旧清晰；卡片、按钮、胶囊、浮层条目统一使用。 |
| 按钮 `btnI` / `Kit.buttonBg` | 主按钮：橙渐变 + 下投影 + 亮边 + 内高光，深色字与深色图标；次按钮：深蓝底 `#1C2B3A` + 描边；激活态：`#2B4358` + 橙描边；图标 + 文字整体水平居中、超宽自动省略；节点位置尺寸不变。 |
| 键帽提示条 `hint` | 底部操作提示改为半透明胶囊 + **遥控器键帽**（`‹←→↑↓›` `‹OK›` `‹返回›` `‹T›` `‹M›` `‹V›` `‹1–9/0›` 等，共 20 处页面/浮层提示统一），说明文字与键帽区分清楚，整条居中不压内容。 |
| 卡片与浮层 `card` / `panel` | 卡片：投影 + 纵向渐变 + 亮边 + 内高光；浮层（单词卡 / AI / 复读 / 更多 / 语音）：双层投影 + 渐变面板 + 亮边；遮罩加深至 `#E0060B11`；首页头部改左侧橙色竖条 + 16px 眉题 + 38px 标题 + 18px 副标题（全部页面统一 `header`）。 |
| 页面级 | 首页：统计卡 38px 数值、带图标徽章的 4 张快捷卡、底部三按钮带图标；语料册：档位色 chip、时长 chip 内时钟图标、已练小节计数；跟读主屏：7 步进度条三态（当前橙底深字 / 已完成青 / 未到灰）、舞台卡、4 个主胶囊带图标（重听 / 播放·暂停 / 录音·停止 / 更多）；难点屏、评分对比、小结按钮全部带图标；今日复习：到期项左侧橙条 + 序号徽章 + 到期文案橙色；自测定级：单选圆（选中橙实心勾）+ 试听按钮带播放图标；泛听页：舞台卡 + 按钮带图标；设置与诊断 / 学习记录：顶部 44×4 彩色强调条 + 38px 数值。 |
| 绘制层缺陷修复 | ① `gradRound / fillRoundGrad` 设置渐变 shader 前未重置 Paint 颜色，残留上一次 `setColor` 的 alpha 会把主按钮渐变压暗（「回首页 / 下一节 / 完成 / 暂停泛听 / 重新加载」等发暗）→ 统一先 `setColor(0xFFFFFFFF)`；② 设置页页脚与底部键帽条重叠 → 页脚上移；③ `icon("next")` 三角坐标笔误修正。 |
| 兼容性 | 只改 `Theme.java / Kit.java / Pages.java` 绘制实现；`reg(action, data, label, …)` 注册顺序、action、data、label、节点数与 `Ui` 状态机 / 日志协议保持不变 → **原 171 项实机 e2e 断言不改一行全部通过**。 |

## 2. v1.2.0 更新要点（对照 PRD 补齐 8 项 · 已回归）

| # | PRD 能力 | 实现 |
|---|---|---|
| 1 | 明日复习队列（Anki 简化节奏） | 新增 `ReviewQueue`（`1→3→7→15` 天，4 轮掌握移出）并接入 `Progress` 持久化；小结词块加入队列次日到期；新增「今日复习」页：**原声带读**（在线播放词块原句）/ **记住了**（+1 档顺延）/ **忘了**（回到今天），首页卡片同步到期数量；队列清空后自动显示空态并把焦点收回「回首页」。 |
| 2 | 排课「易 / 难交替」 | 新增 `Plan.nextSection`：下一节优先未完成且难度与当前节不同的小节，否则最近未完成小节；本视频全完成则切下一视频第 1 节；小结页注明策略。 |
| 3 | 8 周计划 · 每周 ≥4 次 · 每次 ≥10 分钟 · 每 4 周基线对比 | `Progress` 新增 `WEEK_TARGET=4 / DAY_TARGET_MIN=10 / PLAN_WEEKS=8 / BASELINE_EVERY_DAYS=28`、`weekActiveDays/planWeek/recordBaseline/latestBaseline/previousBaseline`；首页/泛听页展示 8 周进度；学习记录页重写：5 个统计卡 + 本周打卡柱状图（目标线 4 次）+ 基线对比卡（语速 wpm / 句中停顿次数，与上次差值、下次重测倒计时）+ 今日/明日复习区 + 最近练习；有效跟读录音自动采样基线（同日刷新，≥28 天追加，最多 16 条）。 |
| 4 | 泛听模式（被动输入） | 新增「泛听模式」页：进入即自动连续播放（句 → 节 → 视频末尾自动停），**只累计真正播放时的专注时间**（暂停 / 返回 / 切后台不计时），不计遍数、不评分、不影响七步进度；显示当前句文本/进度/剩余句/今日专注。 |
| 5 | 快练 3 步 | `Steps.QUICK_STEPS={0,2,6}`（盲听 → 同步朗读 → 录音对比）/ `QUICK_LOOPS={1,1,0}`；`PracticeState.quick` + `stepNo()/stepTotal()/needLoops()`；更多菜单新增「快练 3 步」随时切换，主屏进度条变 3 段并标注「快练 3 步」，第 3 步录音评分后进入评分页/小结，可随时切回七步法。 |
| 6 | 使用者档位与 3 句听力自测定级 | 新增「听力自测定级」页：3 句盲听试听（`levelPlay`）+ 三档选择（泛听档 90%+ / 精练档 70–90% / 暂缓档 <70%）；即时生效并持久化 `user_level`；语料册按档位自动隐藏太难内容（精练档隐藏 B2；暂缓档只显示 A2），支持「显示全部难度（忽略档位）」一键切换，隐藏数量实时展示。 |
| 7 | LLM 真实接入（服务端代理） | `server/app.py` 新增 `POST /api/ai`（OpenAI 兼容对话补全代理）：仅从服务端环境变量 / 启动参数读取 `LLM_BASE_URL / LLM_API_KEY / LLM_MODEL`，**Key 不下发客户端、不写日志**；未配置返回 503。客户端新增 `OnlineApi.fetchHealth/fetchAi`：单词 / 整句 AI 解析优先经 `/api/ai`，按 ①–⑩ 标记分段渲染，来源标注「LLM 生成 · model」；设置页显示 LLM 状态 + 「测试 LLM 连接」；未配置 / 上游失败 / 返回空时自动降级本地模板（本地模板单词固定 6 段）。 |
| 8 | 版本与诊断 | 版本升至 **1.2.0**（`Ui.VERSION`、Manifest versionCode 3、`build_apk.sh`、`server/app.py`）；`STATE/EVT` 日志协议扩展 `quick/stepTotal/stepNo/listenOn/listenPaused/reviewN/userLevel/shelfAll/wk/baseN/llm*/ai*` 等字段；新增 `listen_play/listen_done/quick_toggle/review_*/level_pick/shelf_show_all/llm_test/ai_req/ai_resp/level_play` 事件。 |

## 3. 系统组成

```
┌─────────────────────────── 局域网 / USB 调试 ───────────────────────────┐
│  Sony BRAVIA TV (Android 12 / SDK 31, 1920×1080 override)                │
│  ┌──────────────────────────────────────────────────────────────────┐    │
│  │ com.fubao.shadow  (tv/dist/shadowing-tv.apk, ≈289 KB)            │    │
│  │  MainActivity ─ 遥控键映射 / SpeechRecognizer / ACTION_ASSIST /    │    │
│  │                 系统语音意图 / 深链 / 录音权限 / 生命周期           │    │
│  │  ShadowView   ─ Canvas 自绘 1920×1080 + 帧回调 + 触摸/鼠标命中      │    │
│  │  Pages (ui)   ─ 14 页（首页/语料册/分段/句子/跟读/难点/评分/小结/  │    │
│  │                 学习记录/设置/生词本/今日复习/泛听/自测定级）        │    │
│  │                 + 5 浮层（单词卡/AI/复读/更多/语音）                  │    │
│  │  Ui           ─ 纯 Java 状态机（页面/焦点/七步/快练/选词/AI/复习/   │    │
│  │                 泛听专注计时/档位/基线/语音指令/深链）                │    │
│  │  core (纯 Java，JVM 可测)：CorpusParser/Deck/WordResolver/         │    │
│  │        PracticeState/LoopConfig/Steps/Progress/ReviewQueue/Plan/   │    │
│  │        VocabBook/Shelf/QuoteFinder/AiTemplates/Dates/Fmt/Json/     │    │
│  │        Model/ShadowScore/VoiceCommands                             │    │
│  │  data：OnlineApi（含 /api/health、/api/ai）· ThumbLoader           │    │
│  │  audio：StreamPlayer · Recorder（16k 单声道 WAV + 50ms 能量包络）   │    │
│  │  assets：anki_deck.json（唯一随包数据资源）                         │    │
│  └──────────────────────────────────────────────────────────────────┘    │
│                 │ HTTP GET / POST（JSON / audio/mp4 Range）               │
│                 ▼                                                        │
│  macOS 宿主机：server/app.py (ThreadingHTTPServer :8765, v1.3.0)         │
│   ├─ GET  /api/health     服务与预热进度 + LLM 状态（不含 Key）           │
│   ├─ GET  /api/catalog    在线语料册（32 视频 / 14 频道 / 14 主题）       │
│   ├─ GET  /api/video/<id> 单视频全文（小节 → 句子 → 词级时间轴/音变/语块）│
│   ├─ GET  /api/stream/<id> 取流入口：触发内存缓冲 + 返回播放代理地址      │
│   ├─ GET  /api/audio/<id> 音频代理：yt-dlp 管道 → 内存 bytearray → Range  │
│   └─ POST /api/ai         LLM 解析代理（OpenAI 兼容；未配置 503）         │
└──────────────────────────────────────────────────────────────────────────┘
```

## 4. 目录结构

```
shadowing_tv/
├── 产品原型_C在线.html        交互原型（v0.7，设计参考，不参与构建）
├── 竞品分析与产品规划.html      产品规划稿
├── server/app.py             在线数据与取流 + LLM 代理服务（Python 3 标准库）
├── data/                     抓取期语料输入（youtube_corpus.json、anki_deck.json 等，不随 APK 分发）
└── tv/                       Android TV 工程根
    ├── app/
    │   ├── AndroidManifest.xml       versionCode=4 / versionName=1.3.0；queries / intent-filter
    │   ├── assets/anki_deck.json
    │   ├── res/values|drawable/
    │   └── src/core/...              纯 Java 核心库（含 ReviewQueue / Plan / ShadowScore / VoiceCommands）
    │   └── src/android/...           Android 层（ui / data / audio / MainActivity）
    ├── tests/...                     JUnit 4 单元测试（JVM 上跑 core：49 项）
    ├── tools/
    │   ├── build_apk.sh              资源 → aapt2 link → javac → d8 → 包 dex → zipalign → apksigner
    │   ├── run_unit_tests.sh         JUnitCore DataTest PracticeTest ShadowScoreTest VoiceCommandsTest ReviewQueueTest PlanTest
    │   ├── e2e_tv.py                 实机端到端自动化（adb 按键/意图 + logcat STATE/EVT 断言 + 截图）
    │   ├── mock_llm.py               本地 OpenAI 兼容 Mock LLM（验证 /api/ai 链路用，生产不启动）
    │   └── verify_llm_fallback.py    LLM 未配置 / 上游不可达 两种降级链路实机验证
    ├── dist/shadowing-tv.apk         已签名可安装包（295,521 字节 ≈ 289 KB）
    ├── build/e2e/                    最近一次 e2e 产物（report.json / summary.txt / 53 张截图）
    └── docs/                         本目录：工程说明 / 接口 / 测试报告 / 截图归档
```

## 5. 分层与工程规范

| 层 | 模块 | 职责 | 依赖约束 |
|---|---|---|---|
| 核心领域层 `core` | `Json` `Model` `CorpusParser` `Deck` `WordResolver` `PracticeState` `LoopConfig` `Steps` `Progress` `ReviewQueue` `Plan` `VocabBook` `Shelf` `QuoteFinder` `AiTemplates` `Dates` `Fmt` `ShadowScore` `VoiceCommands` | 语料解析、词库、七步 / 快练状态机、复读配置、进度 / 复习队列 / 8 周计划 / 基线、AI 本地模板与分段、评分、语音指令解析 | 仅依赖 JDK，可在 JVM 直接单测（49 个用例） |
| 数据层 `data` | `OnlineApi` `ThumbLoader` | 在线目录 / 全文 / 取流 / 健康检查 / `/api/ai` 请求、内存缓存、封面高清候选链与 LRU | 只依赖 `core` 与 `HttpURLConnection` |
| 媒体层 `audio` | `StreamPlayer` `Recorder` | 在线音频流播放（异步准备 / seek / 倍速）、录音与 50 ms 能量包络 | `MediaPlayer` / `AudioRecord` |
| 表现层 `ui` | `Theme` `Kit` `Node` `Pages` `ShadowView` | 1920×1080 绘制、焦点节点注册、滚动视口、帧循环、触摸命中 | 只读 `Ui` 状态，写操作全部回调 `Ui` |
| 控制层 | `Ui` | 单状态机：页面路由、遥控键分发、焦点 `nearest`、计时 / 步进 / 浮层、跟读评分、复习 / 泛听 / 快练 / 档位、LLM 调用与降级、语音指令、深链、日志协议 | 通过 `Ui.Host` 接口与 `MainActivity` 解耦 |
| 入口层 | `MainActivity` | 遥控键映射、沉浸式全屏、录音权限、`SpeechRecognizer`、系统助手 / 语音意图 / 深链转发、生命周期 | 组装以上各层 |

工程约定：
- **可测试性**：业务规则全部下沉 `core`（`ReviewQueue`、`Plan`、`ShadowScore`、`VoiceCommands` 等纯逻辑无 Android 依赖）；`Ui` 通过 `Host` 注入时钟 / 重绘 / 权限 / 语音 / 退出。
- **REST 风格 + 单一数据源**：在线服务是语料、音频与 LLM 解析的唯一来源；客户端不缓存到磁盘。
- **LLM 安全边界**：`LLM_API_KEY` 只存在于服务端进程环境；`/api/health` 只暴露 `configured / model / endpointHost`；`POST /api/ai` 的请求、响应、错误与日志均不含 Key；客户端未配置或调用失败时自动回退本地模板并在界面标注来源。
- **可观测性**：`ShadowTV` tag 输出 `STATE {json}`（页面 / 焦点 / 步进 / 泛听 / 复习 / 档位 / 基线 / LLM 状态等）与 `EVT {json}`（`boot/resume/stream_*/audio_start/lap/quick_toggle/shadow_start/rec_*/score/baseline/menu_*/voice_*/deeplink/intent/listen_play/listen_done/review_*/level_pick/shelf_show_all/llm_test/ai_req/ai_resp…`），实机自动化直接消费同一份结构化日志。
- **语音只在本机**：识别文字仅用于本机指令映射，不上传；调起电视助手走系统 `ACTION_ASSIST`。
- **性能**：Canvas 按需重绘；1080p 单帧绘制 `drawMs` 约 12 ms / 峰值 ≤ 75 ms（启动首帧）；在线音频走服务端内存缓冲 + Range 代理；封面 RGB_565 降采样 + 24 MB LRU。
- **视觉规范（v1.3.0）**：所有页面 / 浮层只通过 `Theme` 取色、`Kit.icon(name, cx, cy, s, color)` 取图标、`Pages.header / hint / card / panel / btnI` 绘制通用部件；页面内不再用 emoji 字符充当图标。
- **零媒体落盘**：服务端不落媒体文件；客户端唯一的本地用户数据是录音 WAV（App 私有目录，用于跟读评分与录音对比）。

## 6. 快速开始

```bash
# 1) 启动在线数据服务（后台预热 32 个视频；缓存命中约数秒就绪）
cd shadowing_tv
python3 server/app.py --port 8765 --cache /tmp/shadowing_online_cache_fresh
#    可选：接入真实 OpenAI 兼容 LLM（Key 只放服务端环境）
#    LLM_BASE_URL=https://api.openai.com/v1 LLM_API_KEY=sk-... LLM_MODEL=gpt-4o-mini \
#      python3 server/app.py --port 8765 --cache /tmp/shadowing_online_cache_fresh
#    本地验证可用 Mock LLM（另一终端）：python3 tv/tools/mock_llm.py   # :8790
#    LLM_BASE_URL=http://127.0.0.1:8790/v1 LLM_API_KEY=local-mock-key-0123456789 LLM_MODEL=mock-shadow-tutor \
#      python3 server/app.py --port 8765 --cache /tmp/shadowing_online_cache_fresh

# 2) 构建 APK（需 Android build-tools 35 / platform android-35 / JDK 17+）
cd tv
./tools/build_apk.sh            # → dist/shadowing-tv.apk（295,521 字节）

# 3) 单元测试（核心库 49 项）
./tools/run_unit_tests.sh       # → OK (49 tests)

# 4) 实机端到端（Sony TV 已在 adb 中，地址 <TV_IP>:5555）
python3 tools/e2e_tv.py         # → build/e2e/report.json（171 项断言 / 53 张截图，含 2 张降级场景）

# 5) LLM 降级链路验证（会临时重启 8765 服务，结束后自动恢复 Mock 配置）
python3 tools/verify_llm_fallback.py   # → build/e2e/llm_fallback_report.json（11 项断言）

# 6) 安装到电视
adb -s <TV_IP>:5555 install -r dist/shadowing-tv.apk
```

Android 层默认在线服务地址 `http://<HOST_IP>:8765`（`OnlineApi.DEFAULT_BASE`）。

## 7. 遥控器 / 语音操作速查

| 按键 / 入口 | 作用 |
|---|---|
| 首页卡片 | 继续上次 / 开练下一节 / 在线语料册；快捷卡片：在线语料册 · 泛听模式 · 今日复习（显示到期数）· 听力自测定级（显示档位）；下方：生词本 · 学习记录 · 设置与诊断 |
| ↑ / ↓ | 跟读主屏：↑ 进选词模式（↓ 退出）；页面 / 浮层内移动焦点 |
| ← / → | 跟读主屏：在 4 个胶囊间移动（行首 / 行尾切句）；筛选胶囊、卡片网格、页面按钮同行 / 同列移动 |
| OK / ENTER | 执行焦点动作；跟读主屏：播放 / 暂停；确认步（4/6/7）：进难点屏 / 进单练 / 开始·结束录音；录音中按 OK 结束并评分 |
| 更多 ▾ / 菜单键 | 二级菜单 7 项：字幕 / 语速 / 选词查词 / AI 讲整句 / **复读次数 / 快练 3 步** / 语音助手 |
| T / M / V | T 复读次数浮层；M 录音；V 语音指令浮层（电视系统语音识别 + 交给电视助手） |
| 泛听页 | OK 暂停 / 继续（暂停不计专注）· → 下一节 · 切到跟读练这句 · 回首页 · 返回键离开并停止；进入即自动连播 |
| 今日复习页 | ←→ 在 原声带读 / 记住了 / 忘了 间移动，OK 执行；空态 OK 回首页 |
| 自测定级页 | ↑↓ 选档位（泛听档 / 精练档 / 暂缓档），OK 即时生效；→ 到试听句 / 回首页 / 语料册 |
| 语料册档位条 | ↑ 到档位条：「显示全部难度（忽略档位）」切换；→「听力自测定级」重测 |
| 底部键帽提示 | 每个页面 / 浮层底部胶囊条里的键帽即当前可用按键（`←→↑↓` 移动 · `OK` 执行 · `返回` 回退 · `T/M/V` 等），随页面与焦点上下文变化 |
| 返回 | 逐层返回：提示词 → AI 解析 → 单词卡 → 选词 → 浮层 → 跟读主屏 → 小节清单 → 视频 → 语料册 → 首页；复习 / 泛听 / 自测定级 → 首页 |
| 1–9 / 0 | 首页 / 语料册 / 视频分段 / 句子清单 / 跟读主屏 / 难点屏 / 评分对比 / 小结 / 学习记录 / 设置与诊断 |
| 系统语音搜索 | `MEDIA_PLAY_FROM_SEARCH` / `ACTION_SEARCH` 把 query 交给本应用执行（跟读评分、查词 abandon、**泛听模式、快练、开始复习、记住了、忘了、听力自测、8周计划**、打开电视助手…） |
| 深链 | `shadowingtv://shelf`、`practice`、`compare`、`words`、`home`、**`listen`、`level`、`review`**、`shadow` … |

> 说明：本机 Sony 电视的遥控器语音键（KEYCODE_VOICE_ASSIST / 231）会被系统桌面语音助手拦截（logcat `HomeWatcherReceiver: reason: assist`），因此应用内用 **V 键**、**菜单键 → 更多 → 语音助手** 作为等价入口；`KEYCODE_ASSIST` 也已映射。

## 8. 相关文档

- [在线数据服务 API](API.md)（含 `POST /api/ai` 与 LLM 配置）
- [测试与性能报告](TEST_REPORT.md)（v1.4.0 · 49 单测 + 服务端 764 门全量就绪 + 整句切分 A/B 评测；实机 e2e 待设备网络恢复后补跑）
- 实机截图：`docs/screenshots/`（53 张，1920×1080：e2e 步骤 01–51 + LLM 降级 52–53）
- 原始结果：`docs/test-artifacts/report.json`、`summary.txt`、`e2e_final_run.log`、`llm_fallback_report.json`、`llm_fallback_run.log`
