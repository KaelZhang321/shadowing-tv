package com.fubao.shadow.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaPlayer;
import android.os.SystemClock;
import android.util.Log;

import com.fubao.shadow.audio.Recorder;
import com.fubao.shadow.audio.StreamPlayer;
import com.fubao.shadow.core.AiTemplates;
import com.fubao.shadow.core.Dates;
import com.fubao.shadow.core.Deck;
import com.fubao.shadow.core.Fmt;
import com.fubao.shadow.core.LoopConfig;
import com.fubao.shadow.core.Model;
import com.fubao.shadow.core.Plan;
import com.fubao.shadow.core.PracticeState;
import com.fubao.shadow.core.Progress;
import com.fubao.shadow.core.QuoteFinder;
import com.fubao.shadow.core.ReviewQueue;
import com.fubao.shadow.core.ShadowScore;
import com.fubao.shadow.core.Shelf;
import com.fubao.shadow.core.Steps;
import com.fubao.shadow.core.VocabBook;
import com.fubao.shadow.core.VoiceCommands;
import com.fubao.shadow.core.WordResolver;
import com.fubao.shadow.data.OnlineApi;
import com.fubao.shadow.data.ThumbLoader;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 应用状态机与交互逻辑（对应原型 JS 的 state + render 触发 + ACT + key）。
 * 页面绘制在 {@link Pages}；本类不引用 Canvas 绘图 API。
 */
public final class Ui {
    public static final String TAG = "ShadowTV";
    public static final String VERSION = "1.4.0";
    public static final String PREF = "shadow_prefs";
    public static final String[] PAGES = {"home", "shelf", "video", "section", "practice", "hard", "compare", "summary", "stats", "settings", "words", "review", "listen", "level"};
    public static final String[] PNAMES = {"首页", "在线语料册", "视频分段 / 小节地图", "小节句子清单", "跟读主屏", "难点屏", "跟读评分 · 录音对比", "小节小结", "学习记录", "设置与诊断", "生词本 · 词库", "今日复习", "泛听模式", "听力自测定级"};
    public static final int W = 1920, H = 1080;
    public static final int LEAD_MS = 220, TAIL_MS = 380;

    public interface Host {
        Context ctx();
        void invalidate();
        void postDelayed(Runnable r, long ms);
        void removeCallbacks(Runnable r);
        boolean hasRecordPermission();
        void requestRecordPermission();
        void exitApp();
        /** 通过 Android SpeechRecognizer 调用电视系统语音识别服务（听写）。 */
        void startVoiceRecognition();
        /** 取消正在进行的系统语音识别。 */
        void stopVoiceRecognition();
        /** 调起电视自带智能助手（android.intent.action.ASSIST）；无入口返回 false。 */
        boolean openSystemAssistant();
    }

    public static final class HardItem {
        public final int si; public final String type, from, to, hint;
        HardItem(int si, String type, String from, String to, String hint) { this.si = si; this.type = type; this.from = from; this.to = to; this.hint = hint; }
    }

    // ---------------------------------------------------------------- 基础设施
    public final Host host;
    public final OnlineApi api;
    public final ThumbLoader thumbs;
    public final SharedPreferences sp;
    public final Kit kit = new Kit();

    // 画布与焦点（由 Pages 每帧重建）
    public int viewW = 1920, viewH = 1080;
    public float scaleX = 1f, scaleY = 1f;
    public final List<Node> nodes = new ArrayList<Node>();
    public int foc = 0;
    public final int[] vpPage = new int[2], vpWord = new int[2], vpAi = new int[2];
    public int pageScroll = 0, pageMaxScroll = 0, wordScroll = 0, wordMaxScroll = 0, aiScroll = 0, aiMaxScroll = 0;
    public long lastDrawMs = 0, maxDrawMs = 0;
    public int drawFrames = 0;

    // 数据
    public Model.Corpus corpus;
    public Deck deck;
    public boolean loading = true, loadFailed = false;
    public String loadErr = "", lastNetErr = "";
    public long deckMs = -1, corpusMs = -1, videoFetchMs = -1;
    public long onlineCatalogAt = 0;

    // 会话状态
    public String cur = "home";
    public Model.Video curVideo;
    public int secIdx = 0;
    public Model.Section curSec;
    public Model.Sentence[] curSents = new Model.Sentence[0];
    public final PracticeState P = new PracticeState();
    public LoopConfig loopCfg = new LoopConfig();
    public Progress progress = new Progress();
    public VocabBook vocab = new VocabBook();

    // 浮层 / 交互
    public boolean wordMode = false, wordOpen = false, aiOpen = false, aiShowPrompt = false, loopOpen = false;
    public boolean menuOpen = false;                 // 跟读主屏「更多」二级菜单
    public boolean voiceOpen = false;                // 语音指令浮层（对接电视系统语音识别）
    public boolean voiceListening = false;
    public String voiceText = "", voicePartial = "", voiceErr = "", voiceSay = "";
    private VoiceCommands.Cmd pendingVoice = null;   // 非跟读页收到的语音指令：进入跟读主屏后自动执行
    public int voiceTries = 0, voiceOks = 0;
    public int wIdx = 0;
    public String wordFrom = "practice";
    public WordResolver.WordInfo wordInfo;
    public QuoteFinder.Quote wordCtx;
    public String wordKey = "";
    public String aiKind = "word";
    public long aiRevealAt = 0;
    public boolean aiRevealed = false;
    public String shelfSrc = "全部", shelfLevel = "全部", shelfDur = "全部", shelfTopic = "全部";
    public int wordsTab = 0;
    public int wordsItemsShown = 0;
    public boolean[] hardChecked = new boolean[0];
    public int hardCount = 0;

    // 在线流播放
    public final StreamPlayer player;
    public String streamVid = null;
    public boolean streamReady = false, streamPreparing = false, streamFailed = false;
    public String streamErr = "";
    public int audioResolveMs = -1, audioPrepareMs = -1, firstAudioMs = -1, streamErrorCount = 0;
    public int streamReopenCount = 0;
    public long streamOpenAt = 0;
    public long anchorUptime = 0;
    public long oneShotUntil = 0;
    private int streamReq = 0, epoch = 0, gen = 0, playToken = 0;
    private Runnable pendingReady;
    private String pendingReadyVid;

    // 录音 / 跟读评分
    public final Recorder recorder;
    public Recorder.Result lastRec;
    public ShadowScore.Result lastScore;             // 最近一次录音的本地评分（跨页保留）
    public boolean shadowPending = false;            // 已按「跟读」：原声播完自动开始录音
    private boolean replayOnce = false;              // 确认步里手动「重听」：只播一遍，不推进步骤
    public String recPurpose = "record";             // 本次录音来源：shadow（跟读）/ record（录音键/第 7 步）
    private boolean shadowAfterPerm = false, recordAfterPerm = false;
    public int recCount = 0, audioRecMs = 0;
    public String micErr = "", micSource = "";
    public boolean recPermissionPending = false;
    private MediaPlayer recPlayer;
    public long recPlayerUntil = 0;

    // 在线获取遮罩
    public String busyMsg = null;
    public String busySub = "";

    // 焦点时长 / 动画节流
    private long practiceEnteredAt = 0;
    private long lastAnimTick = 0;

    // Toast
    public String toastMsg = null;
    public long toastUntil = 0;

    // 生词本条目缓存（词库页每帧重算的列表存这里，供 info/trace 与点击）
    public final List<String[]> wordsCache = new ArrayList<String[]>();
    public String infoExtra = "";

    // ---------------- v1.2.0 按 PRD 补齐：泛听 / 快练 / 复习队列 / 档位 / LLM / 8 周计划与基线
    public boolean listenOn = false, listenPaused = false;
    public int listenS = 0;
    public double listenElapsedMs = 0;
    private long listenFocusAccumMs = 0;   // 泛听已累计的「真正在播放」时长（暂停/后台/离开不计）
    private long listenFocusFrom = 0;      // 当前连续播放段的起点（0 表示未计时）
    public int userLevel = 0;                 // 0 未测 / 1 泛听档 / 2 精练档 / 3 暂缓档
    public boolean shelfShowAll = false;      // 语料册忽略档位隐藏，显示全部难度
    public String reviewFrom = "home";
    public boolean llmConfigured = false, llmChecked = false, llmBusy = false;
    public String llmModel = "", llmHost = "", llmNote = "", llmErr = "", llmVersion = "";
    public long llmCheckedAt = 0, llmTestMs = -1;
    public String aiSource = "local", aiModel = "", aiError = "";
    private List<AiTemplates.Sec> aiLlmSecs = null;
    private int aiReqSeq = 0;

    public Ui(Host host, OnlineApi api, ThumbLoader thumbs) {
        this.host = host;
        this.api = api;
        this.thumbs = thumbs;
        this.sp = host.ctx().getSharedPreferences(PREF, Context.MODE_PRIVATE);
        this.player = new StreamPlayer();
        this.recorder = new Recorder();
        long t0 = now();
        deck = loadDeck();
        deckMs = now() - t0;
        loopCfg = LoopConfig.fromJson(sp.getString("loop", null));
        vocab = VocabBook.fromJson(sp.getString("vocab", null));
        progress = Progress.fromJson(sp.getString("progress", null));
        userLevel = sp.getInt("user_level", 0);
        shelfShowAll = sp.getBoolean("shelf_show_all", false);
        startCatalog();
    }

    public static long now() { return SystemClock.uptimeMillis(); }

    private Deck loadDeck() {
        try {
            InputStream in = host.ctx().getAssets().open("anki_deck.json");
            ByteArrayOutputStream bo = new ByteArrayOutputStream(262144);
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            return Deck.parse(new String(bo.toByteArray(), "UTF-8"));
        } catch (Exception e) {
            Log.e(TAG, "loadDeck failed", e);
            return new Deck();
        }
    }

    // ---------------------------------------------------------------- 持久化

    public void saveLoopCfg() { sp.edit().putString("loop", loopCfg.toJson()).apply(); }
    public void saveVocab() { sp.edit().putString("vocab", vocab.toJson()).apply(); }
    public void saveProgress() { sp.edit().putString("progress", progress.toJson()).apply(); }
    public void saveLast() {
        if (curVideo == null) return;
        progress.last.vid = curVideo.id;
        progress.last.sec = secIdx;
        progress.last.s = Math.max(0, P.s);
        progress.last.step = Math.max(0, P.step);
        saveProgress();
    }
    public String today() { return Dates.ymd(Dates.today()); }
    public int todayDays() { return Dates.today(); }

    // ---------------------------------------------------------------- 目录加载

    public void startCatalog() {
        loading = true; loadFailed = false; loadErr = ""; busyMsg = null;
        final long t0 = now();
        api.fetchCatalog(new OnlineApi.Cb<Model.Corpus>() {
            @Override public void ok(Model.Corpus c) {
                corpus = c; corpusMs = now() - t0; loading = false; loadFailed = false; onlineCatalogAt = now();
                if (curVideo == null) initTargetFromPrefs();
                if (curSec == null) ensureSec();
                fetchHealth();
                host.invalidate(); traceState();
            }
            @Override public void fail(String err) {
                corpusMs = now() - t0; loading = false; loadFailed = true; loadErr = err; lastNetErr = err;
                host.invalidate(); traceState();
            }
        });
    }

    private void initTargetFromPrefs() {
        if (corpus == null || corpus.videos.isEmpty()) return;
        Model.Video v = progress.hasLast() ? corpus.byId(progress.last.vid) : null;
        if (v == null) v = corpus.videos.get(0);
        curVideo = v;
        secIdx = clamp(progress.hasLast() ? progress.last.sec : 0, 0, Math.max(0, v.sections.length - 1));
        ensureSec();
        P.reset(progress.hasLast() ? clamp(progress.last.s, 0, Math.max(0, curSents.length - 1)) : 0,
                progress.hasLast() ? clamp(progress.last.step, 0, 6) : 0);
    }

    public void ensureSec() {
        if (curVideo == null) { curSec = null; curSents = new Model.Sentence[0]; return; }
        if (curVideo.sections == null || curVideo.sections.length == 0) { curSec = null; curSents = new Model.Sentence[0]; return; }
        secIdx = clamp(secIdx, 0, curVideo.sections.length - 1);
        curSec = curVideo.sections[secIdx];
        curSents = curSec.sentences != null ? curSec.sentences : new Model.Sentence[0];
        P.s = curSents.length > 0 ? clamp(P.s, 0, curSents.length - 1) : 0;
    }

    public Model.Sentence curSentence() {
        if (curSents == null || curSents.length == 0) return null;
        return curSents[clamp(P.s, 0, curSents.length - 1)];
    }

    public boolean isVideoLoaded(Model.Video v) {
        return v != null && v.sections != null && v.sections.length > 0 && v.sections[0].sentences != null && v.sections[0].sentences.length > 0;
    }

    // ---------------------------------------------------------------- Toast

    public void toast(String msg) {
        if (msg == null) { toastMsg = null; toastUntil = 0; return; }
        toastMsg = msg; toastUntil = now() + 1900;
        host.invalidate();
    }

    // ---------------------------------------------------------------- 在线获取单视频

    public void fetchVideoThen(final String vid, final Runnable then) {
        final Model.Video cur = corpus == null ? null : corpus.byId(vid);
        if (isVideoLoaded(cur)) { then.run(); return; }
        final long t0 = now();
        busyMsg = "正在在线获取字幕与时间轴…";
        busySub = "GET /api/video/" + vid + " · 来自在线服务（不落地本地文件）";
        host.invalidate(); traceState();
        api.fetchVideo(vid, new OnlineApi.Cb<Model.Video>() {
            @Override public void ok(Model.Video v) {
                busyMsg = null;
                videoFetchMs = now() - t0;
                if (corpus != null) {
                    int i = corpus.indexOf(vid);
                    if (i >= 0) corpus.videos.set(i, v);
                    // 同步当前会话引用（curVideo 可能来自进度恢复，尚未带字幕段落）
                    if (curVideo != null && vid.equals(curVideo.id)) {
                        curVideo = v;
                        secIdx = clamp(secIdx, 0, Math.max(0, v.sections == null ? 0 : v.sections.length - 1));
                    }
                }
                host.invalidate(); traceState();
                then.run();
            }
            @Override public void fail(String err) {
                busyMsg = null; lastNetErr = "video: " + err;
                toast("在线获取失败：" + err);
                host.invalidate(); traceState();
            }
        });
    }

    // ---------------------------------------------------------------- 页面切换

    public void show(String p) {
        if (p == null) return;
        boolean wasPractice = "practice".equals(cur);
        boolean wasListen = "listen".equals(cur);
        if ("practice".equals(p)) epoch++;
        closeAllModals();
        shadowPending = false;
        if (!"practice".equals(p)) pendingVoice = null;
        if (wasPractice && !"practice".equals(p)) {
            saveLast();
            if (practiceEnteredAt > 0) {
                int secs = (int) ((now() - practiceEnteredAt) / 1000);
                if (secs > 0) { progress.addFocus(today(), secs); saveProgress(); }
                practiceEnteredAt = 0;
            }
            stopAudioInternal();
            wordMode = false;
            if (recorder.isRunning()) { recorder.abort(); P.recording = false; }
        }
        if (wasListen && !"listen".equals(p)) {
            flushListenFocus();
            listenOn = false; listenPaused = false;
            if (player.isPrepared()) player.pause();
        }
        cur = p; foc = 0; pageScroll = 0; pageMaxScroll = 0;
        stopRecPlayer();
        oneShotUntil = 0;
        if ("practice".equals(p)) {
            ensureSec();
            P.resetForStep();
            P.cc = Steps.CC[P.step];
            P.recording = false;
            practiceEnteredAt = now();
            epoch++;
            gen++;
            foc = 1; // 主操作按钮（节点顺序：0 重听 / 1 主操作 / 2 跟读评分 / 3 更多）
            host.invalidate();
            traceState();
            startStep();
            if (pendingVoice != null) {
                final VoiceCommands.Cmd pc = pendingVoice;
                pendingVoice = null;
                host.postDelayed(new Runnable() {
                    @Override public void run() { if ("practice".equals(cur)) executeVoice(pc); }
                }, 80);
            }
            return;
        }
        if ("listen".equals(p)) {
            ensureSec();
            listenOn = false; listenPaused = false; listenS = 0; listenElapsedMs = 0;
            listenFocusAccumMs = 0; listenFocusFrom = 0;
            foc = 0;
            host.invalidate();
            traceState();
            toggleListen();   // 进入泛听页即开始连续播放
            return;
        }
        if ("video".equals(p)) {
            ensureSec();
            foc = curVideo == null ? 0 : clamp(secIdx, 0, Math.max(0, curVideo.sections.length - 1));
        } else if ("section".equals(p)) {
            ensureSec();
            foc = curSents.length > 0 ? clamp(P.s, 0, curSents.length - 1) : 0;
        } else if ("hard".equals(p)) {
            initHardChecked(); foc = 0;
        } else if ("compare".equals(p)) {
            foc = 2;
        } else if ("summary".equals(p)) {
            if (curVideo != null) { progress.markDone(curVideo.id, secIdx); saveProgress(); }
            foc = 0;
        } else if ("level".equals(p)) {
            foc = userLevel >= 1 ? clamp(userLevel - 1, 0, 2) : 0;
        } else if ("review".equals(p)) {
            foc = 0;
        }
        host.invalidate();
        traceState();
    }

