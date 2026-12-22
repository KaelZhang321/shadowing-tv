package com.fubao.shadow.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** 语音指令解析单元测试（中英文混用）。 */
public class VoiceCommandsTest {
    private static String act(String s) { return VoiceCommands.parse(s).action; }
    private static String arg(String s) { return VoiceCommands.parse(s).arg; }

    @Test public void playbackCommands() {
        assertEquals("replay", act("重听原句"));
        assertEquals("replay", act("再听一遍"));
        assertEquals("replay", act("replay"));
        assertEquals("pause", act("暂停"));
        assertEquals("play", act("继续"));
        assertEquals("next", act("下一句"));
        assertEquals("next", act("next"));
        assertEquals("prev", act("上一句"));
        assertEquals("nextSection", act("下一节"));
        assertEquals("play", act("开始播放"));
    }

    @Test public void shadowAndScore() {
        assertEquals("shadow", act("跟读"));
        assertEquals("shadow", act("开始跟读"));
        assertEquals("shadow", act("跟读评分"));
        assertEquals("shadow", act("shadowing"));
        assertEquals("score", act("评分"));
        assertEquals("score", act("给我打个分"));
        assertEquals("aiSent", act("解释整句"));
        assertEquals("aiSent", act("这句话什么意思"));
        assertEquals("aiWord", act("解释单词"));
        assertEquals("aiWord", act("explain the word"));
    }

    @Test public void lookupWords() {
        assertEquals("lookup", act("查词 abandon"));
        assertEquals("abandon", arg("查词 abandon"));
        assertEquals("lookup", act("查询 resilience"));
        assertEquals("resilience", arg("帮我查一下 resilience 什么意思"));
        assertEquals("lookup", act("abandon 是什么意思"));
        assertEquals("lookup", act("what does resilient mean"));
        assertEquals("resilient", arg("What does resilient mean?"));
        // 没有英文词时按其它指令 / 未知处理
        assertEquals("enterWord", act("查词"));
        assertEquals("enterWord", act("选词模式"));
    }

    @Test public void settingsCommands() {
        assertEquals("cc", act("关闭字幕"));
        assertEquals("off", arg("关闭字幕"));
        assertEquals("cc", act("打开字幕"));
        assertEquals("on", arg("打开字幕"));
        assertEquals("cc", act("开启字幕"));
        assertEquals("on", arg("开启字幕"));
        assertEquals("cc", act("字幕"));
        assertEquals("toggle", arg("字幕"));
        assertEquals("speed", act("语速慢一点"));
        assertEquals("slow", arg("语速慢一点"));
        assertEquals("speed", act("说快一点"));
        assertEquals("fast", arg("说快一点"));
        assertEquals("loop", act("复读次数"));
        assertEquals("hard", act("难点屏"));
        assertEquals("section", act("句子清单"));
        assertEquals("summary", act("小结"));
    }

    @Test public void learningModeCommands() {
        assertEquals("listen", act("泛听模式"));
        assertEquals("listen", act("泛听"));
        assertEquals("listen", act("连续播放"));
        assertEquals("quick", act("快练"));
        assertEquals("quick", act("开始快练"));
        assertEquals("review", act("开始复习"));
        assertEquals("review", act("今日复习"));
        assertEquals("review", act("复习队列"));
        assertEquals("remember", act("记住了"));
        assertEquals("remember", act("我记住了"));
        assertEquals("forgot", act("忘了"));
        assertEquals("forgot", act("没记住"));
        assertEquals("forgot", act("我忘了"));
        assertEquals("level", act("听力自测"));
        assertEquals("level", act("我的档位"));
        assertEquals("plan", act("8周计划"));
        assertEquals("plan", act("周计划"));
        // 不破坏已有指令
        assertEquals("lookup", act("查词 abandon"));
        assertEquals("replay", act("重听原句"));
        assertEquals("loop", act("复读次数"));
        assertEquals("stats", act("学习记录"));
        assertEquals("settings", act("设置"));
        assertEquals("shadow", act("跟读评分"));
        assertEquals(true, VoiceCommands.EXAMPLES.length >= 12);
    }

    @Test public void navigationAndAssistant() {
        assertEquals("home", act("回首页"));
        assertEquals("shelf", act("打开语料册"));
        assertEquals("words", act("生词本"));
        assertEquals("stats", act("学习记录"));
        assertEquals("settings", act("设置"));
        assertEquals("back", act("返回"));
        assertEquals("system", act("打开电视智能助手"));
        assertEquals("help", act("你能做什么"));
        assertEquals("record", act("开始录音"));
        assertEquals("unknown", act("今天天气怎么样"));
    }
}
