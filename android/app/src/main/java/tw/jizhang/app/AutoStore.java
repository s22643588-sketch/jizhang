package tw.jizhang.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/** 存放自動記帳的暫存紀錄與來源 App 設定（App 沒開時也能先記下來）。 */
public final class AutoStore {
    private static final String PREF = "auto";
    private static final String K_PENDING = "pending";
    private static final String K_SOURCES = "sources";
    /** 舊版去重複資料（升級後轉進 K_DEDUPE 再刪掉）。 */
    private static final String K_RECENT = "recent";
    private static final String K_DEDUPE = "dedupe";
    /** 已被網頁取走的那幾筆要補的資料（例如次要來源補的店名）。 */
    private static final String K_PATCH = "patch";
    private static final String K_OVR = "catOverride";

    /** 聊天／簡訊類 App：常出現「付款」字眼但不是真的付款，預設不自動記。 */
    static final Set<String> MESSAGING = new HashSet<>(Arrays.asList(
            "jp.naver.line.android", "com.facebook.orca", "com.whatsapp", "org.telegram.messenger",
            "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms",
            "com.discord", "com.instagram.android", "com.tencent.mm", "com.google.android.gm"));

    /** 簡訊 App：只有內容出現銀行名稱的刷卡簡訊才自動記。 */
    static final Set<String> SMS_APPS = new HashSet<>(Arrays.asList(
            "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms",
            "com.asus.message", "com.sonyericsson.conversations", "com.oneplus.mms", "com.android.messaging"));

    private AutoStore() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static JSONObject obj(SharedPreferences p, String k) {
        try { return new JSONObject(p.getString(k, "{}")); } catch (JSONException e) { return new JSONObject(); }
    }

    private static JSONArray arr(SharedPreferences p, String k) {
        try { return new JSONArray(p.getString(k, "[]")); } catch (JSONException e) { return new JSONArray(); }
    }

