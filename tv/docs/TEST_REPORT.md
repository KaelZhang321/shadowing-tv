# 测试与性能报告（v1.4.0 · 实机验证 + 全站语料验证）

测试日期：2026-12-22 01:49–01:54
被测包：`tv/dist/shadowing-tv.apk`（295,521 字节 / 约 289 KB，versionCode 4 / versionName 1.3.0，minSdk 21 / targetSdk 35，自签名；SHA-256 `881359527efc4894cb33a9294e9255a3289cb3732d3b8df677b628cb237ea4a2`）
实机：Sony BRAVIA 4K VH22（Android 12 / SDK 31），`<TV_IP>:5555`，`wm size` 物理 3840×2160 → override 1920×1080
服务端：macOS 宿主机 `server/app.py` v1.3.0 @ `<HOST_IP>:8765`，`/api/health` → `videosReady=32 / videosTotal=32 / errors={}`；LLM 走本地 Mock（`127.0.0.1:8790`，`mock-shadow-tutor`）
自动化：`tv/tools/e2e_tv.py`（adb 遥控按键 + 系统意图 + logcat `ShadowTV` 结构化 `STATE / EVT` 断言 + 截屏）、`tv/tools/verify_llm_fallback.py`（两种降级链路）

## 0. v1.4.0 增量验证（2026-12-22 07:0x–07:3x）

被测包：`tv/dist/shadowing-tv.apk`（**275,041 字节** / 约 269 KB，versionCode 5 / versionName **1.4.0**，minSdk 21 / targetSdk 35，自签名；SHA-256 `15750991c7293cd7f6528b8d656b368b0fefbe65dedeb92fa5670b5defddb53e`）
服务端：macOS 宿主机 `server/app.py` **v1.4.0** @ `<HOST_IP>:8765`，`--cache /tmp/shadowing_online_cache_fresh`；`/api/health` → `videosReady=764 / videosTotal=764 / errors={}`；启动后约 20 s 完成 764 门语料装配；LLM 走本地 Mock（`127.0.0.1:8790`，`mock-shadow-tutor`）。

| 验证项 | 结果 |
|---|---|
| 单元测试 `tv/tools/run_unit_tests.sh` | **49/49 通过**（`DataTest` 语料断言已改为与全站语料自洽 / 动态计算） |
| 构建 `tv/tools/build_apk.sh` | 通过（aapt2 → javac → d8 → zipalign → 签名） |
| 服务端全量就绪 | **764/764**，`errors={}`；含 1 门仅自动字幕课程的 `corpus_fallback` 兜底 |
| `/api/catalog` | 1,482,549 字节 / **59 ms**，764 个视频；`meta` 20,000+ 句 / 137,261 s |
| `/api/video/<id>`、`/api/stream/<id>`、`/api/audio/<id>` | 抽样 + 音频预热：`/api/audio/HHLfkHkUc14` 200 / 5.9 s / 5,152 KB |
| 整句切分 A/B（`tools/eval_sentence_split.py`，120 门课） | 整句率 76.6→76.9%、逗号结尾 8.4→5.9%、碎片 44→3、相邻重叠 25→0、末词距句尾 1299→599 ms、尾音<120ms 4.0→0.3%（详见 README §0.3） |
| 全站目录一致性 | `parroto_catalog.json` 1712 门 / `parroto_video_ids.json` 1068 命中 / `youtube_corpus.json` 764 门可播；排除 196 下架私有 + 72 无英文字幕 + 39 字幕 429 限流 + 3 地区/不可用，如实统计 |
| 实机 e2e `tv/tools/e2e_tv.py`（171 断言） | **待补跑**：数量断言已动态化（从 `/api/catalog` 取规模与 CEFR 分布）、`nac` 协议已加；本轮执行时电视侧出现 `failed to connect to /<HOST_IP>:8765 after 8000ms`，排查为电视上 Clash VPN 干扰，停用后仍未恢复，随后 `svc wifi disable` 导致 adb over Wi-Fi 断开、电视离线（`adb devices` 为空）。设备网络恢复后执行 `adb connect <TV_IP>:5555` 再跑 `python3 -u tools/e2e_tv.py` 即可 |
| LLM 降级 `tv/tools/verify_llm_fallback.py`（11 断言） | **待补跑**（同样依赖实机 adb；版本断言已更新为 `serverVer=1.4.0`） |