    private void initHardChecked() {
        List<HardItem> items = hardItems();
        hardCount = items.size();
        int shown = Math.min(8, items.size());
        hardChecked = new boolean[shown];
        for (int i = 0; i < shown && i < 3; i++) hardChecked[i] = true;
    }

    @SuppressWarnings("unused")
    private static void unused() { }

    public List<HardItem> hardItems() {
        List<HardItem> out = new ArrayList<HardItem>();
        java.util.HashSet<String> seen = new java.util.HashSet<String>();
        for (int si = 0; si < curSents.length; si++) {
            Model.Sentence s = curSents[si];
            if (s.changes == null) continue;
            for (Model.Change c : s.changes) {
                String k = c.type + "|" + c.from;
                if (seen.contains(k)) continue;
                seen.add(k);
                out.add(new HardItem(si, c.type, c.from, c.to, c.hint));
            }
        }
        return out;
    }

    public void closeAllModals() {
        wordOpen = false; aiOpen = false; aiShowPrompt = false; loopOpen = false; menuOpen = false;
        wordScroll = 0; aiScroll = 0; wordMaxScroll = 0; aiMaxScroll = 0;
        if (voiceOpen || voiceListening) {
            voiceOpen = false; voiceListening = false; voicePartial = ""; voiceErr = ""; voiceSay = "";
            host.stopVoiceRecognition();
        }
    }

    public boolean anyModal() {
        return wordOpen || aiOpen || loopOpen || menuOpen || voiceOpen;
    }

    // ---------------------------------------------------------------- 音频流

    private void stopAudioInternal() {
        epoch++; gen++; streamReq++;
        pendingReady = null;
        if (player.isPrepared()) player.pause();
        P.playing = false;
        P.paused = false;
        P.elapsedMs = 0;
    }

    /** 确保当前视频的在线流已准备好；未准备则发起「解析直链 → prepareAsync」，就绪后执行 onReady。 */
    public void ensureStreamForCurrent(Runnable onReady) {
        if (curVideo == null) return;
        final String vid = curVideo.id;
        if (streamReady && vid.equals(streamVid) && player.isPrepared()) { if (onReady != null) onReady.run(); return; }
        if (streamPreparing && vid.equals(streamVid)) { if (onReady != null) { pendingReady = onReady; pendingReadyVid = vid; } return; }
        startStreamOpen(vid, onReady);
    }

    private void startStreamOpen(final String vid, Runnable onReady) {
        streamVid = vid; streamReady = false; streamFailed = false; streamPreparing = true; streamErr = "";
        streamOpenAt = now(); pendingReady = onReady; pendingReadyVid = onReady == null ? null : vid;
        final int myReq = ++streamReq;
        traceEvt("stream_request\",\"vid\":\"" + esc(vid) + "\"");
        host.invalidate();
        api.fetchStream(vid, new OnlineApi.Cb<OnlineApi.StreamInfo>() {
            @Override public void ok(OnlineApi.StreamInfo info) {
                if (myReq != streamReq || !vid.equals(streamVid)) return;
                audioResolveMs = info.resolveMs;
                streamReopenCount++;
                player.open(info.url, new StreamPlayer.Listener() {
                    @Override public void onPrepared(int token, int prepareMs) {
                        if (myReq != streamReq || !vid.equals(streamVid)) return;
                        streamPreparing = false; streamReady = true; streamFailed = false; audioPrepareMs = prepareMs;
                        traceEvt("stream_ready\",\"resolveMs\":" + audioResolveMs + ",\"prepareMs\":" + prepareMs);
                        host.invalidate(); traceState();
                        Runnable r = pendingReady; pendingReady = null;
                        if (r != null && vid.equals(streamVid)) r.run();
                    }
                    @Override public void onCompletion(int token) {
                        if (myReq != streamReq) return;
                        onPlayerCompleted();
                    }
                    @Override public void onError(int token, String msg) {
                        if (myReq != streamReq) return;
                        streamPreparing = false; streamReady = false; streamFailed = true; streamErr = msg;
                        streamErrorCount++; lastNetErr = "stream: " + msg;
                        P.playing = false; P.paused = false;
                        if ("listen".equals(cur)) { listenOn = false; listenPaused = false; listenFocusPause(); }
                        toast("在线流播放出错 · 按 OK 重试");
                        host.invalidate(); traceState();
                    }
                });
            }
            @Override public void fail(String err) {
                if (myReq != streamReq) return;
                streamPreparing = false; streamReady = false; streamFailed = true; streamErr = err;
                streamErrorCount++; lastNetErr = "stream: " + err;
                P.playing = false; P.paused = false;
                if ("listen".equals(cur)) { listenOn = false; listenPaused = false; listenFocusPause(); }
                toast("在线取流失败 · 按 OK 重试");
                host.invalidate(); traceState();
            }
        });
    }

    private void onPlayerCompleted() {
        if ("practice".equals(cur) && P.playing && !P.paused && !P.recording) {
            Model.Sentence s = curSentence();
            if (s != null && P.elapsedMs < s.durMs) { P.elapsedMs = s.durMs + 1; }
            if (shadowPending) { shadowPending = false; onShadowListenDone(); }
            else if (replayOnce) { replayOnce = false; P.playing = false; P.paused = false; P.elapsedMs = 0; host.invalidate(); traceState(); }
            else onLapComplete();
        }
    }

    /** 进入某个步骤：自动步开播；确认步只渲染并提示。 */
    public void startStep() {
        if (!"practice".equals(cur)) return;
        shadowPending = false;
        replayOnce = false;
        ensureSec();
        if (curSents.length == 0) {
            if (curVideo != null) {
                fetchVideoThen(curVideo.id, new Runnable() {
                    @Override public void run() { ensureSec(); if ("practice".equals(cur)) show("practice"); }
                });
            } else show("home");
            return;
        }
        final int myEpoch = ++epoch;
        gen++;
        P.cc = Steps.CC[P.step];
        P.recording = false;
        host.invalidate();
        traceState();
        if (Steps.USER[P.step]) {
            P.playing = false; P.paused = false;
            toast(P.step == 6 ? "按 OK 或语音键开始录音" : "按 OK 进入「" + Steps.name(P.step, loopCfg) + "」");
            host.invalidate();
            ensureStreamForCurrent(null);
            return;
        }
        ensureStreamForCurrent(new Runnable() {
            @Override public void run() {
                if (myEpoch != epoch || !"practice".equals(cur)) return;
                if (Steps.USER[P.step]) return;
                startSentenceAudio();
            }
        });
    }

    /** 从当前句句首开始播一遍（在线流 seek 到 startMs - 留白）。 */
    private void startSentenceAudio() {
        Model.Sentence s = curSentence();
        if (s == null || !streamReady || !player.isPrepared()) return;
        int lead = Math.min(LEAD_MS, Math.max(0, s.startMs));
        int pos = Math.max(0, s.startMs - lead);
        player.startAt(pos, P.speed);
        long t = now();
        anchorUptime = t + (long) (lead / Math.max(0.1f, P.speed));
        P.playing = true; P.paused = false; P.recording = false; P.elapsedMs = 0;
        if (firstAudioMs < 0 && streamOpenAt > 0) firstAudioMs = (int) (now() - streamOpenAt);
        traceEvt("audio_start\",\"step\":" + P.step + ",\"s\":" + P.s + ",\"speed\":" + P.speed + ",\"resolveMs\":" + audioResolveMs + ",\"prepareMs\":" + audioPrepareMs);
        host.invalidate(); traceState();
    }

    /** 当前步骤名称：七步法带遍数；快练 3 步为「盲听 / 同步朗读 / 录音对比」。 */
    public String stepLabel(int step) {
        return P.quick ? Steps.quickName(step) : Steps.name(step, loopCfg);
    }

    private void onLapComplete() {
        Model.Sentence s = curSentence();
        if (s == null) return;
        int wasStep = P.step;
        int lapIdx = P.repeat;
        boolean wasQuick = P.quick;
        int need = P.needLoops(loopCfg);
        P.playing = false; P.paused = false;
        player.pause();
        int act = P.onLapComplete(loopCfg);
        final int myEpoch = epoch;
        final int myGen = ++gen;
        traceEvt("lap\",\"step\":" + wasStep + ",\"repeat\":" + lapIdx + ",\"act\":" + act + ",\"quick\":" + wasQuick);
        if (act == PracticeState.ACT_RELOOP) {
            toast(stepLabel(wasStep) + " · 第 " + P.repeat + " / " + need + " 遍");
            host.invalidate(); traceState();
            schedule(myGen, myEpoch, 420, new Runnable() {
                @Override public void run() {
                    if (!"practice".equals(cur) || P.step != wasStep || P.recording) return;
                    if (streamReady) startSentenceAudio(); else startStep();
                }
            });
        } else if (act == PracticeState.ACT_NEXT_STEP) {
            saveLast();
            host.invalidate(); traceState();
            schedule(myGen, myEpoch, 850, new Runnable() {
                @Override public void run() {
                    if (!"practice".equals(cur)) return;
                    if (Steps.USER[P.step]) {
                        P.playing = false; P.paused = false; P.cc = Steps.CC[P.step];
                        toast(P.step == 6 ? "按 OK 或语音键开始录音" : "按 OK 进入「" + stepLabel(P.step) + "」");
                        host.invalidate(); traceState();
                        ensureStreamForCurrent(null);
                    } else startStep();
                }
            });
        } else {
            saveLast();
            toast((wasQuick ? "快练完成" : "七步完成") + " · 看本节小结");
            host.invalidate(); traceState();
            schedule(myGen, myEpoch, 900, new Runnable() {
                @Override public void run() { if ("practice".equals(cur)) show("summary"); }
            });
        }
    }

    /** 延迟任务：页面切换 / epoch 变化 / 手动 gen++ 后自动失效。 */
    private void schedule(final int myGen, final int myEpoch, long delayMs, final Runnable r) {
        host.postDelayed(new Runnable() {
            @Override public void run() {
                if (myGen != gen || myEpoch != epoch) return;
                r.run();
            }
        }, delayMs);
    }

    /** 帧回调：驱动播放进度 / 录音超时 / AI 揭示 / toast 过期。返回是否需要重绘。 */
    public boolean onFrame() {
        long t = now();
        boolean need = false;
        if (aiOpen && !aiRevealed && t >= aiRevealAt) { aiRevealed = true; need = true; }
        else if (aiOpen && !aiRevealed) need = true;
        if (toastMsg != null && t >= toastUntil) { toastMsg = null; toastUntil = 0; need = true; }
        if (oneShotUntil > 0 && t >= oneShotUntil) {
            oneShotUntil = 0; if (player.isPrepared()) player.pause(); need = true;
        }
        if (recPlayerUntil > 0 && t >= recPlayerUntil) { stopRecPlayer(); need = true; }
        if (P.recording && recorder.isRunning() && recorder.reachedMax()) { finishRecording(); need = true; }
        if ((loading && !loadFailed) || busyMsg != null || streamPreparing || (P.recording && recorder.isRunning())
                || (voiceOpen && voiceListening) || (aiOpen && llmBusy) || llmBusy) {
            if (t - lastAnimTick >= 110) { lastAnimTick = t; need = true; }
        }
        if ("listen".equals(cur) && listenOn && !listenPaused && streamReady && curSents.length > 0) {
            Model.Sentence ls = curSents[clamp(listenS, 0, curSents.length - 1)];
            if (t - anchorUptime >= ls.durMs + TAIL_MS) {
                listenAdvance();
            } else need = true;
        }
        if ("practice".equals(cur) && P.playing && !P.paused && !P.recording && streamReady) {
            Model.Sentence s = curSentence();
            if (s != null) {
                double elapsed = (t - anchorUptime) * (double) P.speed;
                P.elapsedMs = elapsed;
                if (elapsed >= s.durMs + TAIL_MS) {
                    if (shadowPending) { shadowPending = false; onShadowListenDone(); }
                    else if (replayOnce) { replayOnce = false; P.playing = false; P.paused = false; player.pause(); host.invalidate(); traceState(); }
                    else onLapComplete();
                } else need = true;
            }
        }
        return need;
    }

    // ---------------------------------------------------------------- 播放控制

    public void togglePlay() {
        if (!"practice".equals(cur)) return;
        if (P.recording) { finishRecording(); return; }   // 录音 / 跟读中：主按钮 OK 也直接结束并评分（与状态栏「OK 结束并评分」一致）
        shadowPending = false;
        replayOnce = false;
        Model.Sentence s = curSentence();
        if (s == null) return;
        if (P.playing && !P.paused) {
            P.elapsedMs = (now() - anchorUptime) * (double) P.speed;
            P.playing = false; P.paused = true; player.pause();
            host.invalidate(); traceState();
            toast("已暂停 · 再按播放继续");
            return;
        }
        if (!streamReady) {
            ensureStreamForCurrent(new Runnable() {
                @Override public void run() {
                    if (!"practice".equals(cur)) return;
                    if (P.playing && !P.paused) return;
                    togglePlay();
                }
            });
            toast(streamPreparing ? "正在在线取流…" : "正在重试取流…");
            host.invalidate();
            return;
        }
        double elapsed = P.paused ? P.elapsedMs : 0;
        if (elapsed <= 0 || elapsed >= s.durMs - 30) {
            startSentenceAudio();
            toast("播放");
        } else {
            player.start();
            if (P.speed != 1f) player.setSpeed(P.speed);
            anchorUptime = now() - (long) (elapsed / Math.max(0.1f, P.speed));
            P.playing = true; P.paused = false;
            host.invalidate(); traceState();
            toast("播放");
        }
    }

    public void handlePrimary() {
        if (!"practice".equals(cur)) return;
        if (Steps.USER[P.step]) {
            if (P.step == 6) toggleRec();
            else { initHardChecked(); show("hard"); }
            return;
        }
        togglePlay();
    }

    public void replay() {
        if (!"practice".equals(cur)) return;
        if (P.recording) { toast("录音中 · 先按 OK 结束录音"); return; }
        shadowPending = false;
        ensureStreamForCurrent(new Runnable() {
            @Override public void run() {
                if (!"practice".equals(cur) || P.recording) return;
                epoch++; gen++;
                replayOnce = Steps.USER[P.step];
                startSentenceAudio();
                toast("重听当前句");
            }
        });
        if (!streamReady) toast("正在在线取流…");
    }

    public void nextSent() {
        if (curSents.length == 0) return;
        if (P.recording) { toast("录音中 · 先结束录音"); return; }
        gen++; epoch++;
        shadowPending = false; replayOnce = false;
        wordMode = false;
        P.nextSentence(curSents.length);
        saveLast();
        toast("句子 " + (P.s + 1) + " / " + curSents.length + " · 保持第 " + (P.step + 1) + " 步");
        host.invalidate(); traceState();
        startStep();
    }

    public void prevSent() {
        if (curSents.length == 0) return;
        if (P.recording) { toast("录音中 · 先结束录音"); return; }
        gen++; epoch++;
        shadowPending = false; replayOnce = false;
        wordMode = false;
        P.prevSentence(curSents.length);
        saveLast();
        toast("句子 " + (P.s + 1) + " / " + curSents.length + " · 保持第 " + (P.step + 1) + " 步");
        host.invalidate(); traceState();
        startStep();
    }

