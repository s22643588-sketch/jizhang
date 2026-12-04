package tw.jizhang.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Iterator;

/**
 * Dedupe.State 和 SharedPreferences 字串之間的轉換，並把舊版 "recent" 資料轉成新格式。
 * 任何格式錯誤都只會得到空狀態或略過該筆，不會丟例外（升級後不能閃退）。
 */
final class DedupeCodec {
    private DedupeCodec() {}

    /**
     * @param json      新格式（"dedupe" 鍵）；null 代表還沒有
     * @param oldRecent 舊版 "recent" 鍵的內容；只有 json 為 null 時才會用到
     */
    static Dedupe.State load(String json, String oldRecent) {
        Dedupe.State s = new Dedupe.State();
        try {
            if (json != null) readNew(s, new JSONObject(json));
            else if (oldRecent != null) readOld(s, new JSONObject(oldRecent));
        } catch (Throwable ignored) {
            return new Dedupe.State();
        }
        return s;
    }

    static String save(Dedupe.State s) {
        try {
            JSONObject o = new JSONObject();
            o.put("v", 2);
            o.put("since", s.since);
            JSONObject fp = new JSONObject();
            for (java.util.Map.Entry<String, Long> en : s.fps.entrySet()) fp.put(en.getKey(), (long) en.getValue());
            o.put("fp", fp);
            JSONArray gs = new JSONArray();
            for (Dedupe.Group g : s.groups) {
                JSONObject j = new JSONObject();
                j.put("a", g.amount);
                j.put("t", g.type);
                j.put("b", g.bank);
                j.put("l", g.last4);
                j.put("at", g.time);
                j.put("c", g.chain);
                j.put("pr", g.hasPrimary);
                j.put("lo", g.hasLoyalty);
                if (g.nid > 0) j.put("n", g.nid);
                JSONArray ps = new JSONArray();
                for (String p : g.pkgs) ps.put(p);
                j.put("p", ps);
                gs.put(j);
            }
            o.put("g", gs);
            JSONArray hs = new JSONArray();
            for (Dedupe.Held h : s.held) {
                JSONObject j = new JSONObject();
                j.put("p", h.pkg);
                j.put("a", h.amount);
                j.put("t", h.type);
                j.put("c", h.chain);
                j.put("m", h.merchant);
                j.put("at", h.time);
                j.put("d", h.payload);
                hs.put(j);
            }
            o.put("h", hs);
            JSONObject lg = new JSONObject();
            for (java.util.Map.Entry<String, Long> en : s.legacy.entrySet()) lg.put(en.getKey(), (long) en.getValue());
            o.put("legacy", lg);
            return o.toString();
        } catch (Throwable e) {
            return "{}";
        }
    }

    private static void readNew(Dedupe.State s, JSONObject o) {
        // 沒有 since（較早的新格式資料）→ 0，第一次判斷時設成當下
        long since = o.optLong("since", 0);
        if (since > 0) s.since = since;
        JSONObject fp = o.optJSONObject("fp");
        if (fp != null) {
            Iterator<String> it = fp.keys();
            while (it.hasNext()) {
                String k = it.next();
                long t = fp.optLong(k, 0);
                if (t > 0) s.fps.put(k, t);
            }
        }
        JSONArray gs = o.optJSONArray("g");
        if (gs != null) {
            for (int i = 0; i < gs.length(); i++) {
                JSONObject j = gs.optJSONObject(i);
                if (j == null) continue;
                Dedupe.Group g = new Dedupe.Group();
                g.amount = j.optDouble("a", 0);
                g.type = j.optString("t", "out");
                g.bank = j.optString("b", "");
                g.last4 = j.optString("l", "");
                g.time = j.optLong("at", 0);
                // 以下欄位是後來加的；舊資料沒有時：當成銀行／支付的通知
                g.chain = j.optString("c", "");
                g.hasPrimary = j.optBoolean("pr", true);
                g.hasLoyalty = j.optBoolean("lo", false);
                g.nid = j.optLong("n", 0);
                JSONArray ps = j.optJSONArray("p");
                if (ps != null) for (int k = 0; k < ps.length(); k++) {
                    String p = ps.optString(k, "");
                    if (!p.isEmpty()) g.pkgs.add(p);
                }
                if (g.amount > 0 && g.time > 0 && !g.pkgs.isEmpty()) s.groups.add(g);
            }
        }
        JSONArray hs = o.optJSONArray("h");
        if (hs != null) {
            for (int i = 0; i < hs.length(); i++) {
                JSONObject j = hs.optJSONObject(i);
                if (j == null) continue;
                Dedupe.Held h = new Dedupe.Held();
                h.pkg = j.optString("p", "");
                h.amount = j.optDouble("a", 0);
                h.type = j.optString("t", "out");
                h.chain = j.optString("c", "");
                h.merchant = j.optString("m", "");
                h.time = j.optLong("at", 0);
                h.payload = j.optString("d", "");
                // 暫緩的通知不能弄丟：只要有時間和資料就保留（金額格式怪也照樣放出來記）
                if (!h.pkg.isEmpty() && h.time > 0 && !h.payload.isEmpty()) s.held.add(h);
            }
        }
        JSONObject lg = o.optJSONObject("legacy");
        if (lg != null) {
            Iterator<String> it = lg.keys();
            while (it.hasNext()) {
                String k = it.next();
                long t = lg.optLong(k, 0);
                if (t > 0) s.legacy.put(k, t);
            }
        }
    }

    /**
     * 舊版 recent 的鍵：
     * "k:通知key:金額"（同一則通知）→ 放進 legacy；
     * "x:金額:類型:套件|銀行"（跨 App 用）→ 轉成群組；
     * "a:套件:金額:類型"（同 App 3 分鐘）→ 新規則不用，丟掉。
     * since 保持 0，第一次判斷時設成當下（升級的時間）。
     */
    private static void readOld(Dedupe.State s, JSONObject o) {
        Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            long t = o.optLong(k, 0);
            if (t <= 0) continue;
            if (k.startsWith("k:")) {
                s.legacy.put(k, t);
            } else if (k.startsWith("x:")) {
                try {
                    String rest = k.substring(2);
                    int c1 = rest.indexOf(':');
                    int c2 = rest.indexOf(':', c1 + 1);
                    if (c1 <= 0 || c2 <= c1) continue;
                    String pb = rest.substring(c2 + 1);
                    int bar = pb.indexOf('|');
                    Dedupe.Group g = new Dedupe.Group();
                    g.amount = Double.parseDouble(rest.substring(0, c1));
                    g.type = rest.substring(c1 + 1, c2);
                    String pkg = bar >= 0 ? pb.substring(0, bar) : pb;
                    g.bank = bar >= 0 ? pb.substring(bar + 1) : "";
                    g.time = t;
                    if (pkg.isEmpty() || g.amount <= 0) continue;
                    g.pkgs.add(pkg);
                    s.groups.add(g);
                } catch (RuntimeException ignored) { }
            }
        }
    }
}