> 说明：本节如实区分「已在本轮跑通」与「待设备恢复后补跑」，未以旧版 v1.3.0 的 171/171 结果冒充本轮实机结论。下方第 1–7 节为 v1.3.0 实机基线报告，保留作回归参照。

## 1. 结果总览

| 测试层级 | 用例数 | 结果 |
|---|---|---|
| 核心库单元测试（JUnit 4，`tv/tools/run_unit_tests.sh`） | 49（`DataTest` 12 + `PracticeTest` 16 + `ShadowScoreTest` 7 + `VoiceCommandsTest` 6 + `ReviewQueueTest` 4 + `PlanTest` 4） | **49 / 49 通过** |
| 实机端到端（冷启动，`tv/tools/e2e_tv.py`） | 171 项断言 / 53 张截图 | **171 / 171 通过** |
| LLM 降级链路（`tv/tools/verify_llm_fallback.py`） | 11 项断言 | **11 / 11 通过** |
| 构建 | aapt2 link → javac（--release 8）→ d8 → zipalign → apksigner | 通过（`apksigner verify` OK） |

产物归档（`tv/docs/`）：
- 断言清单 `test-artifacts/summary.txt`（172 行，171 PASS），原始结果 `test-artifacts/report.json`
- 完整运行日志 `test-artifacts/e2e_final_run.log`
- LLM 降级验证：`test-artifacts/llm_fallback_report.json`、`test-artifacts/llm_fallback_run.log`
- 截图 `screenshots/01_home.png … 53_llm_upstream_fallback.png`（53 张：e2e 51 张 + 降级验证 2 张）

## 2. v1.3.0 UI / UX 改造验证（只改绘制层，交互行为零回归）

| 改造项 | 实现 | 实机验证 |
|---|---|---|
| 配色体系 | `Theme` 重写：墨蓝深底 `#0A1017 / #0E1822`，表面 `#15212D / #1D2C3B / #25374A`，文字 `#F6F2EA / #CFDAE4 / #9AABBA`，强调橙 `#FF8B4B` / 青 `#45D6C3` / 紫 `#B39DFF` / 琥珀 `#FFC65C` / 红 `#FF6E6A`；`levelColor` 档位色（A 青 · B1 琥珀 · B2 橙 · C1 紫）；背景加薄荷 / 暖橙氛围光与底部暗角 | 53 张实机截图（`screenshots/`）逐页核对，无低对比文字或色块冲突 |
| 矢量图标集 | `Kit.icon(name, cx, cy, s, color)` 纯 Canvas Path 绘制 33 个图标（play / pause / stop / mic / replay / next / prev / 方向箭头 / chevron / check / close / plus / minus / menudots / cc / speed / search / spark / loop / bolt / voice / library / clock / headphones / signal / chart / gear / book / home / tv / prompt）；页面中 emoji 字符图标全部移除 | 首页快捷卡（library / headphones / clock / signal）、底部按钮（book / chart / gear）、主屏 4 胶囊（replay / pause / mic / menudots）、更多菜单 7 行、单词卡 4 按钮、复习 3 操作、定级试听、语音浮层均显示矢量图标；e2e 未发现 emoji 残留导致的节点/文案变化 |
| 10-foot 焦点环 | 外发光 + 4.5px 深色对比外圈 + 4.5px 橙环 + 1.6px 内侧亮线（`focusRing`） | 焦点位于亮色封面、橙色主按钮、深色面板上均清晰可辨（01 / 04 / 08 / 10 / 21 / 42 号截图） |
| 按钮体系 | `btnI(icon, …, primary, active)`：主按钮橙渐变 + 投影 + 内高光（深色字与图标）、次按钮深蓝底描边、激活态橙描边；图标 + 文字整体居中并自动省略 | 全部按钮文字与图标在按钮内居中、无溢出；节点位置尺寸与原实现一致 |
| 键帽提示条 | `hint()` 解析 `‹…›` 标记：胶囊半透明底 + 等宽键帽（`←→↑↓`、`OK`、`返回`、`T`、`M`、`V`、`1–9/0` 等），20 处页面 / 浮层提示统一 | 首页、语料册、主屏、难点屏、评分对比、小结、复习、泛听、定级、设置、生词本、学习记录、各浮层底部提示均为键帽样式，未压内容 |
| 卡片 / 浮层层次 | `card()` 投影 + 渐变 + 亮边 + 内高光；`panel()` 双层投影 + 渐变面板 + 亮边；遮罩 `#E0060B11`；`header()` 橙竖条 + 16px 眉题 + 38px 标题 + 18px 副标题，全部页面统一 | 首页 / 学习记录统计卡顶部彩色强调条、复习到期项橙条、定级单选圆、语料册档位色 chip 均正常 |
| 绘制缺陷修复 | ① `gradRound/fillRoundGrad` 未重置 Paint 颜色，残留 alpha 使部分主按钮渐变压暗（「回首页 / 下一节 / 完成 / 暂停泛听 / 重新加载」等呈暗褐色）→ 渐变前 `setColor(0xFFFFFFFF)`；② 设置页页脚 y 948→932 避开底部键帽条；③ `icon("next")` 三角第三点坐标修正 | 修复后重编：48 号复习页「回首页」、23 号小结「下一节」、42 号泛听「暂停泛听」、34 号设置「重新加载」均为亮橙主按钮；设置页页脚不再被键帽条遮挡 |
| 回归安全性 | 未改动任何 `reg(action, data, label, 位置, 尺寸)` 的 action / data / label 与注册顺序，未改 `Ui.java` 状态机 | 171 项 e2e 断言**不改一行原样通过**；49 项单测通过；11 项 LLM 降级通过 |