    public void setCC(boolean on) {
        if (P.cc == on) { toast(on ? "字幕 已开" : "字幕 已关"); return; }
        P.cc = on;
        host.invalidate(); traceState();
        toast(on ? "字幕 英（中文字幕轨不存在）" : "字幕 关 · 只听节奏与语调");
    }

    public void toggleCC() {
        P.cc = !P.cc;
        host.invalidate(); traceState();
        toast(P.cc ? "字幕 英（中文字幕轨不存在）" : "字幕 关 · 只听节奏与语调");
    }

    public void setSpeed(float ns) {
        if (Math.abs(ns - P.speed) < 0.01f) { toast("语速 " + String.format(java.util.Locale.US, "%.1f", ns) + "x"); return; }
        if (P.playing && !P.paused) {
            double el = P.elapsedMs;
            P.speed = ns;
            anchorUptime = now() - (long) (el / Math.max(0.1f, ns));
            if (streamReady) player.setSpeed(ns);
        } else P.speed = ns;
        host.invalidate(); traceState();
        toast("语速 " + String.format(java.util.Locale.US, "%.1f", ns) + "x" + (ns < 0.99f ? " · 慢速精听，熟悉后回到 1.0x" : " · 原速"));
    }

    public void toggleSpeed() {
        setSpeed(P.speed == 1f ? 0.8f : 1f);
    }

    // ---------------------------------------------------------------- 泛听模式（连续播放，只累计专注时间）

    /** 开始/继续计一段泛听专注时间（仅在真正播放时调用）。 */
    private void listenFocusResume() {
        if (listenFocusFrom <= 0) listenFocusFrom = now();
    }

    /** 暂停/出错/切后台：结束当前计时段（暂停期间不计专注）。 */
    private void listenFocusPause() {
        if (listenFocusFrom > 0) {
            listenFocusAccumMs += Math.max(0, now() - listenFocusFrom);
            listenFocusFrom = 0;
        }
    }

    /** 离开泛听页 / 销毁 / 泛听完结：把未满 1 秒的零头也结算并累加到今日专注；不足 1 秒不记。 */
    private void flushListenFocus() {
        listenFocusPause();
        int secs = (int) (listenFocusAccumMs / 1000);
        listenFocusAccumMs -= secs * 1000L;
        if (secs > 0) { progress.addFocus(today(), secs); saveProgress(); }
    }

    /** 打开泛听模式：确保当前视频全文已在线获取，再进入「泛听」页自动连续播放。 */
    public void openListen() {
        if (corpus == null) return;
        if (curVideo == null) {
            if (corpus.videos.isEmpty()) return;
            curVideo = corpus.videos.get(0); secIdx = 0; ensureSec();
        }
        final String vid = curVideo.id;
        fetchVideoThen(vid, new Runnable() {
            @Override public void run() {
                ensureSec();
                if ("listen".equals(cur)) { toggleListen(); return; }
                show("listen");
            }
        });
    }

    /** 泛听播放 / 暂停 / 继续。进入泛听页会自动调用一次开始播放。 */
    public void toggleListen() {
        if (!"listen".equals(cur)) return;
        if (listenOn && !listenPaused) {
            listenElapsedMs = Math.max(0, now() - anchorUptime);
            listenPaused = true;
            listenFocusPause();
            if (player.isPrepared()) player.pause();
            toast("泛听已暂停 · OK 继续");
            host.invalidate(); traceState();
            return;
        }
        if (!streamReady) {
            ensureStreamForCurrent(new Runnable() {
                @Override public void run() {
                    if (!"listen".equals(cur)) return;
                    if (listenOn && listenPaused) {
                        player.start();
                        anchorUptime = now() - (long) listenElapsedMs;
                        listenPaused = false;
                        listenFocusResume();
                        toast("继续泛听");
                        host.invalidate(); traceState();
                    } else startListenSentence();
                }
            });
            toast(streamPreparing ? "正在在线取流…" : "正在重试取流…");
            host.invalidate(); traceState();
            return;
        }
        if (listenOn && listenPaused) {
            player.start();
            anchorUptime = now() - (long) listenElapsedMs;
            listenPaused = false;
            listenFocusResume();
            toast("继续泛听");
            host.invalidate(); traceState();
        } else startListenSentence();
    }

    private void startListenSentence() {
        if (!"listen".equals(cur) || curSents.length == 0 || !streamReady || !player.isPrepared()) {
            listenOn = false; listenPaused = false;
            host.invalidate(); traceState();
            return;
        }
        listenS = clamp(listenS, 0, curSents.length - 1);
        Model.Sentence s = curSents[listenS];
        int lead = Math.min(LEAD_MS, Math.max(0, s.startMs));
        player.startAt(Math.max(0, s.startMs - lead), 1f);
        anchorUptime = now() + (long) lead;
        listenOn = true; listenPaused = false; listenElapsedMs = 0;
        listenFocusResume();
        traceEvt("listen_play\",\"vid\":\"" + esc(curVideo == null ? "" : curVideo.id) + "\",\"sec\":" + secIdx + ",\"s\":" + listenS + ",\"durMs\":" + s.durMs);
        host.invalidate(); traceState();
    }

    private void listenAdvance() {
        if (curSents.length > 0 && listenS + 1 < curSents.length) {
            listenS++;
            startListenSentence();
            return;
        }
        if (curVideo != null && curVideo.sections != null && secIdx + 1 < curVideo.sections.length) {
            secIdx++; ensureSec(); listenS = 0;
            toast("泛听继续 · 小节 " + (secIdx + 1) + " / " + curVideo.sections.length);
            startListenSentence();
            return;
        }
        listenOn = false; listenPaused = false;
        if (player.isPrepared()) player.pause();
        flushListenFocus();
        saveProgress();
        traceEvt("listen_done\",\"sec\":" + secIdx + ",\"todayMin\":" + progress.todayMinutes(todayDays()));
        toast("泛听完成 · 今日专注 " + progress.todayMinutes(todayDays()) + " 分钟（目标 10 分钟）");
        host.invalidate(); traceState();
    }

    /** 泛听页手动切到下一节（同一视频内；最后一节则提示结束）。 */
    public void listenNextSec() {
        if (!"listen".equals(cur) || curVideo == null) return;
        if (curVideo.sections == null || secIdx + 1 >= curVideo.sections.length) { toast("已是本视频最后一节 · 可回语料册换一个视频"); return; }
        secIdx++; ensureSec(); listenS = 0;
        toast("泛听 · 小节 " + (secIdx + 1) + " / " + curVideo.sections.length);
        if (listenOn && !listenPaused) startListenSentence();
        else { host.invalidate(); traceState(); }
    }

    // ---------------------------------------------------------------- 快练 3 步（盲听 → 同步朗读 → 录音对比）

    /** 在「更多」菜单 / 语音「快练」里切换：完整七步法 ⇄ 快练 3 步。 */
    public void toggleQuickMode() {
        if (!"practice".equals(cur) || curSents.length == 0) return;
        gen++; epoch++;
        shadowPending = false; replayOnce = false;
        if (P.quick) {
            P.reset(P.s, 0);
            saveLast();
            toast("已切回完整七步法 · 从第 1 步「盲听」开始");
        } else {
            P.resetQuick(P.s);
            saveLast();
            toast("快练 3 步：盲听 → 同步朗读 → 录音对比（时间紧时用）");
        }
        traceEvt("quick_toggle\",\"quick\":" + P.quick + ",\"s\":" + P.s);
        host.invalidate(); traceState();
        startStep();
    }

    // ---------------------------------------------------------------- 复习队列（次日到期 · 原声带读 · 记住了 / 忘了）

    public List<ReviewQueue.Item> reviewItems() {
        List<ReviewQueue.Item> all = progress.review.all();
        final int td = todayDays();
        Collections.sort(all, new Comparator<ReviewQueue.Item>() {
            @Override public int compare(ReviewQueue.Item a, ReviewQueue.Item b) {
                boolean da = a.dueDay <= td, db = b.dueDay <= td;
                if (da != db) return da ? -1 : 1;
                if (a.dueDay != b.dueDay) return a.dueDay < b.dueDay ? -1 : 1;
                return 0;
            }
        });
        return all;
    }

    public int reviewDueCount() { return progress.review.dueCount(todayDays()); }

    public String reviewLabel(ReviewQueue.Item it) {
        if (it == null) return "";
        int d = it.dueDay - todayDays();
        if (d <= 0) return "今天复习";
        if (d == 1) return "明天复习";
        return d + " 天后复习";
    }

    public String reviewStageLabel(ReviewQueue.Item it) {
        if (it == null) return "";
        int stage = clamp(it.stage, 0, ReviewQueue.STEP_DAYS.length - 1);
        return "第 " + (it.stage + 1) + " 轮 · 间隔 " + ReviewQueue.STEP_DAYS[stage] + " 天";
    }

    public void reviewKnow(int idx) {
        List<ReviewQueue.Item> list = reviewItems();
        if (idx < 0 || idx >= list.size()) return;
        ReviewQueue.Item it = list.get(idx);
        boolean mastered = progress.review.markDone(it.text, todayDays());
        saveProgress();
        if (mastered) {
            // 移出后重建列表：若当前项是最后一项 / 列表已空，把焦点收回到仍可用的节点（回首页）
            int left = progress.reviewCount();
            int maxIdx = left <= 0 ? 0 : left * 3 - 1;
            if (foc > maxIdx) foc = left <= 0 ? 0 : maxIdx;
        }
        traceEvt("review_know\",\"text\":\"" + esc(it.text) + "\",\"mastered\":" + mastered + ",\"left\":" + progress.reviewCount());
        if (mastered) toast("已掌握 · 移出复习队列：「" + shortTxt(it.text, 20) + "」");
        else toast("记住了 · " + progress.review.label(it.text, todayDays()));
        host.invalidate(); traceState();
    }

    public void reviewForgot(int idx) {
        List<ReviewQueue.Item> list = reviewItems();
        if (idx < 0 || idx >= list.size()) return;
        ReviewQueue.Item it = list.get(idx);
        progress.review.markAgain(it.text, todayDays());
        saveProgress();
        traceEvt("review_forgot\",\"text\":\"" + esc(it.text) + "\",\"due\":" + it.dueDay);
        toast("忘了 · 已放回「今天复习」：" + shortTxt(it.text, 20));
        host.invalidate(); traceState();
    }

    public void playReviewItem(int idx) {
        List<ReviewQueue.Item> list = reviewItems();
        if (idx < 0 || idx >= list.size()) return;
        final ReviewQueue.Item it = list.get(idx);
        if (it.vid == null || it.vid.isEmpty() || corpus == null || corpus.byId(it.vid) == null) {
            toast("该复习项没有关联原句（可直接用「记住了 / 忘了」推进复习）");
            return;
        }
        fetchVideoThen(it.vid, new Runnable() {
            @Override public void run() {
                Model.Video v = corpus.byId(it.vid);
                if (v == null || v.sections == null || it.sec < 0 || it.sec >= v.sections.length) { toast("复习项原句所在小节已不可用"); return; }
                Model.Section sec = v.sections[it.sec];
                if (sec.sentences == null || sec.sentences.length == 0) { toast("复习项原句尚未加载，请稍后再试"); return; }
                int si = clamp(it.si, 0, sec.sentences.length - 1);
                String needle = it.text == null ? "" : it.text.toLowerCase();
                if (!needle.isEmpty()) {
                    for (int i = 0; i < sec.sentences.length; i++) {
                        String tx = sec.sentences[i].text;
                        if (tx != null && tx.toLowerCase().contains(needle)) { si = i; break; }
                    }
                }
                playReviewSentence(v.id, sec.sentences[si], it.text);
            }
        });
    }

    private void playReviewSentence(final String vid, final Model.Sentence s, final String label) {
        Runnable start = new Runnable() {
            @Override public void run() {
                if (!player.isPrepared()) { toast("在线流未就绪，请再按一次「原声带读」"); return; }
                int lead = Math.min(LEAD_MS, Math.max(0, s.startMs));
                player.startAt(Math.max(0, s.startMs - lead), 1f);
                oneShotUntil = now() + (long) (lead + s.durMs + TAIL_MS);
                traceEvt("review_play\",\"vid\":\"" + esc(vid) + "\",\"startMs\":" + s.startMs + ",\"durMs\":" + s.durMs + ",\"text\":\"" + esc(label == null ? "" : label) + "\"");
                toast("原声带读：" + (label == null || label.isEmpty() ? s.text : label) + " · " + Fmt.fmtSec(s.startMs / 1000) + "–" + Fmt.fmtSec(s.endMs / 1000));
                host.invalidate(); traceState();
            }
        };
        if (streamReady && vid.equals(streamVid) && player.isPrepared()) { start.run(); return; }
        startStreamOpen(vid, start);   // 只为试听开流，不改 curVideo / 不覆盖跟读位置
    }

    // ---------------------------------------------------------------- 使用者档位（首次 3 句听力自测定级）

    public String levelName() {
        return userLevel == 1 ? "泛听档" : userLevel == 2 ? "精练档" : userLevel == 3 ? "暂缓档" : "未测";
    }

    public String levelDesc() {
        switch (userLevel) {
            case 1: return "能听懂 90%+：推荐全部难度（A2 / B1 / B2），泛听与精练都可以";
            case 2: return "能听懂 70–90%：推荐 A2 / B1，语料册自动隐藏 B2";
            case 3: return "能听懂不足 70%：只推 A2，先打基础、暂缓更难材料";
            default: return "尚未自测：做 3 句听力自测后，语料册自动隐藏太难的内容";
        }
    }

    public void pickLevel(int lv) {
        if (lv < 1 || lv > 3) return;
        userLevel = lv;
        shelfShowAll = false;
        if (!Shelf.ALL.equals(shelfLevel) && !levelAllowsLevel(shelfLevel)) shelfLevel = Shelf.ALL;
        sp.edit().putInt("user_level", userLevel).putBoolean("shelf_show_all", false).apply();
        traceEvt("level_pick\",\"level\":" + userLevel + ",\"shelfLevel\":\"" + esc(shelfLevel) + "\"");
        toast("已设定「" + levelName() + "」· " + levelDesc());
        pageScroll = 0;
        host.invalidate(); traceState();
    }

    public void toggleShelfShowAll() {
        shelfShowAll = !shelfShowAll;
        if (!shelfShowAll && !Shelf.ALL.equals(shelfLevel) && !levelAllowsLevel(shelfLevel)) shelfLevel = Shelf.ALL;
        sp.edit().putBoolean("shelf_show_all", shelfShowAll).apply();
        traceEvt("shelf_show_all\",\"on\":" + shelfShowAll + ",\"level\":" + userLevel);
        toast(shelfShowAll ? "语料册显示全部难度（忽略档位隐藏）" : "语料册按「" + levelName() + "」隐藏太难内容");
        pageScroll = 0;
        host.invalidate(); traceState();
    }

    /** 档位是否允许出现该 CEFR 分级：未测或开启「显示全部」时全部允许。 */
    public boolean levelAllowsLevel(String lv) {
        if (shelfShowAll || userLevel == 0 || lv == null) return true;
        if (userLevel == 1) return true;
        if (userLevel == 2) return !"B2".equals(lv);
        return "A2".equals(lv);
    }

    public List<Model.Video> shelfVideos() {
        List<Model.Video> out = new ArrayList<Model.Video>();
        if (corpus == null) return out;
        List<Model.Video> all = Shelf.list(corpus, shelfSrc, shelfLevel, shelfDur, shelfTopic);
        for (Model.Video v : all) if (levelAllowsLevel(v.level)) out.add(v);
        return out;
    }

    public int shelfHiddenCount() {
        if (corpus == null || shelfShowAll || userLevel == 0) return 0;
        List<Model.Video> all = Shelf.list(corpus, shelfSrc, shelfLevel, shelfDur, shelfTopic);
        int h = 0;
        for (Model.Video v : all) if (!levelAllowsLevel(v.level)) h++;
        return h;
    }

    public List<Model.Sentence> levelSentences() {
        List<Model.Sentence> out = new ArrayList<Model.Sentence>();
        if (curSents != null) for (Model.Sentence s : curSents) { out.add(s); if (out.size() >= 3) break; }
        return out;
    }

