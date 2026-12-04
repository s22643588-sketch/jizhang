package tw.jizhang.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * 主次來源＋待確認（docs/打包/台新與OPENPOINT重複記帳.md）。
 * 通知文字是推測的寫法，拿到使用者的實際通知後要補上。
 */
public class LoyaltyTest {

    static final String RICHART = "tw.com.taishinbank.richart";
    static final String OPENPOINT = "tw.net.pic.m.openpoint";
    static final String SMS = "com.google.android.apps.messaging";
    static final String FAMILY_APP = "tw.com.family.app";
    static final String EASY = "com.easycard.wallet";
    static final String LINEPAY = "jp.naver.line.android";
    static final String JKOPAY = "com.jkos.app";
    static final long T0 = 1_764_800_000_000L;
    static final long MIN = 60_000L;

    /** 待記帳清單裡的一筆（模擬 AutoStore）。 */
    static final class Rec {
        long nid;
        double amt;
        String pkg;
        String merchant = "";
        boolean flagged;
        long dupOf;
        String reason = "";
    }

    Dedupe.State st;
    List<Rec> recs;
    long nidSeq;
    int keyNo;

    @Before
    public void setUp() {
        st = new Dedupe.State();
        recs = new ArrayList<>();
        nidSeq = 1000;
        keyNo = 0;
    }

    Rec rec(long nid) {
        for (Rec r : recs) if (r.nid == nid) return r;
        return null;
    }

    void fill(long nid, String m) {
        Rec r = rec(nid);
        if (r != null && r.merchant.isEmpty() && m != null) r.merchant = m;
    }

    /** 和 AutoStore.onDetected() 相同的流程，每次都經過存檔／讀檔。 */
    Dedupe.Verdict feed(String pkg, String label, String text, long now) {
        Parser.Result r = Parser.parse(text);
        assertNotNull("解析不到金額：" + text, r);
        String lc = Stores.loyaltyChain(pkg, label);
        boolean loyalty = !lc.isEmpty();
        Dedupe.Event e = new Dedupe.Event(pkg, "0|" + pkg + "|" + (keyNo++) + "|null|10100", text, now, false,
                r.amount, r.type, loyalty ? "" : r.bank, loyalty ? "" : r.last4);
        e.loyalty = loyalty;
        e.chain = loyalty ? lc : Stores.chainOf(text + " " + r.merchant);
        st = DedupeCodec.load(DedupeCodec.save(st), null);
        Dedupe.Verdict v = Dedupe.check(st, e, now);
        String own = !r.merchant.isEmpty() ? r.merchant : (loyalty ? Stores.displayName(lc) : "");
        switch (v) {
            case NEW:
            case MAYBE_DUP: {
                Rec x = new Rec();
                x.nid = ++nidSeq;
                x.amt = r.amount;
                x.pkg = pkg;
                x.merchant = !r.merchant.isEmpty() ? r.merchant : (!st.lastFill.isEmpty() ? st.lastFill : own);
                if (v == Dedupe.Verdict.MAYBE_DUP) {
                    x.flagged = true;
                    x.dupOf = st.lastDupOf;
                    x.reason = st.lastReason;
                } else {
                    st.lastGroup.nid = x.nid;
                }
                recs.add(x);
                break;
            }
            case CROSS_APP:
                fill(st.lastGroup.nid, !r.merchant.isEmpty() ? r.merchant : st.lastFill);
                break;
            case ABSORBED:
                fill(st.lastGroup.nid, own);
                break;
            case HELD: {
                Dedupe.Held h = st.held.get(st.held.size() - 1);
                h.merchant = own;
                h.payload = "{\"amt\":" + r.amount + "}";
                break;
            }
            default:
                break;
        }
        return v;
    }

