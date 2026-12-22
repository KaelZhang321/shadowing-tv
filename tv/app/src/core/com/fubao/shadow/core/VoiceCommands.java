package com.fubao.shadow.core;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 语音指令解析（中英文混合，纯 Java）：把系统语音识别返回的文本映射为 App 动作。
 * 用于和电视系统语音识别服务（Sony VoiceRecognitionService / Android SpeechRecognizer）打通：
 * 系统负责听写，App 负责理解并执行跟读相关操作。
 */
public final class VoiceCommands {
    private VoiceCommands() { }

    public static final class Cmd {
        public final String action, arg;
        public Cmd(String action, String arg) { this.action = action; this.arg = arg == null ? "" : arg; }
        @Override public String toString() { return action + (arg.isEmpty() ? "" : ":" + arg); }
    }

    private static final Pattern LOOKUP_1 = Pattern.compile(
            "(?:查词|查一下|查一查|查询|帮我查|查|define|look\\s*up|lookup|what\\s+does)\\s+([a-z][a-z'\\-]{1,29})");
    private static final Pattern LOOKUP_2 = Pattern.compile(
            "([a-z][a-z'\\-]{1,29})\\s*(?:是什么意思|什么意思|啥意思|怎么读|怎么念)");
    private static final Pattern LOOKUP_3 = Pattern.compile(
            "what\\s+(?:does|is)\\s+([a-z][a-z'\\-]{1,29})\\s+mean");

    public static String normalize(String raw) {
        if (raw == null) return "";
        String t = raw.toLowerCase(Locale.ROOT).trim();
        // 全角标点 / 常见标点 → 空格；保留字母、数字、中文、撇号、连字符
        t = t.replace('\u2019', '\'').replaceAll("[\\p{Punct}，。？！、：；“”‘’（）()【】《》\\s]+", " ").trim();
        return t;
    }

