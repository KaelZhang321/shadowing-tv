package com.fubao.shadow;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.app.SearchManager;

import com.fubao.shadow.data.OnlineApi;
import com.fubao.shadow.data.ThumbLoader;
import com.fubao.shadow.ui.ShadowView;
import com.fubao.shadow.ui.Ui;

import java.util.ArrayList;

/** 入口 Activity：遥控器按键映射、系统语音识别（电视语音服务）、系统语音搜索意图与生命周期。 */
public final class MainActivity extends Activity implements Ui.Host {
    private static final String TAG = "ShadowTV";
    private static final int REQ_REC = 7001;

    private final Handler h = new Handler(Looper.getMainLooper());
    private OnlineApi api;
    private ThumbLoader thumbs;
    private Ui ui;
    private ShadowView view;
    private boolean paused = false;

    // 系统语音识别（Android SpeechRecognizer → 电视自带 RecognitionService，如 Sony VoiceRecognitionService）
    private SpeechRecognizer sr;
    private boolean srFallback = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemBars();
        api = new OnlineApi(this);
        thumbs = new ThumbLoader();
        ui = new Ui(this, api, thumbs);
        view = new ShadowView(this, ui);
        setContentView(view);
        Log.i(Ui.TAG, "EVT {\"boot\":\"MainActivity\",\"base\":\"" + ui.esc(api.base()) + "\",\"ver\":\"" + Ui.VERSION + "\"}");
        handleIntent(getIntent());
    }

    private void hideSystemBars() {
        View d = getWindow().getDecorView();
        d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    // ---------------------------------------------------------------- Ui.Host

    @Override public Context ctx() { return this; }

    @Override public void invalidate() { if (view != null) view.invalidate(); }

    @Override public void postDelayed(Runnable r, long ms) { h.postDelayed(r, ms); }

    @Override public void removeCallbacks(Runnable r) { h.removeCallbacks(r); }

    @Override public boolean hasRecordPermission() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void requestRecordPermission() {
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_REC);
    }

    @Override public void exitApp() { finish(); }

    @Override public void startVoiceRecognition() {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                srFallback = false;
                startListening(null);
            }
        });
    }

    @Override public void stopVoiceRecognition() {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (sr != null) {
                    try { sr.cancel(); } catch (Exception ignored) { }
                }
                Log.i(TAG, "EVT {\"voice_sr\":\"cancel\"}");
            }
        });
    }

    @Override public boolean openSystemAssistant() {
        try {
            Intent it = new Intent("android.intent.action.ASSIST");
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(it);
            Log.i(TAG, "EVT {\"voice_sr\":\"open_system_assistant\"}");
            return true;
        } catch (ActivityNotFoundException e) {
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- 系统语音识别

    private void ensureRecognizer() {
        if (sr != null) return;
        sr = SpeechRecognizer.createSpeechRecognizer(this);
        sr.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle params) {
                Log.i(TAG, "EVT {\"voice_sr\":\"ready\"}");
            }
            @Override public void onBeginningOfSpeech() {
                Log.i(TAG, "EVT {\"voice_sr\":\"speech_begin\"}");
            }
            @Override public void onRmsChanged(float rmsdB) { }
            @Override public void onBufferReceived(byte[] buffer) { }
            @Override public void onEndOfSpeech() {
                Log.i(TAG, "EVT {\"voice_sr\":\"speech_end\"}");
            }
            @Override public void onError(int error) {
                Log.i(TAG, "EVT {\"voice_sr_error\":" + error + "}");
                // 语言不受支持时去掉语言参数重试一次（使用系统默认语言）
                if ((error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) && !srFallback) {
                    srFallback = true;
                    startListening("default");
                    return;
                }
                if (ui != null) ui.onVoiceError(error, voiceErrName(error));
            }
            @Override public void onResults(Bundle results) {
                ArrayList<String> list = results == null ? null : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                String text = (list != null && !list.isEmpty()) ? list.get(0) : "";
                Log.i(TAG, "EVT {\"voice_sr\":\"results\",\"n\":" + (list == null ? 0 : list.size()) + "}");
                if (ui != null) ui.onVoiceResult(text);
            }
            @Override public void onPartialResults(Bundle partialResults) {
                ArrayList<String> list = partialResults == null ? null : partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (list != null && !list.isEmpty() && ui != null) ui.onVoicePartial(list.get(0));
            }
            @Override public void onEvent(int eventType, Bundle params) { }
        });
    }

    private void startListening(String mode) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Log.i(TAG, "EVT {\"voice_sr\":\"unavailable\"}");
            if (ui != null) ui.onVoiceError(-1001, "电视上没有可用的系统语音识别服务");
            return;
        }
        ensureRecognizer();
        try { sr.cancel(); } catch (Exception ignored) { }
        Intent it = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        it.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, mode == null ? RecognizerIntent.LANGUAGE_MODEL_FREE_FORM : RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        it.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        it.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
        it.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        if (!"default".equals(mode)) {
            it.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN");
            it.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "zh-CN");
        }
        Log.i(TAG, "EVT {\"voice_sr\":\"start\",\"mode\":\"" + (mode == null ? "zh" : mode) + "\"}");
        try {
            sr.startListening(it);
        } catch (Exception e) {
            Log.i(TAG, "EVT {\"voice_sr\":\"start_fail\"}");
            if (ui != null) ui.onVoiceError(-1002, "启动语音识别失败：" + e.getClass().getSimpleName());
        }
    }

    private static String voiceErrName(int code) {
        switch (code) {
            case SpeechRecognizer.ERROR_AUDIO: return "录音出错（请检查电视/遥控器麦克风）";
            case SpeechRecognizer.ERROR_CLIENT: return "识别客户端错误";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: return "没有录音权限";
            case SpeechRecognizer.ERROR_NETWORK: return "识别网络错误";
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: return "识别网络超时";
            case SpeechRecognizer.ERROR_NO_MATCH: return "没听清，请再说一遍";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY: return "识别服务忙，请稍后再试";
            case SpeechRecognizer.ERROR_SERVER: return "识别服务返回错误";
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: return "没有检测到说话（请确认麦克风可用）";
            case SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED: return "识别服务不支持中文";
            case SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE: return "识别语言不可用";
            case SpeechRecognizer.ERROR_TOO_MANY_REQUESTS: return "识别请求过多";
            case SpeechRecognizer.ERROR_SERVER_DISCONNECTED: return "识别服务已断开";
            default: return "识别失败（代码 " + code + "）";
        }
    }

    // ---------------------------------------------------------------- 系统意图（TV 语音搜索 / 深链）

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (intent == null || ui == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            Log.i(TAG, "EVT {\"intent\":\"view\",\"uri\":\"" + ui.esc(intent.getData().toString()) + "\"}");
            ui.onDeepLink(intent.getData().toString());
            return;
        }
        String q = null;
        if ("android.media.action.MEDIA_PLAY_FROM_SEARCH".equals(action)) {
            q = intent.getStringExtra(SearchManager.QUERY);
            if (q == null) q = intent.getStringExtra("query");
        } else if (Intent.ACTION_SEARCH.equals(action)) {
            q = intent.getStringExtra(SearchManager.QUERY);
        }
        if (q != null && !q.trim().isEmpty()) {
            Log.i(TAG, "EVT {\"intent\":\"voice_search\",\"q\":\"" + ui.esc(q) + "\"}");
            ui.onVoiceResult(q);
        }
    }

    // ---------------------------------------------------------------- 按键映射

    private static String mapKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: return "up";
            case KeyEvent.KEYCODE_DPAD_DOWN: return "down";
            case KeyEvent.KEYCODE_DPAD_LEFT: return "left";
            case KeyEvent.KEYCODE_DPAD_RIGHT: return "right";
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_BUTTON_A: return "ok";
            case KeyEvent.KEYCODE_BACK: return "back";
            case KeyEvent.KEYCODE_T: return "t";
            case KeyEvent.KEYCODE_M: return "m";
            case KeyEvent.KEYCODE_V: return "v";        // 语音指令浮层（应用内快捷键，避免系统拦截 231）
            case KeyEvent.KEYCODE_MENU: return "menu";  // 跟读主屏「更多」二级菜单
            case KeyEvent.KEYCODE_SEARCH: return "v";
            case 231: /* KEYCODE_VOICE_ASSIST / 遥控器麦克风键（部分机型系统会拦截为 assist） */
            case KeyEvent.KEYCODE_ASSIST: return "voice";
            case KeyEvent.KEYCODE_0: case KeyEvent.KEYCODE_NUMPAD_0: return "0";
            case KeyEvent.KEYCODE_1: case KeyEvent.KEYCODE_NUMPAD_1: return "1";
            case KeyEvent.KEYCODE_2: case KeyEvent.KEYCODE_NUMPAD_2: return "2";
            case KeyEvent.KEYCODE_3: case KeyEvent.KEYCODE_NUMPAD_3: return "3";
            case KeyEvent.KEYCODE_4: case KeyEvent.KEYCODE_NUMPAD_4: return "4";
            case KeyEvent.KEYCODE_5: case KeyEvent.KEYCODE_NUMPAD_5: return "5";
            case KeyEvent.KEYCODE_6: case KeyEvent.KEYCODE_NUMPAD_6: return "6";
            case KeyEvent.KEYCODE_7: case KeyEvent.KEYCODE_NUMPAD_7: return "7";
            case KeyEvent.KEYCODE_8: case KeyEvent.KEYCODE_NUMPAD_8: return "8";
            case KeyEvent.KEYCODE_9: case KeyEvent.KEYCODE_NUMPAD_9: return "9";
            default: return null;
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        String k = mapKey(keyCode);
        if (k == null) return super.onKeyDown(keyCode, event);
        boolean oneShot = "ok".equals(k) || "back".equals(k) || "t".equals(k) || "m".equals(k) || "voice".equals(k)
                || "v".equals(k) || "menu".equals(k)
                || (k.length() == 1 && Character.isDigit(k.charAt(0)));
        if (oneShot && event.getRepeatCount() > 0) return true;
        if (ui != null) ui.onKey(k);
        return true;
    }

    // ---------------------------------------------------------------- 权限 / 生命周期

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_REC) {
            boolean ok = grantResults != null && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            Log.i(TAG, "EVT {\"perm\":\"RECORD_AUDIO\",\"granted\":" + ok + "}");
            if (ui != null) ui.onRecordPermission(ok);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        paused = false;
        if (view != null) view.startLoop();
        if (ui != null) Log.i(TAG, "EVT {\"resume\":1}");
    }

    @Override
    protected void onPause() {
        super.onPause();
        paused = true;
        if (view != null) view.stopLoop();
        if (ui != null) { ui.onPause(); ui.traceState(); }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (view != null) view.stopLoop();
        if (sr != null) {
            try { sr.destroy(); } catch (Exception ignored) { }
            sr = null;
        }
        if (ui != null) ui.onDestroy();
    }
}
