package tw.jizhang.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 轉帳與繳卡費的配對。純 Java，可在電腦上單元測試。
 *
 * <p>同一次轉帳常有兩則通知：付款方的銀行（轉出／扣繳卡費）和收款方（轉入／信用卡「已收到您的繳款」）。
 * 兩則要合成一筆轉帳，不能變成兩筆。
 *
 * <ul>
 *   <li><b>繳卡費</b>（kind = cardpay）：扣繳（out）和收到繳款（in）金額相同、相差 4 天內、信用卡的銀行與末四碼不衝突
 *       → 配成一筆。信用卡公司常常隔天才發「已收到繳款」，所以時間窗比較長。符合的候選不只一筆時，
 *       只有銀行名稱兩邊都寫且相同的那一筆唯一時才配，否則不配（寧可兩筆都留著，由使用者刪）。</li>
 *   <li><b>一般轉帳</b>（kind = transfer）：轉出和轉入金額相同、10 分鐘內，而且<b>帳號對得上</b>
 *       （轉出通知寫的對方末四碼＝轉入通知自己的末四碼，或反過來）→ 確定配成一筆。
 *       帳號對不上時不配，只把可能的另一筆編號當成提示（pairOf）交給網頁：
 *       網頁知道使用者有哪些帳戶，兩邊都是自己的帳戶時才合併。別人匯款給你、你轉帳給別人同金額，不會被 Android 合併。</li>
 * </ul>
 *
 * <p>同一則通知被簡訊和銀行 App 各送一次（同一側）的情況由 {@link Dedupe} 處理，這裡只配「不同側」。
 */
final class Transfers {
    static final String CARDPAY = "cardpay";
    static final String TRANSFER = "transfer";
    /** 繳卡費兩側的配對時間窗。 */
    static final long CARD_WINDOW = 4 * 86_400_000L;
    /** 一般轉帳兩側的配對時間窗。 */
    static final long XFER_WINDOW = 10 * 60_000L;

    private Transfers() {}

    /** 一則已記下的轉帳通知（只存配對需要的資料）。 */
    static final class Rec {
        long nid;
        String kind = "", dir = "";
        double amount;
        long time;
        String fromBank = "", fromLast4 = "", toBank = "", toLast4 = "";
        /** 已經和另一側配成一筆。 */
        boolean paired;
    }

    static final class State {
        final List<Rec> recs = new ArrayList<>();
    }

    /** 配對結果。 */
    static final class Match {
        /** 配到的另一側（已記下的那一筆）。 */
        Rec other;
        /** true：確定是同一筆，這則不另外記；false：只是提示（pairOf），這則照常記。 */
        boolean sure;
    }