    /**
     * 收到一則看起來是付款的通知（MessagingStyle 通知裡的每一則訊息各呼叫一次）。
     * @param body         比對「是否同一則訊息」用的內容（單則訊息文字或通知內文）
     * @param msgTime      訊息時間戳（MessagingStyle）或 Notification.when；不知道就傳 0
     * @param fromMessages 是否來自 MessagingStyle 的單則訊息
     * @return 大於 0 的編號代表已加入待記帳清單（來源已開啟且不是重複通知），0 代表沒加入
     */
    public static synchronized long onDetected(Context c, String pkg, String label, String text,
                                                  Parser.Result r, String key, long time,
                                                  String body, long msgTime, boolean fromMessages) {
        SharedPreferences p = sp(c);
        JSONObject sources = obj(p, K_SOURCES);
        try {
            boolean msg = MESSAGING.contains(pkg);
            // 簡訊 App 裡的銀行刷卡簡訊例外：有銀行名稱就算
            boolean bankSms = SMS_APPS.contains(pkg) && !r.bank.isEmpty();
            // LINE 裡的 LINE Pay 通知例外：標題或內容有 LINE Pay 才算
            boolean linePay = "jp.naver.line.android".equals(pkg) && text.contains("LINE Pay");
            JSONObject s = sources.optJSONObject(pkg);
            if (s == null) {
                s = new JSONObject();
                s.put("label", label);
                s.put("enabled", !msg || linePay);
                s.put("msg", msg);
                s.put("count", 0);
            }
            if (linePay && !s.optBoolean("lineChecked")) { s.put("enabled", true); s.put("lineChecked", true); }
            if (bankSms && !s.optBoolean("smsChecked")) { s.put("enabled", true); s.put("smsChecked", true); }
            s.put("label", label);
            s.put("count", s.optInt("count") + 1);
            s.put("sample", text.length() > 140 ? text.substring(0, 140) + "…" : text);
            s.put("last", time);
            sources.put(pkg, s);

            boolean enabled = s.optBoolean("enabled");
            if (msg && "jp.naver.line.android".equals(pkg) && !linePay) enabled = false;
            if (SMS_APPS.contains(pkg) && !bankSms) enabled = false;

            SharedPreferences.Editor ed = p.edit().putString(K_SOURCES, sources.toString());

            // 去重複規則見 Dedupe
            long now = System.currentTimeMillis();
            String dj = p.getString(K_DEDUPE, null);
            Dedupe.State st = DedupeCodec.load(dj, dj == null ? p.getString(K_RECENT, null) : null);
            // 會員點數 App（OPENPOINT 等）是次要來源：它提到的銀行常是廣告，不拿來比對
            String loyaltyChain = Stores.loyaltyChain(pkg, label);
            boolean loyalty = !loyaltyChain.isEmpty();
            String bank = loyalty ? "" : r.bank;
            String last4 = loyalty ? "" : r.last4;
            Dedupe.Event ev = new Dedupe.Event(pkg, key, body, msgTime, fromMessages,
                    r.amount, r.type, bank, last4);
            ev.loyalty = loyalty;
            ev.chain = loyalty ? loyaltyChain : Stores.chainOf(text + " " + r.merchant);
            if (!enabled) {
                // 沒開啟的來源：只記「看過」，不參與跨 App 抵銷（以前會擋掉 5 分鐘內同金額的真實刷卡）
                Dedupe.markSeen(st, ev, now);
                ed.putString(K_DEDUPE, DedupeCodec.save(st)).remove(K_RECENT).apply();
                return 0;
            }
            JSONArray pending = arr(p, K_PENDING);
            JSONObject patches = obj(p, K_PATCH);
            Dedupe.Verdict v = Dedupe.check(st, ev, now);

            // 次要來源（會員集點 App）提供的店名：通知裡有店名就用，沒有就用連鎖名稱
            String ownStore = !r.merchant.isEmpty() ? r.merchant : (loyalty ? Stores.displayName(loyaltyChain) : "");
            long added = 0;
            switch (v) {
                case NEW:
                case MAYBE_DUP: {
                    JSONObject o = item(pkg, label, r, bank, last4, text, time, loyalty);
                    if (o.optString("merchant", "").isEmpty()) {
                        String m = !st.lastFill.isEmpty() ? st.lastFill : ownStore;
                        if (!m.isEmpty()) o.put("merchant", m);
                    }
                    if (v == Dedupe.Verdict.MAYBE_DUP) flag(o, st.lastDupOf, st.lastReason);
                    long nid = nextNid(p, ed, now);
                    o.put("nid", nid);
                    pending.put(o);
                    if (v == Dedupe.Verdict.NEW && st.lastGroup != null) st.lastGroup.nid = nid;
                    added = nid;
                    break;
                }
                case CROSS_APP:
                    // 同一筆的另一則主要通知：主要那一筆沒有店名時補上（這則的店名，或認領的次要通知的店名）
                    fill(pending, patches, st.lastGroup, !r.merchant.isEmpty() ? r.merchant : st.lastFill);
                    break;
                case ABSORBED:
                    fill(pending, patches, st.lastGroup, ownStore);
                    break;
                case HELD: {
                    Dedupe.Held h = st.held.get(st.held.size() - 1);
                    JSONObject o = item(pkg, label, r, bank, last4, text, time, true);
                    if (o.optString("merchant", "").isEmpty() && !ownStore.isEmpty()) o.put("merchant", ownStore);
                    h.merchant = ownStore;
                    h.payload = o.toString();
                    break;
                }
                default:
                    break;
            }
            ed.putString(K_PENDING, pending.toString()).putString(K_PATCH, patches.toString());
            ed.putString(K_DEDUPE, DedupeCodec.save(st)).remove(K_RECENT);
            ed.apply();
            if (added > 0 && v == Dedupe.Verdict.MAYBE_DUP) markFlagged(added);
            return added;
        } catch (JSONException e) {
            return 0;
        }
    }

