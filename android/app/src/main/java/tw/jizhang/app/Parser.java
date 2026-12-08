package tw.jizhang.app;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 從付款通知文字解析金額、收支與店家。純 Java，可在電腦上單元測試。 */
public final class Parser {

    public static final class Result {
        public final double amount;
        public final String type;      // "out"、"in"，或 "transfer"（轉帳、繳卡費，見 kind）
        public final String merchant;  // 可能是空字串
        public String bank = "";       // 例：國泰世華（轉帳時是發通知的這個帳戶的銀行）
        public String last4 = "";      // 卡號末四碼（轉帳時是發通知的這個帳戶的末四碼）
        public String pay = "";        // 行動支付名稱，例：LINE Pay
        // ── 以下只有 type 是 "transfer" 時才有 ──
        /** "cardpay"（繳信用卡費）或 "transfer"（一般轉帳、匯款）。 */
        public String kind = "";
        /** 從發通知的帳戶看："out" 轉出／扣款，"in" 轉入／收到繳款。 */
        public String dir = "";
        /** 轉出方、轉入方。不知道的欄位是空字串；name 是戶名（匯款人、收款人）。 */
        public String fromBank = "", fromLast4 = "", fromName = "";
        public String toBank = "", toLast4 = "", toName = "";
        /** 繳卡費通知寫了「本行」（信用卡和扣款帳戶是同一家銀行）。 */
        public boolean rawHome;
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
            "(?:金額|消費|扣款|付款|支付|交易|轉出|轉入|匯出|匯入|匯款|轉帳|扣繳)[:：為\\s]*(?:NT\\$|\\$)?\\s*([0-9][0-9,，]*(?:\\.[0-9]{1,2})?)");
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

    // ── 轉帳與繳卡費（第 2 階段）──────────────────────────────
    // 這些通知不是消費：自己帳戶之間的轉帳只改餘額，扣繳卡費是「銀行帳戶 → 信用卡」，卡上每筆消費早就記過了。
    // 送給網頁時 type 是 "transfer"，由網頁依照使用者建立的帳戶判斷是轉帳還是收入／支出（見交接文件）。

    /** 帳單、繳款提醒（還沒扣款）：整則不記。要同時有「帳單類字眼」和「未來式」，而且沒有「已完成」。 */
    private static final Pattern BILL_CTX = Pattern.compile("帳單|卡款|卡費|帳款|繳款|扣繳");
    private static final Pattern BILL_FUTURE = Pattern.compile("截止|應繳|最低|將於|預計|即將|請於|提醒|到期");
    private static final Pattern BILL_DONE = Pattern.compile("已扣|已繳|已入帳|已收到|成功|完成");
    /** 貸款、保費等不是信用卡，不當成繳卡費。 */
    private static final Pattern NOT_CARD = Pattern.compile("貸款|房貸|信貸|車貸|保費|學費");
    private static final String CARD_BILL = "(?:信用卡(?:款|費|帳款|帳單)|(?<!刷)卡費|(?<!刷)卡款)";
    /** 付款方（銀行帳戶）那一側：自動扣繳卡費、繳卡費成功。 */
    private static final Pattern CARD_DEBIT = Pattern.compile(
            // 金額常夾在中間（「信用卡款 NT$12,345 已於12/05扣繳成功」），所以不排除半形逗號
            CARD_BILL + "[^，。；;]{0,24}(?:扣繳|扣款|繳納|繳款|繳交|轉帳|代繳|自動扣)"
                    + "|(?:扣繳|繳納|繳交|代繳)[^，。；;]{0,12}" + CARD_BILL
                    + "|繳卡費|(?:信用卡|卡費|卡款)[^，,。；;]{0,6}繳(?:款|費)成功");
    /** 收款方（信用卡）那一側：已收到您的繳款。 */
    private static final Pattern CARD_RECV = Pattern.compile(
            "已?收到您?的?(?:信用卡)?(?:繳款|繳費|款項)|感謝您?的?繳款|繳款(?:金額)?[^，,。；;]{0,12}已?入帳");
    private static final Pattern CARD_WORD = Pattern.compile("信用卡|卡款|卡費|帳款");
    /** 一般轉帳、匯款。 */
    private static final Pattern XFER = Pattern.compile("轉出|匯出|轉入|匯入|轉帳|匯款");
    private static final Pattern XFER_OUT = Pattern.compile("轉出|匯出");
    private static final Pattern XFER_IN = Pattern.compile("轉入|匯入|入帳|存入|收到");
    /** 「轉入帳號」「轉出帳號」是欄位名稱，判斷方向前先拿掉。 */
    private static final Pattern XFER_LABEL = Pattern.compile("(?:轉入|轉出|匯入|匯出|匯款|收款|入帳|付款|來源|對方)帳[號戶]");

