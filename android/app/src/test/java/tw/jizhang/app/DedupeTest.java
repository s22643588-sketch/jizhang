package tw.jizhang.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** 自動記帳去重複規則的單元測試（對應 docs/打包/自動記帳去重複修正.md）。 */
public class DedupeTest {

    static final String SMS = "com.google.android.apps.messaging";
    static final String BANK = "com.cathaybk.mymobibank.android";
    static final String WALLET = "com.google.android.apps.walletnfcrel";
    static final long T0 = 1_764_000_000_000L;

    Dedupe.State st;
    int recorded;

    @Before
    public void setUp() {
        st = new Dedupe.State();
        recorded = 0;
    }

    /** 模擬 AutoStore：每次都經過 JSON 存取，確保存檔格式也正確。 */
    Dedupe.Verdict feed(Dedupe.Event e, long now) {
        st = DedupeCodec.load(DedupeCodec.save(st), null);
        Dedupe.Verdict v = Dedupe.check(st, e, now);
        if (v == Dedupe.Verdict.NEW) recorded++;
        return v;
    }

    static Dedupe.Event push(String pkg, String key, String body, long when, double amt) {
        return new Dedupe.Event(pkg, key, body, when, false, amt, "out", "國泰世華", "1234");
    }

    static Dedupe.Event sms(String body, long msgTime, double amt) {
        return new Dedupe.Event(SMS, "0|" + SMS + "|7|null|10123", body, msgTime, true,
                amt, "out", "國泰世華", "1234");
    }

    static final String SMS_TEXT = "國泰世華卡末四碼1234於GOOGLE*Google Play刷卡消費NT$90";
    static final String PUSH_TEXT = "您的信用卡消費NT$90 GOOGLE PLAY";

    // ── 情境 1：連刷三筆同金額 ──────────────────────────────

    @Test
    public void 連刷三筆同金額_同一個App不同通知() {
        for (int i = 0; i < 3; i++) {
            assertEquals(Dedupe.Verdict.NEW,
                    feed(push(BANK, "0|" + BANK + "|" + i + "|null|10200", PUSH_TEXT, T0 + i * 20_000, 90), T0 + i * 20_000));
        }
        assertEquals(3, recorded);
    }

    @Test
    public void 連刷三筆同金額_同一個App重複使用同一個通知id() {
        String key = "0|" + BANK + "|1|null|10200";
        for (int i = 0; i < 3; i++) {
            feed(push(BANK, key, PUSH_TEXT, T0 + i * 5_000, 90), T0 + i * 5_000);
        }
        assertEquals("通知 id 相同但 when 不同，是三筆新的消費", 3, recorded);
    }

    // ── 情境 2：同一則通知更新兩次 ─────────────────────────

    @Test
    public void 同一則通知更新兩次只記一次() {
        String key = "0|" + BANK + "|1|null|10200";
        assertEquals(Dedupe.Verdict.NEW, feed(push(BANK, key, PUSH_TEXT, T0, 90), T0));
        assertEquals(Dedupe.Verdict.SAME_MESSAGE, feed(push(BANK, key, PUSH_TEXT, T0, 90), T0 + 1_000));
        assertEquals(Dedupe.Verdict.SAME_MESSAGE, feed(push(BANK, key, PUSH_TEXT + " ", T0, 90), T0 + 60_000));
        assertEquals(1, recorded);
    }

    @Test
    public void 同一則簡訊在通知更新時重複出現只記一次() {
        assertEquals(Dedupe.Verdict.NEW, feed(sms(SMS_TEXT, T0, 90), T0));
        assertEquals(Dedupe.Verdict.SAME_MESSAGE, feed(sms(SMS_TEXT, T0, 90), T0 + 30_000));
        assertEquals(1, recorded);
    }

    // ── 情境 3：簡訊＋推播各一則 ───────────────────────────

    @Test
    public void 簡訊加推播各一則只記一筆() {
        assertEquals(Dedupe.Verdict.NEW, feed(sms(SMS_TEXT, T0, 90), T0));
        assertEquals(Dedupe.Verdict.CROSS_APP,
                feed(push(BANK, "0|" + BANK + "|1|null|10200", PUSH_TEXT, T0 + 3_000, 90), T0 + 3_000));
        assertEquals(1, recorded);
    }

    @Test
    public void 簡訊加推播超過五分鐘就當成兩筆() {
        feed(sms(SMS_TEXT, T0, 90), T0);
        feed(push(BANK, "0|" + BANK + "|1|null|10200", PUSH_TEXT, T0 + 6 * 60_000, 90), T0 + 6 * 60_000);
        assertEquals(2, recorded);
    }