    public void openLevelTest() {
        if (corpus == null) return;
        if (curSents != null && curSents.length > 0) { show("level"); return; }
        if (curVideo == null) {
            if (corpus.videos.isEmpty()) return;
            curVideo = corpus.videos.get(0); secIdx = 0; ensureSec();
        }
        final String vid = curVideo.id;
        fetchVideoThen(vid, new Runnable() {
            @Override public void run() { ensureSec(); show("level"); }
        });
    }

    /** 定级页「试听」：播当前小节自测句原声（不改跟读位置与步骤）。 */
    public void playLevelSentence(int idx) {
        List<Model.Sentence> ls = levelSentences();
        if (idx < 0 || idx >= ls.size() || curVideo == null) return;
        playReviewSentence(curVideo.id, ls.get(idx), "自测第 " + (idx + 1) + " 句");
    }

    // ---------------------------------------------------------------- LLM 配置 / 解析调用（经在线服务端 /api/ai 代理）

    public void fetchHealth() {
        api.fetchHealth(new OnlineApi.Cb<OnlineApi.Health>() {
            @Override public void ok(OnlineApi.Health h) {
                llmChecked = true; llmCheckedAt = now();
                llmVersion = h.version == null ? "" : h.version;
                llmConfigured = h.llmConfigured;
                llmModel = h.llmModel == null ? "" : h.llmModel;
                llmHost = h.llmHost == null ? "" : h.llmHost;
                llmNote = h.llmNote == null ? "" : h.llmNote;
                llmErr = "";
                traceEvt("health\",\"version\":\"" + esc(llmVersion) + "\",\"llm\":" + llmConfigured + ",\"llmModel\":\"" + esc(llmModel) + "\",\"llmHost\":\"" + esc(llmHost) + "\"");
                host.invalidate(); traceState();
            }
            @Override public void fail(String err) {
                llmChecked = true; llmCheckedAt = now(); llmConfigured = false; llmErr = err == null ? "" : err;
                host.invalidate(); traceState();
            }
        });
    }

    private void startLlm(final String kind, final int seq) {
        final String prompt = "sent".equals(kind) ? AiTemplates.sentPrompt(aiSentence()) : AiTemplates.wordPrompt(wordInfo, wordCtx != null ? wordCtx.s : null);
        if (prompt == null || prompt.isEmpty()) return;
        llmBusy = true; aiRevealed = true; aiSource = "llm"; aiError = "";
        traceEvt("ai_req\",\"kind\":\"" + esc(kind) + "\",\"seq\":" + seq + ",\"model\":\"" + esc(llmModel) + "\",\"promptChars\":" + prompt.length());
        host.invalidate(); traceState();
        api.fetchAi(kind, prompt, new OnlineApi.Cb<OnlineApi.AiResp>() {
            @Override public void ok(OnlineApi.AiResp r) {
                if (seq != aiReqSeq || !aiOpen || !kind.equals(aiKind)) return;
                llmBusy = false;
                List<AiTemplates.Sec> secs = AiTemplates.splitLlm("word".equals(kind), r.text);
                if (secs.isEmpty()) {
                    aiSource = "local"; aiLlmSecs = null; aiError = "LLM 返回空内容";
                    traceEvt("ai_resp\",\"source\":\"local\",\"seq\":" + seq + ",\"err\":\"empty\"");
                    toast("LLM 返回空内容，已回退本地模板");
                    host.invalidate(); traceState();
                    return;
                }
                aiLlmSecs = secs;
                aiSource = "llm";
                aiModel = (r.model == null || r.model.isEmpty()) ? llmModel : r.model;
                aiError = "";
                aiScroll = 0;
                traceEvt("ai_resp\",\"source\":\"llm\",\"seq\":" + seq + ",\"model\":\"" + esc(aiModel) + "\",\"chars\":" + r.text.length() + ",\"secs\":" + secs.size() + ",\"ms\":" + r.ms);
                host.invalidate(); traceState();
            }
            @Override public void fail(String err) {
                if (seq != aiReqSeq || !aiOpen || !kind.equals(aiKind)) return;
                llmBusy = false;
                aiSource = "local"; aiLlmSecs = null;
                aiError = err == null ? "LLM 调用失败" : err;
                if (aiError.contains("llm_not_configured")) llmConfigured = false;
                aiRevealed = true; aiRevealAt = now();
                traceEvt("ai_resp\",\"source\":\"local\",\"seq\":" + seq + ",\"err\":\"" + esc(shortTxt(aiError, 90)) + "\"");
                toast("LLM 不可用，已回退本地模板：" + shortTxt(aiError, 36));
                host.invalidate(); traceState();
            }
        });
    }

    /** 设置页「测试 LLM 连接」：先查健康状态，再用一句小提示词真实走一次 /api/ai。 */
    public void testLlm() {
        if (llmBusy) return;
        llmBusy = true; llmTestMs = -1;
        traceEvt("llm_test\",\"start\":1");
        host.invalidate(); traceState();
        api.fetchHealth(new OnlineApi.Cb<OnlineApi.Health>() {
            @Override public void ok(OnlineApi.Health h) {
                llmChecked = true; llmCheckedAt = now(); llmVersion = h.version == null ? "" : h.version;
                llmConfigured = h.llmConfigured;
                llmModel = h.llmModel == null ? "" : h.llmModel;
                llmHost = h.llmHost == null ? "" : h.llmHost;
                llmNote = h.llmNote == null ? "" : h.llmNote;
                llmErr = "";
                if (!llmConfigured) {
                    llmBusy = false; llmTestMs = -1;
                    traceEvt("llm_test\",\"ok\":false,\"err\":\"not_configured\"");
                    toast("LLM 未配置：服务端设置 LLM_BASE_URL / LLM_API_KEY 后重启即可（客户端会自动回退本地模板）");
                    host.invalidate(); traceState();
                    return;
                }
                final long t0 = now();
                api.fetchAi("sent", "你是鹦鹉跟读 TV 的英语讲解助手。这是一次连接测试：请只回复「连接正常」四个字。", new OnlineApi.Cb<OnlineApi.AiResp>() {
                    @Override public void ok(OnlineApi.AiResp r) {
                        llmBusy = false; llmTestMs = now() - t0;
                        traceEvt("llm_test\",\"ok\":true,\"model\":\"" + esc(r.model == null ? "" : r.model) + "\",\"ms\":" + r.ms + ",\"chars\":" + r.text.length());
                        toast("LLM 连接正常 · 模型 " + ((r.model == null || r.model.isEmpty()) ? llmModel : r.model) + " · " + r.ms + " ms · 返回 " + r.text.length() + " 字");
                        host.invalidate(); traceState();
                    }
                    @Override public void fail(String err) {
                        llmBusy = false; llmTestMs = now() - t0;
                        if (err != null && err.contains("llm_not_configured")) llmConfigured = false;
                        traceEvt("llm_test\",\"ok\":false,\"err\":\"" + esc(shortTxt(err == null ? "" : err, 90)) + "\"");
                        toast("LLM 测试失败：" + shortTxt(err == null ? "" : err, 44));
                        host.invalidate(); traceState();
                    }
                });
            }
            @Override public void fail(String err) {
                llmBusy = false; llmChecked = true; llmConfigured = false; llmErr = err == null ? "" : err;
                traceEvt("llm_test\",\"ok\":false,\"err\":\"" + esc(shortTxt(llmErr, 90)) + "\"");
                toast("健康检查失败：" + shortTxt(llmErr, 44));
                host.invalidate(); traceState();
            }
        });
    }

    public String aiTag() {
        if (aiShowPrompt) return "提示词 · 可交给 LLM";
        if (llmBusy && aiOpen) return "LLM 解析中… · " + (llmModel.isEmpty() ? "在线代理" : llmModel);
        if ("llm".equals(aiSource) && aiLlmSecs != null && !aiLlmSecs.isEmpty()) return AiTemplates.tagLlm(aiModel);
        if (aiError != null && !aiError.isEmpty()) return "LLM 调用失败 · 本地模板输出";
        return AiTemplates.TAG_LOCAL;
    }

    // ---------------------------------------------------------------- 选词 / 单词卡

    public void enterWordMode() {
        if (!"practice".equals(cur)) return;
        if (P.recording) { toast("录音中 · 先结束录音再选词"); return; }
        if (curSents.length == 0) return;
        if (wordMode) { exitWordMode(); return; }
        shadowPending = false;
        Model.Sentence s = curSentence(); if (s == null) return;
        if (P.playing && !P.paused) {
            P.elapsedMs = (now() - anchorUptime) * (double) P.speed;
            P.playing = false; P.paused = true; player.pause();
        }
        wordMode = true;
        int st = 0;
        for (int i = 0; i < s.words.length; i++) {
            if (!WordResolver.isFuncKey(deck, s.words[i].w)) { st = i; break; }
        }
        wIdx = Math.min(st, s.words.length - 1);
        host.invalidate(); traceState();
        toast("选词 · ←→ 移动 · OK 查词 / AI 解析 · 按 ↑ 退出");
    }

    public void exitWordMode() {
        if (!wordMode) return;
        wordMode = false;
        host.invalidate(); traceState();
        toast("已退出选词");
    }

    public void moveWordCursor(int d) {
        Model.Sentence s = curSentence(); if (s == null || s.words.length == 0) return;
        wIdx = (wIdx + d + s.words.length) % s.words.length;
        host.invalidate(); traceState();
    }

    public void openWordByIndex(int i) {
        Model.Sentence s = curSentence();
        if (s == null || i < 0 || i >= s.words.length) return;
        QuoteFinder.Quote q = new QuoteFinder.Quote();
        q.s = s; q.v = curVideo; q.secIdx = secIdx; q.si = P.s; q.wi = i; q.same = true;
        openWordByText(s.words[i].w, q, "practice");
    }

    public void openWordByText(String raw, QuoteFinder.Quote ctx, String from) {
        WordResolver.WordInfo info = WordResolver.resolve(deck, raw);
        if (info.raw.isEmpty()) return;
        if (ctx == null) ctx = QuoteFinder.find(deck, corpus, curVideo, secIdx, info.raw);
        wordInfo = info; wordCtx = ctx; wordKey = info.key != null ? info.key : info.raw; wordFrom = from;
        wordOpen = true; aiOpen = false; aiShowPrompt = false; menuOpen = false; loopOpen = false;
        wordScroll = 0; aiScroll = 0; foc = 0;
        host.invalidate(); traceState();
    }

    public void closeWord() {
        wordOpen = false; wordScroll = 0; foc = "practice".equals(cur) ? 1 : 0;
        host.invalidate(); traceState();
    }

    public void toggleAddWord() {
        if (wordInfo == null) return;
        if (wordInfo.key == null) { toast("内置词库未收录此词形，暂不能加入生词本"); return; }
        boolean added = vocab.toggle(wordKey, "今天");
        saveVocab();
        toast(added ? "已加入生词本 · 今天先过一遍（间隔 1 / 3 / 7 / 15 天）" : "已从生词本移出");
        host.invalidate(); traceState();
    }

    public void wordReplay() {
        if (wordCtx == null || wordCtx.s == null) return;
        final QuoteFinder.Quote q = wordCtx;
        closeAllModals(); foc = 0;
        if (q.v == null) return;
        final boolean sameVideo = curVideo != null && q.v.id.equals(curVideo.id);
        boolean samePlace = sameVideo && q.secIdx == secIdx && "practice".equals(cur);
        if (samePlace) {
            P.s = clamp(q.si, 0, Math.max(0, curSents.length - 1));
            saveLast();
            host.invalidate();
            replay();
            toast("回原句重听 · 第 " + (P.s + 1) + " 句");
            return;
        }
        final int targetSec = q.secIdx, targetSi = q.si;
        fetchVideoThen(q.v.id, new Runnable() {
            @Override public void run() {
                Model.Video v = corpus.byId(q.v.id);
                if (v == null) return;
                applyStartSection(v, targetSec, targetSi, P.step);
                toast("已跳到示例句 · 小节 " + (targetSec + 1) + " 第 " + (targetSi + 1) + " 句");
            }
        });
    }

    // ---------------------------------------------------------------- AI 解析

    public void openAi(String kind) {
        if ("word".equals(kind) && wordInfo == null) return;
        if ("sent".equals(kind) && aiSentence() == null) return;
        aiKind = kind; aiShowPrompt = false; aiOpen = true; aiRevealed = false; aiRevealAt = now() + 460;
        menuOpen = false; loopOpen = false;
        aiScroll = 0; foc = 0;
        aiLlmSecs = null; aiError = ""; aiSource = "local"; aiModel = "";
        int seq = ++aiReqSeq;
        if (llmConfigured) startLlm(kind, seq);
        host.invalidate(); traceState();
    }

    public void closeAi() {
        aiOpen = false; aiShowPrompt = false; aiScroll = 0;
        aiReqSeq++;
        llmBusy = false;
        foc = (!wordOpen && "practice".equals(cur)) ? 1 : 0;
        host.invalidate(); traceState();
    }

    public Model.Sentence aiSentence() {
        if (wordOpen && wordCtx != null && wordCtx.s != null) return wordCtx.s;
        return curSentence();
    }

    public List<AiTemplates.Sec> aiSections() {
        if (aiLlmSecs != null && !aiLlmSecs.isEmpty()) return aiLlmSecs;
        if ("sent".equals(aiKind)) {
            Model.Sentence s = aiSentence();
            int wpm = -1;
            if (s != null && curSec != null && curSents != null) {
                for (Model.Sentence x : curSents) if (x == s) { wpm = curSec.wpm; break; }
            }
            return AiTemplates.sentSections(deck, s, wpm);
        }
        Model.Sentence cs = wordCtx != null ? wordCtx.s : null;
        int si = wordCtx != null ? wordCtx.si : 0;
        int wi = wordCtx != null ? wordCtx.wi : 0;
        return AiTemplates.wordSections(deck, wordInfo, cs, si, wi);
    }

    public String aiPrompt() {
        if ("sent".equals(aiKind)) return AiTemplates.sentPrompt(aiSentence());
        return AiTemplates.wordPrompt(wordInfo, wordCtx != null ? wordCtx.s : null);
    }

    public void togglePrompt() {
        aiShowPrompt = !aiShowPrompt; aiScroll = 0; foc = 0;
        host.invalidate(); traceState();
    }

    // ---------------------------------------------------------------- 复读次数

    public void openLoop() {
        if (loopOpen) return;
        menuOpen = false; loopOpen = true; foc = 0;
        host.invalidate(); traceState();
    }

    public void closeLoop() {
        if (!loopOpen) return;
        loopOpen = false; foc = "practice".equals(cur) ? 1 : 0;
        toast("复读次数：盲听 " + loopCfg.get("listen") + " / 跟读 " + loopCfg.get("mumble") + " / 同步 " + loopCfg.get("sync")
                + " / 脱稿 " + loopCfg.get("free") + " 遍（每句 " + loopCfg.total() + " 遍）");
        host.invalidate(); traceState();
    }

    // ---------------------------------------------------------------- 更多菜单（二级功能）

    public void openMenu() {
        if (!"practice".equals(cur)) return;
        if (menuOpen) return;
        wordOpen = false; aiOpen = false; loopOpen = false;
        menuOpen = true; foc = 0;
        traceEvt("menu_open");
        host.invalidate(); traceState();
    }

    public void closeMenu() {
        if (!menuOpen) return;
        menuOpen = false; foc = "practice".equals(cur) ? 1 : 0;
        host.invalidate(); traceState();
    }

    public void menuItem(String key) {
        if (key == null) return;
        traceEvt("menu_item\",\"key\":\"" + esc(key) + "\"");
        if ("cc".equals(key)) { menuOpen = false; toggleCC(); foc = 1; host.invalidate(); traceState(); }
        else if ("speed".equals(key)) { menuOpen = false; toggleSpeed(); foc = 1; host.invalidate(); traceState(); }
        else if ("word".equals(key)) { menuOpen = false; foc = 1; enterWordMode(); }
        else if ("aiSent".equals(key)) { menuOpen = false; openAi("sent"); }
        else if ("loop".equals(key)) { menuOpen = false; openLoop(); }
        else if ("voice".equals(key)) { menuOpen = false; openVoice(); }
        else if ("hard".equals(key)) { menuOpen = false; initHardChecked(); show("hard"); }
        else if ("quick".equals(key)) { menuOpen = false; foc = 1; toggleQuickMode(); }
    }