    /** 對方帳號：有銀行代碼的「(812)****5678」「812-****5678」。 */
    private static final Pattern CP_CODE = Pattern.compile(
            "[(（]([0-9]{3})[)）][-－\\s]?[*＊xX0-9\\-]*?([0-9]{4})(?![0-9])"
                    + "|(?<![0-9])([0-9]{3})[-－][*＊xX]{2,}[0-9*＊xX\\-]*?([0-9]{4})(?![0-9])");
    /** 對方帳號：有欄位名稱的。轉出時找「轉入帳號」，轉入時找「轉出帳號／匯款帳號」。 */
    private static final Pattern CP_LABEL_OUT = Pattern.compile(
            "(?:轉入|匯入|收款|對方|入帳)帳[號戶](?:末[四4五5]碼)?[:：\\s]*[*＊xX0-9\\-]*?([0-9]{4})(?![0-9])");
    private static final Pattern CP_LABEL_IN = Pattern.compile(
            "(?:轉出|匯出|匯款|付款|來源|對方)帳[號戶](?:末[四4五5]碼)?[:：\\s]*[*＊xX0-9\\-]*?([0-9]{4})(?![0-9])");
    /** 自己的帳戶末四碼（銀行通知通常寫「您的帳戶*1234」「帳號末四碼1234」）。 */
    private static final Pattern ACC = Pattern.compile(
            "(?:帳戶|帳號|戶頭|活存)(?:末[四4五5]碼|後[四4五5]碼|尾[數號碼])?[:：\\s]*[*＊xX\\-]*([0-9]{4,})");
    /** 信用卡末四碼。 */
    private static final Pattern CARD_L4 = Pattern.compile(
            "(?:卡號|卡片|信用卡|卡)(?:末[四4]碼|後[四4]碼|尾[數號碼])[:：\\s]*[*＊xX\\-]*([0-9]{4})(?![0-9])"
                    + "|(?:卡號|信用卡)[:：\\s]*[*＊xX\\-]+([0-9]{4})(?![0-9])");
    /** 戶名：匯款人、收款人。 */
    private static final Pattern NAME = Pattern.compile(
            "(?:匯款人|轉出人|付款人|收款人|受款人|戶名)(?:戶名|姓名)?[:：\\s]*([^\\s，,。；;:：0-9()（）*＊]{1,12})");
    private static final Pattern NEAR_CARD = Pattern.compile("^.{0,4}?(?:信用卡|卡費|卡款)");

