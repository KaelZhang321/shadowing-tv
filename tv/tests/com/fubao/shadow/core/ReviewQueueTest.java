package com.fubao.shadow.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 明日复习队列（1 → 3 → 7 → 15 天间隔复习）单元测试。 */
public class ReviewQueueTest {
    @Test public void addIsDueNextDay() {
        ReviewQueue q = new ReviewQueue();
        assertEquals(0, q.size());
        assertTrue(q.add("How are you", "vid1", 0, 3, 100));
        assertFalse(q.add("how are you", "vid1", 0, 4, 100)); // 重复（大小写不敏感）
        assertFalse(q.add("   ", "vid1", 0, 5, 100));          // 空文本
        assertEquals(1, q.size());
        assertEquals(0, q.dueCount(100));
        assertEquals(1, q.dueCount(101));
        assertEquals("明天复习", q.label("How are you", 100));
        assertEquals("今天复习", q.label("How are you", 101));
        assertEquals("待复习", q.label("How are you", 102));
        assertEquals(-1, q.daysUntilDue("not in queue", 101));
        assertEquals(1, q.daysUntilDue("HOW ARE YOU", 100));
        ReviewQueue.Item it = q.get("how are you");
        assertNotNull(it);
        assertEquals("vid1", it.vid);
        assertEquals(3, it.si);
        assertEquals(0, it.stage);
        assertEquals(100, it.addedDay);
    }

    @Test public void intervalProgressionAndMastery() {
        ReviewQueue q = new ReviewQueue();
        q.add("at the end of the day", "v", 1, 2, 10);
        // 第 1 轮（11 天到期）：记住了 → stage 1，3 天后
        assertFalse(q.markDone("at the end of the day", 11));
        assertEquals(1, q.get("at the end of the day").stage);
        assertEquals(14, q.get("at the end of the day").dueDay);
        assertEquals("3 天后复习", q.label("at the end of the day", 11));
        assertEquals(0, q.dueCount(13));
        assertEquals(1, q.dueCount(14));
        // 第 2 轮（14 天）：→ 7 天后（21）
        assertFalse(q.markDone("at the end of the day", 14));
        assertEquals(21, q.get("at the end of the day").dueDay);
        assertEquals("7 天后复习", q.label("at the end of the day", 14));
        // 第 3 轮（21 天）：→ 15 天后（36）
        assertFalse(q.markDone("at the end of the day", 21));
        assertEquals(36, q.get("at the end of the day").dueDay);
        assertEquals("15 天后复习", q.label("at the end of the day", 21));
        // 第 4 轮（36 天）：达到 MASTER_STAGE → 移出队列
        assertTrue(q.markDone("at the end of the day", 36));
        assertEquals(0, q.size());
        assertFalse(q.markDone("at the end of the day", 37)); // 已移出
    }

    @Test public void forgotStepsBackAndDueToday() {
        ReviewQueue q = new ReviewQueue();
        q.add("a lot of", "v", 0, 0, 1);
        q.markDone("a lot of", 2);                 // stage 1, due 5
        q.markDone("a lot of", 5);                 // stage 2, due 12
        q.markAgain("a lot of", 12);               // 忘了：stage 1, due 12（今天）
        assertEquals(1, q.get("a lot of").stage);
        assertEquals(12, q.get("a lot of").dueDay);
        assertEquals(1, q.dueCount(12));
        q.markAgain("a lot of", 12);               // stage 0，仍今天
        assertEquals(0, q.get("a lot of").stage);
        assertEquals(1, q.dueCount(12));
        q.markAgain("unknown", 12);                // 不在队列：无操作
        assertEquals(1, q.size());
        assertTrue(q.remove("a lot of"));
        assertFalse(q.remove("a lot of"));
        assertEquals(0, q.size());
    }

    @Test public void dueOrderAndJsonRoundTrip() {
        ReviewQueue q = new ReviewQueue();
        q.add("first", "v1", 0, 1, 20);   // 21 天到期
        q.add("second", "v2", 1, 2, 21);  // 22 天到期
        assertEquals(0, q.dueCount(20));
        assertEquals(1, q.dueCount(21));
        assertEquals("first", q.due(21).get(0).text);
        assertEquals(2, q.dueCount(22));
        q.markDone("first", 21);   // stage 1, due 24
        q.markAgain("second", 21); // stage 0, due 21
        assertEquals(1, q.dueCount(22));
        assertEquals(1, q.dueCount(23));
        assertEquals(2, q.dueCount(24));
        String js = q.toJson();
        ReviewQueue r = ReviewQueue.fromJson(js);
        assertEquals(2, r.size());
        ReviewQueue.Item a = r.get("first"), b = r.get("second");
        assertEquals("v1", a.vid); assertEquals(0, a.sec); assertEquals(1, a.si);
        assertEquals(1, a.stage); assertEquals(24, a.dueDay); assertEquals(20, a.addedDay);
        assertEquals(0, b.stage); assertEquals(21, b.dueDay); assertEquals(2, b.si); assertEquals("v2", b.vid);
        assertEquals(js, r.toJson());
        assertEquals(0, ReviewQueue.fromJson(null).size());
        assertEquals(0, ReviewQueue.fromJson("{bad").size());
        assertNull(r.get("missing"));
    }
}