    @Test
    public void 不同銀行或不同卡號不抵銷() {
        feed(sms(SMS_TEXT, T0, 90), T0);
        feed(new Dedupe.Event(BANK, "k2", "玉山消費NT$90", T0 + 1_000, false, 90, "out", "玉山", ""), T0 + 1_000);
        feed(new Dedupe.Event(WALLET, "k3", "消費NT$90", T0 + 2_000, false, 90, "out", "國泰世華", "9999"), T0 + 2_000);
        assertEquals(3, recorded);
    }

    @Test
    public void 收入和支出不抵銷() {
        feed(sms(SMS_TEXT, T0, 90), T0);
        feed(new Dedupe.Event(BANK, "k", "退款NT$90", T0 + 1_000, false, 90, "in", "國泰世華", ""), T0 + 1_000);
        assertEquals(2, recorded);
    }

    // ── 情境 4：簡訊 3 則＋推播 3 則 ───────────────────────

    @Test
    public void 簡訊三則加推播三則_先簡訊後推播() {
        for (int i = 0; i < 3; i++) feed(sms(SMS_TEXT, T0 + i * 10_000, 90), T0 + i * 10_000);
        for (int i = 0; i < 3; i++) {
            long t = T0 + 40_000 + i * 10_000;
            assertEquals(Dedupe.Verdict.CROSS_APP,
                    feed(push(BANK, "0|" + BANK + "|" + i + "|null|10200", PUSH_TEXT, t, 90), t));
        }
        assertEquals(3, recorded);
    }

    @Test
    public void 簡訊三則加推播三則_交錯抵達() {
        for (int i = 0; i < 3; i++) {
            long t = T0 + i * 15_000;
            feed(push(BANK, "0|" + BANK + "|" + i + "|null|10200", PUSH_TEXT, t, 90), t);
            feed(sms(SMS_TEXT, t + 2_000, 90), t + 2_000);
        }
        assertEquals(3, recorded);
    }

    @Test
    public void 簡訊三則加推播兩則_多出的簡訊還是記() {
        for (int i = 0; i < 2; i++) feed(push(BANK, "k" + i, PUSH_TEXT, T0 + i * 1000, 90), T0 + i * 1000);
        for (int i = 0; i < 3; i++) feed(sms(SMS_TEXT, T0 + 5_000 + i * 1000, 90), T0 + 5_000 + i * 1000);
        assertEquals(3, recorded);
    }

    @Test
    public void 同一筆消費有三個App通知只記一筆() {
        feed(sms(SMS_TEXT, T0, 90), T0);
        feed(push(BANK, "k1", PUSH_TEXT, T0 + 1_000, 90), T0 + 1_000);
        feed(new Dedupe.Event(WALLET, "k2", "Google Play NT$90", T0 + 2_000, false, 90, "out", "", ""), T0 + 2_000);
        assertEquals(1, recorded);
    }

    // ── 情境 5：三封內容完全相同的簡訊 ─────────────────────