    public static Cmd parse(String raw) {
        String t = normalize(raw);
        if (t.isEmpty()) return new Cmd("unknown", "");

        // 1) 查词（带英文单词）优先
        Matcher m = LOOKUP_3.matcher(t);
        if (m.find()) return new Cmd("lookup", m.group(1));
        m = LOOKUP_1.matcher(t);
        if (m.find()) {
            String w = m.group(1);
            if (!w.equals("up") && !w.equals("this") && !w.equals("that")) return new Cmd("lookup", w);
        }
        m = LOOKUP_2.matcher(t);
        if (m.find()) return new Cmd("lookup", m.group(1));

        // 2) 学习模式（PRD 补齐：泛听 / 快练 / 复习队列 / 档位自测）
        if (has(t, "泛听模式", "泛听", "连续播放", "连续听", "只听", "extensive listening", "listen mode", "background listen")) return new Cmd("listen", "");
        if (has(t, "快练模式", "快练", "快速练", "三步练", "quick practice", "quick mode")) return new Cmd("quick", "");
        if (has(t, "今日复习", "明日复习", "复习队列", "开始复习", "复习", "review")) return new Cmd("review", "");
        // 「没记住 / 忘了」先于「记住」判断
        if (has(t, "没记住", "记不住", "忘记了", "忘了", "forgot", "forgotten", "didn't remember")) return new Cmd("forgot", "");
        if (has(t, "记住了", "记住", "记得了", "remembered", "got it")) return new Cmd("remember", "");
        if (has(t, "听力自测", "自测定级", "水平测试", "我的档位", "设置档位", "档位", "level test", "placement")) return new Cmd("level", "");
        if (has(t, "8周计划", "8 周计划", "八周计划", "周计划", "学习计划", "study plan")) return new Cmd("plan", "");

        // 3) 帮助 / 系统助手
        if (has(t, "帮助", "能做什么", "怎么用", "指令", "help", "what can you do")) return new Cmd("help", "");
        if (has(t, "电视助手", "智能助手", "系统助手", "电视的助手", "assistant")) return new Cmd("system", "");

        // 3) 跟读评分 / 评分
        if (has(t, "跟读评分", "开始跟读", "跟读练习", "跟读", "shadowing", "shadow")) return new Cmd("shadow", "");
        if (has(t, "评分", "打分", "打个分", "得分", "分数", "多少分", "几分", "点评", "score")) return new Cmd("score", "");

        // 4) 播放控制（顺序：暂停/继续/录音/重听/上下句）
        if (has(t, "暂停", "停一下", "pause", "stop")) return new Cmd("pause", "");
        if (has(t, "继续", "接着", "resume", "continue")) return new Cmd("play", "");
        if (has(t, "录音", "record")) return new Cmd("record", "");
        if (has(t, "重听", "再听", "重新播放", "再放一遍", "再来一遍", "replay", "play again", "listen again", "repeat")) return new Cmd("replay", "");
        if (has(t, "下一节", "下一课", "下个视频", "下一个视频", "next section", "next lesson")) return new Cmd("nextSection", "");
        if (has(t, "下一句", "下句", "next sentence", "next one") || t.equals("next")) return new Cmd("next", "");
        if (has(t, "上一句", "上句", "previous", "prev sentence", "last sentence") || t.equals("prev") || t.equals("previous")) return new Cmd("prev", "");
        if (has(t, "播放", "开始", "继续播放", "play")) return new Cmd("play", "");

        // 5) 讲解
        if (has(t, "解释整句", "讲整句", "讲解整句", "分析整句", "整句解析", "这句话什么意思", "这句什么意思", "这句话的意思", "explain this sentence", "explain sentence", "explain the sentence")) return new Cmd("aiSent", "");
        if (has(t, "解释单词", "讲单词", "讲解单词", "分析单词", "单词解析", "解释这个单词", "explain the word", "explain word")) return new Cmd("aiWord", "");

        // 6) 设置类
        if (has(t, "字幕", "captions", "caption", "subtitles", "subtitle")) {
            String arg = "toggle";
            if (has(t, "打开", "开启", "显示", "打开字幕", "on", "show")) arg = "on";
            else if (has(t, "关闭", "关掉", "关", "off", "hide", "不要")) arg = "off";
            return new Cmd("cc", arg);
        }
        if (has(t, "语速", "变速", "speed", "慢一点", "慢点", "快一点", "快点")) {
            String arg = "toggle";
            if (has(t, "慢", "slow")) arg = "slow";
            else if (has(t, "快", "正常", "fast", "normal")) arg = "fast";
            return new Cmd("speed", arg);
        }
        if (has(t, "复读次数", "复读", "遍数", "循环次数", "重复次数", "loop")) return new Cmd("loop", "");
        if (has(t, "难点屏", "难点", "标记难点", "hard")) return new Cmd("hard", "");
        if (has(t, "选词模式", "选词", "选单词", "查词模式", "查词", "word mode")) return new Cmd("enterWord", "");
        if (has(t, "句子清单", "句子列表", "看句子")) return new Cmd("section", "");
        if (has(t, "小结", "总结", "summary")) return new Cmd("summary", "");

        // 7) 页面导航
        if (has(t, "首页", "回首页", "主页", "主界面", "home")) return new Cmd("home", "");
        if (has(t, "语料册", "课程列表", "课程", "选课", "shelf", "courses", "catalog")) return new Cmd("shelf", "");
        if (has(t, "生词本", "单词本", "词库", "vocabulary", "wordbook", "words")) return new Cmd("words", "");
        if (has(t, "学习记录", "记录", "进度", "stats", "progress")) return new Cmd("stats", "");
        if (has(t, "设置", "诊断", "settings")) return new Cmd("settings", "");
        if (has(t, "返回", "退出", "关闭", "back", "close", "cancel")) return new Cmd("back", "");

        return new Cmd("unknown", t);
    }

    private static boolean has(String t, String... keys) {
        for (String k : keys) if (t.contains(k)) return true;
        return false;
    }

    /** 界面上展示的示例指令。 */
    public static final String[] EXAMPLES = {
            "跟读评分", "重听原句", "下一句", "解释整句", "查词 abandon", "关闭字幕", "语速慢一点", "回首页",
            "泛听模式", "快练", "开始复习", "记住了"
    };
}
