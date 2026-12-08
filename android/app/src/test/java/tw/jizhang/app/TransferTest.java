package tw.jizhang.app;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

/** 第 2 階段：支付工具不記帳、扣繳卡費與一般轉帳。 */
public class TransferTest {

    private static final long MIN = 60_000L;
    private static final long DAY = 86_400_000L;

    private static Parser.Result p(String s) {
        return Parser.parse(s);
    }

    private static void assertXfer(Parser.Result r, String kind, String dir, double amt) {
        assertNotNull("應該辨識成轉帳", r);
        assertEquals("transfer", r.type);
        assertEquals(kind, r.kind);
        assertEquals(dir, r.dir);
        assertEquals(amt, r.amount, 0.001);
    }

    // ───────────── 扣繳卡費 ─────────────

    @Test public void 銀行自動扣繳本行信用卡款() {
        Parser.Result r = p("台新銀行 您的帳戶*1234於12/05自動扣繳本行信用卡款NT$12,345");
        assertXfer(r, "cardpay", "out", 12345);
        assertEquals("台新", r.fromBank);
        assertEquals("1234", r.fromLast4);
        assertTrue(r.rawHome);
    }

    @Test public void 銀行扣繳他行信用卡款() {
        Parser.Result r = p("玉山銀行 您的帳戶*5566 已扣繳國泰世華信用卡款 NT$3,000");
        assertXfer(r, "cardpay", "out", 3000);
        assertEquals("玉山", r.fromBank);
        assertEquals("5566", r.fromLast4);
        assertEquals("國泰世華", r.toBank);
    }

    @Test public void 信用卡帳款扣款與繳卡費() {
        assertXfer(p("中國信託 信用卡帳款扣款成功 金額NT$8,000 帳戶末四碼4321"), "cardpay", "out", 8000);
        assertXfer(p("永豐 繳卡費成功 NT$2,500"), "cardpay", "out", 2500);
        assertXfer(p("您已繳納信用卡款 NT$1,200"), "cardpay", "out", 1200);
    }

    @Test public void 信用卡已收到您的繳款() {
        Parser.Result r = p("國泰世華信用卡已收到您的繳款 NT$5,000，卡號末四碼 5678");
        assertXfer(r, "cardpay", "in", 5000);
        assertEquals("國泰世華", r.toBank);
        assertEquals("5678", r.toLast4);
        assertXfer(p("【國泰世華】感謝您繳款NT$12,345，已於12/06入帳"), "cardpay", "in", 12345);
    }

    @Test public void 帳單與繳款提醒不記() {
        assertNull(p("您本期信用卡帳單應繳金額 NT$12,345，繳款截止日 12/15"));
        assertNull(p("國泰世華 信用卡款將於12/15自動扣繳 NT$12,345"));
        assertNull(p("提醒您 最低應繳金額 NT$1,000"));
    }

    @Test public void 已經扣款的通知即使提到下期帳單也要記() {
        assertXfer(p("台新銀行 信用卡款 NT$12,345 已於12/05扣繳成功，下期帳單將於1/5寄送"), "cardpay", "out", 12345);
    }

    @Test public void 一般消費不是轉帳() {
        Parser.Result r = p("國泰世華 您的信用卡末四碼1234於全家消費NT$120 Apple Pay");
        assertNotNull(r);
        assertEquals("out", r.type);
        assertEquals("", r.kind);
        Parser.Result a = p("玉山 信用卡末四碼1234 扣款成功 NT$300 於7-ELEVEN");
        assertEquals("out", a.type);
        // 回饋將於次月入帳不是帳單提醒
        Parser.Result b = p("台新 您刷卡消費 NT$500，回饋將於次月入帳");
        assertNotNull(b);
        assertEquals("out", b.type);
    }

    @Test public void 電費保費貸款扣繳不是卡費() {
        assertEquals("out", p("台北富邦 您的帳戶已扣繳電費 NT$1,280").type);
        Parser.Result loan = p("合作金庫 房貸繳款已入帳 NT$20,000");
        assertTrue(loan == null || !"cardpay".equals(loan.kind));
    }

    // ───────────── 一般轉帳 ─────────────

    @Test public void 轉出到對方帳號() {
        Parser.Result r = p("【中國信託】您的帳戶末四碼1234於12/05 14:03轉出NT$5,000至(812)****5678");
        assertXfer(r, "transfer", "out", 5000);
        assertEquals("中國信託", r.fromBank);
        assertEquals("1234", r.fromLast4);
        assertEquals("台新", r.toBank);
        assertEquals("5678", r.toLast4);
    }

    @Test public void 轉帳交易成功與轉入帳號欄位() {
        Parser.Result r = p("國泰世華 轉帳交易成功 轉出金額 3,000 元 轉入帳號 013-****9999 帳戶*1111");
        assertXfer(r, "transfer", "out", 3000);
        assertEquals("9999", r.toLast4);
        assertEquals("1111", r.fromLast4);
    }