    /** 金融機構代碼 → 銀行名稱（只列常見的；名稱和 BANKS 一致）。 */
    private static final String[][] BANK_CODES = {
            {"004", "臺灣銀行"}, {"005", "土地銀行"}, {"006", "合作金庫"}, {"007", "第一銀行"}, {"008", "華南"},
            {"009", "彰化銀行"}, {"011", "上海商銀"}, {"012", "台北富邦"}, {"013", "國泰世華"}, {"016", "高雄銀行"},
            {"017", "兆豐"}, {"048", "王道"}, {"052", "渣打"}, {"053", "台中銀行"}, {"054", "京城"},
            {"081", "滙豐"}, {"103", "新光"}, {"108", "陽信"}, {"118", "板信"}, {"700", "中華郵政"},
            {"803", "聯邦"}, {"805", "遠東商銀"}, {"806", "元大"}, {"807", "永豐"}, {"808", "玉山"},
            {"809", "凱基"}, {"810", "星展"}, {"812", "台新"}, {"816", "安泰"}, {"822", "中國信託"},
            {"823", "將來"}, {"824", "LINE Bank"}, {"826", "樂天"}};

    static String bankOfCode(String code) {
        if (code == null) return "";
        for (String[] b : BANK_CODES) if (b[0].equals(code)) return b[1];
        return "";
    }

    /** 文字裡提到銀行的位置：{開始, 結束} → 名稱，依出現順序。 */
    private static final class Mention {
        final int start, end; final String name;
        Mention(int s, int e, String n) { start = s; end = e; name = n; }
    }

    private static java.util.List<Mention> bankMentions(String t) {
        java.util.List<Mention> out = new java.util.ArrayList<>();
        for (String[] b : BANKS) {
            Matcher m = Pattern.compile(b[0], Pattern.CASE_INSENSITIVE).matcher(t);
            while (m.find()) {
                boolean overlap = false;
                for (Mention x : out) if (m.start() < x.end && x.start < m.end()) { overlap = true; break; }
                if (!overlap) out.add(new Mention(m.start(), m.end(), b[1]));
            }
        }
        out.sort((a, b) -> Integer.compare(a.start, b.start));
        return out;
    }

    /** 帳單、繳款提醒（還沒扣款）。 */
    static boolean isBillNotice(String t) {
        return BILL_CTX.matcher(t).find() && BILL_FUTURE.matcher(t).find() && !BILL_DONE.matcher(t).find();
    }

    /** 判斷是不是轉帳類：回傳 {kind, dir}；不是就回傳 null。 */
    static String[] transferKind(String t) {
        boolean notCard = NOT_CARD.matcher(t).find();
        if (!notCard) {
            // 收款方（信用卡）的說法優先：卡片公司的通知常同時寫「扣繳」和「感謝您的繳款」
            if (CARD_RECV.matcher(t).find() && (CARD_WORD.matcher(t).find() || !bankOf(t).isEmpty())) {
                return new String[]{"cardpay", "in"};
            }
            if (CARD_DEBIT.matcher(t).find()) return new String[]{"cardpay", "out"};
        }
        if (!XFER.matcher(t).find()) return null;
        String d = XFER_LABEL.matcher(t).replaceAll(" ");
        if (XFER_OUT.matcher(d).find()) return new String[]{"transfer", "out"};
        if (XFER_IN.matcher(d).find()) return new String[]{"transfer", "in"};
        if (!XFER.matcher(d).find()) return null;    // 只有「轉入帳號」這類欄位名稱
        return new String[]{"transfer", "out"};       // 「轉帳成功」「匯款交易」：發通知的是付款方
    }

    private static boolean inside(int pos, int[] range) {
        return range != null && pos >= range[0] && pos < range[1];
    }

    /** 自己的帳戶末四碼（跳過對方帳號那一段）。 */
    private static String ownAcc(String t, int[] cpRange) {
        Matcher m = ACC.matcher(t);
        while (m.find()) {
            if (inside(m.start(), cpRange)) continue;
            String d = m.group(1);
            return d.substring(d.length() - 4);
        }
        return "";
    }

    private static String cardLast4(String t) {
        Matcher m = CARD_L4.matcher(t);
        if (m.find()) return m.group(1) != null ? m.group(1) : m.group(2);
        return "";
    }

