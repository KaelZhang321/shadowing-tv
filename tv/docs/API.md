# 在线数据服务 API（server/app.py）· v1.4.0

- 基址：`http://<宿主机局域网 IP>:8765`（当前实机：`http://<HOST_IP>:8765`）
- 协议：HTTP/1.1，JSON（UTF-8，`Cache-Control: no-store`，`Access-Control-Allow-Origin: *`）
- 媒体：`audio/mp4` 字节流，支持 `Range: bytes=start-end` / `bytes=start-` / `bytes=-suffix`
- 日志：标准输出 `[HH:MM:SS] ...`，含请求路径、状态码、耗时与媒体缓冲统计；LLM 调用只记 `kind / model / 字数 / 耗时`，**不记 Key、不记完整提示词**
- 端点：`GET /`、`GET /api/health`、`GET /api/catalog`、`GET /api/video/<id>`、`GET /api/stream/<id>`、`GET /api/audio/<id>`、`POST /api/ai`

## 1. `GET /api/health`

服务与后台在线抓取（字幕/元数据 → 语料装配）进度；v1.2.0 起附带 LLM 配置状态（只报是否配置 / 模型名 / 上游主机，不含 Key）；v1.4.0 服务端接口与字段不变，仅版本号、语料规模（764 门 / 274 频道 / 28 主题）与 `corpus_fallback` 兜底逻辑更新。

```json
{"ok":true,"service":"shadowing-online","version":"1.4.0","ready":true,"building":false,
 "videosReady":764,"videosTotal":764,"errors":{},"uptimeSec":3593,"serverTime":"2026-12-22T00:17:31+08:00",
 "llm":{"configured":true,"model":"mock-shadow-tutor","endpointHost":"127.0.0.1:8790",
        "note":"API Key 仅保存在服务端环境变量，不下发客户端、不写日志；未配置时客户端回退本地模板"}}
```

| 字段 | 含义 |
|---|---|
| `ready` | 预热完成（32 个视频装配完毕） |
| `building` | 是否仍在后台抓取/装配 |
| `videosReady/videosTotal` | 就绪视频数 / 目标视频数（32） |
| `errors` | `{videoId: 错误}`，全部就绪时为空对象 |
| `llm.configured` | 服务端是否同时配置了 `LLM_BASE_URL` 与 `LLM_API_KEY` |
| `llm.model` | 服务端使用的模型名（未配置时也展示默认值） |
| `llm.endpointHost` | 上游主机（`host:port`，不含路径与凭据）；未配置时为空串 |

客户端启动时读 `llm.configured` 决定是否展示「LLM 已配置」并把设置页状态置为已配置 / 未配置；**客户端不持有 Key**。

## 2. `GET /api/catalog`

在线语料册：`{meta, videos:[lite_video...]}`。

- 当前规模（v1.2.0）：**32 个视频 / 14 个频道 / 14 个主题 / 3,186 句 / 16,881 秒 / 530 条预览句**；频道含 TED、TED-Ed、TEDx Talks、BBC Learning English、Easy Languages、Speak English With Vanessa、English with Lucy、mmmEnglish、SciShow、Kurzgesagt – In a Nutshell、National Geographic、CrashCourse、Pixar、Insider Food；级别 B1=16 / B2=8 / A2=8。
- `meta`：`source/fetchedAt/tool/videoCount/totalSentences/totalDurationSec/totalPreviewSentences/captions/levelMethod/usage/skipped/online:true`；实测 `videoCount=32, totalSentences=3186, totalDurationSec=16881, totalPreviewSentences=530`。
- `videos[]`：每个视频去掉 `sections[].sentences` 正文的轻量结构（保留标题、频道、时长、难度估算 `level/wpm`、小节摘要 `startLabel/endLabel/sentenceCount` 等）。
- 实测耗时：1–5 ms（服务端内存）；客户端 `corpusMs` 实测 166–175 ms（含 JSON 解析与建索引）。

## 3. `GET /api/video/<videoId>`

单视频全文：`{meta, ...video, servedAt}`，结构：
`sections[] → sentences[] → {text, startMs, endMs, durMs, words[{w,startMs,endMs}], changes[{from,to,type,hint}], chunks[]}`。