    /** 和 AutoStore.releaseHeld() 相同的流程。 */
    void release(long now) {
        st = DedupeCodec.load(DedupeCodec.save(st), null);
        for (Dedupe.Released r : Dedupe.releaseDue(st, now)) {
            if (r.absorbed) {
                fill(r.group.nid, r.held.merchant);
                continue;
            }
            Rec x = new Rec();
            x.nid = ++nidSeq;
            x.amt = r.held.amount;
            x.pkg = r.held.pkg;
            x.merchant = r.held.merchant;
            x.flagged = true;
            x.dupOf = r.dupOf;
            x.reason = r.reason;
            r.group.nid = x.nid;
            recs.add(x);
        }
    }

    int firm() {
        int n = 0;
        for (Rec r : recs) if (!r.flagged) n++;
        return n;
    }

    List<Rec> flagged() {
        List<Rec> out = new ArrayList<>();
        for (Rec r : recs) if (r.flagged) out.add(r);
        return out;
    }

    static final String R85 = "Richart 台新Richart 您已於7-ELEVEN完成付款NT$85";
    static final String R80 = "Richart 台新Richart 您已於7-ELEVEN完成付款NT$80";
    static final String R85_NOSTORE = "Richart 您的台新帳戶付款成功 NT$85";
    static final String R80_NOSTORE = "Richart 您的台新帳戶付款成功 NT$80";
    static final String OP85 = "OPENPOINT 您於 7-ELEVEN 消費 $85，獲得 OPENPOINT 1 點";
    static final String OP85_YUAN = "OPENPOINT 交易成功 金額 85 元";
    static final String OP35 = "OPENPOINT 您於 7-ELEVEN 消費 $35，獲得 OPENPOINT 0 點";

    // ── 規則 1：次要通知 5 分鐘內有主要通知 → 不另外記，只補店名 ──

    @Test
    public void 台新先到_OPENPOINT同金額後到_不另外記並補店名() {
        assertEquals(Dedupe.Verdict.NEW, feed(RICHART, "Richart", R85_NOSTORE, T0));
        assertEquals(Dedupe.Verdict.ABSORBED, feed(OPENPOINT, "OPENPOINT", OP85, T0 + 20_000));
        release(T0 + 10 * MIN);
        assertEquals(1, recs.size());
        assertEquals("7-ELEVEN", recs.get(0).merchant);
    }

    @Test
    public void 主要那一筆已有店名就不覆蓋() {
        feed(RICHART, "Richart", "Richart 付款給 星巴克 NT$85", T0);
        feed(OPENPOINT, "OPENPOINT", OP85, T0 + 20_000);
        assertEquals(1, recs.size());
        assertEquals("星巴克", recs.get(0).merchant);
    }

    @Test
    public void 金額不同_同一家超商_5分鐘到時合併() {
        feed(RICHART, "Richart", R80, T0);
        assertEquals("金額不同先暫緩", Dedupe.Verdict.HELD, feed(OPENPOINT, "OPENPOINT", OP85, T0 + 30_000));
        release(T0 + 4 * MIN);
        assertEquals(1, recs.size());
        assertEquals(1, st.held.size());
        release(T0 + 30_000 + 5 * MIN);
        assertEquals(0, st.held.size());
        assertEquals(1, recs.size());
        assertEquals(80, recs.get(0).amt, 0.001);
        assertFalse(recs.get(0).flagged);
    }

    @Test
    public void OPENPOINT通知裡提到別家銀行也不影響() {
        feed(RICHART, "Richart", R85, T0);
        feed(OPENPOINT, "OPENPOINT", "OPENPOINT 您於7-ELEVEN消費$85，中信卡友加碼送點", T0 + 5_000);
        release(T0 + 10 * MIN);
        assertEquals(1, recs.size());
    }

    // ── 規則 2：次要通知先到，主要通知後到 ─────────────────

    @Test
    public void OPENPOINT先到_台新同金額後到_只記台新並補店名() {
        assertEquals(Dedupe.Verdict.HELD, feed(OPENPOINT, "OPENPOINT", OP85_YUAN, T0));
        assertEquals(Dedupe.Verdict.NEW, feed(RICHART, "Richart", R85_NOSTORE, T0 + 2 * MIN));
        release(T0 + 10 * MIN);
        assertEquals(1, recs.size());
        assertEquals(RICHART, recs.get(0).pkg);
        assertEquals("7-ELEVEN", recs.get(0).merchant);
        assertEquals(0, st.held.size());
    }