    public void stepLoop(String key, int d) {
        loopCfg.inc(key, d);
        saveLoopCfg();
        host.invalidate(); traceState();
    }

    public void applyLoopPreset(String csv) {
        if (!loopCfg.applyPreset(csv)) return;
        saveLoopCfg();
        toast("已套用预设：" + loopCfg.slash() + " 遍 / 句");
        host.invalidate(); traceState();
    }

    // ---------------------------------------------------------------- 难点屏 / 录音对比 / 小结

    public void toggleHard(int i) {
        if (i < 0 || i >= hardChecked.length) return;
        hardChecked[i] = !hardChecked[i];
        toast(hardChecked[i] ? "已标记难点，加入单练队列" : "已取消标记");
        host.invalidate(); traceState();
    }

    public int hardCheckedCount() {
        int n = 0;
        for (boolean b : hardChecked) if (b) n++;
        return n;
    }

    public void hardDone() {
        gen++; epoch++;
        P.hardDone();
        P.cc = Steps.CC[P.step];
        saveLast();
        show("practice");
    }

    public void listenOriginal() {
        Model.Sentence s = curSentence();
        if (s == null || curSents.length == 0) { toast("当前没有可重听的句子"); return; }
        ensureStreamForCurrent(new Runnable() {
            @Override public void run() {
                Model.Sentence s2 = curSentence();
                if (s2 == null || !streamReady) return;
                int lead = Math.min(LEAD_MS, Math.max(0, s2.startMs));
                player.startAt(Math.max(0, s2.startMs - lead), P.speed);
                oneShotUntil = now() + (long) ((lead + s2.durMs + TAIL_MS) / Math.max(0.1f, P.speed));
                host.invalidate(); traceState();
            }
        });
        toast(streamReady ? "重听原句（在线流）" : "正在在线取流…");
    }