    @Test public void 轉入與匯款人() {
        Parser.Result r = p("台新銀行：您的帳戶*5678 轉入 NT$5,000，匯款人 王小明");
        assertXfer(r, "transfer", "in", 5000);
        assertEquals("台新", r.toBank);
        assertEquals("5678", r.toLast4);
        assertEquals("王小明", r.fromName);
        assertEquals("台新", r.bank);
        assertEquals("5678", r.last4);
    }

    @Test public void 薪資轉入() {
        Parser.Result r = p("玉山銀行 薪資轉入 NT$45,000 帳戶*5678");
        assertXfer(r, "transfer", "in", 45000);
        assertEquals("玉山", r.toBank);
    }

    @Test public void 銀行代碼對照() {
        assertEquals("台新", Parser.bankOfCode("812"));
        assertEquals("中國信託", Parser.bankOfCode("822"));
        assertEquals("", Parser.bankOfCode("999"));
    }

    // ───────────── 配對 ─────────────

    private static Transfers.Rec rec(long nid, String kind, String dir, double amt, long time,
                                     String fb, String fl, String tb, String tl) {
        Transfers.Rec r = new Transfers.Rec();
        r.nid = nid; r.kind = kind; r.dir = dir; r.amount = amt; r.time = time;
        r.fromBank = fb; r.fromLast4 = fl; r.toBank = tb; r.toLast4 = tl;
        return r;
    }

    @Test public void 扣繳和隔天的已收到繳款配成一筆() {
        Transfers.State s = new Transfers.State();
        long t0 = 1_700_000_000_000L;
        Transfers.Rec debit = rec(1, "cardpay", "out", 12345, t0, "玉山", "5566", "國泰世華", "");
        assertNull(Transfers.match(s, debit, t0));
        Transfers.add(s, debit);
        Transfers.Rec recv = rec(0, "cardpay", "in", 12345, t0 + DAY, "", "", "國泰世華", "5678");
        Transfers.Match m = Transfers.match(s, recv, t0 + DAY);
        assertNotNull(m);
        assertTrue(m.sure);
        assertSame(debit, m.other);
        assertEquals("5678", debit.toLast4);   // 補上卡號
        assertEquals("5566", debit.fromLast4);
    }

    @Test public void 先收到繳款後扣繳也能配() {
        Transfers.State s = new Transfers.State();
        long t0 = 1_700_000_000_000L;
        Transfers.Rec recv = rec(7, "cardpay", "in", 3000, t0, "", "", "台新", "1111");
        Transfers.add(s, recv);
        Transfers.Match m = Transfers.match(s, rec(0, "cardpay", "out", 3000, t0 + 3 * MIN, "台新", "2222", "台新", ""), t0 + 3 * MIN);
        assertNotNull(m);
        assertTrue(m.sure);
        assertEquals("2222", recv.fromLast4);
    }

    @Test public void 繳卡費金額不同或銀行不同不配() {
        Transfers.State s = new Transfers.State();
        long t0 = 1_700_000_000_000L;
        Transfers.add(s, rec(1, "cardpay", "out", 12345, t0, "玉山", "5566", "國泰世華", ""));
        assertNull(Transfers.match(s, rec(0, "cardpay", "in", 12000, t0 + MIN, "", "", "國泰世華", ""), t0 + MIN));
        assertNull(Transfers.match(s, rec(0, "cardpay", "in", 12345, t0 + MIN, "", "", "台新", ""), t0 + MIN));
    }

    @Test public void 繳卡費超過四天不配() {
        Transfers.State s = new Transfers.State();
        long t0 = 1_700_000_000_000L;
        Transfers.add(s, rec(1, "cardpay", "out", 500, t0, "玉山", "", "", ""));
        assertNull(Transfers.match(s, rec(0, "cardpay", "in", 500, t0 + 5 * DAY, "", "", "台新", ""), t0 + 5 * DAY));
    }

    @Test public void 一筆收到繳款只配一筆扣繳() {
        Transfers.State s = new Transfers.State();
        long t0 = 1_700_000_000_000L;
        Transfers.Rec a = rec(1, "cardpay", "out", 1000, t0, "玉山", "", "台新", "");
        Transfers.Rec b = rec(2, "cardpay", "out", 1000, t0 + MIN, "玉山", "", "國泰世華", "");
        Transfers.add(s, a);
        Transfers.add(s, b);
        Transfers.Match m = Transfers.match(s, rec(0, "cardpay", "in", 1000, t0 + 2 * MIN, "", "", "台新", ""), t0 + 2 * MIN);
        assertNotNull(m);
        assertSame(a, m.other);
        assertFalse(b.paired);
        // 第二則收到繳款（台新）沒有可配的了
        assertNull(Transfers.match(s, rec(0, "cardpay", "in", 1000, t0 + 3 * MIN, "", "", "台新", ""), t0 + 3 * MIN));
    }