    @Test
    public void OPENPOINT先到_台新金額不同但同一家店_5分鐘到時合併() {
        feed(OPENPOINT, "OPENPOINT", OP85, T0);
        feed(RICHART, "Richart", R80, T0 + MIN);
        release(T0 + 5 * MIN);
        assertEquals(1, recs.size());
        assertEquals(RICHART, recs.get(0).pkg);
        assertFalse(recs.get(0).flagged);
    }

    @Test
    public void 暫緩的通知存檔讀檔後不會遺失() {
        feed(OPENPOINT, "OPENPOINT", OP85, T0);
        Dedupe.State back = DedupeCodec.load(DedupeCodec.save(st), null);
        assertEquals(1, back.held.size());
        assertEquals(85, back.held.get(0).amount, 0.001);
        assertEquals("7-ELEVEN", back.held.get(0).merchant);
        assertEquals(T0 + Dedupe.HOLD, Dedupe.nextRelease(back));
    }

    // ── 規則 3：5 分鐘內沒有主要通知 → 記一筆待確認 ────────

    @Test
    public void 只有OPENPOINT_付現金_5分鐘後記一筆待確認() {
        assertEquals(Dedupe.Verdict.HELD, feed(OPENPOINT, "OPENPOINT", OP85, T0));
        release(T0 + 5 * MIN - 1);
        assertEquals(0, recs.size());
        release(T0 + 5 * MIN);
        assertEquals(1, recs.size());
        Rec r = recs.get(0);
        assertTrue(r.flagged);
        assertEquals(Dedupe.REASON_SECONDARY_ONLY, r.reason);
        assertEquals(0, r.dupOf);
        assertEquals(85, r.amt, 0.001);
        assertEquals("7-ELEVEN", r.merchant);
    }

    @Test
    public void OPENPOINT晚6分鐘才到_記一筆待確認() {
        feed(RICHART, "Richart", R85, T0);
        assertEquals(Dedupe.Verdict.HELD, feed(OPENPOINT, "OPENPOINT", OP85, T0 + 6 * MIN));
        release(T0 + 11 * MIN);
        assertEquals(1, firm());
        assertEquals(1, flagged().size());
        assertEquals(Dedupe.REASON_SECONDARY_ONLY, flagged().get(0).reason);
    }

    @Test
    public void 金額不同_台新沒寫店家_記一筆待確認並指向台新那筆() {
        feed(RICHART, "Richart", R80_NOSTORE, T0);
        feed(OPENPOINT, "OPENPOINT", OP85, T0 + 30_000);
        release(T0 + 30_000 + 5 * MIN);
        assertEquals(1, firm());
        List<Rec> f = flagged();
        assertEquals(1, f.size());
        assertEquals(Dedupe.REASON_SECONDARY_DIFF, f.get(0).reason);
        assertEquals(recs.get(0).nid, f.get(0).dupOf);
    }

    @Test
    public void OPENPOINT先到_台新金額不同又沒寫店家_記一筆待確認() {
        feed(OPENPOINT, "OPENPOINT", OP85, T0);
        feed(RICHART, "Richart", R80_NOSTORE, T0 + MIN);
        release(T0 + 5 * MIN);
        assertEquals(1, firm());
        assertEquals(1, flagged().size());
        assertEquals(Dedupe.REASON_SECONDARY_DIFF, flagged().get(0).reason);
    }

    // ── 不能把兩筆真的不同的消費合併 ────────────────────

    @Test
    public void 兩筆711消費各有台新和OPENPOINT_記兩筆() {
        feed(RICHART, "Richart", R85, T0);
        feed(OPENPOINT, "OPENPOINT", OP85, T0 + 10_000);
        feed(RICHART, "Richart", "Richart 台新Richart 您已於7-ELEVEN完成付款NT$40", T0 + 2 * MIN);
        feed(OPENPOINT, "OPENPOINT", "OPENPOINT 您於 7-ELEVEN 消費 $40，獲得 OPENPOINT 0 點", T0 + 2 * MIN + 10_000);
        release(T0 + 20 * MIN);
        assertEquals(2, firm());
        assertEquals(0, flagged().size());
    }