## 3. 对照 PRD 补齐的 8 项（v1.2.0 实现范围 · 本轮回归通过）

| # | PRD 能力 | 实现要点 | 实机验证 |
|---|---|---|---|
| 1 | 明日复习队列 | `ReviewQueue`：间隔 `1→3→7→15` 天，4 轮掌握移出；`Progress` 持久化；小结词块自动入队；今日复习页：原声带读 / 记住了 / 忘了 | 节 3（09.4） |
| 2 | 排课「易 / 难交替」 | `Plan.nextSection`：优先未完成且难度与当前节不同的小节，否则最近未完成；全完成切下一视频 | 单测 `PlanTest` |
| 3 | 8 周计划 / 每周 ≥4 次 / 每次 ≥10 分钟 / 4 周基线 | `WEEK_TARGET=4 / DAY_TARGET_MIN=10 / PLAN_WEEKS=8 / BASELINE_EVERY_DAYS=28`；学习记录页重写（统计卡 + 打卡柱状图 + 基线对比卡）；有效录音自动采样基线 | 节 3（09.2 后学习记录、09.6、09.7 重启保留） |
| 4 | 泛听模式 | 连续播放（句 → 节 → 视频末尾停）；只累计真实播放时的专注时间（暂停 / 返回 / 切后台不计时）；不计遍数、不评分 | 节 3（09.2） |
| 5 | 快练 3 步 | `Steps.QUICK_STEPS={0,2,6}` + `QUICK_LOOPS={1,1,0}`；主屏进度条 3 段；第 3 步录音评分；可随时切回七步法 | 节 3（09.3、09.5） |
| 6 | 使用者档位 / 3 句自测定级 | 3 句试听 + 三档（泛听 90%+ / 精练 70–90% / 暂缓 <70%）；语料册按档位隐藏（全部 32 · 精练 24/隐 8 · 暂缓 8/隐 24），可「显示全部难度」 | 节 3（09.1） |
| 7 | LLM 真实接入（服务端代理） | `POST /api/ai` + `GET /api/health.llm`；Key 仅服务端环境变量；客户端分段渲染 + 来源标注 + 设置页测试连接 + 失败降级本地模板 | 节 8 设置页 + 降级验证 11/11 |
| 8 | 版本与日志协议 | 1.2.0 引入（`STATE/EVT` 扩展快练 / 泛听 / 复习 / 档位 / 基线 / LLM 字段与事件）；v1.3.0 起版本号 1.3.0（versionCode 4） | 全部断言基于该协议 |