    @Test public void 兩筆都看不出銀行時不亂配() {
        Transfers.State s = new Transfers.State();
        long t0 = 1_700_000_000_000L;
        Transfers.add(s, rec(1, "cardpay", "out", 1000, t0, "玉山", "", "", ""));
        Transfers.add(s, rec(2, "cardpay", "out", 1000, t0 + MIN, "玉山", "", "", ""));
        assertNull(Transfers.match(s, rec(0, "cardpay", "in", 1000, t0 + 2 * MIN, "", "", "台新", ""), t0 + 2 * MIN));
    }

    @Test public void 自己帳戶互轉帳號對得上配成一筆() {
        Transfers.State s = new Transfers.State();
        long t0 = 1_700_000_000_000L;
        Transfers.Rec out = rec(1, "transfer", "out", 5000, t0, "中國信託", "1234", "台新", "5678");
        Transfers.add(s, out);
        Transfers.Match m = Transfers.match(s, rec(0, "transfer", "in", 5000, t0 + MIN, "", "", "台新", "5678"), t0 + MIN);
        assertNotNull(m);
        assertTrue(m.sure);
    }

    @Test public void 帳號對不上只給提示不合併() {
        Transfers.State s = new Transfers.State();
        long t0 = 1_700_000_000_000L;
        Transfers.add(s, rec(1, "transfer", "out", 5000, t0, "中國信託", "1234", "", ""));
        Transfers.Match m = Transfers.match(s, rec(0, "transfer", "in", 5000, t0 + MIN, "", "", "台新", "5678"), t0 + MIN);
        assertNotNull(m);
        assertFalse("沒有帳號可以確認：只是提示", m.sure);
        assertFalse(m.other.paired);
    }

    @Test public void 轉給朋友和朋友匯款進來帳號不同不合併() {
        Transfers.State s = new Transfers.State();
        long t0 = 1_700_000_000_000L;
        // 轉給朋友的 9999 帳戶，同時另一個帳戶 5678 收到別人匯款
        Transfers.add(s, rec(1, "transfer", "out", 5000, t0, "中國信託", "1234", "台新", "9999"));
        assertNull(Transfers.match(s, rec(0, "transfer", "in", 5000, t0 + MIN, "", "", "台新", "5678"), t0 + MIN));
    }

    @Test public void 轉帳超過十分鐘不配() {
        Transfers.State s = new Transfers.State();
        long t0 = 1_700_000_000_000L;
        Transfers.add(s, rec(1, "transfer", "out", 5000, t0, "中國信託", "1234", "台新", "5678"));
        assertNull(Transfers.match(s, rec(0, "transfer", "in", 5000, t0 + 11 * MIN, "", "", "台新", "5678"), t0 + 11 * MIN));
    }

    @Test public void 轉帳和繳卡費不互配() {
        Transfers.State s = new Transfers.State();
        long t0 = 1_700_000_000_000L;
        Transfers.add(s, rec(1, "transfer", "out", 5000, t0, "中國信託", "1234", "", ""));
        assertNull(Transfers.match(s, rec(0, "cardpay", "in", 5000, t0 + MIN, "", "", "台新", ""), t0 + MIN));
    }

    @Test public void 配對狀態存取() {
        Transfers.State s = new Transfers.State();
        long t0 = 1_700_000_000_000L;
        Transfers.Rec r = rec(9, "cardpay", "out", 12345, t0, "玉山", "5566", "國泰世華", "");
        r.paired = true;
        Transfers.add(s, r);
        Transfers.State b = Transfers.load(Transfers.save(s));
        assertEquals(1, b.recs.size());
        Transfers.Rec x = b.recs.get(0);
        assertEquals(9, x.nid);
        assertEquals("國泰世華", x.toBank);
        assertTrue(x.paired);
        assertEquals(0, Transfers.load("壞掉的資料").recs.size());
        assertEquals(0, Transfers.load(null).recs.size());
    }

    // ───────────── 和第 1 階段去重複的關係 ─────────────

    @Test public void 同一則扣繳的簡訊和銀行App推播只算一次() {
        Dedupe.State s = new Dedupe.State();
        long t0 = 1_700_000_000_000L;
        Dedupe.Event sms = new Dedupe.Event("com.google.android.apps.messaging", "k1", "台新 扣繳信用卡款 12345",
                0, false, 12345, "x:cardpay:out", "台新", "1234");
        Dedupe.Event app = new Dedupe.Event("tw.com.taishinbank.mobile", "k2", "扣繳信用卡款 NT$12,345",
                0, false, 12345, "x:cardpay:out", "台新", "1234");
        assertEquals(Dedupe.Verdict.NEW, Dedupe.check(s, sms, t0));
        assertEquals(Dedupe.Verdict.CROSS_APP, Dedupe.check(s, app, t0 + MIN));
    }