    @Test
    public void 連刷三筆同金額的711_每筆都有台新和OPENPOINT_記三筆() {
        for (int i = 0; i < 3; i++) {
            feed(RICHART, "Richart", R85, T0 + i * 30_000);
            feed(OPENPOINT, "OPENPOINT", OP85, T0 + i * 30_000 + 3_000);
        }
        release(T0 + 20 * MIN);
        assertEquals(3, firm());
        assertEquals(0, flagged().size());
    }

    @Test
    public void 現金買711_再用台新買711_現金那筆不會被吃掉() {
        feed(OPENPOINT, "OPENPOINT", OP35, T0);                       // 現金
        feed(RICHART, "Richart", R85, T0 + 2 * MIN);
        feed(OPENPOINT, "OPENPOINT", OP85, T0 + 2 * MIN + 5_000);
        release(T0 + 20 * MIN);
        assertEquals(1, firm());
        List<Rec> f = flagged();
        assertEquals(1, f.size());
        assertEquals("現金那筆照樣記（待確認）", 35, f.get(0).amt, 0.001);
    }

    @Test
    public void 台新買711後_現金又買一筆711_現金那筆不會被吃掉() {
        feed(RICHART, "Richart", R85, T0);
        feed(OPENPOINT, "OPENPOINT", OP35, T0 + MIN);                 // 現金，比 85 那則先到
        feed(OPENPOINT, "OPENPOINT", OP85, T0 + MIN + 10_000);
        release(T0 + 20 * MIN);
        assertEquals(1, firm());
        assertEquals(1, flagged().size());
        assertEquals(35, flagged().get(0).amt, 0.001);
    }

    @Test
    public void 現金買711加台新付全家_同金額也不合併() {
        feed(OPENPOINT, "OPENPOINT", OP35, T0);
        feed(RICHART, "Richart", "Richart 台新Richart 您已於全家便利商店完成付款NT$35", T0 + MIN);
        release(T0 + 20 * MIN);
        assertEquals(1, firm());
        assertEquals(1, flagged().size());
        assertEquals(Dedupe.REASON_SECONDARY_ONLY, flagged().get(0).reason);
    }

    // ── 主要來源之間：無法確定時記一筆待確認 ────────────

    @Test
    public void 兩個支付App同金額又沒有銀行資料_記一筆待確認() {
        assertEquals(Dedupe.Verdict.NEW, feed(LINEPAY, "LINE", "LINE Pay 付款完成 NT$85", T0));
        assertEquals(Dedupe.Verdict.MAYBE_DUP, feed(JKOPAY, "街口支付", "街口支付 付款成功 $85", T0 + 30_000));
        assertEquals(1, firm());
        Rec f = flagged().get(0);
        assertEquals(Dedupe.REASON_SAME_AMOUNT, f.reason);
        assertEquals(recs.get(0).nid, f.dupOf);
    }

    @Test
    public void 銀行簡訊加銀行推播_末四碼相同_確定是同一筆() {
        feed(SMS, "訊息", "國泰世華 您的信用卡末四碼1234於7-ELEVEN消費NT$85", T0);
        assertEquals(Dedupe.Verdict.CROSS_APP,
                feed("com.cathaybk.mymobibank.android", "國泰世華", "國泰世華 信用卡 末四碼1234 消費 NT$85", T0 + 5_000));
        assertEquals(1, recs.size());
    }

    @Test
    public void icashPay加銀行簡訊_無法確認_記一筆待確認() {
        feed(SMS, "訊息", "國泰世華 您的信用卡末四碼1234於7-ELEVEN消費NT$85", T0);
        assertEquals(Dedupe.Verdict.MAYBE_DUP,
                feed("tw.com.icash.icashpay", "icash Pay", "icash Pay 付款成功 $85 7-ELEVEN", T0 + 5_000));
        assertEquals(1, firm());
        assertEquals(1, flagged().size());
    }