## 4. 单元测试（49 项，全部通过）

- `DataTest`（12）：JSON 解析/转义；语料解析（32 视频 / 14 频道 / 14 主题 / 3,186 句 / 530 预览句 / 16,881 秒；B1=16 / B2=8 / A2=8）；小节/句子/词级时间轴/音变/语块；`Deck` 词库；`WordResolver`（`are → be` 等）；`LoopConfig` 1–8 边界与预设（每步 3 遍 = 12）；`Steps` 七步 / 快练 3 步（`QUICK_STEPS={0,2,6}`、`QUICK_LOOPS={1,1,0}`）；`Progress` / `VocabBook` / `Shelf` / `Dates` / `Fmt`；`AiTemplates` 单词 6 段、整句 5 段、`splitLlm` 分段；**新增 `aiWordSectionsAlwaysSix`：无原句语境（语音查词 / 词库直查）时本地单词模板仍固定 6 段（第 ⑤ 段说明当前无关联语境）**。
- `PracticeTest`（16）：`PracticeState` 步进、自动步遍数循环、确认步停住、`hardDone` 衔接、`onLapComplete`、切换句子重置、录音进第 7 步、**快练模式（`toggleQuick` / `stepNo` / `stepTotal` / `needLoops` / 第 3 步录音后完成与评分页衔接 / 保留与切回七步法）**、`QuoteFinder` 语境查找、AI 段落。
- `ShadowScoreTest`（7）：满分/标准录音 → 90+ 且五维之和 = 总分；静音 / 低于阈值 → `valid=false, total=0, grade="未检测到人声"`；起音过晚/过早扣分；时长过短扣分；停顿过多扣分（`pauseCount`）；等级边界；建议 ≤ 3 条且确定性。
- `VoiceCommandsTest`（6）：**新增泛听模式 / 快练 / 开始复习 / 记住了 / 忘了 / 听力自测 / 8周计划 / 解释整句 / AI 讲整句等指令映射**；原有查词、暂停继续、字幕/语速/复读/难点屏/选词/回首页/打开电视助手；空串与无关文本 → `unknown`；帮助；`EXAMPLES` 全部可解析。
- `ReviewQueueTest`（4）：**新入队当天到期（stage 0，间隔 1 天）；记住了按 1→3→7→15 推进；第 4 轮掌握移出；忘了回到今天（stage 0）且 `due=now`；持久化序列化往返**。
- `PlanTest`（4）：**易/难交替选择下一节；同难度退化到最近未完成；全部完成切下一视频第 1 节；无可用小节返回空/单节视频保持**。

## 5. 实机端到端（171 项断言，全部 PASS）

前 8 节（0–8）沿用并回归通过 v1.1.0 的 109 项（安装冷启动、在线语料册 32 视频 / 14 频道筛选 / 16:9 封面、跟读主屏自动七步、更多二级菜单、难点屏、跟读评分、语音打通、设置诊断 / 学习记录 / 生词本 / 深链 / 重启持久化），本轮（v1.3.0）数值：`versionName=1.3.0`、`serverVer=1.3.0`、首页导航节点 `['resume','today','shelf','shelf','listen','reviewOpen','levelTest','words','stats','settings']`、冷启动至目录就绪 **864 ms**、`resolveMs=0 / prepareMs=97 / firstAudioMs=246`、`drawMs 12 / 峰值 75`、`frames=918`、`streamErrCnt=0`、`deckMs=44 / corpusMs=213`。

第 9 节（62 项新增断言）按实机日志摘录：

**9.1 听力自测定级与档位隐藏**
- 首页快捷卡片 →「听力自测定级」；页面节点 `levelPick×3 + levelPlay×3 + levelBack + shelf`；首次进入 `userLevel=0, sents=3, foc=0`（默认焦点 = 档位 1 泛听档）。
- 选「精练档（70–90%）」：`EVT level_pick {level:2, shelfLevel:"全部"}`，`userLevel 0→2`；语料册 `count=24 hidden=8`（隐藏 8 个 B2）；再进自测定级默认焦点 `foc=1`（当前档位）。
- 语料册档位条「显示全部难度（忽略档位）」：`shelfAll=true → count=32 hidden=0`；再按恢复 `count=24 hidden=8`。
- 选「暂缓档（<70%）」：`userLevel 2→3`，语料册只显示 A2 `count=8 hidden=24`；返回首页后首页卡片显示 `level=2`（精练档）。

