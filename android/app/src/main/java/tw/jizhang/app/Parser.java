package tw.jizhang.app;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 從付款通知文字解析金額、收支與店家。純 Java，可在電腦上單元測試。 */
public final class Parser {

    public static final class Result {
        public final double amount;
        public final String type;      // "out" 或 "in"
        public final String merchant;  // 可能是空字串
        public String bank = "";       // 例：國泰世華
        public String last4 = "";      // 卡號末四碼
        public String pay = "";        // 行動支付名稱，例：LINE Pay
        Result(double amount, String type, String merchant) {
            this.amount = amount; this.type = type; this.merchant = merchant;
        }
    }

    private static final Pattern SKIP = Pattern.compile("驗證碼|OTP|動態密碼|一次性密碼|認證碼|密碼函|未成功|失敗|取消交易|交易取消|預授權取消");
    private static final Pattern OUT = Pattern.compile("消費|刷卡|付款|支付|扣款|交易|已付|繳費|購買|扣繳|簽帳");
    private static final Pattern IN = Pattern.compile("入帳|轉入|收款|已收到|退款|退貨|存入|匯入");
    private static final Pattern STRONG_OUT = Pattern.compile("消費|刷卡|扣款|付款成功|支付成功");

    // 去掉餘額、回饋、點數這類不是本次金額的片段
    private static final Pattern NOISE = Pattern.compile(
            "(可用|帳戶|錢包|卡片)?餘額[^，,。；;\\n]*|(回饋|點數|紅利|LINE ?POINTS|現金回饋|累積)[^，,。；;\\n]*|額度[^，,。；;\\n]*");

    // 點數不是金額：「獲得 1 點」「OPENPOINT 3點」（後面接數字的「14點30分」是時間，不刪）
    private static final Pattern POINTS = Pattern.compile("[0-9０-９][0-9０-９,，]*\\s*點(?![0-9０-９鐘半])");

    // 有寫「實付／實際支付」時，那才是真正付出去的錢（例如點數折抵後）。要在去掉點數、回饋片段之前找。
    private static final Pattern AMT_PAID = Pattern.compile(
            "(?:實付金額|實付|實際支付|實際付款)[:：為\\s]*(?:NT\\$|NTD|\\$|＄)?\\s*([0-9][0-9,，]*(?:\\.[0-9]{1,2})?)");

    private static final Pattern AMT_PREFIX = Pattern.compile(
            "(?:NT\\$|NTD|TWD|新臺幣|新台幣|臺幣|台幣|＄|\\$)\\s*([0-9][0-9,，]*(?:\\.[0-9]{1,2})?)");
    private static final Pattern AMT_LABEL = Pattern.compile(
            "(?:金額|消費|扣款|付款|支付|交易)[:：為\\s]*(?:NT\\$|\\$)?\\s*([0-9][0-9,，]*(?:\\.[0-9]{1,2})?)");
    private static final Pattern AMT_SUFFIX = Pattern.compile(
            "([0-9][0-9,，]*(?:\\.[0-9]{1,2})?)\\s*(?:元|塊)");

    private static final Pattern[] MERCHANT = {
            Pattern.compile("(?:商店|店家|特店|商家|收款方|商戶)(?:名稱)?[:：]\\s*([^\\s，,。；;\\n]{1,24})"),
            Pattern.compile("付款給\\s*([^\\s，,。；;\\n]{1,24})"),
            Pattern.compile("於\\s*([^\\s，,。；;\\n0-9/:]{2,24}?)\\s*(?:消費|刷卡|付款|支付|交易|扣款)"),
            Pattern.compile("在\\s*([^\\s，,。；;\\n0-9/:]{2,24}?)\\s*(?:消費|刷卡|付款|支付|交易|完成)"),
            Pattern.compile("(?:向|至)\\s*([^\\s，,。；;\\n0-9/:]{2,24}?)\\s*(?:付款|支付|消費)"),
            Pattern.compile("[(（]([^0-9)）\\s]{2,24})[)）]"),
    };

