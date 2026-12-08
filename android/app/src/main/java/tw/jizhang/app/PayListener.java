package tw.jizhang.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import org.json.JSONObject;

import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.List;

/** 監聽付款通知，解析後放進 AutoStore，並跳一則「已自動記帳」通知。 */
public class PayListener extends NotificationListenerService {
    static final String CHANNEL = "auto";

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            handle(sbn);
        } catch (Throwable ignored) {
            // 任何一則通知格式異常都不能讓服務掛掉
        }
        releaseHeld();
        // 店名補給已記進 App 的那一筆時，叫網頁來拿（pullPatches）
        if (AutoStore.takePatchSignal()) MainActivity.ping();
    }

    // ---------- 暫緩的次要來源通知（會員集點 App）：5 分鐘後沒有主要來源就記一筆「待確認」 ----------
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable releaser = this::releaseHeld;

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        releaseHeld();
    }

    @Override
    public void onListenerDisconnected() {
        handler.removeCallbacks(releaser);
        super.onListenerDisconnected();
    }

    /** 放出到期的暫緩通知並跳通知；還有沒到期的就排下一次。服務被系統關掉時，網頁取資料時也會放出。 */
    private void releaseHeld() {
        try {
            List<JSONObject> rel = AutoStore.releaseHeld(this);
            for (JSONObject o : rel) {
                Parser.Result r = new Parser.Result(o.optDouble("amt", 0), o.optString("type", "out"),
                        o.optString("merchant", ""));
                notifyRecorded(o.optString("label", o.optString("pkg", "")), r, o.optLong("nid"));
            }
            if (!rel.isEmpty() || AutoStore.takePatchSignal()) MainActivity.ping();
            handler.removeCallbacks(releaser);
            long next = AutoStore.nextRelease(this);
            if (next > 0) handler.postDelayed(releaser, Math.max(1_000L, next - System.currentTimeMillis() + 1_000L));
        } catch (Throwable ignored) { }
    }

    private void handle(StatusBarNotification sbn) {
        String pkg = sbn.getPackageName();
        if (pkg == null || pkg.equals(getPackageName())) return;
        Notification n = sbn.getNotification();
        if (n == null) return;
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        Bundle ex = n.extras;
        if (ex == null) return;

        String title = str(ex.getCharSequence(Notification.EXTRA_TITLE));
        String sub = str(ex.getCharSequence(Notification.EXTRA_SUB_TEXT));
        String label = null;

        // 簡訊 App 常把同一寄件人的多封簡訊合併成一則 MessagingStyle 通知並持續更新；
        // 連續收到時系統還可能合併更新，只送出最後一次。所以要逐則讀 EXTRA_MESSAGES，
        // 用每則訊息自己的時間戳判斷是不是新簡訊。
        List<Msg> msgs = messages(ex);
        if (!msgs.isEmpty()) {
            CharSequence conv = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
            String head = conv != null && conv.length() > 0 ? conv.toString() : title;
            for (Msg m : msgs) {
                String text = (head + " " + m.text).replaceAll("\\s+", " ").trim();
                Parser.Result r = Parser.parse(text);
                if (r == null) continue;
                if (label == null) label = appLabel(pkg);
                long at = m.time > 0 ? m.time : sbn.getPostTime();
                long nid = AutoStore.onDetected(this, pkg, label, text, r, sbn.getKey(), at,
                        m.text, m.time, true);
                if (nid > 0) { notifyRecorded(label, r, nid); MainActivity.ping(); }
            }
            return;
        }

        CharSequence big = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
        String body = str(big != null ? big : ex.getCharSequence(Notification.EXTRA_TEXT));
        String text = (title + " " + body + " " + sub).replaceAll("\\s+", " ").trim();
        if (text.isEmpty()) return;

        Parser.Result r = Parser.parse(text);
        if (r == null) return;

        label = appLabel(pkg);
        // 用 Notification.when 區分「同一則通知更新」和「同一個通知 id 送出新的一筆」
        long nid = AutoStore.onDetected(this, pkg, label, text, r, sbn.getKey(), sbn.getPostTime(),
                body.isEmpty() ? text : body, n.when, false);
        if (nid > 0) {
            notifyRecorded(label, r, nid);
            MainActivity.ping();
        }
    }

    private static final class Msg {
        final String text;
        final long time;
        Msg(String text, long time) { this.text = text; this.time = time; }
    }

    /** 讀 MessagingStyle 的訊息（依時間先後）；不是 MessagingStyle 就回傳空清單。 */
    private static List<Msg> messages(Bundle ex) {
        List<Msg> out = new ArrayList<>();
        Parcelable[] arr;
        try {
            arr = ex.getParcelableArray(Notification.EXTRA_MESSAGES);
        } catch (Throwable e) {
            return out;
        }
        if (arr == null) return out;
        for (Parcelable pa : arr) {
            if (!(pa instanceof Bundle)) continue;
            Bundle b = (Bundle) pa;
            CharSequence t = b.getCharSequence("text");
            if (t == null || t.length() == 0) continue;
            out.add(new Msg(t.toString(), b.getLong("time", 0)));
        }
        return out;
    }

    private static String str(CharSequence cs) {
        return cs == null ? "" : cs.toString();
    }

    private String appLabel(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence l = pm.getApplicationLabel(ai);
            if (l != null && l.length() > 0) return l.toString();
        } catch (Exception ignored) { }
        return pkg;
    }

    /** 通知上的一鍵分類按鈕（Android 最多顯示 3 個）。 */
    static final String[] QUICK = {"飲食", "交通"};

    private void notifyRecorded(String label, Parser.Result r, long nid) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        ensureChannel(nm);
        Intent i = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        int notifId = (int) (nid & 0x7fffffff);
        String amt = new DecimalFormat("#,##0.##").format(r.amount);
        String what = r.merchant.isEmpty() ? label : r.merchant;
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle((AutoStore.isFlagged(nid) ? "待確認 · " : "") + title(r) + amt)
                .setContentText(AutoStore.isFlagged(nid)
                        ? what + " · 可能和另一筆重複，請到明細確認"
                        : "transfer".equals(r.type) ? what + " · 點一下到 App 查看"
                        : what + " · 下面按一下就能分類")
                .setContentIntent(pi)
                .setAutoCancel(true);
        if ("out".equals(r.type)) {   // 收入、轉帳不需要分類按鈕
            Icon ic = Icon.createWithResource(this, R.drawable.ic_stat);
            int k = 0;
            for (String cat : QUICK) {
                Intent ci = new Intent(this, CatAction.class)
                        .putExtra("nid", nid).putExtra("cat", cat).putExtra("notif", notifId);
                PendingIntent cp = PendingIntent.getBroadcast(this, notifId * 4 + (k++), ci,
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                b.addAction(new Notification.Action.Builder(ic, cat, cp).build());
            }
            Intent oi = new Intent(this, MainActivity.class)
                    .putExtra("openNid", nid)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent op = PendingIntent.getActivity(this, notifId * 4 + 3, oi,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.addAction(new Notification.Action.Builder(ic, "其他分類…", op).build());
        }
        nm.notify(notifId, b.build());
    }

    /** 通知標題（金額前面那段）。 */
    static String title(Parser.Result r) {
        if ("transfer".equals(r.type)) {
            if ("cardpay".equals(r.kind)) return "out".equals(r.dir) ? "自動記帳 · 繳卡費 $" : "自動記帳 · 卡費已入帳 $";
            return "out".equals(r.dir) ? "自動記帳 · 轉出 $" : "自動記帳 · 轉入 $";
        }
        return "in".equals(r.type) ? "自動記帳 +$" : "自動記帳 −$";
    }

    static void ensureChannel(NotificationManager nm) {
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "自動記帳", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("偵測到付款並自動記帳時通知你");
            nm.createNotificationChannel(ch);
        }
    }
}