    /** 找另一側；找到確定的會把兩邊標成已配對。找不到回傳 null。 */
    static Match match(State s, Rec e, long now) {
        prune(s, now);
        boolean card = CARDPAY.equals(e.kind);
        long window = card ? CARD_WINDOW : XFER_WINDOW;
        List<Rec> cands = new ArrayList<>();
        for (Rec r : s.recs) {
            if (r.paired || !r.kind.equals(e.kind) || r.dir.equals(e.dir)) continue;
            if (Math.abs(r.amount - e.amount) >= 0.005 || Math.abs(e.time - r.time) > window) continue;
            cands.add(r);
        }
        if (cands.isEmpty()) return null;
        Rec out = null;
        boolean sure = false;
        if (card) {
            // 信用卡的銀行與末四碼不能衝突
            List<Rec> ok = new ArrayList<>();
            List<Rec> strong = new ArrayList<>();
            for (Rec r : cands) {
                if (!compatible(r.toBank, e.toBank) || !compatible(r.toLast4, e.toLast4)) continue;
                ok.add(r);
                if (same(r.toBank, e.toBank) || same(r.toLast4, e.toLast4)) strong.add(r);
            }
            if (ok.size() == 1) { out = ok.get(0); sure = true; }
            else if (strong.size() == 1) { out = strong.get(0); sure = true; }
        } else {
            Rec weak = null;
            for (Rec r : cands) {
                Rec o = "out".equals(e.dir) ? e : r;   // 轉出那一側
                Rec i = "out".equals(e.dir) ? r : e;   // 轉入那一側
                // 同一個帳戶的轉出＋轉入（例如退回）不是自己帳戶互轉
                if (same(o.fromLast4, i.toLast4) && compatible(o.fromBank, i.toBank)) continue;
                boolean hit = (same(o.toLast4, i.toLast4) && compatible(o.toBank, i.toBank))
                        || (same(i.fromLast4, o.fromLast4) && compatible(i.fromBank, o.fromBank));
                boolean conflict = (!o.toLast4.isEmpty() && !i.toLast4.isEmpty() && !o.toLast4.equals(i.toLast4))
                        || (!i.fromLast4.isEmpty() && !o.fromLast4.isEmpty() && !i.fromLast4.equals(o.fromLast4));
                if (hit && !conflict) {
                    if (out == null || Math.abs(e.time - r.time) < Math.abs(e.time - out.time)) out = r;
                } else if (!conflict) {
                    if (weak == null || Math.abs(e.time - r.time) < Math.abs(e.time - weak.time)) weak = r;
                }
            }
            if (out != null) sure = true;
            else out = weak;
        }
        if (out == null) return null;
        Match m = new Match();
        m.other = out;
        m.sure = sure;
        if (sure) {
            out.paired = true;
            e.paired = true;
            merge(out, e);
        }
        return m;
    }

    /** 把 b 知道、a 不知道的帳戶資料補進 a。 */
    static void merge(Rec a, Rec b) {
        if (a.fromBank.isEmpty()) a.fromBank = b.fromBank;
        if (a.fromLast4.isEmpty()) a.fromLast4 = b.fromLast4;
        if (a.toBank.isEmpty()) a.toBank = b.toBank;
        if (a.toLast4.isEmpty()) a.toLast4 = b.toLast4;
    }

    static void add(State s, Rec r) {
        s.recs.add(r);
    }

    static void prune(State s, long now) {
        Iterator<Rec> it = s.recs.iterator();
        while (it.hasNext()) {
            Rec r = it.next();
            long w = CARDPAY.equals(r.kind) ? CARD_WINDOW : XFER_WINDOW;
            if (now - r.time > w + 60_000L) it.remove();
        }
        while (s.recs.size() > 100) s.recs.remove(0);
    }

    private static boolean same(String a, String b) {
        return !a.isEmpty() && a.equals(b);
    }

    private static boolean compatible(String a, String b) {
        return a.isEmpty() || b.isEmpty() || a.equals(b);
    }

    // ── 存取（SharedPreferences 的 JSON 字串）；格式壞掉就當成空的，不丟例外 ──
    static State load(String json) {
        State s = new State();
        if (json == null || json.isEmpty()) return s;
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                Rec r = new Rec();
                r.nid = o.optLong("n");
                r.kind = o.optString("k", "");
                r.dir = o.optString("d", "");
                r.amount = o.optDouble("a", 0);
                r.time = o.optLong("t");
                r.fromBank = o.optString("fb", "");
                r.fromLast4 = o.optString("fl", "");
                r.toBank = o.optString("tb", "");
                r.toLast4 = o.optString("tl", "");
                r.paired = o.optBoolean("p");
                if (!r.kind.isEmpty() && !r.dir.isEmpty() && r.amount > 0) s.recs.add(r);
            }
        } catch (Exception ignored) { }
        return s;
    }

    static String save(State s) {
        JSONArray a = new JSONArray();
        try {
            for (Rec r : s.recs) {
                JSONObject o = new JSONObject();
                o.put("n", r.nid).put("k", r.kind).put("d", r.dir).put("a", r.amount).put("t", r.time)
                        .put("fb", r.fromBank).put("fl", r.fromLast4).put("tb", r.toBank).put("tl", r.toLast4)
                        .put("p", r.paired);
                a.put(o);
            }
        } catch (Exception ignored) { }
        return a.toString();
    }
}