    /** 待記帳清單裡的一筆（不含編號）。給網頁的欄位見 docs/打包/台新與OPENPOINT重複記帳.md。 */
    private static JSONObject item(String pkg, String label, Parser.Result r, String bank, String last4,
                                   String text, long time, boolean secondary) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("pkg", pkg);
        o.put("label", label);
        o.put("amt", r.amount);
        o.put("type", r.type);
        o.put("merchant", r.merchant);
        o.put("bank", bank);
        o.put("last4", last4);
        o.put("pay", r.pay);
        o.put("text", text.length() > 300 ? text.substring(0, 300) : text);
        o.put("time", time);
        o.put("source", secondary ? "secondary" : "primary");
        return o;
    }

    /** 標成「待確認（可能重複）」。 */
    private static void flag(JSONObject o, long dupOf, String reason) throws JSONException {
        o.put("maybeDup", true);
        if (dupOf > 0) o.put("dupOf", dupOf);
        o.put("dupReason", reason == null ? "" : reason);
    }

    private static long nextNid(SharedPreferences p, SharedPreferences.Editor ed, long now) {
        long nid = Math.max(now, Math.max(p.getLong("lastNid", 0), lastNidCache) + 1);
        lastNidCache = nid;
        ed.putLong("lastNid", nid);
        return nid;
    }

    /** 同一次處理裡可能連續配好幾個編號（放出暫緩＋這則），還沒 apply 前用這個避免重複。 */
    private static long lastNidCache = 0;

    /**
     * 把店名補給群組對應的那一筆（那一筆原本沒有店名時才補）。
     * 還在待記帳清單就直接改；已經被網頁取走就放進補充清單，由網頁用 pullPatches() 取走。
     */
    private static void fill(JSONArray pending, JSONObject patches, Dedupe.Group g, String merchant)
            throws JSONException {
        if (g == null || g.nid <= 0 || merchant == null || merchant.isEmpty()) return;
        for (int i = 0; i < pending.length(); i++) {
            JSONObject o = pending.optJSONObject(i);
            if (o == null || o.optLong("nid") != g.nid) continue;
            if (o.optString("merchant", "").isEmpty()) o.put("merchant", merchant);
            return;
        }
        String k = String.valueOf(g.nid);
        // 舊版網頁不會取 patches：最多留 200 筆，避免一直累積
        if (patches.optJSONObject(k) == null && patches.length() < 200) {
            JSONObject x = new JSONObject();
            x.put("merchant", merchant);
            patches.put(k, x);
            patchSignal = true;
        }
    }

    /** 有新的 patch 時設成 true，PayListener 看到就叫網頁來拿。 */
    private static volatile boolean patchSignal = false;

    /** 有沒有新的 patch 等網頁來拿（讀一次就清掉）。 */
    public static boolean takePatchSignal() {
        boolean b = patchSignal;
        patchSignal = false;
        return b;
    }

    /**
     * 放出等超過 5 分鐘、沒有主要來源認領的次要通知，各記一筆並標成「待確認」。
     * @return 放出的那幾筆（已加進待記帳清單），給 PayListener 跳通知用
     */
    public static synchronized List<JSONObject> releaseHeld(Context c) {
        List<JSONObject> out = new ArrayList<>();
        SharedPreferences p = sp(c);
        String dj = p.getString(K_DEDUPE, null);
        if (dj == null) return out;
        try {
            Dedupe.State st = DedupeCodec.load(dj, null);
            long now = System.currentTimeMillis();
            List<Dedupe.Released> due = Dedupe.releaseDue(st, now);
            if (due.isEmpty()) return out;
            SharedPreferences.Editor ed = p.edit();
            JSONArray pending = arr(p, K_PENDING);
            JSONObject patches = obj(p, K_PATCH);
            for (Dedupe.Released r : due) {
                if (r.absorbed) {
                    // 同一家超商、附近有主要來源：不另外記，只補店名
                    fill(pending, patches, r.group, r.held.merchant);
                    continue;
                }
                JSONObject o;
                try { o = new JSONObject(r.held.payload); } catch (JSONException e) { o = new JSONObject(); }
                if (!o.has("amt")) o.put("amt", r.held.amount);
                if (!o.has("type")) o.put("type", r.held.type);
                if (!o.has("pkg")) o.put("pkg", r.held.pkg);
                if (!o.has("time")) o.put("time", r.held.time);
                o.put("source", "secondary");
                flag(o, r.dupOf, r.reason);
                long nid = nextNid(p, ed, now);
                o.put("nid", nid);
                r.group.nid = nid;
                pending.put(o);
                markFlagged(nid);
                out.add(o);
            }
            ed.putString(K_PENDING, pending.toString()).putString(K_PATCH, patches.toString())
                    .putString(K_DEDUPE, DedupeCodec.save(st)).apply();
        } catch (JSONException ignored) { }
        return out;
    }

    /** 最早一筆暫緩通知要放出的時間；沒有就回傳 0。 */
    public static synchronized long nextRelease(Context c) {
        String dj = sp(c).getString(K_DEDUPE, null);
        return dj == null ? 0 : Dedupe.nextRelease(DedupeCodec.load(dj, null));
    }

    /** 最近標成待確認的編號（只給通知顯示用，不存檔）。 */
    private static final Set<Long> FLAGGED = new HashSet<>();

    private static void markFlagged(long nid) {
        if (FLAGGED.size() > 50) FLAGGED.clear();
        FLAGGED.add(nid);
    }

    public static synchronized boolean isFlagged(long nid) {
        return FLAGGED.contains(nid);
    }

    /** 網頁端取走「已取走的那筆要補的資料」：{nid: {merchant}}（取走後清空）。 */
    public static synchronized String drainPatches(Context c) {
        SharedPreferences p = sp(c);
        String s = p.getString(K_PATCH, "{}");
        p.edit().putString(K_PATCH, "{}").commit();
        return s;
    }

    /** 使用者在通知上按了分類：還沒被 App 取走就直接改，已取走就記到待套用清單。 */
    public static synchronized void setCat(Context c, long nid, String cat) {
        SharedPreferences p = sp(c);
        try {
            JSONArray pending = arr(p, K_PENDING);
            for (int i = 0; i < pending.length(); i++) {
                JSONObject o = pending.getJSONObject(i);
                if (o.optLong("nid") == nid) {
                    o.put("cat", cat);
                    p.edit().putString(K_PENDING, pending.toString()).apply();
                    return;
                }
            }
            JSONObject ovr = obj(p, K_OVR);
            ovr.put(String.valueOf(nid), cat);
            p.edit().putString(K_OVR, ovr.toString()).apply();
        } catch (JSONException ignored) { }
    }

    /** 網頁端取走「已記帳後才在通知上改分類」的清單（取走後清空）。 */
    public static synchronized String drainOverrides(Context c) {
        SharedPreferences p = sp(c);
        String s = p.getString(K_OVR, "{}");
        p.edit().putString(K_OVR, "{}").commit();
        return s;
    }

    /** 網頁端取走待記帳清單（取走後清空）。先放出等太久的次要通知，一起交給網頁。 */
    public static synchronized String drain(Context c) {
        releaseHeld(c);
        SharedPreferences p = sp(c);
        String s = p.getString(K_PENDING, "[]");
        p.edit().putString(K_PENDING, "[]").commit();
        return s;
    }

    public static synchronized String sources(Context c) {
        JSONObject sources = obj(sp(c), K_SOURCES);
        JSONArray out = new JSONArray();
        Iterator<String> it = sources.keys();
        try {
            while (it.hasNext()) {
                String pkg = it.next();
                JSONObject s = sources.getJSONObject(pkg);
                JSONObject o = new JSONObject();
                o.put("pkg", pkg);
                o.put("label", s.optString("label", pkg));
                o.put("enabled", s.optBoolean("enabled"));
                o.put("msg", s.optBoolean("msg"));
                o.put("count", s.optInt("count"));
                o.put("sample", s.optString("sample"));
                o.put("last", s.optLong("last"));
                out.put(o);
            }
        } catch (JSONException ignored) { }
        return out.toString();
    }

    public static synchronized void setEnabled(Context c, String pkg, boolean on) {
        SharedPreferences p = sp(c);
        JSONObject sources = obj(p, K_SOURCES);
        JSONObject s = sources.optJSONObject(pkg);
        if (s == null) return;
        try {
            s.put("enabled", on);
            sources.put(pkg, s);
        } catch (JSONException ignored) { }
        p.edit().putString(K_SOURCES, sources.toString()).apply();
    }
}
