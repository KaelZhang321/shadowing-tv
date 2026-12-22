package com.fubao.shadow.core;

import java.util.ArrayList;
import java.util.List;

/** 语料领域模型（与 tools/fetch_youtube_corpus.py 产物一一对应）。 */
public final class Model {
    private Model() { }

    public static final class Word {
        public final String w;
        public final int t;
        public Word(String w, int t) { this.w = w; this.t = t; }
    }

    public static final class Change {
        public final String type, from, to, hint;
        public Change(String type, String from, String to, String hint) {
            this.type = type; this.from = from; this.to = to; this.hint = hint;
        }
    }

    public static final class Sentence {
        public final String text;
        public final int startMs, endMs, durMs;
        public final Word[] words;
        public final Change[] changes;
        public final String[] chunks;

        public Sentence(String text, int startMs, int endMs, int durMs, Word[] words, Change[] changes, String[] chunks) {
            this.text = text; this.startMs = startMs; this.endMs = endMs; this.durMs = durMs;
            this.words = words; this.changes = changes; this.chunks = chunks;
        }

        /** 与前端一致的词级时间查询：返回当前时间（相对句首毫秒）已读到的词下标，未开始为 -1。 */
        public int wordIndexAt(double elapsedMs) {
            int hi = -1;
            for (int i = 0; i < words.length; i++) {
                if (elapsedMs >= words[i].t) hi = i; else break;
            }
            return hi;
        }
    }

    public static final class Section {
        public final String id;
        public final int n, startMs, endMs, sentenceCount, wpm;
        public final String startLabel, endLabel, level, levelBasis, difficulty;
        public final double durationSec;
        public final String[] changes;
        public final Sentence[] sentences;

        public Section(String id, int n, int startMs, int endMs, String startLabel, String endLabel,
                       double durationSec, int sentenceCount, int wpm, String level, String levelBasis,
                       String difficulty, String[] changes, Sentence[] sentences) {
            this.id = id; this.n = n; this.startMs = startMs; this.endMs = endMs;
            this.startLabel = startLabel; this.endLabel = endLabel; this.durationSec = durationSec;
            this.sentenceCount = sentenceCount; this.wpm = wpm; this.level = level;
            this.levelBasis = levelBasis; this.difficulty = difficulty; this.changes = changes;
            this.sentences = sentences;
        }
    }

    public static final class RestSection {
        public final int n, startMs, endMs, sentenceCount, wpm;
        public final String startLabel, endLabel, level, difficulty;
        public final double durationSec;

        public RestSection(int n, int startMs, int endMs, String startLabel, String endLabel,
                           double durationSec, int sentenceCount, int wpm, String level, String difficulty) {
            this.n = n; this.startMs = startMs; this.endMs = endMs;
            this.startLabel = startLabel; this.endLabel = endLabel; this.durationSec = durationSec;
            this.sentenceCount = sentenceCount; this.wpm = wpm; this.level = level; this.difficulty = difficulty;
        }
    }

    public static final class Video {
        public final String id, videoId, title, titleFull, speaker, channel, duration, uploadDate, category,
                level, topic, thumbnail, captionsKind, viewsLabel;
        public final int durationSec, totalSentences, totalSections, wpm;
        public final double longWordPct, avgWords;
        public final String[] topics;
        public final Section[] sections;
        public final RestSection[] restSections;

        public Video(String id, String videoId, String title, String titleFull, String speaker, String channel,
                     String duration, int durationSec, String viewsLabel, String uploadDate, String category,
                     String level, int wpm, double longWordPct, double avgWords, String topic, String[] topics,
                     String thumbnail, String captionsKind, int totalSentences, int totalSections,
                     Section[] sections, RestSection[] restSections) {
            this.id = id; this.videoId = videoId; this.title = title; this.titleFull = titleFull;
            this.speaker = speaker; this.channel = channel; this.duration = duration;
            this.durationSec = durationSec; this.viewsLabel = viewsLabel; this.uploadDate = uploadDate;
            this.category = category; this.level = level; this.wpm = wpm; this.longWordPct = longWordPct;
            this.avgWords = avgWords; this.topic = topic; this.topics = topics; this.thumbnail = thumbnail;
            this.captionsKind = captionsKind; this.totalSentences = totalSentences;
            this.totalSections = totalSections; this.sections = sections; this.restSections = restSections;
        }

        public int previewSentences() {
            int n = 0;
            for (Section s : sections) n += s.sentences.length;
            return n;
        }
    }

    public static final class Corpus {
        public final int totalSentences, totalDurationSec, totalPreviewSentences, videoCount;
        public final List<Video> videos;

        public Corpus(int totalSentences, int totalDurationSec, int totalPreviewSentences, int videoCount,
                      List<Video> videos) {
            this.totalSentences = totalSentences; this.totalDurationSec = totalDurationSec;
            this.totalPreviewSentences = totalPreviewSentences; this.videoCount = videoCount;
            this.videos = new ArrayList<Video>(videos);
        }

        public Video byId(String id) {
            for (Video v : videos) if (v.id.equals(id)) return v;
            return null;
        }

        public int indexOf(String id) {
            for (int i = 0; i < videos.size(); i++) if (videos.get(i).id.equals(id)) return i;
            return -1;
        }
    }
}
