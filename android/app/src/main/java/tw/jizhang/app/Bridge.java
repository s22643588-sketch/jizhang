package tw.jizhang.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** 網頁（window.Android）可以呼叫的原生功能。 */
public class Bridge {
    private final MainActivity a;

    Bridge(MainActivity a) { this.a = a; }

    // ---------- 資料鏡像：每次存檔都寫一份到 App 私有檔案，localStorage 遺失時可還原 ----------
    private File dataFile() { return new File(a.getFilesDir(), "data.json"); }

    @JavascriptInterface
    public synchronized String loadData() {
        File f = dataFile();
        if (!f.exists()) return null;
        try (InputStream in = new FileInputStream(f)) {
            return new String(readAll(in), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    @JavascriptInterface
    public synchronized boolean saveData(String json) {
        if (json == null || json.isEmpty()) return false;
        File tmp = new File(a.getFilesDir(), "data.json.tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException e) {
            return false;
        }
        File f = dataFile();
        // 保留上一版，萬一寫壞還有一份
        if (f.exists()) {
            File bak = new File(a.getFilesDir(), "data.prev.json");
            bak.delete();
            f.renameTo(bak);
        }
        return tmp.renameTo(f);
    }

    // ---------- 自動記帳 ----------
    @JavascriptInterface
    public String pullPending() { return AutoStore.drain(a); }

    @JavascriptInterface
    public String getSources() { return AutoStore.sources(a); }

    @JavascriptInterface
    public void setSourceEnabled(String pkg, boolean on) { AutoStore.setEnabled(a, pkg, on); }

    @JavascriptInterface
    public boolean hasNotifAccess() {
        String flat = Settings.Secure.getString(a.getContentResolver(), "enabled_notification_listeners");
        return flat != null && flat.contains(a.getPackageName());
    }

    @JavascriptInterface
    public void openNotifSettings() {
        a.runOnUiThread(() -> safeStart(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
    }

    @JavascriptInterface
    public void openAppInfo() {
        a.runOnUiThread(() -> safeStart(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + a.getPackageName()))));
    }

    @JavascriptInterface
    public void openBatterySettings() {
        a.runOnUiThread(() -> {
            if (!safeStart(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) {
                safeStart(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + a.getPackageName())));
            }
        });
    }

    // ---------- 更新 ----------
    @JavascriptInterface
    public String version() {
        try {
            PackageInfo pi = a.getPackageManager().getPackageInfo(a.getPackageName(), 0);
            return pi.versionName;
        } catch (Exception e) {
            return "";
        }
    }

    @JavascriptInterface
    public void checkUpdate() { UpdateChecker.check(a, true); }

    // ---------- 計步（孵蛋用） ----------
    @JavascriptInterface
    public String stepStatus() { return StepTracker.status(a); }

    @JavascriptInterface
    public String getSteps() { return String.valueOf(StepTracker.total(a)); }

    @JavascriptInterface
    public void requestStepPermission() { a.runOnUiThread(a::askStepPermission); }

    /** 通知上按了分類、但那筆已經記進 App 的：{nid: 類別} */
    @JavascriptInterface
    public String pullOverrides() { return AutoStore.drainOverrides(a); }

    /**
     * 已經記進 App 的自動記帳要補的資料：{"<nid>": {"merchant": "7-ELEVEN"}}（取一次就清掉）。
     * 目前只有店名：次要來源（OPENPOINT 等）晚到時補給主要那一筆，網頁只在那筆沒有店名時才套用。
     */
    @JavascriptInterface
    public String pullPatches() { return AutoStore.drainPatches(a); }

    /** 從通知「其他分類…」打開時要編輯的那筆（取一次就清掉）。 */
    @JavascriptInterface
    public String takeOpenNid() {
        long n = MainActivity.openNid;
        MainActivity.openNid = 0;
        return n > 0 ? String.valueOf(n) : "";
    }

    // ---------- 振動回饋 ----------
    /**
     * 按鈕觸感回饋。kind：tap（數字鍵、分類、一般按鈕）、confirm（儲存成功）、warn（刪除確認、輸入錯誤）；
     * 其他值一律當 tap。用 View.performHapticFeedback()，不需要 VIBRATE 權限，並遵守系統的「觸控振動」開關。
     * 這裡在 JavaBridge 執行緒，只丟一個 Runnable 到 UI 執行緒就返回，不會卡住網頁。
     */
    @JavascriptInterface
    public void haptic(String kind) {
        final int fx = hapticConstant(kind);
        try {
            a.runOnUiThread(() -> {
                try {
                    WebView w = a.webView();
                    if (w != null) w.performHapticFeedback(fx);
                } catch (Throwable ignored) { }
            });
        } catch (Throwable ignored) { }
    }

    static int hapticConstant(String kind) {
        boolean r = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R; // API 30
        if ("confirm".equals(kind)) {
            return r ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.VIRTUAL_KEY;
        }
        if ("warn".equals(kind)) {
            return r ? HapticFeedbackConstants.REJECT : HapticFeedbackConstants.LONG_PRESS;
        }
        return HapticFeedbackConstants.KEYBOARD_TAP;
    }

    // ---------- 匯出檔案到「下載」資料夾 ----------
    @JavascriptInterface
    public boolean saveFile(String name, String content, String mime) {
        try {
            ContentResolver cr = a.getContentResolver();
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime == null ? "application/octet-stream" : mime.split(";")[0]);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) return false;
            try (OutputStream out = cr.openOutputStream(uri)) {
                if (out == null) return false;
                out.write(content.getBytes(StandardCharsets.UTF_8));
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean safeStart(Intent i) {
        try {
            a.startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }
}