- 未知 id → `404 {"error":"unknown video"}`；未就绪且等待 120 s 仍缺失 → `503 {"error":"video not ready","detail":...}`。
- 实测耗时：0–22 ms（服务端内存）。

## 4. `GET /api/stream/<videoId>`

在线取流入口。**不把 googlevideo 直链交给客户端**，而是触发/复用服务端内存缓冲，并返回局域网代理地址：

```json
{"videoId":"iG9CE55wbtY","url":"/api/audio/iG9CE55wbtY","proxy":"/api/audio/iG9CE55wbtY",
 "mime":"audio/mp4","format":"m4a","resolveMs":0,"requestMs":0,"resolvedAt":1797864390.4,
 "expiresAt":1797865590,"expiresInSec":1200,"cached":false,"bufferKB":0}
```

- `resolveMs/requestMs`：本次调用耗时（缓存命中或新起拉流线程均在 0–5 ms 量级）。
- `cached`：是否已有完整内存缓冲；`bufferKB`：当前已缓冲 KB。
- 客户端解析后即使用 `base() + proxy` 作为 `MediaPlayer` 数据源。

## 5. `GET /api/audio/<videoId>`

音频代理（内存缓冲 + Range 语义）。

行为：
1. `ensure_media(vid)`：若内存中无可用会话，则启动后台线程执行
   `yt-dlp --no-warnings --no-playlist --quiet --no-progress -f 'bestaudio[ext=m4a]/bestaudio/best' -o - https://www.youtube.com/watch?v=<vid>`，
   把 stdout 以 64 KB 块追加进 `bytearray`（不落地任何文件）；失败（如上游 403）自动重试最多 6 次（递增退避 0.4 / 0.8 / 1.2 / 1.8 / 2.5 s，应对 YouTube 短时抖动）。
2. 请求线程等待会话 `done`（最长 45 s）；仍未就绪 → `502 {"error":"media buffer not ready","detail":...}`。
3. 就绪后按 `Range` 从内存切片发送：
   - 无 `Range` → `200`，`Content-Length = total`，`Content-Range` 不发送；
   - `Range: bytes=a-b` → `206`，`Content-Range: bytes a-b/total`（`b` 省略到末尾；`bytes=-n` 取末尾 n 字节；越界 → `416` 带 `Content-Range: bytes */total`）。
   - 响应头：`Content-Type: audio/mp4`、`Accept-Ranges: bytes`、`Cache-Control: no-store`。
4. LRU：内存最多保留 `MEDIA_MAX=3` 个视频的完整缓冲（单视频上限 64 MB），新视频触发淘汰最久未用的已完成会话。
5. 观众日志（标准输出）：
   - `[media] <vid> 拉流完成 19021 KB 用时 9552ms 尝试 1 次`
   - `[media] <vid> 请求 range=None ua=stagefright/1.2 ... → 200 0-19477578/19477579 缓冲等待 9465ms (拉流用时 9552ms)`
   - `[media] <vid> 发送完成 19021 KB（0-19477578）`

为什么这样设计（实机教训）：
- 电视直连 googlevideo：`prepareMs=13401`，且常因国际链路慢 / 链接过期 403 而卡死；
- 服务端旧版「urllib 直连透传」：上游吞吐仅 ~32 KB/s，8 分钟才发出 8 MB，播放器 `start()` 阻塞；
- 改为「yt-dlp 管道 → 内存缓冲 → 本地代理」后：冷态首次拉流 7–10 s（受 YouTube 链路波动），热态 `prepareMs ≈ 100 ms`、`firstAudioMs ≈ 160–230 ms`、`streamErrCnt=0`。

## 6. `POST /api/ai`（v1.2.0 新增 · LLM 解析代理）

客户端点击单词卡 / 句子卡的「AI 解析」时调用；服务端以 OpenAI 兼容的 `/chat/completions` 转发，Key 只存在服务端。客户端若拿不到结果（未配置、上游不可达、超时）**自动回退本地模板**并在卡片上标注来源（`LLM 生成` / `本地模板`）。

请求头：`Content-Type: application/json`，请求体 ≤ 64 KB。

