package com.fubao.shadow.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** corpus.json -> Model.Corpus。 */
public final class CorpusParser {
    private CorpusParser() { }

    @SuppressWarnings("unchecked")
    public static Model.Corpus parse(String json) {
        Map<String, Object> root = Json.obj(Json.parse(json));
        Map<String, Object> meta = Json.obj(root.get("meta"));
        List<Object> vids = Json.arr(root.get("videos"));
        List<Model.Video> videos = new ArrayList<Model.Video>();
        if (vids != null) for (Object o : vids) videos.add(video(Json.obj(o)));
        return new Model.Corpus(
                Json.integer(meta, "totalSentences", 0),
                Json.integer(meta, "totalDurationSec", 0),
                Json.integer(meta, "totalPreviewSentences", 0),
                Json.integer(meta, "videoCount", videos.size()),
                videos);
    }

    private static Model.Video video(Map<String, Object> m) {
        List<Object> secs = Json.arr(m.get("sections"));
        Model.Section[] sections = new Model.Section[secs == null ? 0 : secs.size()];
        if (secs != null) for (int i = 0; i < sections.length; i++) sections[i] = section(Json.obj(secs.get(i)));
        List<Object> rest = Json.arr(m.get("restSections"));
        Model.RestSection[] rests = new Model.RestSection[rest == null ? 0 : rest.size()];
        if (rest != null) for (int i = 0; i < rests.length; i++) rests[i] = rest(Json.obj(rest.get(i)));
        return new Model.Video(
                Json.str(m, "id"), Json.str(m, "videoId"), Json.str(m, "title"), Json.str(m, "titleFull"),
                Json.str(m, "speaker"), Json.str(m, "channel"), Json.str(m, "duration"),
                Json.integer(m, "durationSec", 0), Json.str(m, "viewsLabel"), Json.str(m, "uploadDate"),
                Json.str(m, "category"), Json.str(m, "level"), Json.integer(m, "wpm", 0),
                Json.dbl(m, "longWordPct", 0), Json.dbl(m, "avgWords", 0), Json.str(m, "topic"),
                Json.strArray(m, "topics"), Json.str(m, "thumbnail"), Json.str(m, "captionsKind"),
                Json.integer(m, "totalSentences", 0), Json.integer(m, "totalSections", 0),
                sections, rests);
    }

    private static Model.Section section(Map<String, Object> m) {
        List<Object> sents = Json.arr(m.get("sentences"));
        Model.Sentence[] sentences = new Model.Sentence[sents == null ? 0 : sents.size()];
        if (sents != null) for (int i = 0; i < sentences.length; i++) sentences[i] = sentence(Json.obj(sents.get(i)));
        return new Model.Section(
                Json.str(m, "id"), Json.integer(m, "n", 0), Json.integer(m, "startMs", 0),
                Json.integer(m, "endMs", 0), Json.str(m, "startLabel"), Json.str(m, "endLabel"),
                Json.dbl(m, "durationSec", 0), Json.integer(m, "sentenceCount", sentences.length),
                Json.integer(m, "wpm", 0), Json.str(m, "level"), Json.str(m, "levelBasis"),
                Json.str(m, "difficulty"), Json.strArray(m, "changes"), sentences);
    }

    private static Model.RestSection rest(Map<String, Object> m) {
        return new Model.RestSection(
                Json.integer(m, "n", 0), Json.integer(m, "startMs", 0), Json.integer(m, "endMs", 0),
                Json.str(m, "startLabel"), Json.str(m, "endLabel"), Json.dbl(m, "durationSec", 0),
                Json.integer(m, "sentenceCount", 0), Json.integer(m, "wpm", 0), Json.str(m, "level"),
                Json.str(m, "difficulty"));
    }

    private static Model.Sentence sentence(Map<String, Object> m) {
        List<Object> ws = Json.arr(m.get("words"));
        Model.Word[] words = new Model.Word[ws == null ? 0 : ws.size()];
        if (ws != null) for (int i = 0; i < words.length; i++) {
            Map<String, Object> w = Json.obj(ws.get(i));
            words[i] = new Model.Word(Json.str(w, "w"), Json.integer(w, "t", 0));
        }
        List<Object> cs = Json.arr(m.get("changes"));
        Model.Change[] changes = new Model.Change[cs == null ? 0 : cs.size()];
        if (cs != null) for (int i = 0; i < changes.length; i++) {
            Map<String, Object> c = Json.obj(cs.get(i));
            changes[i] = new Model.Change(Json.str(c, "type"), Json.str(c, "from"), Json.str(c, "to"), Json.str(c, "hint"));
        }
        return new Model.Sentence(
                Json.str(m, "text"), Json.integer(m, "startMs", 0), Json.integer(m, "endMs", 0),
                Json.integer(m, "durMs", 0), words, changes, Json.strArray(m, "chunks"));
    }
}