**9.2 泛听模式（连续播放 + 专注计时）**
- 进入即播：`EVT listen_play {vid:"HHLfkHkUc14", sec:1, s:0, durMs:1560}`；状态 `on=true paused=false stream=ready`；不进入七步法（`stepTotal=7 quick=False`）。
- OK 暂停：`listenPaused=true`，暂停 **10 秒**内无 `listen_play`、当前句不变（`s=1→1`）；OK 继续后自动连播到下一句。
- 返回键离开 → 首页并停止播放。
- **专注计时**：进入前 `focusSec=82`，退出后 `focusSec=90`，**`delta=8 s`**（播放约 5–7 秒 + 计整秒；暂停的 10 秒未计入——若暂停也计时则 ≥14 秒），`todayMin=1→2`；学习记录同步 `focusSec=90 doneSecs=1 wk=1 planWeek=1`。

**9.3 快练 3 步**
- 更多菜单 7 项 + 返回（`n=8`），焦点 5 =「快练 3 步」；OK：`EVT quick_toggle {quick:true, s:0}`，`stepNo=1/3 stepName=盲听`，自动播放。
- 盲听 1 遍自动进第 2 步「同步朗读」（`step=2 stepNo=2/3`，`EVT lap {step:0, act:1, quick:true}`）；同步 1 遍后停在第 3 步确认（`stepNo=3/3 stepName=录音对比 fl=开始录音`）。
- 第 3 步 OK → `EVT rec_start purpose=record` → 录音结束：`rec_done {durMs:2600, avgDb:-65, onsetMs:-1}` → `score {valid:false, total:0, grade:"未检测到人声", quick:true, purpose:"record", refDurMs:1560, recDurMs:2600}` → 自动进评分页。
- 本机麦克风无有效人声 → `baseline=false baseN=0`（**不采样基线、不编造数据**）；评分页「完成」→ 小结 `chunks=5 reviewed=1 done=2`。

**9.4 今日复习队列**
- 小结「今日复习」按钮可达 → 复习页 `na=['reviewPlay','reviewKnow','reviewForgot','reviewBack']`，`items=1 due=0 shown=1 stage0=1 firstDue=1 firstStage=0`（今日加入 · 第 1 轮间隔 1 天 · 明天到期）。
- 「原声带读」：`EVT review_play {vid:"HHLfkHkUc14", startMs:1350, durMs:730, text:"How are you"}`（在线播放原句）。
- 「记住了」：`firstDue=3 firstStage=1`（第 2 轮 · 间隔 3 天，仍在队列）；「忘了」：`firstDue=0 firstStage=0` 回到今天到期 `due=1`。
- 连续「记住了」4 次：`[(mastered=false,left=1) ×3, (mastered=true,left=0)]`（1 → 3 → 7 → 15 天，第 4 轮掌握移出）；空态 `na=['reviewBack']`、焦点自动落到「回首页」`fa=reviewBack`、`items=0 firstStage=-1`。
- 回首页：今日复习卡片归零 `reviewN=0 reviewDue=0`。

**9.5 快练保留与切回七步法**
- 离开小结再进跟读主屏：`quick=1 stepNo=3/3 stepName=录音对比`（快练状态保留）；菜单再按「快练 3 步」：`EVT quick_toggle {quick:false, s:0}` → `stepNo=1/7 stepName=盲听 3 遍`。

**9.6 语音新指令（系统意图 `MEDIA_PLAY_FROM_SEARCH`）**
- 「泛听模式」→ `cmd=listen` 进入泛听页连续播放（浮层关闭）；「快练」→ 从首页直接进跟读主屏并开启快练（`quick=1 stepNo=1/3`）；再说一次「快练」→ 切回七步法（`quick=0 stepNo=1/7`）。
- 「开始复习」→ 今日复习页（空态）；「听力自测」→ 自测定级页（当前档位精练档 `foc=1`）；「8周计划」→ 学习记录页（第 1/8 周 · 本周 1/4 次）。