```json
{"kind":"word","prompt":"单词：serendipity\n原句：...\n要求：①词义与词性 ②在本句中的含义 ③常见搭配 ④发音/音变提示 ⑤易混词"}
```

| 字段 | 必填 | 说明 |
|---|---|---|
| `kind` | 否 | `"word"`（单词讲解）或 `"sent"`（整句讲解），缺省 `"sent"`；其它值 → `400 bad_kind` |
| `prompt` | 是 | 用户提示词，1–6000 字；空 → `400 empty_prompt`；> 6000 → `413 prompt_too_long` |

成功响应（`200`）：

```json
{"ok":true,"source":"llm","kind":"word","model":"mock-shadow-tutor",
 "text":"① ...\n② ...\n③ ...\n④ ...\n⑤ ...","ms":412,
 "usage":{"prompt_tokens":210,"completion_tokens":188,"total_tokens":398},"llmChars":312}
```

| 字段 | 含义 |
|---|---|
| `ok` / `source` | 成功为 `true` / `"llm"` |
| `model` | 上游实际返回的模型名（缺省回显配置的模型） |
| `text` | 讲解正文（服务端已 `strip()`）；客户端按 `①②③…` 编号切段并套用自己的小标题（单词讲解满 6 段用 6 段小标题、否则 5 段；整句 5 段；完全无编号时整段归入 ①），正文内容不改写 |
| `ms` | 上游调用耗时（毫秒） |
| `usage` | 上游 `usage` 原样透传；缺失时为 `{}` |
| `llmChars` | `text` 字符数 |

调用上游的参数（固定在服务端）：`model=LLM_MODEL`、`temperature=0.4`、`max_tokens=900`、`timeout=25 s`；`system` 提示词要求简体中文、分点、不评分不排名不编造词源。

错误响应（均为 `{"ok":false,"error":"...","detail":"..."}`，部分带 `llm` 状态）：

| 状态码 | `error` | 场景 | 客户端行为 |
|---|---|---|---|
| 400 | `bad_json` | 请求体不是 JSON 对象 | 回退本地模板，提示「LLM 不可用」 |
| 400 | `bad_kind` | `kind` 非 `word`/`sent` | 同上 |
| 400 | `empty_prompt` | `prompt` 为空 | 同上 |
| 413 | `prompt_too_long` | `prompt` 超过 6000 字 | 同上 |
| 503 | `llm_not_configured` | 未配置 `LLM_BASE_URL` 或 `LLM_API_KEY`（带 `llm` 对象） | 同上，并标记客户端 `llmConfigured=false` |
| 502 | `llm_upstream_error` | 上游 HTTP 错误（`detail: "upstream HTTP <code> ..."`）、网络异常、返回非 JSON、缺少 `choices[0].message.content`、空内容 | 同上，`aiErr` 记录原因 |
| 500 | `<repr>` | 未预期异常 | 同上 |

服务端日志样例（不含 Key、不含提示词正文）：

```
[llm] word ok model=mock-shadow-tutor chars=312 412ms
[llm] sent 上游 HTTP 401 (180ms)
[llm] word 调用失败 (3ms): URLError: <urlopen error [Errno 61] Connection refused>
POST /api/ai                       200  415ms
```

### LLM 配置

三种方式，优先级：启动参数 > 环境变量 > 默认值。

| 环境变量 | 启动参数 | 默认 | 说明 |
|---|---|---|---|
| `LLM_BASE_URL` | `--llm-base` | 空（未启用） | OpenAI 兼容基址，如 `https://api.example.com/v1`；服务端拼接 `/chat/completions` |
| `LLM_API_KEY` | `--llm-key` | 空（未启用） | 上游 Key；仅服务端持有，不下发、不写日志 |
| `LLM_MODEL` | `--llm-model` | `gpt-4o-mini` | 模型名 |

示例：

```bash
LLM_BASE_URL=https://api.example.com/v1 LLM_API_KEY=sk-**** LLM_MODEL=gpt-4o-mini \
  python3 -u server/app.py --port 8765
```