    private static final String[][] BANKS = {
            {"國泰世華|國泰|CUBE", "國泰世華"}, {"玉山", "玉山"}, {"中國信託|中信", "中國信託"}, {"台新|Richart", "台新"},
            {"富邦", "台北富邦"}, {"永豐|大戶|DAWHO", "永豐"}, {"聯邦", "聯邦"}, {"第一銀行|第一銀|一銀", "第一銀行"},
            {"華南", "華南"}, {"兆豐", "兆豐"}, {"合作金庫|合庫", "合作金庫"}, {"彰化銀行|彰銀", "彰化銀行"},
            {"土地銀行|土銀", "土地銀行"}, {"臺灣銀行|台灣銀行|臺銀|台銀", "臺灣銀行"}, {"星展|花旗", "星展"},
            {"滙豐|匯豐", "滙豐"}, {"渣打", "渣打"}, {"新光", "新光"}, {"元大", "元大"}, {"凱基", "凱基"},
            {"遠東商銀|遠銀", "遠東商銀"}, {"王道", "王道"}, {"樂天", "樂天"}, {"將來銀行", "將來"},
            {"LINE ?Bank|連線銀行", "LINE Bank"}, {"上海商銀|上海銀行", "上海商銀"}, {"安泰", "安泰"}, {"陽信", "陽信"},
            {"台中銀|臺中銀", "台中銀行"}, {"京城", "京城"}, {"高雄銀", "高雄銀行"}, {"板信", "板信"}};
    private static final String[][] PAYS = {
            {"LINE ?Pay", "LINE Pay"}, {"街口", "街口支付"}, {"全支付|PX ?Pay", "全支付"}, {"全盈", "全盈+PAY"},
            {"悠遊付", "悠遊付"}, {"icash ?Pay", "icash Pay"}, {"橘子支付|GAMA ?PAY", "橘子支付"}, {"Pi ?拍錢包", "Pi 拍錢包"},
            {"台灣Pay|臺灣Pay", "台灣Pay"}, {"Apple ?Pay", "Apple Pay"}, {"Google ?(Pay|錢包|Wallet)", "Google Pay"},
            {"Samsung ?(Pay|錢包)", "Samsung Pay"}, {"一卡通 ?Money|iPASS ?MONEY", "一卡通 MONEY"}};
    private static final Pattern[] LAST4 = {
            Pattern.compile("(?:末四碼|末4碼|後四碼|後4碼|末碼|尾數|尾號|卡末四碼)[^0-9]{0,4}([0-9]{4})"),
            Pattern.compile("[*＊xX]{2,}[- ]?([0-9]{4})(?![0-9])"),
            Pattern.compile("[0-9]{4}[- ][0-9*＊xX]{4}[- ][0-9*＊xX]{4}[- ]([0-9]{4})"),
            Pattern.compile("[(（]([0-9]{4})[)）]")};

    /** 找出文字裡的銀行名稱（找不到回傳空字串）。 */
    public static String bankOf(String t) {
        if (t == null) return "";
        for (String[] b : BANKS) if (Pattern.compile(b[0], Pattern.CASE_INSENSITIVE).matcher(t).find()) return b[1];
        return "";
    }

    private static String payOf(String t) {
        for (String[] b : PAYS) if (Pattern.compile(b[0], Pattern.CASE_INSENSITIVE).matcher(t).find()) return b[1];
        return "";
    }

    private static String last4Of(String t) {
        for (Pattern p : LAST4) {
            Matcher m = p.matcher(t);
            if (m.find()) return m.group(1);
        }
        return "";
    }

    private Parser() {}

    public static Result parse(String text) {
        if (text == null) return null;
        String t = text.replace(' ', ' ').trim();
        if (t.isEmpty() || SKIP.matcher(t).find()) return null;
        boolean out = OUT.matcher(t).find();
        boolean in = IN.matcher(t).find();
        if (!out && !in) return null;

        String clean = POINTS.matcher(NOISE.matcher(t).replaceAll(" ")).replaceAll(" ");
        double amt = firstAmount(AMT_PAID, t);
        if (amt <= 0) amt = firstAmount(AMT_PREFIX, clean);
        if (amt <= 0) amt = firstAmount(AMT_LABEL, clean);
        if (amt <= 0) amt = firstAmount(AMT_SUFFIX, clean);
        if (amt <= 0 || amt >= 10_000_000) return null;

        String type = (in && !STRONG_OUT.matcher(t).find()) ? "in" : "out";
        if (in && !out) type = "in";

        String merchant = "";
        for (Pattern p : MERCHANT) {
            Matcher m = p.matcher(clean);
            if (m.find()) {
                String s = m.group(1).replaceAll("^[「『(（\\[]+|[」』)）\\]：:]+$", "").trim();
                if (s.length() >= 1 && !s.matches(".*(您|你的|帳戶|信用卡|金融卡|本行).*")) { merchant = s; break; }
            }
        }
        if (!bankOf(merchant).isEmpty()) merchant = "";
        Result res = new Result(amt, type, merchant);
        res.bank = bankOf(t);
        res.last4 = last4Of(t);
        res.pay = payOf(t);
        return res;
    }

    private static double firstAmount(Pattern p, String s) {
        Matcher m = p.matcher(s);
        while (m.find()) {
            String num = m.group(1).replace(",", "").replace("，", "");
            try {
                double v = Double.parseDouble(num);
                if (v > 0) return v;
            } catch (NumberFormatException ignored) { }
        }
        return 0;
    }
}
