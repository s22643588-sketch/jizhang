package tw.jizhang.app;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 自動記帳通知上的「飲食／交通」按鈕：直接改分類，不用打開 App。 */
public class CatAction extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        long nid = i.getLongExtra("nid", 0);
        String cat = i.getStringExtra("cat");
        int notif = i.getIntExtra("notif", 0);
        if (nid <= 0 || cat == null) return;
        AutoStore.setCat(c, nid, cat);
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            PayListener.ensureChannel(nm);
            Notification n = new Notification.Builder(c, PayListener.CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("已分類為「" + cat + "」✓")
                    .setTimeoutAfter(4000)
                    .setAutoCancel(true)
                    .build();
            nm.notify(notif, n);
        }
        MainActivity.ping();
    }
}