未配置时 `/api/health.llm.configured=false`，客户端 `llm=false`、设置页显示「LLM 未配置」、不做 `/api/ai` 请求，直接走本地模板（`aiSrc=local`）。

### 本地 Mock（仅验证链路，不代表真实模型质量）

`tv/tools/mock_llm.py` 提供 OpenAI 兼容的 `/v1/chat/completions`（Bearer Key ≥ 10 字符），以及 `GET /v1/models`、`/health`、`/stats`；按提示词是否含「单词：」返回 5 段单词或整句讲解（每段带序号）。用于验证「已配置 → 走 LLM → 解析分段 → 来源标注 → 设置页测试连接」全链路。

```bash
python3 tv/tools/mock_llm.py --port 8790
LLM_BASE_URL=http://127.0.0.1:8790/v1 LLM_API_KEY=local-mock-key-0123456789 LLM_MODEL=mock-shadow-tutor \
  python3 -u server/app.py --port 8765
```

## 7. `GET /`

返回服务名、版本与端点列表：

```json
{"service":"shadowing-online","version":"1.4.0",
 "endpoints":["/api/health","/api/catalog","/api/video/<id>","/api/stream/<id>","/api/audio/<id>","POST /api/ai"]}
```

## 8. 客户端超时与重试

| 请求 | 连接/读取超时 | 失败处理 |
|---|---|---|
| `fetchCatalog` | 8 s / 95 s | 展示在线服务不可达页，可按 OK 重试（`reload`） |
| `fetchVideo` | 8 s / 30 s | toast + 错误计数 `streamErrCnt` |
| `fetchStream` | 8 s / 10 s | 播放器错误回调 → 「在线流播放出错 · 按 OK 重试」 |
| 音频流加载 | `prepareAsync` 无主线程阻塞 | `onError` → 释放并提示重试 |
| `fetchAi`（`POST /api/ai`） | 4 s / 32 s（服务端上游超时 25 s，留出余量） | 回退本地模板，toast + `aiErr` 记录，`aiSrc=local` |
| 设置页「测试连接」 | 同 `fetchAi`（`kind=sent`，固定短提示词） | `llm_test ok=false err=...`，展示失败原因 |

## 9. 错误约定

| 状态码 | 场景 | 响应体 |
|---|---|---|
| 404 | 未知路径 / 未知 videoId | `{"error":"..."}` |
| 416 | Range 越界 | 空体 + `Content-Range: bytes */total` |
| 502 | 上游拉流失败或缓冲未就绪；LLM 上游错误 | `{"error":"media buffer not ready","detail":"..."}` / `{"ok":false,"error":"llm_upstream_error","detail":"..."}` |
| 503 | 视频尚未装配完成；LLM 未配置 | `{"error":"video not ready",...}` / `{"ok":false,"error":"llm_not_configured","detail":"...","llm":{...}}` |
| 413 | `/api/ai` 提示词过长 | `{"ok":false,"error":"prompt_too_long","detail":"..."}` |
| 500 | 未预期异常 | `{"error":"<repr>"}` |


## 9. v1.4.0 补充说明

- 语料来源：`/api/catalog` 的 `meta.source` 现为「parroto.app 全站课程同步（25 主题 / 1712 门）· 可播课程取 YouTube 人工 CC 英文字幕」；`meta.tool` 追加 `tools/sync_parroto_corpus.py`；`meta.captions` 标注 v1.4 整句切分（SBD 句界 + ASR 词级校准 + DP 最优分句）。
- 语料规模：`videoCount=764`、`totalSentences≈20000`、`totalDurationSec≈137261`；`lite_video` 去 `sentences`，仅保留 `sections`/`restSections` 摘要，目录响应约 1.48 MB。
- 仅自动字幕课程（无人工 CC）由 `corpus_fallback()` 从 `data/youtube_corpus.json` 取同流水线预装配结果，返回 `captionsKind=自动字幕`；其余课程仍由服务端 `warm_up` 用 `F.build_video` 在线装配。
- 客户端 `STATE` 日志协议新增 `nac`（按 action 汇总计数，如 `"nac":{"filterSrc":41,"openReal":764}`），兼容原 `na`（受 logcat 单行长度限制只取前 160 项）；`n`（节点总数）不变。
