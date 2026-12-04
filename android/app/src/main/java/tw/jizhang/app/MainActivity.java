package tw.jizhang.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

public class MainActivity extends Activity {
    /** 固定的虛擬網址：網頁資料（localStorage）綁定這個來源，App 更新後不變，資料就會保留。 */
    static final String HOST = "jizhang.app.local";
    static final String HOME = "https://" + HOST + "/index.html";
    private static final int REQ_FILE = 11;

    private static volatile MainActivity active;
    /** 從通知「其他分類…」打開時，要直接開啟的那筆自動記帳編號。 */
    static volatile long openNid = 0;
    private WebView web;
    private ValueCallback<Uri[]> fileCb;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#f3f2f2"));
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        setupBars(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setTextZoom(100);
        s.setMediaPlaybackRequiresUserGesture(true);

        web.addJavascriptInterface(new Bridge(this), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (!HOST.equals(u.getHost())) return null;
                String path = assetPath(u.getPath());
                if (path == null) {
                    return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", new HashMap<>(), null);
                }
                try {
                    InputStream in = getAssets().open(path);
                    WebResourceResponse r = new WebResourceResponse(mime(path), "utf-8", in);
                    Map<String, String> h = new HashMap<>();
                    h.put("Cache-Control", "no-cache");
                    r.setResponseHeaders(h);
                    return r;
                } catch (IOException e) {
                    return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", new HashMap<>(), null);
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (HOST.equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                try {
                    startActivityForResult(Intent.createChooser(i, "選擇備份檔"), REQ_FILE);
                } catch (Exception e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }
        });

        takeOpenNid(getIntent());
        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl(HOME);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    /** 狀態列／導覽列／鍵盤留白，讓網頁不會被蓋住（Android 15 預設全螢幕）。 */
    private void setupBars(View root) {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(light, light);
            }
            root.setOnApplyWindowInsetsListener((v, ins) -> {
                Insets b = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
                v.setPadding(b.left, b.top, b.right, b.bottom);
                return WindowInsets.CONSUMED;
            });
        } else {
            getWindow().setStatusBarColor(Color.parseColor("#f3f2f2"));
            getWindow().setNavigationBarColor(Color.parseColor("#f3f2f2"));
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
    }

    /**
     * 網址路徑 → APK 裡的 assets 路徑（www/...），支援子資料夾（例如 www/img/pets/live/fox1.webp）。
     * 只能讀 www 底下：含 ".."、"."、反斜線或控制字元的路徑一律回傳 null（404）。
     * Uri.getPath() 已經把 %2e%2e 之類的編碼解開，所以這裡檢查的是解碼後的路徑。
     */
    static String assetPath(String path) {
        if (path == null || path.isEmpty() || path.equals("/")) return "www/index.html";
        StringBuilder out = new StringBuilder("www");
        for (String seg : path.split("/")) {
            if (seg.isEmpty()) continue;                      // 開頭的 / 或連續的 //
            if (seg.equals("..") || seg.equals(".")) return null;
            for (int i = 0; i < seg.length(); i++) {
                char ch = seg.charAt(i);
                if (ch == '\\' || ch < 0x20 || ch == 0x7f) return null;
            }
            out.append('/').append(seg);
        }
        return out.length() == 3 ? "www/index.html" : out.toString();
    }

    static String mime(String path) {
        String p = path.toLowerCase(java.util.Locale.ROOT);
        if (p.endsWith(".html") || p.endsWith(".htm")) return "text/html";
        if (p.endsWith(".js") || p.endsWith(".mjs")) return "application/javascript";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".json")) return "application/json";
        if (p.endsWith(".webmanifest")) return "application/manifest+json";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".webp")) return "image/webp";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".gif")) return "image/gif";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".avif")) return "image/avif";
        if (p.endsWith(".ico")) return "image/x-icon";
        if (p.endsWith(".woff2")) return "font/woff2";
        if (p.endsWith(".woff")) return "font/woff";
        if (p.endsWith(".ttf")) return "font/ttf";
        if (p.endsWith(".otf")) return "font/otf";
        if (p.endsWith(".mp3")) return "audio/mpeg";
        if (p.endsWith(".ogg")) return "audio/ogg";
        if (p.endsWith(".wav")) return "audio/wav";
        if (p.endsWith(".mp4")) return "video/mp4";
        if (p.endsWith(".webm")) return "video/webm";
        if (p.endsWith(".wasm")) return "application/wasm";
        if (p.endsWith(".txt")) return "text/plain";
        if (p.endsWith(".csv")) return "text/csv";
        return "application/octet-stream";
    }

    private static void takeOpenNid(Intent i) {
        if (i != null && i.hasExtra("openNid")) openNid = i.getLongExtra("openNid", 0);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        takeOpenNid(intent);
    }

    /** 有新的自動記帳時，從背景服務叫網頁來拿。 */
    static void ping() {
        MainActivity m = active;
        if (m != null) m.runOnUiThread(m::pull);
    }

    /** 給 Bridge 用（例如振動回饋）；Activity 銷毀後是 null。只能在 UI 執行緒使用。 */
    WebView webView() {
        return web;
    }

    private void pull() {
        if (web != null) web.evaluateJavascript("window.__onNative&&window.__onNative()", null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        active = this;
        pull();
        StepTracker.start(this);
        UpdateChecker.check(this, false);
    }

    /** 計步器有新數字時，叫網頁把步數加到孵化中的蛋。 */
    static void stepPing() {
        MainActivity m = active;
        if (m != null && m.web != null) m.runOnUiThread(() -> m.web.evaluateJavascript("window.__onSteps&&window.__onSteps()", null));
    }

    void askStepPermission() {
        requestPermissions(new String[]{Manifest.permission.ACTIVITY_RECOGNITION}, 7);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == 7) {
            StepTracker.start(this);
            if (web != null) web.evaluateJavascript("window.__onSteps&&window.__onSteps();window.__onNative&&window.__onNative()", null);
        }
    }

    @Override
    protected void onPause() {
        active = null;
        StepTracker.stop(this);
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (web != null) web.saveState(out);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_FILE && fileCb != null) {
            Uri[] r = null;
            if (res == RESULT_OK && data != null && data.getData() != null) r = new Uri[]{data.getData()};
            fileCb.onReceiveValue(r);
            fileCb = null;
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (web == null) { super.onBackPressed(); return; }
        web.evaluateJavascript("window.__back?window.__back():false", v -> {
            if (!"true".equals(v)) moveTaskToBack(true);
        });
    }

    @Override
    protected void onDestroy() {
        if (active == this) active = null;
        if (web != null) {
            web.removeJavascriptInterface("Android");
            web.destroy();
            web = null; // 還在排隊的 UI 工作（例如振動回饋）不會碰到已銷毀的 WebView
        }
        super.onDestroy();
    }
}
