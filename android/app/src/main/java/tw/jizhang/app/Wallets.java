package tw.jizhang.app;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 支付工具 App（LINE Pay、街口、Google 錢包等）。純 Java，可在電腦上單元測試。
 *
 * <p>第 2 階段起，支付工具 App 自己發的通知<b>一律不記帳</b>，也不做「待確認」：使用者不用支付工具的餘額付款，
 * 錢一定會從銀行帳戶或信用卡出去，銀行／信用卡的通知才是記帳依據；支付工具的通知只會造成重複。
 *
 * <p>判斷依據是<b>通知來自哪個 App</b>（套件名稱或 App 名稱），不是通知內容。
 * 銀行或信用卡 App 的通知裡寫了「Apple Pay」「LINE Pay」照樣要記。
 *
 * <p>「自動記帳」頁的支付工具開關：新偵測到的預設關閉；升級前已經開啟的改成關閉，舊值存在 {@code prevEnabled}。
 * 使用者自己打開後照第 1 階段的規則記（當成主要來源）。
 */
final class Wallets {
    /** 確定的套件名稱。其他支付工具用 App 名稱判斷（套件名稱不確定，見 {@link #LABEL}）。 */
    private static final Set<String> PKG = new HashSet<>();
    static {
        PKG.add("com.google.android.apps.walletnfcrel");  // Google 錢包（Google Pay）
        PKG.add("com.samsung.android.spay");              // Samsung Wallet（Samsung Pay）
        PKG.add("com.samsung.android.samsungpay.gear");   // Samsung Pay（手錶）
        PKG.add("jp.naver.line.android");                 // LINE：只有 LINE Pay 的通知會被解析成付款
    }

    /**
     * App 名稱（系統顯示的名稱）關鍵字。只列支付工具專屬的名稱，
     * 不能用「Pay」「Wallet」這類通用字：玉山銀行的 App 就叫「玉山Wallet」。
     */
    private static final Pattern LABEL = Pattern.compile(
            "LINE ?Pay|街口|JKO ?PAY|全支付|PX ?Pay|全盈|悠遊付|icash ?Pay|橘子支付|GAMA ?PAY|Pi ?拍錢包|Pi錢包"
                    + "|台灣 ?Pay|臺灣 ?Pay|TWQR|一卡通|iPASS ?MONEY|Apple ?Pay|Google ?(?:Pay|錢包|Wallet)"
                    + "|Samsung ?(?:Pay|Wallet|錢包)",
            Pattern.CASE_INSENSITIVE);

    /** 遷移版本：1 = 第 2 階段把已開啟的支付工具改成關閉。 */
    static final int MIGRATION = 1;

    private Wallets() {}

    /** 這個 App 是不是支付工具。 */
    static boolean isWallet(String pkg, String label) {
        if (pkg != null && PKG.contains(pkg)) return true;
        return label != null && !label.isEmpty() && LABEL.matcher(label).find();
    }

    /**
     * 升級遷移：已經記錄的來源裡，是支付工具的標上 {@code wallet:true}；
     * 原本開啟的改成關閉，舊值存進 {@code prevEnabled}（方便日後還原）。重複呼叫不會重複改。
     * @return 這次被關閉的來源數
     */
    static int migrate(JSONObject sources) {
        int n = 0;
        Iterator<String> it = sources.keys();
        try {
            while (it.hasNext()) {
                String pkg = it.next();
                JSONObject s = sources.optJSONObject(pkg);
                if (s == null) continue;
                if (!isWallet(pkg, s.optString("label", ""))) continue;
                s.put("wallet", true);
                if (!s.has("prevEnabled")) {
                    boolean on = s.optBoolean("enabled");
                    s.put("prevEnabled", on);
                    if (on) n++;
                    s.put("enabled", false);
                }
            }
        } catch (JSONException ignored) { }
        return n;
    }
}
