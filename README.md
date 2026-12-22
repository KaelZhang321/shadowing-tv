# Parrot Shadowing TV · 鹦鹉跟读 TV

[English](README.md) | [简体中文](#简体中文) · [Project Site](https://KaelZhang321.github.io/shadowing-tv/) · [APK](tv/dist/shadowing-tv.apk)

A native **Android TV** shadowing (repeat-after-speech) English learning app with a companion
online corpus service. Built for the 10-foot living-room experience: remote-control navigation,
online YouTube subtitle/audio streaming, whole-sentence clipping, a 7-step shadowing drill,
voice comparison, spaced-review vocabulary, and an optional LLM tutor behind a server-side proxy.

> **v1.4.0** (versionCode 5) — Full-catalog sync (764 playable courses), whole-sentence
> segmentation algorithm, 10-foot layout rebuild, and a brand-new logo & identity.

## Highlights

- **764 playable courses** · 20,041 sentences · 274 channels · 28 topics, streamed on demand from
  the companion service (no local media files on the TV).
- **Whole-sentence clipping** — rule-based Sentence Boundary Detection + cue merging + ASR
  word-level timing calibration + dynamic-programming optimal segmentation. See
  [evaluation results](tv/docs/README.md#03-整句切分算法保证整句截取).
- **7-step shadowing flow** — listen → quiet shadow → sync shadow → read & understand →
  shadow without script → compare & self-assess → summary, with A/B audio comparison and
  sentence-level looping.
- **10-foot TV UI** — 3-column 16:9 course cards, sidebar filters (source / CEFR / duration /
  topic), off-screen virtualization, focus ring, and remote key hints.
- **Adaptive placement** — 3-sentence self-test sets a CEFR tier (Listen-wide / Refined / Slow)
  and hides overly hard courses unless "Show all levels" is enabled.
- **Voice & AI** — on-device speech recognition for shadowing comparison, plus an OpenAI-compatible
  LLM tutor proxied by the server (API key never reaches the TV).
- **8-week study plan** — baseline vs. current WPM / pause metrics, daily goal, review queue,
  and easy/hard alternation.

## Architecture

```
Android TV (Java, custom Canvas UI, no WebView)      Online service (Python stdlib HTTP)
┌──────────────────────────────────────────┐        ┌──────────────────────────────────┐
│ MainActivity → Ui (input/state/audio)    │  HTTP  │ server/app.py                    │
│  ├─ Pages / Kit / Theme (10-foot drawing)│◄──────►│  ├─ /api/catalog  /api/video      │
│  ├─ OnlineApi (JSON) / StreamPlayer      │        │  ├─ /api/stream   /api/audio      │
│  ├─ Shelf / Model / Progress / Review    │        │  ├─ /api/ai       /api/health     │
│  └─ Voice (speech) + Microphone (record) │        │  └─ yt-dlp + fetch_youtube_corpus │
└──────────────────────────────────────────┘        └──────────────┬───────────────────┘
                                                                   ▼
                                                   YouTube captions (json3) + audio streams
```

## Quick start

```bash
# 1) Prepare data (see data/README.md; VIDEO_IDS can be a short list for a quick test)
python3 tools/sync_parroto_corpus.py

# 2) Start the online service (set LLM_BASE_URL / LLM_API_KEY / LLM_MODEL for AI tutor)
python3 server/app.py --host 0.0.0.0 --port 8765 --cache /tmp/shadowing_cache

# 3) Install the signed APK on an Android TV / emulator
adb install -r tv/dist/shadowing-tv.apk
# Set the service address in Settings on the TV (defaults to http://<HOST_IP>:8765)

# 4) Run unit tests
(cd tv && ./tools/run_unit_tests.sh)
```

Requires JDK 17+, Android SDK 35 + build-tools 35, Python 3, `yt-dlp`, Node 18+ and Chrome
(for the optional full-catalog sync). See [tv/docs/README.md](tv/docs/README.md) for the full
build/test guide and [tv/docs/API.md](tv/docs/API.md) for the HTTP API.

## Repository layout

| Path | Description |
|---|---|
| `tv/app/src/` | Native Android TV client (Java) |
| `tv/app/res/` | Strings, launcher icon, Leanback banner |
| `tv/tests/` | JUnit unit tests (49 tests) |
| `tv/tools/` | APK build, unit-test runner, e2e & LLM fallback harness, mock LLM |
| `tv/docs/` | Product README, API spec, test report, 53 UI screenshots |
| `tv/dist/` | Signed v1.4.0 APK |
| `server/app.py` | Online corpus / streaming / LLM proxy service |
| `tools/` | Corpus sync, whole-sentence segmentation, A/B evaluator, brand asset generator |
| `index.html`, `assets/` | Bilingual GitHub Pages landing site |

> **Note:** generated datasets, third-party dictionaries, and the APK signing keystore are
> excluded from this public repository. See [data/README.md](data/README.md).

## License

MIT for source code — see [LICENSE](LICENSE). Course titles, thumbnails, captions, and audio
belong to their respective creators and platforms; this project does not redistribute them.

---

## 简体中文

# 鹦鹉跟读 TV · Parrot Shadowing TV

面向 Android TV 的英语影子跟读（Shadowing）应用，配套在线语料服务。按电视遥控器操作与
「10 英尺观看距离」设计：在线 YouTube 字幕/音频流、整句截取、七步跟读法、录音对比、
复习词库，以及由服务端代理的可选 LLM 辅导。

> **v1.4.0**（versionCode 5）—— 全站课程同步（764 门可播课程）、整句切分算法、
> 10-foot 布局重构，以及全新品牌名称与 Logo。

**核心能力**

- **764 门可播课程 / 20,041 句 / 274 频道 / 28 主题**，目录、字幕、音频全部向在线服务请求，电视本地不存媒体文件。
- **整句截取**：规则式 SBD 句界 + cue 合并 + ASR 词级时间戳校准 + DP 最优分句；120 门课 A/B 评测显示碎片句 44→3、相邻重叠 25→0、末词距句尾 1299→599 ms。
- **七步跟读法**：盲听 → 小声跟读 → 同步跟读 → 弄懂原文 → 不看原文跟读 → 录音对比 → 总结，支持 A/B 对比与单句复读。
- **大屏布局**：左侧筛选栏（来源/分级/时长/主题）+ 右侧 3 列 16:9 封面网格，屏外卡片虚拟化，764 门课程不卡顿。
- **自测定级**：3 句听力测试设定 CEFR 档位，自动隐藏过难课程；可一键「显示全部难度」。
- **语音与 AI**：语音识别对比跟读；LLM 辅导走服务端代理，Key 不落地到电视端。

**快速启动**

```bash
python3 tools/sync_parroto_corpus.py      # 生成语料（也可自定义 VIDEO_IDS 快速试用）
python3 server/app.py --host 0.0.0.0 --port 8765 --cache /tmp/shadowing_cache
adb install -r tv/dist/shadowing-tv.apk   # 在电视「设置」中填写服务地址
(cd tv && ./tools/run_unit_tests.sh)      # 49 项单元测试
```

详细构建、API 与测试说明见 [`tv/docs/`](tv/docs/README.md)。源码采用 MIT 协议；课程名称、封面、字幕与音频归原作者及平台所有，本项目不分发这些内容。