**9.7 深链与重启持久化**
- 深链：`shadowingtv://listen` → 泛听页自动播放；`level` → 自测定级页（保留档位）；`review` → 复习页空态。
- `am force-stop` 重启后：复读预设 `3,3,3,3=12`；`videos=32 vocab=1 done=2 level=2 wk=1/4 planWeek=1 todayMin=2 reviewN=0 reviewDue=0`；`baseN=0`；`focusSec=114` 前后一致；LLM 仍 `llm=true mock-shadow-tutor`；语料册按精练档 `count=24 hidden=8 shelfAll=false`。

## 6. LLM 链路与降级验证（11 项，全部通过）

**e2e 内（Mock LLM 已配置）**
- 首页启动 `/api/health`：`llm=True model=mock-shadow-tutor`（客户端不持有 Key）。
- 单词卡 AI 解析：`EVT ai_req {kind:"word", seq:1, model:"mock-shadow-tutor", promptChars:190}` → `EVT ai_resp {source:"llm", seq:1, model:"mock-shadow-tutor", chars:154, secs:5, ms:13}`；单词卡 6 段、来源标注 `LLM 生成 · mock-shadow-tutor`。
- 整句 AI 讲解：`ai_req {kind:"sent", seq:3, promptChars:183}` → `ai_resp {source:"llm", chars:158, secs:5, ms:2}`（整句 5 段）。
- 设置页：`llm=1 llmModel=mock-shadow-tutor llmHost=127.0.0.1:8790 serverVer=1.3.0`；「测试 LLM 连接」→ `EVT llm_test {ok:true, model:"mock-shadow-tutor", ms:1, chars:158}`。

**`verify_llm_fallback.py`（真机双场景）**

| 场景 | 服务端配置 | 实测结果 |
|---|---|---|
| A 未配置 | 无 `LLM_BASE_URL / LLM_API_KEY` | `/api/health llm.configured=false`（`model=gpt-4o-mini, endpointHost=""`）→ 冷启动客户端 `llm=false` → 单词 AI 解析不走 `/api/ai`（`ai_req=0`）直接本地模板 `aiSrc=local aiSecs=6 aiErr=""` → 设置页 `llm=0 llmTestMs=-1` → 「测试 LLM 连接」`llm_test {ok:false, err:"not_configured"}`，页面不崩、保持 `llm=0` |
| B 已配置但上游不可达 | `LLM_BASE_URL=http://127.0.0.1:1/v1` + Key | `/api/health llm.configured=true model=unreachable-model endpointHost=127.0.0.1:1` → 客户端 `llm=true` → 真实 `POST /api/ai` → 服务端 502 `llm_upstream_error` → 客户端 `ai_resp {source:"local", err:"HTTP 502 llm_upstream_error URLError: <urlopen error [Errno 61] Connection refused>"}`，回退本地模板 `aiSrc=local aiSecs=6`（单词仍 6 段），`llm` 保持 true |
| 恢复 | Mock LLM `127.0.0.1:8790` | `/api/health ready=true llm.configured=true model=mock-shadow-tutor` → 应用首页 `llm=true mock-shadow-tutor` |

> 说明：**LLM 输出质量由真实模型决定，本轮用 Mock 只验证链路（代理、鉴权、超时、分段、来源标注、降级）**；未使用任何真实商用 LLM Key，因此不对真实模型回答质量作断言。`server/app.py` 对真实 OpenAI 兼容端点（`{LLM_BASE_URL}/chat/completions`，`temperature 0.4 / max_tokens 900 / timeout 25 s`）的调用代码与 Mock 走同一条路径。

## 7. 性能实测（v1.3.0）