    private static Result transfer(String t, double amt, String kind, String dir) {
        Result r = new Result(amt, "transfer", "");
        r.kind = kind;
        r.dir = dir;
        r.pay = payOf(t);
        java.util.List<Mention> banks = bankMentions(t);
        boolean out = "out".equals(dir);
        if ("cardpay".equals(kind)) {
            r.rawHome = t.contains("本行");
            // 信用卡是哪家：緊接在「信用卡／卡費」前面的銀行；寫「本行」就是發通知的這家
            Mention card = null;
            for (Mention b : banks) if (NEAR_CARD.matcher(t.substring(b.end)).find()) { card = b; break; }
            String other = "";
            for (Mention b : banks) if (b != card) { other = b.name; break; }
            if (out) {
                r.fromBank = other;
                r.fromLast4 = ownAcc(t, null);
                r.toBank = card != null ? card.name : (t.contains("本行") ? other : "");
                r.toLast4 = cardLast4(t);
            } else {
                r.toBank = card != null ? card.name : other;
                r.toLast4 = cardLast4(t);
                if (r.toLast4.isEmpty()) {
                    String l = last4Of(t);
                    String acc = ownAcc(t, null);
                    if (!l.equals(acc)) r.toLast4 = l;
                }
                // 卡片公司有時會寫扣款帳戶（「已自您的帳戶*1234扣繳」）
                r.fromLast4 = ownAcc(t, null);
                if (!r.fromLast4.isEmpty() && card != null) {
                    for (Mention b : banks) if (b != card) { r.fromBank = b.name; break; }
                }
            }
        } else {
            // 一般轉帳：先找對方帳號，再找自己的帳號（跳過對方那段）
            int[] cp = null;
            String cpBank = "", cpLast4 = "";
            Matcher m = CP_CODE.matcher(t);
            if (m.find()) {
                cp = new int[]{m.start(), m.end()};
                cpBank = bankOfCode(m.group(1) != null ? m.group(1) : m.group(3));
                cpLast4 = m.group(2) != null ? m.group(2) : m.group(4);
            } else {
                m = (out ? CP_LABEL_OUT : CP_LABEL_IN).matcher(t);
                if (m.find()) {
                    cp = new int[]{m.start(), m.end()};
                    cpLast4 = m.group(1);
                }
            }
            String own = "";
            for (Mention b : banks) {
                if (inside(b.start, cp)) { if (cpBank.isEmpty()) cpBank = b.name; continue; }
                if (own.isEmpty()) own = b.name;
            }
            String ownL4 = ownAcc(t, cp);
            if (ownL4.equals(cpLast4) && cp == null) ownL4 = "";
            Matcher nm = NAME.matcher(t);
            String name = nm.find() ? nm.group(1) : "";
            if (out) {
                r.fromBank = own; r.fromLast4 = ownL4;
                r.toBank = cpBank; r.toLast4 = cpLast4; r.toName = name;
            } else {
                r.toBank = own; r.toLast4 = ownL4;
                r.fromBank = cpBank; r.fromLast4 = cpLast4; r.fromName = name;
            }
        }
        r.bank = out ? r.fromBank : r.toBank;
        r.last4 = out ? r.fromLast4 : r.toLast4;
        return r;
    }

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
        if (isBillNotice(t)) return null;
        String[] xfer = transferKind(t);
        boolean out = OUT.matcher(t).find();
        boolean in = IN.matcher(t).find();
        if (xfer == null && !out && !in) return null;

        String clean = POINTS.matcher(NOISE.matcher(t).replaceAll(" ")).replaceAll(" ");
        double amt = firstAmount(AMT_PAID, t);
        if (amt <= 0) amt = firstAmount(AMT_PREFIX, clean);
        if (amt <= 0) amt = firstAmount(AMT_LABEL, clean);
        if (amt <= 0) amt = firstAmount(AMT_SUFFIX, clean);
        if (amt <= 0 || amt >= 10_000_000) return null;
        if (xfer != null) return transfer(t, amt, xfer[0], xfer[1]);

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
