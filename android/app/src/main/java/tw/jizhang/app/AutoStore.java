package tw.jizhang.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/** 存放自動記帳的暫存紀錄與來源 App 設定（App 沒開時也能先記下來）。 */
public final class AutoStore {
    private static final String PREF = "auto";
    private static final String K_PENDING = "pending";
    private static final String K_SOURCES = "sources";
    private static final String K_RECENT = "recent";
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
     * 收到一則看起來是付款的通知。
     * @return 大於 0 的編號代表已加入待記帳清單（來源已開啟且不是重複通知），0 代表沒加入
     */
    public static synchronized long onDetected(Context c, String pkg, String label, String text,
                                                  Parser.Result r, String key, long time) {
        SharedPreferences p = sp(c);
        JSONObject sources = obj(p, K_SOURCES);
        JSONObject recent = obj(p, K_RECENT);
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

            // 去除重複：同一則通知更新、或同 App 同金額 3 分鐘內
            long now = System.currentTimeMillis();
            String k1 = "k:" + key + ":" + r.amount;
            String k2 = "a:" + pkg + ":" + r.amount + ":" + r.type;
            // 同一筆刷卡常同時收到「銀行簡訊」和「銀行 App 推播」：不同 App、同金額、同銀行（或沒寫銀行）5 分鐘內只記一次
            String pre = "x:" + r.amount + ":" + r.type + ":";
            boolean cross = false;
            Iterator<String> ks = recent.keys();
            while (ks.hasNext()) {
                String k = ks.next();
                if (!k.startsWith(pre)) continue;
                String[] parts = k.substring(pre.length()).split("\\|", -1);
                String opkg = parts[0], obank = parts.length > 1 ? parts[1] : "";
                if (!opkg.equals(pkg) && now - recent.optLong(k) < 300_000
                        && (obank.isEmpty() || r.bank.isEmpty() || obank.equals(r.bank))) cross = true;
            }
            boolean dup = recent.has(k1) || (recent.has(k2) && now - recent.optLong(k2) < 180_000) || cross;
            recent.put(k1, now);
            recent.put(k2, now);
            if (!dup) recent.put(pre + pkg + "|" + r.bank, now);
            pruneRecent(recent, now);

            long added = 0;
            if (enabled && !dup) {
                long nid = Math.max(now, p.getLong("lastNid", 0) + 1);
                JSONArray pending = arr(p, K_PENDING);
                JSONObject o = new JSONObject();
                o.put("nid", nid);
                o.put("pkg", pkg);
                o.put("label", label);
                o.put("amt", r.amount);
                o.put("type", r.type);
                o.put("merchant", r.merchant);
                o.put("bank", r.bank);
                o.put("last4", r.last4);
                o.put("pay", r.pay);
                o.put("text", text.length() > 300 ? text.substring(0, 300) : text);
                o.put("time", time);
                pending.put(o);
                p.edit().putString(K_PENDING, pending.toString()).putLong("lastNid", nid).apply();
                added = nid;
            }
            p.edit().putString(K_SOURCES, sources.toString()).putString(K_RECENT, recent.toString()).apply();
            return added;
        } catch (JSONException e) {
            return 0;
        }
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

    private static void pruneRecent(JSONObject recent, long now) {
        Iterator<String> it = recent.keys();
        Set<String> drop = new HashSet<>();
        while (it.hasNext()) {
            String k = it.next();
            if (now - recent.optLong(k) > 86_400_000L) drop.add(k);
        }
        for (String k : drop) recent.remove(k);
    }

    /** 網頁端取走待記帳清單（取走後清空）。 */
    public static synchronized String drain(Context c) {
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