    @Test
    public void 全家會員App加悠遊付_同金額只記一筆() {
        feed(EASY, "悠遊付", "悠遊付 付款成功 NT$120 全家便利商店", T0);
        assertEquals(Dedupe.Verdict.ABSORBED,
                feed(FAMILY_APP, "全家便利商店", "全家便利商店 會員消費 $120，累積 1 點", T0 + 20_000));
        release(T0 + 10 * MIN);
        assertEquals(1, recs.size());
    }

    // ── 規則 4：點數不是消費 ──────────────────────────────

    @Test
    public void 只有點數沒有金額的通知不記() {
        assertNull(Parser.parse("OPENPOINT 消費 1 點"));
        assertNull(Parser.parse("OPENPOINT 您於7-ELEVEN消費獲得1點，點數餘額253點"));
        assertNull(Parser.parse("OPENPOINT 本次消費累積 1 點"));
        assertNull(Parser.parse("OPENPOINT 點數入帳通知 您獲得 3 點"));
        assertNull(Parser.parse("全家便利商店 消費獲得 2 點"));
    }

    @Test
    public void 有金額又有點數時取金額_實付優先_時間不受影響() {
        assertEquals(85, Parser.parse("OPENPOINT 您於7-ELEVEN消費85元，本次獲得1點，點數餘額253點").amount, 0.001);
        assertEquals(85, Parser.parse(OP85).amount, 0.001);
        assertEquals(80, Parser.parse("OPENPOINT 交易明細 7-ELEVEN 消費金額$85 點數折抵$5 實付$80").amount, 0.001);
        assertEquals(85, Parser.parse("台新銀行 您的台新卡於14點30分在統一超商消費NT$85").amount, 0.001);
    }

    // ── 辨識與存檔 ────────────────────────────────────────

    @Test
    public void 辨識連鎖與次要來源() {
        assertEquals(Stores.C711, Stores.chainOf("您已於7-ELEVEN完成付款"));
        assertEquals(Stores.C711, Stores.chainOf("7-11 消費"));
        assertEquals(Stores.C711, Stores.chainOf("統一超商"));
        assertEquals("", Stores.chainOf("消費 NT$1711"));
        assertEquals("", Stores.chainOf("NT$ 7-1100"));
        assertEquals(Stores.FAMILY, Stores.chainOf("全家便利商店"));
        assertEquals(Stores.C711, Stores.loyaltyChain(OPENPOINT, "OPENPOINT"));
        assertEquals(Stores.C711, Stores.loyaltyChain("x.y", "OPENPOINT"));
        assertEquals(Stores.FAMILY, Stores.loyaltyChain("x.y", "全家便利商店"));
        assertEquals("", Stores.loyaltyChain(RICHART, "Richart"));
        assertEquals("", Stores.loyaltyChain("tw.com.icash.icashpay", "icash Pay"));
        assertEquals("", Stores.loyaltyChain(EASY, "悠遊付"));
        assertEquals("7-ELEVEN", Stores.displayName(Stores.C711));
    }

    @Test
    public void 舊資料沒有新欄位時的預設值() {
        Dedupe.State old = DedupeCodec.load(
                "{\"v\":2,\"since\":1,\"g\":[{\"a\":85,\"t\":\"out\",\"b\":\"\",\"l\":\"\",\"at\":" + T0 + ",\"p\":[\"x\"]}]}", null);
        Dedupe.Group og = old.groups.get(0);
        assertTrue(og.hasPrimary);
        assertFalse(og.hasLoyalty);
        assertEquals("", og.chain);
        assertEquals(0, og.nid);
        assertEquals(0, old.held.size());
        // 暫緩清單裡格式不完整的項目略過，不會丟例外
        Dedupe.State bad = DedupeCodec.load("{\"h\":[1,null,{\"p\":\"x\"},{\"p\":\"x\",\"at\":5,\"d\":\"{}\"}]}", null);
        assertEquals(1, bad.held.size());
    }
}