| 指标 | 实测值 | 说明 |
|---|---|---|
| 首页冷启动 → 在线目录 32 视频就绪 | **864 ms** | 服务端已预热；`corpusMs` 213 ms |
| 在线取流 `resolveMs` / `prepareMs` | 0 ms / **97 ms** | 复用服务端内存缓冲（热态；服务端拉流 4,053 ms / 5,152 KB 已提前完成） |
| 首帧出声 `firstAudioMs` | **246 ms** | 进入跟读主屏自动播放 |
| `drawMs` 最近 / 峰值（1080p 自绘） | **12 ms / 75 ms** | 峰值出现在启动首帧；918 帧均值 < 15 ms（新增矢量图标与投影后与原实现持平） |
| `streamErrCnt` / `micErr` | 0 / 空 | 整轮 e2e 无取流错误、无麦克风初始化错误 |
| 主动作耗时 | `deckMs=44`、`review_play` 即时 | 词库装载、复习原声定位均为毫秒级 |
| 内存 / 流量 | 服务端缓存最近 3 个视频（LRU，单视频 ≤ 64 MB）；客户端不落盘媒体 | 首个测试视频 5,152 KB |

服务端拉流稳定性：测试期间观测到 YouTube 对 `yt-dlp` 音频下载偶发短时 `403 Forbidden`（连续重试可能整段窗口失败，窗口过后恢复）。本轮将服务端拉流重试由 3 次/0.6 s 间隔改为 **6 次、递增退避（0.4/0.8/1.2/1.8/2.5 s）**，并在 01:20 实测恢复（第 1 次即成功，4,370 ms）；同时修正 `/api/audio` 失败时访问日志误记 `200` 的问题（现如实记 `502`）。

## 8. 发现并修复的缺陷

| # | 现象 | 根因 | 修复 |
|---|---|---|---|
| 1 | 泛听页暂停后专注时间仍增长；切后台 / 离开 / 播放出错也计时 | 进入页面记起点、退出时一次性结算 | 改为 `listenFocusResume / listenFocusPause / flushListenFocus` 状态机：仅播放期间累计，暂停 / 切后台 / 出错 / 离开即停表，实测暂停 10 s 后 `delta=8 s` |
| 2 | 从更多菜单开启快练后，第 3 步按 OK 不开始录音 | `menuItem("quick")` 关闭菜单后焦点仍在 `menuItem`，未回到主按钮 `primary` | `menuItem("quick")` 置 `foc=1`（主操作），第 3 步 OK 正常触发 `rec_start purpose=record` |
| 3 | 复习队列最后一项「掌握了」后焦点悬空 | 队列项减少后 `foc` 超出新节点范围 | `reviewKnow` 中按剩余项重算并夹取焦点，空态自动落到 `reviewBack` |
| 4 | 语音查词 / 词库直查（无原句语境）的本地单词解析只有 1 段，与跟读页 6 段不一致 | `AiTemplates.wordSections` 第 ⑤ 段依赖 `ctxS != null` | 无语境时补 ⑤ 段说明并保留 6 段结构；新增单测 `aiWordSectionsAlwaysSix` |
| 5 | 服务端拉流多次在数秒内全部 403 失败，e2e 首节超时 | YouTube 短时抖动窗口内 3 次 / 0.6 s 重试全部落在窗口内 | 重试 6 次 + 递增退避；失败时仍按 502 返回并提示重试 |
| 6 | `/api/audio/<id>` 失败时访问日志记 `200` | `_serve_audio` 内部 `_send(502)` 但外层 `code` 未更新 | `_serve_audio` 返回状态码，外层日志如实记录（实测日志 `502 2273ms`） |
| 7 | （v1.3.0 新 UI）部分主按钮呈暗褐色、对比度不足（回首页 / 下一节 / 完成 / 暂停泛听 / 重新加载等） | `gradRound / fillRoundGrad` 只设 shader 未重置 Paint 颜色，沿用上一次 `setColor` 残留的 alpha（如 0x4D）把橙色渐变压暗 | 两个渐变方法绘制前 `p.setColor(0xFFFFFFFF)`；修复后重编 APK，171 项 e2e 与降级验证全部重跑通过 |
| 8 | 设置页页脚文字被底部键帽提示条压住 | 页脚 y=948 与胶囊条上沿重叠 | 页脚上移至 y=932 |
| 9 | LLM 降级验证脚本重启 8765 服务后继承终端代理变量，影响服务端 yt-dlp 拉流 | 子进程 `env = dict(os.environ)` 未剔除 `HTTP(S)_PROXY` | `verify_llm_fallback.py` 重启服务时剔除代理变量（仅测试脚本；服务端本身不假定无代理） |