    public void playRecording() {
        if (lastRec == null || !lastRec.ok || lastRec.path.isEmpty()) { toast("还没有可播放的录音"); return; }
        stopRecPlayer();
        try {
            final MediaPlayer mp = new MediaPlayer();
            recPlayer = mp;
            mp.setDataSource(lastRec.path);
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer m) { stopRecPlayer(); host.invalidate(); }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override public boolean onError(MediaPlayer m, int what, int extra) { stopRecPlayer(); toast("录音播放失败"); return true; }
            });
            mp.prepare();
            mp.start();
            recPlayerUntil = now() + lastRec.durMs + 1500;
            toast("播放我的录音");
            host.invalidate(); traceState();
        } catch (Exception e) {
            stopRecPlayer();
            toast("录音播放失败：" + e.getMessage());
        }
    }

    public void stopRecPlayer() {
        recPlayerUntil = 0;
        if (recPlayer != null) {
            try { recPlayer.stop(); } catch (Exception ignored) { }
            try { recPlayer.release(); } catch (Exception ignored) { }
            recPlayer = null;
        }
    }

    public void rerecord() {
        P.repeat = 0; P.elapsedMs = 0;
        saveLast();
        show("practice");
        host.postDelayed(new Runnable() {
            @Override public void run() {
                if ("practice".equals(cur) && !P.recording) startShadow();
            }
        }, 480);
    }

    public void compareDone() {
        if (P.step == 6) show("summary"); else show("practice");
    }

    /**
     * 跟读（引导式）：先播一遍当前句原声，播完自动开始录音跟读；再按一次结束并评分。
     * 不改变当前所在步骤（第 7 步录音走 record 流程会切到第 7 步）。
     */
    public void startShadow() {
        if (!"practice".equals(cur)) return;
        if (curSents.length == 0) return;
        if (P.recording) { finishRecording(); return; }
        if (menuOpen || loopOpen || aiOpen || wordOpen || voiceOpen) closeAllModals();
        if (!host.hasRecordPermission()) {
            shadowAfterPerm = true; recPermissionPending = true;
            host.requestRecordPermission();
            toast("需要麦克风权限：请在弹窗中选择允许后自动开始跟读");
            return;
        }
        shadowPending = true;
        traceEvt("shadow_start\",\"step\":" + P.step + ",\"s\":" + P.s + ",\"playing\":" + P.playing);
        if (P.playing && !P.paused) {
            // 正在播原声：这一遍播完立刻开始跟读录音
            toast("听完这句原声，自动开始跟读录音…");
            host.invalidate(); traceState();
            return;
        }
        ensureStreamForCurrent(new Runnable() {
            @Override public void run() {
                if (!"practice".equals(cur) || !shadowPending || P.recording) return;
                epoch++; gen++;
                replayOnce = false;
                startSentenceAudio();
                toast("● 先听原声 · 播完自动开始跟读录音，读完按 OK 评分");
                host.invalidate(); traceState();
            }
        });
        if (!streamReady) toast(streamPreparing ? "正在在线取流… 取到后先听原声再跟读" : "正在在线取流…");
        host.invalidate(); traceState();
    }

    /** 原声播完 → 自动进入跟读录音（shadow 流程不改变步骤）。 */
    private void onShadowListenDone() {
        P.playing = false; P.paused = false;
        if (player.isPrepared()) player.pause();
        if (!"practice".equals(cur)) return;
        if (beginRec("shadow")) {
            toast("● 跟读中 · 跟着节奏读完，按 OK 结束并评分");
            host.invalidate(); traceState();
        }
    }

    /** 开始录音；purpose = "shadow"（跟读，保持当前步骤）或 "record"（第 7 步录音 / 录音键，切到第 7 步）。 */
    private boolean beginRec(String purpose) {
        if (curSents.length == 0) return false;
        recPurpose = purpose;
        if (!host.hasRecordPermission()) {
            recPermissionPending = true;
            if ("shadow".equals(purpose)) shadowAfterPerm = true; else recordAfterPerm = true;
            host.requestRecordPermission();
            toast("需要麦克风权限：请在弹窗中选择允许");
            return false;
        }
        boolean ok = recorder.start(host.ctx());
        if (!ok) {
            micErr = "AudioRecord 初始化失败（设备无麦克风或被占用）";
            toast("麦克风不可用：" + micErr);
            host.invalidate(); traceState();
            return false;
        }
        gen++; epoch++;
        shadowPending = false; replayOnce = false;
        if (player.isPrepared()) player.pause();
        if ("record".equals(purpose)) {
            P.beginRecording();
            P.cc = Steps.CC[6];
        } else {
            P.playing = false; P.paused = false; P.elapsedMs = 0;
            P.recording = true;
        }
        saveLast();
        micErr = "";
        traceEvt("rec_start\",\"purpose\":\"" + purpose + "\",\"step\":" + P.step + ",\"s\":" + P.s);
        host.invalidate(); traceState();
        return true;
    }

    public void toggleRec() {
        if (!"practice".equals(cur)) return;
        if (curSents.length == 0) return;
        if (!P.recording) {
            if (beginRec("record")) toast("● 录音中 · 边理解边跟读 · 再按 OK 结束并评分");
        } else finishRecording();
    }

    public boolean finishRecording() {
        if (!P.recording) return false;
        Recorder.Result r = recorder.stop(host.ctx());
        P.endRecording();
        micSource = recorder.sourceName();
        if (r.ok) {
            lastRec = r; recCount++; audioRecMs = r.durMs; micErr = "";
            Model.Sentence s = curSentence();
            ShadowScore.Result sr = ShadowScore.score(s, r.durMs, r.onsetMs, r.avgDb, r.peakDb, r.pauseRatio, r.env);
            lastScore = sr;
            boolean baseRec = false;
            if (sr.valid && sr.recWpm > 0 && curVideo != null) {
                baseRec = progress.recordBaseline(todayDays(), sr.recWpm, sr.pauseCount, curVideo.id);
                if (baseRec) saveProgress();
            }
            traceEvt("rec_done\",\"durMs\":" + r.durMs + ",\"avgDb\":" + Math.round(r.avgDb) + ",\"onsetMs\":" + r.onsetMs
                    + ",\"pauseRatio\":" + String.format(java.util.Locale.US, "%.2f", r.pauseRatio) + ",\"src\":\"" + recorder.sourceName() + "\"");
            traceEvt("score\",\"valid\":" + sr.valid + ",\"total\":" + sr.total + ",\"grade\":\"" + sr.grade
                    + "\",\"rhythm\":" + sr.rhythm + ",\"complete\":" + sr.complete + ",\"fluency\":" + sr.fluency
                    + ",\"volume\":" + sr.volume + ",\"onset\":" + sr.onset + ",\"corr\":" + String.format(java.util.Locale.US, "%.2f", sr.corr)
                    + ",\"purpose\":\"" + recPurpose + "\",\"refDurMs\":" + sr.refDurMs + ",\"recDurMs\":" + sr.recDurMs
                    + ",\"recWpm\":" + sr.recWpm + ",\"pauseCount\":" + sr.pauseCount + ",\"quick\":" + P.quick
                    + ",\"baseline\":" + baseRec + ",\"baselines\":" + progress.baselines().size());
            if (baseRec) traceEvt("baseline\",\"wpm\":" + sr.recWpm + ",\"pauses\":" + sr.pauseCount + ",\"n\":" + progress.baselines().size());
            toast(sr.valid ? ("跟读评分 " + sr.total + " 分 · " + sr.grade + " · 查看分项与建议") : "未检测到清晰人声 · 评分无效（0 分）");
            host.invalidate(); traceState();
            final int myEpoch = epoch;
            schedule(gen, myEpoch, 560, new Runnable() {
                @Override public void run() { if ("practice".equals(cur)) show("compare"); }
            });
            return true;
        } else {
            lastRec = r; micErr = r.error; lastScore = null;
            toast("录音失败：" + r.error);
            host.invalidate(); traceState();
            return false;
        }
    }

    public void onRecordPermission(boolean granted) {
        recPermissionPending = false;
        boolean shadow = shadowAfterPerm, record = recordAfterPerm;
        shadowAfterPerm = false; recordAfterPerm = false;
        if (granted) {
            toast("已获得麦克风权限");
            if ("practice".equals(cur) && !P.recording) {
                if (shadow) startShadow(); else if (record) toggleRec();
            }
        } else {
            toast("未授予麦克风权限：跟读评分不可用，其它练习不受影响");
        }
        host.invalidate(); traceState();
    }

    // ---------------------------------------------------------------- 语音指令（电视系统语音服务）

    public void openVoice() {
        if (busyMsg != null || isLoading()) return;
        if (P.recording) { toast("录音中 · 先按 OK 结束录音再用语音指令"); return; }
        if (voiceOpen) return;
        wordOpen = false; aiOpen = false; loopOpen = false; menuOpen = false;
        pendingVoice = null;
        voiceOpen = true; voiceListening = true; voiceText = ""; voicePartial = ""; voiceErr = ""; voiceSay = ""; foc = 0;
        voiceTries++;
        traceEvt("voice_open\",\"page\":\"" + esc(cur) + "\"");
        host.invalidate(); traceState();
        host.startVoiceRecognition();
    }

    public void closeVoice() {
        if (!voiceOpen && !voiceListening) return;
        voiceOpen = false; voiceListening = false; voicePartial = "";
        host.stopVoiceRecognition();
        if (!anyModal()) foc = "practice".equals(cur) ? 1 : 0;
        host.invalidate(); traceState();
    }

    public void retryVoice() {
        voiceOpen = true; voiceListening = true; voicePartial = ""; voiceErr = ""; voiceText = ""; voiceSay = ""; foc = 0;
        voiceTries++;
        traceEvt("voice_retry");
        host.invalidate(); traceState();
        host.startVoiceRecognition();
    }

    private void openSystemAssistantAction() {
        boolean ok = host.openSystemAssistant();
        traceEvt("voice_system\",\"ok\":" + ok);
        toast(ok ? "已调起电视系统智能助手" : "这台电视未提供系统智能助手入口（ACTION_ASSIST 无响应）");
    }

    public void onVoicePartial(String t) {
        if (!voiceOpen && !voiceListening) return;
        voicePartial = t == null ? "" : t;
        host.invalidate();
    }

    public void onVoiceError(int code, String msg) {
        traceEvt("voice_error\",\"code\":" + code + ",\"msg\":\"" + esc(msg) + "\"");
        voiceListening = false; voicePartial = "";
        if (!voiceOpen) { toast("语音识别：" + msg); return; }
        voiceErr = msg;
        host.invalidate(); traceState();
    }

    public void onVoiceResult(String text) {
        String t = text == null ? "" : text.trim();
        traceEvt("voice_result\",\"text\":\"" + esc(t) + "\"");
        VoiceCommands.Cmd c = VoiceCommands.parse(t);
        if (!voiceOpen) {
            // 来自系统意图（MEDIA_PLAY_FROM_SEARCH / ACTION_SEARCH）或超时后的识别结果
            voiceListening = false; voicePartial = "";
            if ("unknown".equals(c.action) || "help".equals(c.action)) {
                if (!"practice".equals(cur)) navigate("practice");
                voiceOpen = true; voiceText = t;                 voiceErr = "没有匹配到指令" + (t.isEmpty() ? "（没有听清）" : "「" + t + "」");
                voiceSay = "换一种说法，或点「交给电视助手」；示例：跟读评分 / 重听原句 / 下一句 / 解释整句 / 查词 abandon / 关闭字幕 / 语速慢一点 / 回首页 / 泛听模式 / 快练 / 开始复习";
                foc = 0; host.invalidate(); traceState();
                return;
            }
            voiceTries++;
            if ("system".equals(c.action)) {
                traceEvt("voice_action\",\"cmd\":\"system\",\"ok\":true,\"src\":\"intent\"");
                openSystemAssistantAction();
                return;
            }
            boolean ok = executeVoice(c);
            traceEvt("voice_action\",\"cmd\":\"" + esc(c.toString()) + "\",\"ok\":" + ok + ",\"src\":\"intent\"");
            if (ok) { voiceOks++; toast("语音指令：" + labelOf(c) + (t.isEmpty() ? "" : "（“" + t + "”）")); }
            return;
        }
        voiceListening = false; voicePartial = ""; voiceText = t; voiceErr = ""; voiceSay = "";
        if (t.isEmpty() || "unknown".equals(c.action)) {
            voiceErr = "没有匹配到指令" + (t.isEmpty() ? "（没有听清）" : "「" + t + "」");
            voiceSay = "换一种说法，或点「交给电视助手」用电视自带 AI；示例：跟读评分 / 重听原句 / 下一句 / 解释整句 / 查词 abandon / 关闭字幕 / 语速慢一点 / 回首页 / 泛听模式 / 快练 / 开始复习";
            host.invalidate(); traceState();
            return;
        }
        if ("help".equals(c.action)) {
            voiceSay = "可以说：跟读评分 / 重听原句 / 暂停 / 继续 / 下一句 / 上一句 / 解释整句 / 查词 abandon / 打开字幕 / 关闭字幕 / 语速慢一点 / 复读次数 / 选词 / 回首页 / 生词本 / 泛听模式 / 快练 / 开始复习 / 记住了 / 忘了 / 听力自测 / 打开电视助手";
            host.invalidate(); traceState();
            return;
        }
        if ("system".equals(c.action)) {
            traceEvt("voice_action\",\"cmd\":\"system\",\"ok\":true");
            closeVoice();
            openSystemAssistantAction();
            return;
        }
        boolean ok = executeVoice(c);
        traceEvt("voice_action\",\"cmd\":\"" + esc(c.toString()) + "\",\"ok\":" + ok + ",\"text\":\"" + esc(t) + "\"");
        if (ok) {
            voiceOks++;
            closeVoice();
            toast("语音指令：" + labelOf(c) + "（“" + t + "”）");
        } else {
            voiceErr = "「" + labelOf(c) + "」当前不可用：可能尚未进入跟读主屏，或还没有选中单词";
            host.invalidate(); traceState();
        }
    }

    private String labelOf(VoiceCommands.Cmd c) {
        String a = c.action, arg = c.arg;
        if ("lookup".equals(a)) return "查词 " + arg;
        if ("replay".equals(a)) return "重听当前句";
        if ("shadow".equals(a)) return "跟读评分";
        if ("score".equals(a)) return "查看评分";
        if ("record".equals(a)) return "开始/结束录音";
        if ("pause".equals(a)) return "暂停";
        if ("play".equals(a)) return "播放/继续";
        if ("next".equals(a)) return "下一句";
        if ("prev".equals(a)) return "上一句";
        if ("nextSection".equals(a)) return "下一节";
        if ("aiSent".equals(a)) return "AI 讲整句";
        if ("aiWord".equals(a)) return "AI 解析单词";
        if ("cc".equals(a)) return "on".equals(arg) ? "打开字幕" : "off".equals(arg) ? "关闭字幕" : "切换字幕";
        if ("speed".equals(a)) return "slow".equals(arg) ? "语速 0.8x" : "fast".equals(arg) ? "语速 1.0x" : "切换语速";
        if ("loop".equals(a)) return "复读次数";
        if ("hard".equals(a)) return "难点屏";
        if ("enterWord".equals(a)) return "选词查词";
        if ("section".equals(a)) return "句子清单";
        if ("summary".equals(a)) return "小节小结";
        if ("home".equals(a)) return "回首页";
        if ("shelf".equals(a)) return "在线语料册";
        if ("words".equals(a)) return "生词本";
        if ("stats".equals(a)) return "学习记录";
        if ("settings".equals(a)) return "设置与诊断";
        if ("back".equals(a)) return "返回";
        if ("system".equals(a)) return "电视系统助手";
        if ("help".equals(a)) return "指令帮助";
        if ("listen".equals(a)) return "泛听模式";
        if ("quick".equals(a)) return "快练 3 步";
        if ("review".equals(a)) return "今日复习";
        if ("remember".equals(a)) return "记住了";
        if ("forgot".equals(a)) return "忘了";
        if ("level".equals(a)) return "听力自测定级";
        if ("plan".equals(a)) return "8 周计划";
        return a;
    }

    private boolean ensurePracticeQuick() {
        if ("practice".equals(cur)) return true;
        if (curVideo != null && isVideoLoaded(curVideo) && curSents != null && curSents.length > 0) {
            show("practice");
            return "practice".equals(cur);
        }
        showPracticeFromCurrent();
        toast("正在进入跟读主屏… 进入后再试一次该指令");
        return false;
    }

    private boolean executeVoice(VoiceCommands.Cmd c) {
        String a = c.action, arg = c.arg;
        boolean practiceAct = "replay".equals(a) || "shadow".equals(a) || "record".equals(a) || "next".equals(a) || "prev".equals(a)
                || "hard".equals(a) || "enterWord".equals(a) || "aiSent".equals(a) || "play".equals(a) || "score".equals(a);
        if (practiceAct && !"practice".equals(cur)) {
            pendingVoice = c;
            boolean ready = curVideo != null && isVideoLoaded(curVideo) && curSents != null && curSents.length > 0;
            if (ready) show("practice"); else showPracticeFromCurrent();
            return true;
        }
        switch (a) {
            case "lookup": {
                WordResolver.WordInfo info = WordResolver.resolve(deck, arg);
                if (info == null || info.raw == null || info.raw.isEmpty()) { toast("查词失败：「" + arg + "」"); return false; }
                if (curVideo == null && corpus != null && !corpus.videos.isEmpty()) { curVideo = corpus.videos.get(0); secIdx = 0; ensureSec(); }
                openWordByText(arg, null, "voice");
                return true;
            }
            case "replay": if (!ensurePracticeQuick()) return false; replay(); return true;
            case "shadow": if (!ensurePracticeQuick()) return false; startShadow(); return true;
            case "score":
                if (lastScore == null) { if (!ensurePracticeQuick()) return false; toast("还没有评分：按「跟读」录一遍，或说「开始跟读」"); return true; }
                if (curSents == null || curSents.length == 0) return false;
                show("compare"); return true;
            case "record": if (!ensurePracticeQuick()) return false; toggleRec(); return true;
            case "pause":
                if ("practice".equals(cur) && P.playing && !P.paused) { togglePlay(); return true; }
                toast("当前没有在播放的原声"); return true;
            case "play":
                if (!"practice".equals(cur)) { if (!ensurePracticeQuick()) return false; return true; }
                if (!P.playing || P.paused) togglePlay();
                return true;
            case "next": if (!ensurePracticeQuick()) return false; nextSent(); return true;
            case "prev": if (!ensurePracticeQuick()) return false; prevSent(); return true;
            case "nextSection": startNextSection(); return true;
            case "aiSent": if (!ensurePracticeQuick()) return false; openAi("sent"); return true;
            case "aiWord":
                if (wordInfo == null) { toast("还没有选中单词：说「查词 abandon」或先按 ↑ 选词"); return false; }
                openAi("word"); return true;
            case "cc":
                if ("on".equals(arg)) setCC(true);
                else if ("off".equals(arg)) setCC(false);
                else if ("practice".equals(cur)) toggleCC();
                else { toast("请先进入跟读主屏再切换字幕"); return false; }
                return true;
            case "speed":
                if ("slow".equals(arg)) setSpeed(0.8f);
                else if ("fast".equals(arg)) setSpeed(1f);
                else if ("practice".equals(cur)) toggleSpeed();
                else { toast("请先进入跟读主屏再切换语速"); return false; }
                return true;
            case "loop": openLoop(); return true;
            case "hard":
                if (!ensurePracticeQuick()) return false;
                initHardChecked(); show("hard"); return true;
            case "enterWord": if (!ensurePracticeQuick()) return false; if (!wordMode) enterWordMode(); return true;
            case "section":
                if (curVideo == null) return false;
                navigate("section"); return true;
            case "summary": navigate("summary"); return true;
            case "home": show("home"); return true;
            case "shelf": show("shelf"); return true;
            case "words": if (corpus == null) return false; show("words"); return true;
            case "stats": if (corpus == null) return false; show("stats"); return true;
            case "settings": if (corpus == null) return false; show("settings"); return true;
            case "listen": if (corpus == null) return false; openListen(); return true;
            case "quick":
                if ("practice".equals(cur)) { toggleQuickMode(); return true; }
                if (!ensurePracticeQuick()) return false;
                toggleQuickMode(); return true;
            case "review":
                if (corpus == null) return false;
                show("review"); return true;
            case "remember":
                if (!"review".equals(cur)) {
                    if (progress.reviewCount() == 0) { toast("复习队列为空：在小节小结里把高频词块加入明日复习"); return true; }
                    show("review");
                }
                reviewKnow(0); return true;
            case "forgot":
                if (!"review".equals(cur)) {
                    if (progress.reviewCount() == 0) { toast("复习队列为空：在小节小结里把高频词块加入明日复习"); return true; }
                    show("review");
                }
                reviewForgot(0); return true;
            case "level": openLevelTest(); return true;
            case "plan": if (corpus == null) return false; show("stats"); return true;
            case "back": handleBack(); return true;
            default: return false;
        }
    }

    // ---------------------------------------------------------------- 深链（shadowingtv://…）

    public void onDeepLink(String uri) {
        if (uri == null) return;
        traceEvt("deeplink\",\"uri\":\"" + esc(uri) + "\"");
        String s = uri.trim();
        int i = s.indexOf("://");
        if (i >= 0) s = s.substring(i + 3);
        String query = "";
        int q = s.indexOf('?');
        if (q >= 0) { query = s.substring(q + 1); s = s.substring(0, q); }
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        s = s.toLowerCase(java.util.Locale.US);
        String page = s, arg = "";
        int sl = s.indexOf('/');
        if (sl >= 0) { page = s.substring(0, sl); arg = s.substring(sl + 1); }
        if ("open".equals(page) || "page".equals(page) || "go".equals(page)) { page = arg; arg = ""; }
        int pi = query.indexOf("page=");
        if (pi >= 0) {
            String v = query.substring(pi + 5);
            int amp = v.indexOf('&');
            if (amp >= 0) v = v.substring(0, amp);
            page = v.toLowerCase(java.util.Locale.US);
        }
        if (corpus == null) { toast("语料尚未加载完成，请稍后再试"); return; }
        if ("video".equals(page) && !arg.isEmpty()) {
            Model.Video v = corpus.byId(arg);
            if (v != null) { curVideo = v; secIdx = 0; ensureSec(); navigate("video"); return; }
        }
        if ("shadow".equals(page) || "follow".equals(page)) {
            if (!"practice".equals(cur)) navigate("practice");
            host.postDelayed(new Runnable() {
                @Override public void run() { if ("practice".equals(cur) && !P.recording) startShadow(); }
            }, 800);
            return;
        }
        if ("listen".equals(page)) { openListen(); return; }
        if ("level".equals(page)) { openLevelTest(); return; }
        if ("score".equals(page)) {
            if (lastScore != null && curSents != null && curSents.length > 0) { show("compare"); return; }
            toast("还没有评分：进入跟读主屏按「跟读」录一遍");
            navigate("practice");
            return;
        }
        boolean known = false;
        for (String p : PAGES) if (p.equals(page)) { known = true; break; }
        if (known) { navigate(page); return; }
        toast("无法识别的链接：" + uri);
    }

    // ---------------------------------------------------------------- 指针 / 空鼠点击

    /** 把 1920×1080 设计稿坐标的点击换算为命中节点（浮层节点在列表末尾，优先命中）。 */
    public void tap(float x, float y) {
        if (busyMsg != null || isLoading()) return;
        for (int i = nodes.size() - 1; i >= 0; i--) {
            Node n = nodes.get(i);
            if (x >= n.x - 4 && x <= n.x + n.w + 4 && y >= n.y - 4 && y <= n.y + n.h + 4) {
                if (foc != i) { foc = i; ensureVisible(n); }
                traceEvt("tap\",\"action\":\"" + esc(n.action) + "\",\"label\":\"" + esc(n.label) + "\"");
                dispatch(n);
                host.invalidate(); traceState();
                return;
            }
        }
    }

    // ---------------------------------------------------------------- 生词本页

    public void buildWordsCache() {
        wordsCache.clear();
        wordsItemsShown = 0;
        List<String[]> out = wordsCache;
        String note = "";
        if (wordsTab == 0) {
            List<String> keys = vocab.keys();
            for (String k : keys) {
                WordResolver.WordInfo r = WordResolver.resolve(deck, k);
                Deck.Entry e = r.e;
                int st = vocab.get(k) != null ? vocab.get(k).st : 0;
                out.add(new String[]{k, e != null ? e.p : "", e != null ? e.zh : "（内置库未收录）", "生词本 · " + VocabBook.dueLabel(st), st >= 2 ? "teal" : "violet", k});
            }
        } else if (wordsTab == 1) {
            java.util.HashSet<String> seen = new java.util.HashSet<String>();
            for (Model.Sentence s : curSents) addWordsFromSentence(s, seen, out);
        } else if (wordsTab == 2 && curVideo != null) {
            java.util.HashSet<String> seen = new java.util.HashSet<String>();
            for (Model.Section sec : curVideo.sections) for (Model.Sentence s : sec.sentences) addWordsFromSentence(s, seen, out);
        } else {
            List<String> ks = new ArrayList<String>(deck.words.keySet());
            java.util.Collections.sort(ks);
            for (String k : ks) {
                Deck.Entry e = deck.words.get(k);
                if (e == null || e.fx) continue;
                out.add(new String[]{k, e.p, e.zh, e.r.length > 0 ? "词根拆解" : "语境记忆", e.r.length > 0 ? "teal" : "muted", k});
            }
        }
        int total = out.size();
        if (total > 90) {
            while (out.size() > 90) out.remove(out.size() - 1);
            infoExtra = "limit";
        } else infoExtra = "";
        wordsItemsShown = out.size();
        wordsTotal = total;
    }

    public int wordsTotal = 0;

    private void addWordsFromSentence(Model.Sentence s, java.util.HashSet<String> seen, List<String[]> out) {
        for (Model.Word w : s.words) {
            WordResolver.WordInfo r = WordResolver.resolve(deck, w.w);
            if (r.key == null || r.e == null || r.e.fx) continue;
            if (seen.contains(r.key)) continue;
            seen.add(r.key);
            out.add(new String[]{r.raw, r.e.p, r.e.zh, r.e.r.length > 0 ? "词根拆解" : "语境记忆", r.e.r.length > 0 ? "teal" : "muted", r.key});
        }
    }

    // ---------------------------------------------------------------- 视频 / 小节入口

    public void openReal(Model.Video v) {
        if (v == null) return;
        final String vid = v.id;
        fetchVideoThen(vid, new Runnable() {
            @Override public void run() {
                Model.Video full = corpus.byId(vid);
                if (full == null) return;
                applyStartSection(full, 0, 0, 0);
                toast("开练 · " + Fmt.capFirst(full.title).substring(0, Math.min(30, Fmt.capFirst(full.title).length())) + " · 小节 1");
            }
        });
    }

    public void resumeLast() {
        if (corpus == null || corpus.videos.isEmpty()) return;
        Model.Video v = progress.hasLast() ? corpus.byId(progress.last.vid) : null;
        if (v == null) v = corpus.videos.get(0);
        final String vid = v.id;
        fetchVideoThen(vid, new Runnable() {
            @Override public void run() {
                Model.Video full = corpus.byId(vid);
                if (full == null) return;
                curVideo = full;
                secIdx = clamp(progress.hasLast() ? progress.last.sec : 0, 0, Math.max(0, full.sections.length - 1));
                ensureSec();
                P.reset(progress.hasLast() ? clamp(progress.last.s, 0, Math.max(0, curSents.length - 1)) : 0,
                        progress.hasLast() ? clamp(progress.last.step, 0, 6) : 0);
                P.cc = Steps.CC[P.step];
                show("practice");
            }
        });
    }

    public void showPracticeFromCurrent() {
        if (curVideo == null) { resumeLast(); return; }
        if ("practice".equals(cur)) return;
        final String vid = curVideo.id;
        fetchVideoThen(vid, new Runnable() {
            @Override public void run() { ensureSec(); if (!"practice".equals(cur)) show("practice"); }
        });
    }

    public void applyStartSection(Model.Video v, int idx, int sIdx, int step) {
        if (v == null || v.sections == null || idx < 0 || idx >= v.sections.length) return;
        curVideo = v; secIdx = idx; ensureSec();
        P.reset(clamp(sIdx, 0, Math.max(0, curSents.length - 1)), clamp(step, 0, 6));
        P.cc = Steps.CC[P.step];
        saveLast();
        show("practice");
    }

    public void startAtSectionFromVideo(int idx) {
        if (curVideo == null) return;
        final String vid = curVideo.id;
        final int target = idx;
        fetchVideoThen(vid, new Runnable() {
            @Override public void run() {
                Model.Video full = corpus.byId(vid);
                if (full == null) return;
                applyStartSection(full, target, 0, 0);
                ensureSec();
                if (curSec != null) toast("小节 " + (secIdx + 1) + " · " + curSec.startLabel + "–" + curSec.endLabel + " · " + curSec.sentenceCount + " 句");
            }
        });
    }

    /**
     * 下一节：在同一视频内按「易 / 难交替」排课（Plan.nextSection，优先未完成且难度相反的小节）；
     * 本视频可练小节全部完成 / 只剩当前节时，切到语料册下一个视频的第 1 节。
     */
    public void startNextSection() {
        if (corpus == null || corpus.videos.isEmpty()) return;
        Model.Video v = curVideo != null ? curVideo : corpus.videos.get(0);
        final int idx; final Model.Video tv; final boolean alternate;
        int nxt = -1;
        if (v.sections != null && v.sections.length > 1) {
            boolean[] dn = new boolean[v.sections.length];
            for (int d : progress.doneList(v.id)) if (d >= 0 && d < dn.length) dn[d] = true;
            int nx = Plan.nextSection(v.sections, dn, secIdx);
            if (nx >= 0 && nx != secIdx) nxt = nx;
        } else if (v.sections != null && v.sections.length == 1 && !progress.isDone(v.id, 0) && secIdx == 0) {
            nxt = 0; // 单小节视频还没练完：继续这一节
        }
        if (nxt >= 0) {
            tv = v; idx = nxt;
            alternate = v.sections.length > 1;
        } else {
            int i = corpus.indexOf(v.id);
            tv = corpus.videos.get((i + 1) % corpus.videos.size());
            idx = 0;
            alternate = false;
        }
        final String vid = tv.id;
        fetchVideoThen(vid, new Runnable() {
            @Override public void run() {
                Model.Video full = corpus.byId(vid);
                if (full == null) return;
                curVideo = full; secIdx = Math.min(idx, full.sections.length - 1); ensureSec();
                P.reset(0, 0);
                saveLast();
                show("practice");
                if (curSec != null) {
                    String pre = alternate ? "下一节（易/难交替）· " : (tv.id.equals(v.id) ? "下一节 · " : "下一视频 · ");
                    toast(pre + "小节 " + (secIdx + 1) + " · " + curSec.startLabel + "–" + curSec.endLabel + " · " + curSec.difficulty + " · " + curSec.sentenceCount + " 句");
                }
            }
        });
    }

    /** 小结页「加入明日复习队列」：记录来源视频 / 小节 / 命中句序号，次日到期后可原声带读。 */
    public void toggleReviewChunk(String c) {
        if (c == null || c.trim().isEmpty()) return;
        int today = todayDays();
        boolean added;
        if (progress.review.contains(c)) {
            progress.review.remove(c);
            added = false;
        } else {
            String vid = curVideo != null ? curVideo.id : progress.last.vid;
            int sec = curVideo != null ? secIdx : progress.last.sec;
            int si = 0;
            String low = c.toLowerCase();
            for (int i = 0; i < curSents.length; i++) {
                String tx = curSents[i].text;
                if (tx != null && tx.toLowerCase().contains(low)) { si = i; break; }
            }
            added = progress.review.add(c, vid, sec, si, today);
        }
        saveProgress();
        traceEvt("chunk_review\",\"text\":\"" + esc(c) + "\",\"added\":" + added + ",\"count\":" + progress.reviewCount() + ",\"due\":" + reviewDueCount());
        toast(added ? "已加入明日复习队列 · 明天以「原声带读」出现" : "已从复习队列移除");
        host.invalidate(); traceState();
    }

    // ---------------------------------------------------------------- 焦点导航

    public Node nodeAt(int i) { return (i >= 0 && i < nodes.size()) ? nodes.get(i) : null; }

    public void setF(int i) {
        int n = nodes.size();
        if (n == 0) { foc = 0; return; }
        foc = ((i % n) + n) % n;
        ensureVisible(nodes.get(foc));
        host.invalidate();
    }

    /**
     * 方向键移动焦点（几何距离：主轴 1，副轴 1.6 加权）。
     * 左右移动时先只在「同一行」里找最近的邻居，避免从筛选胶囊 / 卡片行跳到下一行的按钮；
     * 同一行到头后再在同一组（筛选胶囊 / 视频卡片）内换行或循环，保证每个按钮都能到达。
     */
    public boolean nearest(String dir) {
        int n = nodes.size();
        if (n == 0) return false;
        int curI = Math.max(0, Math.min(foc, n - 1));
        Node curN = nodes.get(curI);
        float cx = curN.cx(), cy = curN.cy();
        int best = -1; float bd = 1e9f;
        boolean left = "left".equals(dir), right = "right".equals(dir), up = "up".equals(dir), down = "down".equals(dir);
        if (left || right) {
            for (int i = 0; i < n; i++) {
                if (i == curI) continue;
                Node e = nodes.get(i);
                if (Math.abs(e.cy() - cy) > Math.max(26f, Math.min(curN.h, e.h) * 0.6f)) continue;
                float dx = e.cx() - cx;
                if (left ? dx >= -8 : dx <= 8) continue;
                float d = Math.abs(dx);
                if (d < bd) { bd = d; best = i; }
            }
            if (best >= 0) { setF(best); return true; }
            // 同一行没有可去节点：同一组筛选胶囊 / 视频卡片顺延到下一行（或循环）
            String a = curN.action == null ? "" : curN.action;
            if (a.startsWith("filter") || "openReal".equals(a)) {
                int first = -1, last = -1;
                for (int i = 0; i < n; i++) {
                    if (i == curI || !a.equals(nodes.get(i).action)) continue;
                    if (first < 0) first = i;
                    last = i;
                }
                if (first >= 0) {
                    int t = right ? curI + 1 : curI - 1;
                    if (t >= n || t < first || !a.equals(nodes.get(t).action)) t = right ? first : last;
                    setF(t); return true;
                }
            }
        }
        for (int i = 0; i < n; i++) {
            if (i == curI) continue;
            Node e = nodes.get(i);
            float dx = e.cx() - cx, dy = e.cy() - cy;
            boolean ok = (left && dx < -8) || (right && dx > 8) || (up && dy < -8) || (down && dy > 8);
            if (!ok) continue;
            float d = (left || right) ? (Math.abs(dx) + Math.abs(dy) * 1.6f) : (Math.abs(dy) + Math.abs(dx) * 1.6f);
            if (d < bd) { bd = d; best = i; }
        }
        if (best >= 0) { setF(best); return true; }
        return false;
    }

    private int scrollOf(int kind) { return kind == 1 ? pageScroll : kind == 2 ? wordScroll : kind == 3 ? aiScroll : 0; }

    private void setScroll(int kind, int v) {
        if (kind == 1) pageScroll = Math.max(0, Math.min(pageMaxScroll, v));
        else if (kind == 2) wordScroll = Math.max(0, Math.min(wordMaxScroll, v));
        else if (kind == 3) aiScroll = Math.max(0, Math.min(aiMaxScroll, v));
    }

    private void ensureVisible(Node n) {
        if (n.scroll == Node.SCROLL_NONE) return;
        int[] vp = n.scroll == Node.SCROLL_PAGE ? vpPage : n.scroll == Node.SCROLL_WORD ? vpWord : vpAi;
        if (vp[1] <= vp[0]) return;
        int sc = scrollOf(n.scroll);
        if (n.y < vp[0] + 6) sc -= (int) (vp[0] + 6 - n.y);
        else if (n.y + n.h > vp[1] - 6) sc += (int) (n.y + n.h - (vp[1] - 6));
        setScroll(n.scroll, sc);
    }

    // ---------------------------------------------------------------- 按键

    public void onKey(String k) {
        if (busyMsg != null) return;
        if ("voice".equals(k) || "v".equals(k)) {
            if (voiceOpen) closeVoice(); else openVoice();
            host.invalidate(); traceState();
            return;
        }
        if ("menu".equals(k)) {
            if (menuOpen) closeMenu();
            else if (!anyModal() && "practice".equals(cur)) openMenu();
            host.invalidate(); traceState();
            return;
        }
        if (k.length() == 1 && Character.isDigit(k.charAt(0))) {
            if (isLoading()) return;
            int d = k.charAt(0) - '0';
            String p = d == 0 ? PAGES[9] : PAGES[d - 1];
            closeAllModals();
            shadowPending = false;
            navigate(p);
            host.invalidate(); traceState();
            return;
        }
        if ("t".equals(k)) {
            if (loopOpen) closeLoop();
            else if (!aiOpen && !wordOpen && !menuOpen && !voiceOpen) openLoop();
            host.invalidate(); traceState();
            return;
        }
        if ("m".equals(k)) {
            if (anyModal()) return;
            if ("practice".equals(cur)) {
                if (wordMode) wordMode = false;
                toggleRec();
            } else showPracticeFromCurrent();
            host.invalidate(); traceState();
            return;
        }
        if ("ok".equals(k)) { okKey(); host.invalidate(); traceState(); return; }
        if ("back".equals(k)) { handleBack(); host.invalidate(); traceState(); return; }
        boolean modal = anyModal();
        if ("up".equals(k) || "down".equals(k)) {
            if (modal) {
                if (aiOpen) {
                    int tgt = clamp(aiScroll + ("down".equals(k) ? 150 : -150), 0, aiMaxScroll);
                    if (tgt != aiScroll) { aiScroll = tgt; traceState(); return; }
                }
                nearest(k); traceState(); return;
            }
            if ("practice".equals(cur)) {
                if (wordMode) {
                    if ("up".equals(k)) exitWordMode();
                    else { wordMode = false; setF(1); }
                    traceState(); return;
                }
                if ("up".equals(k)) { enterWordMode(); return; }
            }
            nearest(k); traceState(); return;
        }
        if ("left".equals(k) || "right".equals(k)) {
            boolean isLeft = "left".equals(k);
            if (modal) { nearest(k); traceState(); return; }
            if ("practice".equals(cur)) {
                if (wordMode) { moveWordCursor(isLeft ? -1 : 1); return; }
                Node e = nodeAt(foc);
                if (e != null && "pill".equals(e.group)) {
                    // 胶囊行内左右移动；已在行首 / 行尾则切到上一句 / 下一句
                    int t = nearestInGroup("pill", k);
                    if (t >= 0) { setF(t); traceState(); return; }
                    if (isLeft) prevSent(); else nextSent();
                    return;
                }
                // 其它按钮（上一句 / 下一句等）：先看同行左右是否有按钮，没有则切句
                if (nearest(k)) { traceState(); return; }
                if (isLeft) prevSent(); else nextSent();
                return;
            }
            nearest(k); traceState(); return;
        }
    }

    /** 只在指定分组内按方向找最近节点（避免胶囊行左右移动时跳到下方按钮）。 */
    private int nearestInGroup(String group, String dir) {
        int n = nodes.size();
        if (n == 0) return -1;
        Node curN = nodes.get(Math.max(0, Math.min(foc, n - 1)));
        float cx = curN.cx(), cy = curN.cy();
        boolean left = "left".equals(dir);
        int best = -1; float bd = 1e9f;
        for (int i = 0; i < n; i++) {
            if (i == foc) continue;
            Node e = nodes.get(i);
            if (!group.equals(e.group)) continue;
            float dx = e.cx() - cx;
            if (left ? dx < -8 : dx > 8) {
                float d = Math.abs(dx) + Math.abs(e.cy() - cy) * 1.6f;
                if (d < bd) { bd = d; best = i; }
            }
        }
        return best;
    }

    public boolean isLoading() { return loading || loadFailed; }

    private void okKey() {
        if (loading) { return; }
        if (loadFailed) { startCatalog(); return; }
        Node e = nodeAt(foc);
        if (e == null) return;
        boolean modal = anyModal();
        if ("practice".equals(cur) && wordMode && !modal) {
            if ("enterWord".equals(e.action)) { exitWordMode(); return; }
            openWordByIndex(wIdx);
            return;
        }
        dispatch(e);
    }

    private void handleBack() {
        if (voiceOpen) { closeVoice(); return; }
        if (menuOpen) { closeMenu(); return; }
        if (aiOpen) {
            if (aiShowPrompt) { aiShowPrompt = false; aiScroll = 0; toast("返回解析"); host.invalidate(); traceState(); return; }
            closeAi(); return;
        }
        if (wordOpen) { closeWord(); return; }
        if (loopOpen) { closeLoop(); return; }
        if ("practice".equals(cur) && wordMode) { exitWordMode(); return; }
        if ("practice".equals(cur)) {
            if (P.recording) { finishRecording(); return; }
            shadowPending = false;
            saveLast(); show("section"); return;
        }
        if ("section".equals(cur)) { show("video"); return; }
        if ("video".equals(cur)) { show("shelf"); return; }
        if ("home".equals(cur)) { host.exitApp(); return; }
        if ("shelf".equals(cur)) { show("home"); return; }
        if ("hard".equals(cur) || "compare".equals(cur)) { show("practice"); return; }
        if ("review".equals(cur) || "listen".equals(cur) || "level".equals(cur)) { show("home"); return; }
        show("home");
    }

    private void navigate(String p) {
        if (p == null) return;
        if ("practice".equals(p)) {
            if ("practice".equals(cur)) {
                closeAllModals();
                foc = 1;
                host.invalidate(); traceState();
                return;
            }
            showPracticeFromCurrent(); return;
        }
        if ("listen".equals(p)) { openListen(); return; }
        if ("level".equals(p)) { openLevelTest(); return; }
        if ("review".equals(p)) { if (corpus == null) return; show("review"); return; }
        if ("video".equals(p) || "section".equals(p)) {
            if (curVideo == null) return;
            final String dest = p;
            fetchVideoThen(curVideo.id, new Runnable() {
                @Override public void run() {
                    if ("video".equals(dest)) show("video");
                    else { ensureSec(); show("section"); }
                }
            });
            return;
        }
        if ("hard".equals(p) || "compare".equals(p) || "summary".equals(p)) {
            if (curSents.length == 0) return;
            if ("hard".equals(p)) initHardChecked();
            if ("compare".equals(p) && lastScore == null) { toast("还没有评分：进入跟读主屏按「跟读」录一遍即可评分"); return; }
            show(p);
            return;
        }
        if (corpus == null) return;
        show(p);
    }

    private void dispatch(Node e) {
        String a = e.action;
        switch (a) {
            case "subFocus":
            case "primary": handlePrimary(); break;
            case "resume": resumeLast(); break;
            case "today": startNextSection(); break;
            case "shelf": show("shelf"); break;
            case "video": show("video"); break;
            case "words": show("words"); break;
            case "stats": show("stats"); break;
            case "settings": show("settings"); break;
            case "home": show("home"); break;
            case "openReal": {
                Model.Video v = corpus == null ? null : corpus.byId(e.data);
                if (v != null) openReal(v);
                break;
            }
            case "filterSrc": shelfSrc = e.data; pageScroll = 0; host.invalidate(); traceState(); break;
            case "filterLevel": {
                if (!Shelf.ALL.equals(e.data) && !levelAllowsLevel(e.data)) {
                    toast("当前「" + levelName() + "」隐藏了 " + e.data + "：在「听力自测定级」里切档位或点「显示全部难度」");
                    break;
                }
                shelfLevel = e.data; pageScroll = 0; host.invalidate(); traceState(); break;
            }
            case "filterDur": shelfDur = e.data; pageScroll = 0; host.invalidate(); traceState(); break;
            case "filterTopic": shelfTopic = e.data; pageScroll = 0; host.invalidate(); traceState(); break;
            case "levelTest": openLevelTest(); break;
            case "levelPick": pickLevel(parseInt(e.data, 1)); break;
            case "levelPlay": playLevelSentence(parseInt(e.data, 0)); break;
            case "shelfAll": toggleShelfShowAll(); break;
            case "levelBack": show("home"); break;
            case "review":
            case "reviewOpen": show("review"); break;
            case "reviewPlay": playReviewItem(parseInt(e.data, 0)); break;
            case "reviewKnow": reviewKnow(parseInt(e.data, 0)); break;
            case "reviewForgot": reviewForgot(parseInt(e.data, 0)); break;
            case "reviewBack": show("home"); break;
            case "listen": openListen(); break;
            case "listenToggle": toggleListen(); break;
            case "listenNextSec": listenNextSec(); break;
            case "listenPractice": show("practice"); break;
            case "listenHome": show("home"); break;
            case "llmTest": testLlm(); break;
            case "pickSeg": {
                int idx = parseInt(e.data, 0);
                startAtSectionFromVideo(idx);
                break;
            }
            case "startCurrentSeg": {
                if (curVideo == null) break;
                final String vid = curVideo.id; final int idx = secIdx;
                fetchVideoThen(vid, new Runnable() {
                    @Override public void run() {
                        Model.Video full = corpus.byId(vid);
                        if (full == null) return;
                        applyStartSection(full, idx, 0, 0);
                    }
                });
                break;
            }
            case "openSection": {
                if (curVideo == null) break;
                fetchVideoThen(curVideo.id, new Runnable() {
                    @Override public void run() { ensureSec(); show("section"); }
                });
                break;
            }
            case "pickSentence": {
                int i = parseInt(e.data, 0);
                applyStartSection(curVideo, secIdx, i, 0);
                break;
            }
            case "startSecBtn": applyStartSection(curVideo, secIdx, P.s, 0); break;
            case "replay": replay(); break;
            case "prev": prevSent(); break;
            case "reload":
            case "retry": startCatalog(); break;
            case "shadow": startShadow(); break;
            case "menuOpen": openMenu(); break;
            case "menuClose": closeMenu(); break;
            case "menuItem": menuItem(e.data); break;
            case "voiceOpen": openVoice(); break;
            case "voiceClose": closeVoice(); break;
            case "voiceRetry": retryVoice(); break;
            case "voiceSystem": openSystemAssistantAction(); break;
            case "cc": toggleCC(); break;
            case "speed": toggleSpeed(); break;
            case "record": toggleRec(); break;
            case "next": nextSent(); break;
            case "loopRow":
            case "loopOpen": openLoop(); break;
            case "loopDec": stepLoop(e.data, -1); break;
            case "loopInc": stepLoop(e.data, 1); break;
            case "loopPreset": applyLoopPreset(e.data); break;
            case "loopClose": closeLoop(); break;
            case "enterWord": enterWordMode(); break;
            case "aiWord": openAi("word"); break;
            case "aiSent": openAi("sent"); break;
            case "addWord": toggleAddWord(); break;
            case "wordReplay": wordReplay(); break;
            case "wordClose": closeWord(); break;
            case "wordJump": openWordByText(e.data, null, wordFrom); break;
            case "aiPrompt": togglePrompt(); break;
            case "aiBack": closeAi(); break;
            case "aiCloseAll": {
                closeAi(); if (wordOpen) closeWord();
                wordMode = false; foc = 0;
                host.invalidate(); traceState();
                break;
            }
            case "chunk": toggleReviewChunk(e.data); break;
            case "summaryNext": startNextSection(); break;
            case "summaryHome": show("home"); break;
            case "mark": toggleHard(parseInt(e.data, 0)); break;
            case "hardDone": hardDone(); break;
            case "cmpListen": listenOriginal(); break;
            case "cmpPlayRec": playRecording(); break;
            case "cmpRerecord":
            case "scoreAgain": rerecord(); break;
            case "cmpDone": compareDone(); break;
            case "wordTab": wordsTab = parseInt(e.data, 0); pageScroll = 0; host.invalidate(); traceState(); break;
            case "openWordItem": openWordByText(e.data, null, "words"); break;
            default: break;
        }
    }

    // ---------------------------------------------------------------- 生命周期

    public void onPause() {
        if (P.playing && !P.paused && "practice".equals(cur)) {
            P.elapsedMs = (now() - anchorUptime) * (double) P.speed;
            P.playing = false; P.paused = true;
        }
        if ("listen".equals(cur) && listenOn && !listenPaused) {
            listenElapsedMs = Math.max(0, now() - anchorUptime);
            listenPaused = true;
            listenFocusPause();
        }
        shadowPending = false;
        player.pause();
        stopRecPlayer();
        if (P.recording && recorder.isRunning()) finishRecording();
        if (voiceOpen || voiceListening) {
            voiceOpen = false; voiceListening = false; voicePartial = "";
            host.stopVoiceRecognition();
        }
        aiReqSeq++; llmBusy = false;
        saveLast();
    }

    public void onDestroy() {
        gen++; epoch++; streamReq++;
        if ("listen".equals(cur)) flushListenFocus();
        if (voiceOpen || voiceListening) host.stopVoiceRecognition();
        player.release();
        stopRecPlayer();
        recorder.abort();
        api.shutdown();
        thumbs.shutdown();
        saveLoopCfg(); saveVocab(); saveProgress();
    }

    // ---------------------------------------------------------------- 追踪（实机自动化测试 / 性能日志）

    public static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default: if (c < 0x20) b.append(' '); else b.append(c);
            }
        }
        return b.toString();
    }

    /** partialJson 形如：事件名\",\"k\":v（自动包成 {"evt":"事件名","k":v} 合法 JSON，供 logcat 自动化解析）。 */
    public void traceEvt(String partialJson) {
        Log.i(TAG, "EVT {\"evt\":\"" + partialJson + "}");
    }

    public String streamState() {
        if (streamPreparing) return "preparing";
        if (streamReady) return "ready";
        if (streamFailed) return "failed";
        return "idle";
    }

    public String infoForPage() {
        switch (cur) {
            case "home": return "videos=" + (corpus == null ? 0 : corpus.videos.size()) + " vocab=" + vocab.size() + " done=" + progress.totalDoneSections()
                    + " level=" + userLevel + " wk=" + progress.thisWeekDays(todayDays()) + "/" + Progress.WEEK_TARGET
                    + " planWeek=" + progress.planWeek(todayDays()) + " todayMin=" + progress.todayMinutes(todayDays())
                    + " reviewN=" + progress.reviewCount() + " reviewDue=" + reviewDueCount();
            case "shelf": return "src=" + shelfSrc + " level=" + shelfLevel + " dur=" + shelfDur + " topic=" + shelfTopic
                    + " count=" + shelfVideos().size() + " hidden=" + shelfHiddenCount() + " userLevel=" + userLevel + " shelfAll=" + shelfShowAll;
            case "video": return "segs=" + (curVideo == null ? 0 : curVideo.sections.length) + " rests=" + (curVideo == null ? 0 : curVideo.restSections.length)
                    + " secIdx=" + secIdx + " loaded=" + isVideoLoaded(curVideo);
            case "section": return "sec=" + secIdx + " sents=" + curSents.length + " ps=" + P.s;
            case "practice": return "s=" + (P.s + 1) + "/" + curSents.length + " elapsedMs=" + Math.round(P.elapsedMs) + " resolveMs=" + audioResolveMs
                    + " prepareMs=" + audioPrepareMs + " firstAudioMs=" + firstAudioMs + " streamErr=" + (streamErr == null ? "" : streamErr.replace(' ', '_'))
                    + " recOk=" + (lastRec != null && lastRec.ok) + " recMs=" + (lastRec != null ? lastRec.durMs : 0)
                    + " shadow=" + (shadowPending ? 1 : 0) + " recPurpose=" + recPurpose + " score=" + (lastScore == null ? -1 : lastScore.total)
                    + " quick=" + (P.quick ? 1 : 0) + " stepNo=" + P.stepNo() + "/" + P.stepTotal() + " stepName=" + stepLabel(P.step);
            case "hard": return "items=" + hardCount + " checked=" + hardCheckedCount();
            case "compare": return "recOk=" + (lastRec != null && lastRec.ok) + " recMs=" + (lastRec != null ? lastRec.durMs : 0)
                    + " onsetMs=" + (lastRec != null ? lastRec.onsetMs : -1) + " pauseRatio=" + (lastRec != null ? String.format(java.util.Locale.US, "%.2f", lastRec.pauseRatio) : "0")
                    + " env=" + (lastRec != null && lastRec.env != null ? lastRec.env.length : 0)
                    + " score=" + (lastScore == null ? -1 : lastScore.total) + " valid=" + (lastScore != null && lastScore.valid)
                    + " grade=" + (lastScore == null ? "" : lastScore.grade)
                    + " rhythm=" + (lastScore == null ? -1 : lastScore.rhythm) + " complete=" + (lastScore == null ? -1 : lastScore.complete)
                    + " fluency=" + (lastScore == null ? -1 : lastScore.fluency) + " volume=" + (lastScore == null ? -1 : lastScore.volume)
                    + " onset=" + (lastScore == null ? -1 : lastScore.onset) + " purpose=" + recPurpose
                    + " recWpm=" + (lastScore == null ? 0 : lastScore.recWpm) + " pauseCount=" + (lastScore == null ? 0 : lastScore.pauseCount)
                    + " quick=" + (P.quick ? 1 : 0) + " baselines=" + progress.baselines().size();
            case "summary": return "chunks=" + chunkList().size() + " reviewed=" + progress.reviewCount() + " due=" + reviewDueCount()
                    + " done=" + (curVideo == null ? 0 : progress.doneCount(curVideo.id));
            case "stats": return "focusSec=" + progress.totalFocusSec() + " doneSecs=" + progress.totalDoneSections() + " streak=" + progress.streak(todayDays())
                    + " wk=" + progress.thisWeekDays(todayDays()) + " planWeek=" + progress.planWeek(todayDays())
                    + " reviewN=" + progress.reviewCount() + " reviewDue=" + reviewDueCount()
                    + " baseN=" + progress.baselines().size()
                    + " baseWpm=" + (progress.latestBaseline() == null ? 0 : progress.latestBaseline().wpm)
                    + " basePauses=" + (progress.latestBaseline() == null ? 0 : progress.latestBaseline().pauses)
                    + " prevWpm=" + (progress.previousBaseline() == null ? 0 : progress.previousBaseline().wpm);
            case "settings": return "deckMs=" + deckMs + " corpusMs=" + corpusMs + " prepareMs=" + audioPrepareMs + " resolveMs=" + audioResolveMs
                    + " firstAudioMs=" + firstAudioMs + " drawMs=" + lastDrawMs + " maxDrawMs=" + maxDrawMs + " frames=" + drawFrames
                    + " streamErrCnt=" + streamErrorCount + " recCount=" + recCount + " micErr=" + (micErr == null ? "" : micErr.replace(' ', '_'))
                    + " voice=" + voiceTries + "/" + voiceOks + " base=" + api.base()
                    + " llm=" + (llmConfigured ? 1 : 0) + " llmModel=" + llmModel + " llmHost=" + llmHost + " llmTestMs=" + llmTestMs
                    + " serverVer=" + llmVersion + " llmBusy=" + llmBusy;
            case "words": return "tab=" + wordsTab + " items=" + wordsItemsShown + " total=" + wordsTotal + " vocab=" + vocab.size();
            case "review": {
                ReviewQueue.Item f0 = progress.reviewCount() == 0 ? null : reviewItems().get(0);
                return "items=" + progress.reviewCount() + " due=" + reviewDueCount() + " shown=" + reviewItems().size()
                        + " stage0=" + (progress.reviewCount() == 0 ? 0 : 1)
                        + " firstDue=" + (f0 == null ? 0 : f0.dueDay - todayDays())
                        + " firstStage=" + (f0 == null ? -1 : f0.stage);
            }
            case "listen": return "vid=" + (curVideo == null ? "" : curVideo.id) + " sec=" + secIdx + " s=" + listenS + "/" + curSents.length
                    + " on=" + listenOn + " paused=" + listenPaused + " stream=" + streamState() + " todayMin=" + progress.todayMinutes(todayDays());
            case "level": return "userLevel=" + userLevel + " sents=" + levelSentences().size() + " shelfAll=" + shelfShowAll;
            default: return "";
        }
    }

    public List<String> chunkList() {
        List<String> chunks = new ArrayList<String>();
        java.util.HashSet<String> seen = new java.util.HashSet<String>();
        for (Model.Sentence s : curSents) {
            if (s.chunks == null) continue;
            for (String c : s.chunks) {
                String k = c.toLowerCase();
                if (seen.contains(k)) continue;
                seen.add(k); chunks.add(c);
                if (chunks.size() >= 5) return chunks;
            }
        }
        return chunks;
    }

    public void traceState() {
        StringBuilder b = new StringBuilder(512);
        b.append("STATE {\"page\":\"").append(esc(cur)).append("\",\"foc\":").append(foc).append(",\"n\":").append(nodes.size());
        Node f = nodeAt(foc);
        b.append(",\"fl\":\"").append(esc(f == null ? "" : f.label)).append("\",\"fa\":\"").append(esc(f == null ? "" : f.action)).append("\"");
        b.append(",\"na\":[");
        for (int i = 0; i < nodes.size() && i < 160; i++) { if (i > 0) b.append(','); b.append('"').append(esc(nodes.get(i).action)).append('"'); }
        b.append("]");
        // v1.4：按 action 汇总计数（na 受 logcat 单行长度限制只取前 160 项，全站语料数千节点时不够用）
        b.append(",\"nac\":{");
        java.util.LinkedHashMap<String, Integer> nm = new java.util.LinkedHashMap<String, Integer>();
        for (int i = 0; i < nodes.size(); i++) {
            String a = nodes.get(i).action;
            Integer c = nm.get(a);
            nm.put(a, c == null ? 1 : c + 1);
        }
        boolean firstNa = true;
        for (java.util.Map.Entry<String, Integer> en : nm.entrySet()) {
            if (!firstNa) b.append(',');
            firstNa = false;
            b.append('"').append(esc(en.getKey())).append("\":").append(en.getValue());
        }
        b.append("},\"modal\":\"").append(voiceOpen ? "voice" : menuOpen ? "menu" : aiOpen ? "ai" : wordOpen ? "word" : loopOpen ? "loop" : "").append("\"");
        b.append(",\"menu\":").append(menuOpen).append(",\"voice\":").append(voiceOpen).append(",\"listening\":").append(voiceListening);
        b.append(",\"voiceText\":\"").append(esc(voiceText)).append("\",\"voiceErr\":\"").append(esc(voiceErr)).append("\"");
        b.append(",\"score\":").append(lastScore == null ? -1 : lastScore.total).append(",\"scoreValid\":").append(lastScore != null && lastScore.valid);
        b.append(",\"shadow\":").append(shadowPending).append(",\"recPurpose\":\"").append(esc(recPurpose)).append("\"");
        b.append(",\"wordMode\":").append(wordMode).append(",\"wIdx\":").append(wIdx);
        b.append(",\"word\":\"").append(esc(wordKey)).append("\",\"raw\":\"").append(esc(wordInfo == null ? "" : wordInfo.raw)).append("\"");
        b.append(",\"ctx\":").append(wordCtx != null && wordCtx.s != null ? 1 : 0);
        b.append(",\"vocab\":").append(vocab.size());
        b.append(",\"aiKind\":\"").append(aiKind).append("\",\"aiRevealed\":").append(aiRevealed).append(",\"aiSecs\":").append(aiOpen ? aiSections().size() : 0);
        b.append(",\"prompt\":").append(aiShowPrompt);
        b.append(",\"loops\":\"").append(loopCfg.csv()).append("\",\"total\":").append(loopCfg.total());
        b.append(",\"step\":").append(P.step).append(",\"repeat\":").append(P.repeat).append(",\"s\":").append(P.s);
        b.append(",\"playing\":").append(P.playing).append(",\"paused\":").append(P.paused).append(",\"cc\":").append(P.cc);
        b.append(",\"speed\":").append(String.format(java.util.Locale.US, "%.1f", P.speed)).append(",\"recording\":").append(P.recording);
        b.append(",\"stream\":\"").append(streamState()).append("\",\"busy\":\"").append(busyMsg != null ? "1" : "").append("\"");
        b.append(",\"loading\":").append(loading ? 1 : loadFailed ? 2 : 0);
        b.append(",\"err\":\"").append(esc(lastNetErr)).append("\"");
        // v1.2.0 新功能状态（供实机 e2e 断言）
        b.append(",\"quick\":").append(P.quick).append(",\"stepTotal\":").append(P.stepTotal()).append(",\"stepNo\":").append(P.stepNo());
        b.append(",\"listenOn\":").append(listenOn).append(",\"listenPaused\":").append(listenPaused).append(",\"listenS\":").append(listenS);
        b.append(",\"reviewN\":").append(progress.reviewCount()).append(",\"reviewDue\":").append(reviewDueCount());
        b.append(",\"userLevel\":").append(userLevel).append(",\"shelfAll\":").append(shelfShowAll);
        Progress.Baseline lb = progress.latestBaseline();
        b.append(",\"wk\":").append(progress.thisWeekDays(todayDays())).append(",\"planWeek\":").append(progress.planWeek(todayDays()));
        b.append(",\"baseN\":").append(progress.baselines().size()).append(",\"baseWpm\":").append(lb == null ? 0 : lb.wpm)
                .append(",\"basePauses\":").append(lb == null ? 0 : lb.pauses);
        b.append(",\"llm\":").append(llmConfigured).append(",\"llmModel\":\"").append(esc(llmModel)).append("\",\"llmBusy\":").append(llmBusy);
        b.append(",\"aiSrc\":\"").append(esc(aiSource)).append("\",\"aiModel\":\"").append(esc(aiModel)).append("\",\"aiErr\":\"").append(esc(shortTxt(aiError, 80))).append("\"");
        b.append(",\"info\":\"").append(esc(infoForPage())).append("\"}");
        Log.i(TAG, b.toString());
    }

    // ---------------------------------------------------------------- 小工具

    public static String shortTxt(String s, int n) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').trim();
        return t.length() <= n ? t : t.substring(0, Math.max(0, n - 1)) + "…";
    }

    public static int clamp(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }

    public static int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }
}