    /** Google 訊息：同一寄件人合併成一則 MessagingStyle 通知，每來一封就更新一次，內含所有未讀訊息。 */
    @Test
    public void 三封內容完全相同的簡訊_通知逐次更新() {
        List<Long> times = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            times.add(T0 + i * 8_000);
            long now = T0 + i * 8_000 + 500;
            for (long ts : times) feed(sms(SMS_TEXT, ts, 90), now);   // 每次更新都帶著全部訊息
        }
        assertEquals(3, recorded);
    }

    /** 連續收到時系統可能合併更新：只收到一次通知，裡面已經有三封。 */
    @Test
    public void 三封內容完全相同的簡訊_只收到一次合併後的通知() {
        long now = T0 + 3_000;
        for (int i = 0; i < 3; i++) feed(sms(SMS_TEXT, T0 + i * 1_000, 90), now);
        assertEquals(3, recorded);
    }

    /** 不是 MessagingStyle 的簡訊 App：靠 Notification.when 區分。 */
    @Test
    public void 三封內容完全相同的簡訊_一般通知靠when區分() {
        String key = "0|com.android.mms|1|null|10100";
        for (int i = 0; i < 3; i++) {
            feed(new Dedupe.Event("com.android.mms", key, SMS_TEXT, T0 + i * 4_000, false, 90, "out", "國泰世華", "1234"),
                    T0 + i * 4_000);
        }
        assertEquals(3, recorded);
    }

    /** 真的無法區分（同 key、同內容、沒有 when）：只能當成同一則通知更新。這是唯一會少記的情況。 */
    @Test
    public void 完全無法區分時當成同一則() {
        String key = "0|x|1|null|1";
        feed(new Dedupe.Event("x", key, SMS_TEXT, 0, false, 90, "out", "", ""), T0);
        feed(new Dedupe.Event("x", key, SMS_TEXT, 0, false, 90, "out", "", ""), T0 + 1_000);
        assertEquals(1, recorded);
    }

    @Test
    public void 三封相同簡訊加三則推播最後是三筆() {
        for (int i = 0; i < 3; i++) feed(sms(SMS_TEXT, T0 + i * 1_000, 90), T0 + 3_000);
        for (int i = 0; i < 3; i++) feed(push(BANK, "p" + i, PUSH_TEXT, T0 + 4_000 + i, 90), T0 + 4_000 + i);
        assertEquals(3, recorded);
    }

    // ── 其他 ──────────────────────────────────────────────

    @Test
    public void 很舊的訊息不再記() {
        assertEquals(Dedupe.Verdict.STALE, feed(sms(SMS_TEXT, T0, 90), T0 + 8L * 86_400_000L));
        assertEquals(0, recorded);
    }

    @Test
    public void 過期的配對群組會被清掉() {
        feed(sms(SMS_TEXT, T0, 90), T0);
        feed(push(BANK, "k", PUSH_TEXT, T0 + 3_600_000, 90), T0 + 3_600_000);
        assertEquals(1, st.groups.size());
    }

    @Test
    public void 搭配Parser解析真實格式() {
        Parser.Result a = Parser.parse("國泰世華 您的信用卡末四碼1234於GOOGLE*Google Play刷卡消費NT$90");
        Parser.Result b = Parser.parse("國泰世華 您的信用卡末四碼1234於GOOGLE*Google Play刷卡消費NT$90");
        assertNotNull(a);
        assertNotNull(b);
        feed(new Dedupe.Event(SMS, "k", "msg", T0, true, a.amount, a.type, a.bank, a.last4), T0);
        feed(new Dedupe.Event(SMS, "k", "msg", T0 + 5_000, true, b.amount, b.type, b.bank, b.last4), T0 + 6_000);
        assertEquals(2, recorded);
    }

    // ── 通知裡殘留的舊訊息（since）────────────────────────

    static final long DAY = 86_400_000L;

    /** 升級後第一次收到新簡訊：通知裡還有 3 天前、1 小時前（舊版已記過）的未讀簡訊。 */
    @Test
    public void 升級後通知裡的舊簡訊不重記_只記新的一封() {
        long now = T0;
        String old = "{\"k:0|" + SMS + "|7|null|10123:90.0\":" + (now - 3_600_000L) + "}";
        st = DedupeCodec.load(null, old);
        assertEquals(Dedupe.Verdict.STALE, feed(sms(SMS_TEXT, now - 3 * DAY, 90), now));
        assertEquals(Dedupe.Verdict.STALE, feed(sms(SMS_TEXT, now - 3_600_000L, 90), now));
        assertEquals(Dedupe.Verdict.NEW, feed(sms(SMS_TEXT, now - 800, 90), now));
        assertEquals(1, recorded);

        // 之後通知再更新（又來一封新簡訊），舊的仍然不記
        long later = now + DAY;
        feed(sms(SMS_TEXT, now - 3 * DAY, 90), later);
        feed(sms(SMS_TEXT, now - 3_600_000L, 90), later);
        feed(sms(SMS_TEXT, now - 800, 90), later);
        assertEquals(Dedupe.Verdict.NEW, feed(sms(SMS_TEXT, later - 500, 90), later));
        assertEquals(2, recorded);
    }

    /** 第一次開通知權限（沒有任何舊資料）：通知裡權限開啟前的未讀簡訊不記。 */
    @Test
    public void 第一次開通知權限時通知裡的舊簡訊不記() {
        long now = T0;
        feed(sms(SMS_TEXT, now - 2 * DAY, 90), now);
        feed(sms(SMS_TEXT, now - 10 * 60_000L, 90), now);
        feed(sms(SMS_TEXT, now - 1_000, 90), now);
        assertEquals(1, recorded);
        assertEquals(now, st.since);
    }

    /** 較早的新格式資料沒有 since：視為當下開始追蹤。 */
    @Test
    public void 沒有since的新格式資料視為當下() {
        Dedupe.State s = DedupeCodec.load("{\"v\":2,\"fp\":{},\"g\":[]}", null);
        assertEquals(0, s.since);
        assertEquals(Dedupe.Verdict.STALE, Dedupe.check(s, sms(SMS_TEXT, T0 - DAY, 90), T0));
        assertEquals(T0, s.since);
        assertEquals(T0, DedupeCodec.load(DedupeCodec.save(s), null).since);
    }

    /** 來源沒開啟時看過的簡訊，之後開啟來源也不補記；開啟後的新簡訊照記。 */
    @Test
    public void 來源關閉期間的簡訊開啟後不補記() {
        Dedupe.markSeen(st, sms(SMS_TEXT, T0, 90), T0);
        Dedupe.markSeen(st, sms(SMS_TEXT, T0 + 60_000, 90), T0 + 60_000);
        long on = T0 + 120_000;
        assertEquals(Dedupe.Verdict.SAME_MESSAGE, feed(sms(SMS_TEXT, T0, 90), on));
        assertEquals(Dedupe.Verdict.SAME_MESSAGE, feed(sms(SMS_TEXT, T0 + 60_000, 90), on));
        assertEquals(Dedupe.Verdict.NEW, feed(sms(SMS_TEXT, on - 500, 90), on));
        assertEquals(1, recorded);
        assertEquals("沒開啟的來源不建立配對群組", 1, st.groups.size());
    }

    /**
     * 通知權限關掉一段時間再打開：追蹤開始後、但監聽沒在跑時收到的簡訊，從來沒被看過，
     * 依「漏記比多記嚴重」會補記；追蹤開始前的、已記過的都不會重記。
     */
    @Test
    public void 監聽中斷期間收到的簡訊會補記() {
        feed(sms(SMS_TEXT, T0, 90), T0);                   // since = T0，記 1 筆
        long missed = T0 + DAY;                            // 監聽中斷時收到（沒處理到）
        long back = T0 + 2 * DAY;                          // 重新開啟後收到新簡訊
        feed(sms(SMS_TEXT, T0, 90), back);
        feed(sms(SMS_TEXT, missed, 90), back);
        feed(sms(SMS_TEXT, back - 500, 90), back);
        assertEquals(3, recorded);
    }

    // ── 舊資料相容 ────────────────────────────────────────

    @Test
    public void 舊版recent資料可以讀進來不會出錯() {
        String key = "0|" + SMS + "|7|null|10123";
        String old = "{\"k:" + key + ":90.0\":" + T0
                + ",\"a:" + SMS + ":90.0:out\":" + T0
                + ",\"x:90.0:out:" + SMS + "|國泰世華\":" + T0 + "}";
        Dedupe.State s = DedupeCodec.load(null, old);
        assertEquals(1, s.legacy.size());
        assertEquals(1, s.groups.size());
        assertTrue(s.groups.get(0).pkgs.contains(SMS));
        assertEquals("國泰世華", s.groups.get(0).bank);
        assertEquals(90.0, s.groups.get(0).amount, 0.001);

        // 升級前已記過的簡訊（訊息時間早於舊紀錄）→ 不重記
        assertEquals(Dedupe.Verdict.SAME_MESSAGE, Dedupe.check(s, sms(SMS_TEXT, T0 - 2_000, 90), T0 + 10_000));
        // 升級後才來的新簡訊（時間晚於舊紀錄）→ 要記
        assertEquals(Dedupe.Verdict.NEW, Dedupe.check(s, sms(SMS_TEXT, T0 + 20_000, 90), T0 + 20_500));
        // 升級前已記過的簡訊，配對到的銀行推播 → 抵銷
        assertEquals(Dedupe.Verdict.CROSS_APP, Dedupe.check(s, push(BANK, "b", PUSH_TEXT, T0 + 30_000, 90), T0 + 30_000));
    }

    @Test
    public void 損壞或空的資料不會丟例外() {
        String[] bad = {"", "null", "[]", "{", "{\"fp\":5}", "{\"g\":[1,null,{\"a\":\"x\"}]}", "not json"};
        for (String b : bad) {
            assertNotNull(DedupeCodec.load(b, null));
            assertNotNull(DedupeCodec.load(null, b));
        }
        Dedupe.State s = DedupeCodec.load(null, "{\"x:abc:out:pkg|\":1,\"x::\":2,\"k:a\":\"str\"}");
        assertEquals(0, s.groups.size());
        assertEquals(0, s.legacy.size());
        assertEquals(Dedupe.Verdict.NEW, Dedupe.check(new Dedupe.State(), sms(SMS_TEXT, T0, 90), T0));
    }

    @Test
    public void 新格式存檔後讀回來內容一樣() {
        feed(sms(SMS_TEXT, T0, 90), T0);
        feed(push(BANK, "k", PUSH_TEXT, T0 + 1000, 90), T0 + 1000);
        Dedupe.State back = DedupeCodec.load(DedupeCodec.save(st), "{\"k:ignored:1.0\":1}");
        assertEquals(st.fps.keySet(), back.fps.keySet());
        assertEquals(1, back.groups.size());
        assertEquals(2, back.groups.get(0).pkgs.size());
        assertEquals(0, back.legacy.size());
    }
}
