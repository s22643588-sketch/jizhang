package tw.jizhang.app;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 自動記帳的去重複判斷。純 Java（不依賴 Android），可在電腦上單元測試。
 *
 * <p>規則（漏記比多記嚴重；不確定時記下來並標成「待確認」，不直接丟掉）：
 * <ol>
 *   <li><b>同一則訊息被重新送出／更新</b>：用「訊息指紋」辨認，只記一次。
 *       MessagingStyle 的訊息用 App＋訊息時間戳＋內容；一般通知用 App＋通知 key＋通知時間（when）＋內容。</li>
 *   <li><b>同一個 App 的新訊息</b>：指紋不同就記，金額相同也記。</li>
 *   <li><b>主要來源之間</b>（銀行、信用卡、行動支付）：同金額、5 分鐘內、資料不衝突，而且
 *       <b>銀行或卡號末四碼兩邊都有寫且相同</b> → 確定是同一筆，不記（一對一配對）。
 *       只有同金額、時間近，但沒有銀行／末四碼可以確認 → 記一筆並標成「待確認」（{@link Verdict#MAYBE_DUP}）。</li>
 *   <li><b>次要來源</b>（會員集點、超商 App，名單在 {@link Stores}）：
 *     <ul>
 *       <li>前後 5 分鐘內有<b>同金額</b>的主要來源 → 不另外記，只把店名補給主要那一筆（{@link Verdict#ABSORBED}）。</li>
 *       <li>其他情況先暫緩（{@link Verdict#HELD}），存在狀態裡不會遺失；5 分鐘內來了同金額的主要來源就直接合併。
 *           5 分鐘到時由 {@link #releaseDue} 決定：
 *           附近有主要來源、兩邊確定是同一家超商、而且那一筆還沒有這個次要 App 的通知 → 合併（金額不同也算，例如點數折抵）；
 *           附近有主要來源但無法確定是同一家店 → 記一筆並標成「待確認」；
 *           附近沒有主要來源（例如付現金）→ 記一筆並標成「待確認」。
 *           金額不同的合併要等到 5 分鐘到時才決定，是為了讓「同金額」的那則次要通知先配對，
 *           避免把另一筆現金消費誤併進去。</li>
 *       <li>兩邊明確寫了不同家超商時一律不合併。</li>
 *     </ul></li>
 * </ol>
 */
public final class Dedupe {

    /** 不同 App 同一筆消費的配對時間窗。 */
    static final long CROSS_WINDOW = 5 * 60_000L;
    /** 訊息指紋保留多久。 */
    static final long FP_TTL = 8 * 86_400_000L;
    /** MessagingStyle 裡超過這麼舊的訊息不再處理（避免指紋過期後被重記）。 */
    static final long MSG_MAX_AGE = 7 * 86_400_000L;
    /** 舊版資料（升級前的 recent）保留多久。 */
    static final long LEGACY_TTL = 86_400_000L;
    /** 次要來源（會員集點 App）等主要來源的時間，以及和主要來源配對的前後時間窗。 */
    static final long HOLD = 5 * 60_000L;
    /** 時間比較的容許誤差。 */
    static final long SLACK = 2_000L;
    /** 「開始追蹤之前」的判斷容許誤差（簡訊時間戳和處理時間可能差幾秒）。 */
    static final long SINCE_SLACK = 60_000L;

    private Dedupe() {}

    /** 一則被解析成付款的訊息。 */
    public static final class Event {
        public String pkg = "";
        /** StatusBarNotification.getKey()。 */
        public String key = "";
        /** 拿來比對「內容是否相同」的文字：MessagingStyle 用單則訊息內容，一般通知用內文。 */
        public String body = "";
        /** MessagingStyle 訊息的時間戳，或一般通知的 Notification.when；不知道就是 0。 */
        public long msgTime;
        /** 是否來自 MessagingStyle（EXTRA_MESSAGES）的單則訊息。 */
        public boolean fromMessages;
        public double amount;
        public String type = "out";
        public String bank = "";
        public String last4 = "";
        /** 是否來自會員點數 App（次要來源）。 */
        public boolean loyalty;
        /** 提到的超商連鎖（見 Stores），不知道就是空字串。 */
        public String chain = "";

        public Event() {}

        public Event(String pkg, String key, String body, long msgTime, boolean fromMessages,
                     double amount, String type, String bank, String last4) {
            this.pkg = nz(pkg); this.key = nz(key); this.body = nz(body);
            this.msgTime = msgTime; this.fromMessages = fromMessages;
            this.amount = amount; this.type = type == null ? "out" : type;
            this.bank = nz(bank); this.last4 = nz(last4);
        }
    }

    /** 暫緩中的次要來源通知（等主要來源）。 */
    public static final class Held {
        public String pkg = "";
        public double amount;
        public String type = "out";
        public String chain = "";
        /** 次要通知裡的店名（沒有就用連鎖名稱），合併時補給主要那一筆。 */
        public String merchant = "";
        /** 抵達時間。 */
        public long time;
        /** AutoStore 要記進待記帳清單的資料（JSON 字串，不含編號）。 */
        public String payload = "";
    }

    /** 一筆已記下的消費（可能由多個 App 的通知合併而成）。 */
    public static final class Group {
        public double amount;
        public String type = "out";
        public String bank = "";
        public String last4 = "";
        /** 第一則通知抵達的時間。 */
        public long time;
        public final Set<String> pkgs = new HashSet<>();
        /** 超商連鎖（見 Stores），不知道就是空字串。 */
        public String chain = "";
        /** 有沒有銀行／支付等主要來源的通知。 */
        public boolean hasPrimary = true;
        /** 有沒有會員點數 App 的通知。 */
        public boolean hasLoyalty;
        /** 待記帳清單裡對應的編號（AutoStore 設定；0 代表不知道）。 */
        public long nid;
    }

    /** 存在 SharedPreferences 的狀態。 */
    public static final class State {
        /** 訊息指紋 → 最後一次看到的時間。 */
        public final Map<String, Long> fps = new HashMap<>();
        public final List<Group> groups = new ArrayList<>();
        /** 升級前舊版的「k:通知key:金額」紀錄 → 時間。 */
        public final Map<String, Long> legacy = new HashMap<>();
        /**
         * 開始用這套規則追蹤的時間；0 代表還沒設定（第一次判斷時設成當下）。
         * 簡訊通知會保留整串未讀訊息，這個時間之前的訊息不是「新的」：
         * 要嘛升級前舊版已經記過，要嘛是第一次開通知權限前就收到的。
         */
        public long since;
        /** 暫緩中的次要來源通知。 */
        public final List<Held> held = new ArrayList<>();

        // ── 以下是最近一次 check() 的結果，不存檔 ──
        /** 建立、併入或相關的群組。 */
        public transient Group lastGroup;
        /** 待確認時：可能和哪一筆重複（待記帳編號；0 代表不知道）。 */
        public transient long lastDupOf;
        /** 待確認的原因（見 REASON_*）。 */
        public transient String lastReason = "";
        /** 要補給 lastGroup 那一筆的店名（次要來源提供）；沒有就是空字串。 */
        public transient String lastFill = "";
        /** 這次主要通知認領的暫緩次要通知（已從 held 移除）；沒有就是 null。 */
        public transient Held lastClaimed;
    }

    /** 待確認原因：次要來源附近沒有主要來源（例如付現金）。 */
    public static final String REASON_SECONDARY_ONLY = "secondary_only";
    /** 待確認原因：次要來源附近有主要來源，但金額不同、無法確定是同一家店。 */
    public static final String REASON_SECONDARY_DIFF = "secondary_amount_differs";
    /** 待確認原因：主要來源之間同金額、時間近，但沒有銀行／末四碼可以確認。 */
    public static final String REASON_SAME_AMOUNT = "same_amount_near";

    public enum Verdict {
        /** 新的一筆，要記。 */
        NEW,
        /** 同一則訊息再次送出（通知更新），不記。 */
        SAME_MESSAGE,
        /** 另一個主要來源已記過同一筆消費（銀行或末四碼相同），不記。 */
        CROSS_APP,
        /** 可能重複：記一筆，但標成「待確認」（原因與對象見 State.lastReason／lastDupOf）。 */
        MAYBE_DUP,
        /** 次要來源併入附近的主要來源那一筆，不記（店名見 State.lastFill）。 */
        ABSORBED,
        /** 次要來源先暫緩，等主要來源（AutoStore 要把資料放進 State.held 的最後一筆）。 */
        HELD,
        /** 太舊的訊息（通知裡殘留的舊簡訊），不記。 */
        STALE
    }

    /** 判斷並更新狀態。只對「已開啟的來源」呼叫。 */
    public static Verdict check(State s, Event e, long now) {
        s.lastGroup = null;
        s.lastDupOf = 0;
        s.lastReason = "";
        s.lastFill = "";
        s.lastClaimed = null;
        prune(s, now);
        if (s.since <= 0) s.since = now;

        if (isStale(s, e, now)) return Verdict.STALE;

        // 1) 同一則訊息
        String fp = fingerprint(e);
        if (s.fps.containsKey(fp)) {
            s.fps.put(fp, now);
            return Verdict.SAME_MESSAGE;
        }
        // 升級前就記過的通知（舊版用 通知key＋金額 記錄）：訊息時間不晚於舊紀錄才算同一則
        Long old = s.legacy.get(legacyKey(e));
        if (old != null && (e.msgTime <= 0 || e.msgTime <= old + SLACK)) {
            s.fps.put(fp, now);
            return Verdict.SAME_MESSAGE;
        }
        s.fps.put(fp, now);

        if (e.loyalty) return checkSecondary(s, e, now);
        return checkPrimary(s, e, now);
    }

    /** 主要來源（銀行、信用卡、行動支付）。 */
    private static Verdict checkPrimary(State s, Event e, long now) {
        // 和其他主要來源配對：同金額、5 分鐘內、資料不衝突；有銀行／末四碼確認的優先，其次最早的
        Group best = null;
        boolean bestStrong = false;
        for (Group g : s.groups) {
            if (!g.hasPrimary || g.pkgs.contains(e.pkg)) continue;
            if (!g.type.equals(e.type) || !sameAmount(g.amount, e.amount)) continue;
            if (Math.abs(now - g.time) > CROSS_WINDOW) continue;
            if (chainConflict(g.chain, e.chain)) continue;
            if (!compatible(g.bank, e.bank) || !compatible(g.last4, e.last4)) continue;
            boolean strong = same(g.bank, e.bank) || same(g.last4, e.last4);
            if (best == null || (strong && !bestStrong) || (strong == bestStrong && g.time < best.time)) {
                best = g;
                bestStrong = strong;
            }
        }
        Verdict v;
        if (best != null) {
            best.pkgs.add(e.pkg);
            if (best.chain.isEmpty()) best.chain = e.chain;
            if (best.bank.isEmpty()) best.bank = e.bank;
            if (best.last4.isEmpty()) best.last4 = e.last4;
            s.lastGroup = best;
            if (bestStrong) {
                v = Verdict.CROSS_APP;
            } else {
                v = Verdict.MAYBE_DUP;
                s.lastDupOf = best.nid;
                s.lastReason = REASON_SAME_AMOUNT;
            }
        } else {
            Group g = newGroup(e.amount, e.type, e.bank, e.last4, e.chain, now, e.pkg);
            s.groups.add(g);
            s.lastGroup = g;
            v = Verdict.NEW;
        }

        // 認領 5 分鐘內暫緩、同金額的次要通知（金額不同的等 releaseDue 再決定）
        Group g = s.lastGroup;
        Held claim = null;
        for (Held h : s.held) {
            if (g.pkgs.contains(h.pkg) || !h.type.equals(g.type)) continue;
            if (Math.abs(now - h.time) > HOLD) continue;
            if (chainConflict(g.chain, h.chain) || !sameAmount(h.amount, e.amount)) continue;
            if (claim == null || Math.abs(now - h.time) < Math.abs(now - claim.time)) claim = h;
        }
        if (claim != null) {
            s.held.remove(claim);
            g.pkgs.add(claim.pkg);
            g.hasLoyalty = true;
            if (g.chain.isEmpty()) g.chain = claim.chain;
            s.lastClaimed = claim;
            s.lastFill = claim.merchant;
        }
        return v;
    }

    /** 次要來源（會員集點、超商 App）。 */
    private static Verdict checkSecondary(State s, Event e, long now) {
        Group best = null;
        for (Group g : s.groups) {
            if (!g.hasPrimary || g.pkgs.contains(e.pkg) || !g.type.equals(e.type)) continue;
            if (Math.abs(now - g.time) > HOLD) continue;
            if (chainConflict(g.chain, e.chain) || !sameAmount(g.amount, e.amount)) continue;
            if (best == null || Math.abs(now - g.time) < Math.abs(now - best.time)) best = g;
        }
        if (best != null) {
            best.pkgs.add(e.pkg);
            best.hasLoyalty = true;
            if (best.chain.isEmpty()) best.chain = e.chain;
            s.lastGroup = best;
            return Verdict.ABSORBED;
        }
        Held h = new Held();
        h.pkg = e.pkg;
        h.amount = e.amount;
        h.type = e.type;
        h.chain = e.chain;
        h.time = now;
        s.held.add(h);
        return Verdict.HELD;
    }

    /**
     * 處理等滿 5 分鐘的暫緩次要通知。每一則的結果是下列其中一種：
     * <ul>
     *   <li>absorbed：附近有主要來源、確定是同一家超商、那一筆還沒有這個次要 App 的通知 → 合併，不記
     *       （呼叫端把店名補給 group 那一筆）。</li>
     *   <li>否則記一筆並標成「待確認」：附近有主要來源時原因是 {@link #REASON_SECONDARY_DIFF}（dupOf 指向那一筆），
     *       沒有時是 {@link #REASON_SECONDARY_ONLY}。呼叫端記下後要把編號寫回 group.nid。</li>
     * </ul>
     */
    public static List<Released> releaseDue(State s, long now) {
        List<Released> out = new ArrayList<>();
        Iterator<Held> it = s.held.iterator();
        while (it.hasNext()) {
            Held h = it.next();
            if (now - h.time < HOLD) continue;
            it.remove();
            Released r = new Released();
            r.held = h;
            Group near = null;
            for (Group g : s.groups) {
                if (!g.hasPrimary || g.pkgs.contains(h.pkg) || !g.type.equals(h.type)) continue;
                if (Math.abs(g.time - h.time) > HOLD || chainConflict(g.chain, h.chain)) continue;
                if (near == null || Math.abs(g.time - h.time) < Math.abs(near.time - h.time)) near = g;
            }
            if (near != null) {
                near.pkgs.add(h.pkg);
                near.hasLoyalty = true;
            }
            if (near != null && sameChain(near.chain, h.chain)) {
                r.absorbed = true;
                r.group = near;
                out.add(r);
                continue;
            }
            if (near != null) {
                r.dupOf = near.nid;
                r.reason = REASON_SECONDARY_DIFF;
            } else {
                r.reason = REASON_SECONDARY_ONLY;
            }
            Group g = newGroup(h.amount, h.type, "", "", h.chain, h.time, h.pkg);
            g.hasPrimary = false;
            g.hasLoyalty = true;
            s.groups.add(g);
            r.group = g;
            out.add(r);
        }
        return out;
    }

    /** releaseDue() 放出的一筆。 */
    public static final class Released {
        public Held held;
        /** true：合併進 group 那一筆，不記；false：記一筆待確認，group 是這筆自己的群組。 */
        public boolean absorbed;
        public Group group;
        public long dupOf;
        public String reason = "";
    }

    /** 最早一筆暫緩通知要在什麼時候放出；沒有暫緩就回傳 0。 */
    public static long nextRelease(State s) {
        long t = 0;
        for (Held h : s.held) if (t == 0 || h.time + HOLD < t) t = h.time + HOLD;
        return t;
    }

    private static Group newGroup(double amount, String type, String bank, String last4, String chain,
                                  long time, String pkg) {
        Group g = new Group();
        g.amount = amount;
        g.type = type;
        g.bank = bank;
        g.last4 = last4;
        g.chain = chain;
        g.time = time;
        g.pkgs.add(pkg);
        return g;
    }

    /** 兩邊都知道是哪家超商、但不同家 → 一定是不同筆。 */
    private static boolean chainConflict(String a, String b) {
        return !a.isEmpty() && !b.isEmpty() && !a.equals(b);
    }

    private static boolean sameChain(String a, String b) {
        return !a.isEmpty() && a.equals(b);
    }

    private static boolean same(String a, String b) {
        return !a.isEmpty() && a.equals(b);
    }

    /**
     * 來源沒開啟時呼叫：只記下「看過這則訊息」，不建立配對群組。
     * 之後使用者開啟這個來源，通知裡殘留的這些訊息不會被補記。
     */
    public static void markSeen(State s, Event e, long now) {
        prune(s, now);
        if (s.since <= 0) s.since = now;
        if (isStale(s, e, now)) return;
        s.fps.put(fingerprint(e), now);
    }

    /** MessagingStyle 通知裡殘留的舊訊息：太舊，或早於開始追蹤的時間。 */
    static boolean isStale(State s, Event e, long now) {
        if (!e.fromMessages || e.msgTime <= 0) return false;
        return now - e.msgTime > MSG_MAX_AGE || e.msgTime < s.since - SINCE_SLACK;
    }

    static String fingerprint(Event e) {
        String b = norm(e.body);
        String h = Integer.toHexString(b.hashCode()) + "." + b.length();
        if (e.fromMessages) return "m|" + e.pkg + "|" + e.msgTime + "|" + h;
        if (e.msgTime > 0) return "w|" + e.pkg + "|" + e.key + "|" + e.msgTime + "|" + h;
        return "t|" + e.pkg + "|" + e.key + "|" + h;
    }

    /** 舊版 AutoStore 的 k1 格式："k:" + key + ":" + amount（double 直接接字串）。 */
    static String legacyKey(Event e) {
        return "k:" + e.key + ":" + e.amount;
    }

    static void prune(State s, long now) {
        Iterator<Map.Entry<String, Long>> it = s.fps.entrySet().iterator();
        while (it.hasNext()) if (now - it.next().getValue() > FP_TTL) it.remove();
        it = s.legacy.entrySet().iterator();
        while (it.hasNext()) if (now - it.next().getValue() > LEGACY_TTL) it.remove();
        Iterator<Group> gi = s.groups.iterator();
        while (gi.hasNext()) if (now - gi.next().time > CROSS_WINDOW * 2) gi.remove();
    }

    private static boolean sameAmount(double a, double b) {
        return Math.abs(a - b) < 0.005;
    }

    private static boolean compatible(String a, String b) {
        return a.isEmpty() || b.isEmpty() || a.equals(b);
    }

    private static String norm(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").trim();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