（v1.2.0 的 6 项与 v1.1.0 的 12 项缺陷见历史记录；本轮全部回归通过。服务端拉流重试 6 次 + 递增退避与 `_serve_audio` 状态码修正沿用 v1.2.0。）

## 9. 已知限制与说明

- **跟读评分是本地声学信号模型，不是音素级/AI 发音评测**：按 50 ms 帧能量包络、起音延迟、时长完整度、停顿占比、与原句节奏相关度 5 维给出 0–100 分与等级；不联网、不调用 LLM、不排名。
- **本台 BRAVIA 测试机麦克风为静音电平**：两轮录音（跟读 4,200 ms `avgDb=-64`、快练 2,600 ms `avgDb=-65`）链路正常但无有效人声 → 评分如实 `valid=false, total=0, grade=未检测到人声`；因此 **基线采样未触发（`baseN=0`）、基线对比卡显示「暂无有效基线」**，学习记录中基线对比数据为 0 是如实结果而非缺失；有效人声下的分数区间由 `ShadowScoreTest` 覆盖，带可用麦克风的设备可直接看到真实得分与基线写入。
- **在线依赖与 YouTube 抖动**：语料 / 音频全部在线获取；冷态首次进入某视频需服务端拉流（通常 4–10 s，受 YouTube 链路波动）；测试期间出现过 YouTube 短时 403 窗口（约 2 分钟），已用重试 + 退避缓解，极端网络下客户端会收到 502 并提示「在线流播放出错 · 按 OK 重试」。
- **LLM**：本轮未接真实商用模型，仅 Mock 验证链路与两种降级；真实 LLM 的响应时延、内容质量与配额取决于所配置的供应商；`POST /api/ai` 上游超时 25 s、客户端读取超时 32 s，超时同样回退本地模板。
- **电视语音识别链路**：本机已绑定 Sony `VoiceRecognitionService`（`start(zh) → ready → speech_begin`），无外部人声输入时约 6 秒超时提示；指令解析与执行闭环通过系统语音意图 `MEDIA_PLAY_FROM_SEARCH` 全链路实测（含本轮新增 8 条指令）。真人对遥控器说话的实际识别准确率取决于 Sony 识别服务与麦克风，本报告不对此作断言。
- **电视自带智能助手**：`ACTION_ASSIST` 可真实拉起 Sony `com.sony.dtv.searchapp/com.sony.dtv.assist.AssistProxyActivity`；本应用不伪造其能力。
- **语料口径**：32 个真实 YouTube 视频（人工 CC 对齐自动字幕），14 频道 / 14 主题 / 96 节 / 3,186 句 / 16,881 秒；难度为启发式估算（wpm + 长词占比 + 平均句长），非官方 CEFR。
- **App 包内容**：仅内置 `assets/anki_deck.json`（词库）与界面资源；不包含任何语料、字幕、音频素材。

## 10. 复现

```bash
cd shadowing_tv
# 终端 1：Mock LLM（可选，仅验证链路）
python3 tv/tools/mock_llm.py --port 8790
# 终端 2：在线服务（带 Mock LLM 配置；真实 LLM 换成真实 LLM_BASE_URL / LLM_API_KEY）
LLM_BASE_URL=http://127.0.0.1:8790/v1 LLM_API_KEY=local-mock-key-0123456789 LLM_MODEL=mock-shadow-tutor \
  python3 server/app.py --port 8765 --cache /tmp/shadowing_online_cache_fresh
cd tv
./tools/run_unit_tests.sh                 # OK (49 tests)
./tools/build_apk.sh                      # dist/shadowing-tv.apk (295,521 字节 · versionCode 4 / 1.3.0)
python3 tools/e2e_tv.py                   # 171 / 171 通过，产物写入 build/e2e/（53 张截图）
python3 tools/verify_llm_fallback.py      # 11 / 11 通过（会临时重启 8765 服务，结束恢复 Mock 配置）
```