    @Test public void 轉帳不會和同金額的消費互相抵銷() {
        Dedupe.State s = new Dedupe.State();
        long t0 = 1_700_000_000_000L;
        Dedupe.Event spend = new Dedupe.Event("com.cathaybk.mymobibank.android", "k1", "消費 5000",
                0, false, 5000, "out", "國泰世華", "1234");
        Dedupe.Event xfer = new Dedupe.Event("tw.com.taishinbank.mobile", "k2", "轉出 5000",
                0, false, 5000, "x:transfer:out", "台新", "1234");
        assertEquals(Dedupe.Verdict.NEW, Dedupe.check(s, spend, t0));
        assertEquals(Dedupe.Verdict.NEW, Dedupe.check(s, xfer, t0 + MIN));
    }

    // ───────────── 支付工具 ─────────────

    @Test public void 支付工具名單() {
        assertTrue(Wallets.isWallet("com.google.android.apps.walletnfcrel", "Google 錢包"));
        assertTrue(Wallets.isWallet("com.samsung.android.spay", "Samsung Wallet"));
        assertTrue(Wallets.isWallet("jp.naver.line.android", "LINE"));
        assertTrue(Wallets.isWallet("x.unknown", "街口支付"));
        assertTrue(Wallets.isWallet("x.unknown", "全支付"));
        assertTrue(Wallets.isWallet("x.unknown", "全盈+PAY"));
        assertTrue(Wallets.isWallet("x.unknown", "悠遊付"));
        assertTrue(Wallets.isWallet("x.unknown", "icash Pay"));
        assertTrue(Wallets.isWallet("x.unknown", "橘子支付"));
        assertTrue(Wallets.isWallet("x.unknown", "Pi 拍錢包"));
        assertTrue(Wallets.isWallet("x.unknown", "台灣Pay"));
        assertTrue(Wallets.isWallet("x.unknown", "一卡通 iPASS MONEY"));
        assertTrue(Wallets.isWallet("x.unknown", "LINE Pay"));
    }

    @Test public void 銀行和其他App不是支付工具() {
        assertFalse(Wallets.isWallet("tw.com.taishinbank.mobile", "台新Richart"));
        assertFalse(Wallets.isWallet("com.esunbank.x", "玉山Wallet"));
        assertFalse(Wallets.isWallet("com.android.vending", "Google Play 商店"));
        assertFalse(Wallets.isWallet("tw.net.pic.m.openpoint", "OPENPOINT"));
        assertFalse(Wallets.isWallet("x", "LINE Bank"));
        assertFalse(Wallets.isWallet("com.cathaybk.x", "國泰世華CUBE"));
        assertFalse(Wallets.isWallet(null, null));
    }

    @Test public void 升級時已開啟的支付工具改成關閉並保留舊值() throws Exception {
        JSONObject src = new JSONObject(
                "{\"com.jkos.app\":{\"label\":\"街口支付\",\"enabled\":true},"
                        + "\"jp.naver.line.android\":{\"label\":\"LINE\",\"enabled\":true,\"msg\":true,\"lineChecked\":true},"
                        + "\"x.pi\":{\"label\":\"Pi 拍錢包\",\"enabled\":false},"
                        + "\"tw.com.taishinbank.mobile\":{\"label\":\"台新Richart\",\"enabled\":true}}");
        assertEquals(2, Wallets.migrate(src));
        JSONObject jko = src.getJSONObject("com.jkos.app");
        assertFalse(jko.getBoolean("enabled"));
        assertTrue(jko.getBoolean("prevEnabled"));
        assertTrue(jko.getBoolean("wallet"));
        assertFalse(src.getJSONObject("jp.naver.line.android").getBoolean("enabled"));
        assertFalse(src.getJSONObject("x.pi").getBoolean("prevEnabled"));
        JSONObject bank = src.getJSONObject("tw.com.taishinbank.mobile");
        assertTrue(bank.getBoolean("enabled"));
        assertFalse(bank.has("wallet"));
        assertFalse(bank.has("prevEnabled"));
    }

    @Test public void 遷移後使用者自己打開不會再被關掉() throws Exception {
        JSONObject src = new JSONObject("{\"com.jkos.app\":{\"label\":\"街口支付\",\"enabled\":true}}");
        Wallets.migrate(src);
        src.getJSONObject("com.jkos.app").put("enabled", true);   // 使用者自己打開
        assertEquals(0, Wallets.migrate(src));
        assertTrue(src.getJSONObject("com.jkos.app").getBoolean("enabled"));
    }
}
