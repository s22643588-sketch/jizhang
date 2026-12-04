package tw.jizhang.app;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 超商連鎖與「會員點數 App」的辨識。純 Java，可在電腦上單元測試。
 *
 * <p>會員點數 App（例如 OPENPOINT）在使用者用銀行／行動支付付款時也會跳通知，
 * 等於同一筆消費多一則通知；它的金額可能是折扣前、點數折抵前的金額，也可能晚幾分鐘才到。
 * 這類 App 在去重複時當成「次要來源」，見 {@link Dedupe}。
 */
final class Stores {
    static final String C711 = "711";
    static final String FAMILY = "family";
    static final String HILIFE = "hilife";
    static final String OK = "ok";

    private static final String[][] CHAINS = {
            // 7-11 一定要有連字號，並且前後不能接數字，避免把金額 1711 之類誤認成 7-11
            {"7-?ELEVEN|(?<![0-9０-９])[7７] ?[-－‐] ?[1１][1１](?![0-9０-９])|統一超商|小七|OPENPOINT|OPEN ?POINT", C711},
            {"全家|Family ?Mart|FamiPort|FamiPay", FAMILY},
            {"萊爾富|Hi-?Life", HILIFE},
            {"OK ?超商|OK ?mart", OK},
    };
    private static final Pattern[] CHAIN_P = new Pattern[CHAINS.length];
    static {
        for (int i = 0; i < CHAINS.length; i++) CHAIN_P[i] = Pattern.compile(CHAINS[i][0], Pattern.CASE_INSENSITIVE);
    }

    /** 已知的會員點數 App 套件名稱 → 連鎖。 */
    private static final Map<String, String> LOYALTY_PKG = new HashMap<>();
    static {
        LOYALTY_PKG.put("tw.net.pic.m.openpoint", C711);   // OPENPOINT
    }

    /** App 名稱關鍵字 → 連鎖（套件名稱不確定時用 App 名稱判斷）。 */
    private static final String[][] LOYALTY_LABEL = {
            {"OPENPOINT|OPEN ?POINT", C711},
            {"全家便利商店|全家會員|My ?FamilyMart", FAMILY},
            {"萊爾富", HILIFE},
            {"OKmart|OK ?超商", OK},
    };

    private Stores() {}

    /** 連鎖的顯示名稱（補店名用）。 */
    static String displayName(String chain) {
        if (C711.equals(chain)) return "7-ELEVEN";
        if (FAMILY.equals(chain)) return "全家";
        if (HILIFE.equals(chain)) return "萊爾富";
        if (OK.equals(chain)) return "OK超商";
        return "";
    }

    /** 文字裡提到的超商連鎖；沒有就回傳空字串。 */
    static String chainOf(String text) {
        if (text == null || text.isEmpty()) return "";
        for (int i = 0; i < CHAIN_P.length; i++) if (CHAIN_P[i].matcher(text).find()) return CHAINS[i][1];
        return "";
    }

    /** 這個 App 是不是會員點數 App；是的話回傳它的連鎖，不是就回傳空字串。 */
    static String loyaltyChain(String pkg, String label) {
        if (pkg != null) {
            String c = LOYALTY_PKG.get(pkg);
            if (c != null) return c;
        }
        if (label == null || label.isEmpty()) return "";
        for (String[] l : LOYALTY_LABEL) {
            if (Pattern.compile(l[0], Pattern.CASE_INSENSITIVE).matcher(label).find()) return l[1];
        }
        return "";
    }
}
