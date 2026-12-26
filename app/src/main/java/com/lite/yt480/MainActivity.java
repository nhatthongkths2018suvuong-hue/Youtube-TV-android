package com.lite.yt480;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.webkit.WebBackForwardList;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.ListView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Toàn bộ giao diện (thanh tìm kiếm, bàn phím, danh sách video) nằm trong trang web,
 * do inject.js dựng và điều khiển bằng remote. Phần native chỉ lo: WebView, phím bấm,
 * menu Cài đặt, cookie giao diện tối.
 */
public class MainActivity extends Activity {

    // Đặt false nếu không muốn app tự dọn các tiến trình nền của ứng dụng khác khi mở
    private static final boolean CLEAN_BACKGROUND = true;

    private static final String HOME = "https://m.youtube.com/";
    private static final String[] ALLOWED = {
            "youtube.com", "youtu.be", "google.com", "gstatic.com",
            "googlevideo.com", "ytimg.com", "googleusercontent.com", "ggpht.com"
    };

    // Chất lượng: tên hiển thị và tên nội bộ của YouTube (mặc định 1080p)
    private static final String[] Q_NAMES = {"360p", "480p", "720p", "1080p"};
    private static final String[] Q_VALS = {"medium", "large", "hd720", "hd1080"};
    private static final int DEFAULT_Q = 3;
    // Cỡ chữ của trang (%)
    private static final int[] ZOOMS = {100, 125, 150, 175, 200};

    // Chế độ điều khiển: 0 = tự nhận diện, 1 = cảm ứng (điện thoại), 2 = remote (TV)
    private static final String[] MODE_NAMES = {"Tự động", "Cảm ứng", "Remote (TV)"};

    private SharedPreferences prefs;
    private FrameLayout root;
    private WebView web;
    private TvSimple simple; // chỉ dùng cho Android 4.4
    private View customView;
    private WebChromeClient.CustomViewCallback customCallback;
    private AlertDialog settings;
    private String injectJs = "";
    // true khi người dùng đang gõ chữ trong một ô nhập thật của trang (khi đó không chiếm phím mũi tên/OK)
    private volatile boolean webTyping = false;
    private final Handler ui = new Handler();
    private long lastExitBack = 0;
    private WifiManager.WifiLock wifiLock;
    private int retries = 0;

    /** Cầu nối để JavaScript trong trang gọi về app. Chỉ có 2 hàm, không làm gì nguy hiểm. */
    private class Bridge {
        @JavascriptInterface
        public void openSettings() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    showSettings();
                }
            });
        }

        @JavascriptInterface
        public void openSearch() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    showNativeSearch();
                }
            });
        }

        @JavascriptInterface
        public void typing(boolean t) {
            webTyping = t;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("yt480", MODE_PRIVATE);
        injectJs = readAsset("inject.js");

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        if (Build.VERSION.SDK_INT < 21) setupSimple();

        enterImmersive();
        try {
            // Luồng giao diện được ưu tiên hơn các tiến trình nền: cuộn/điều hướng mượt hơn trên box yếu
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
        } catch (Exception ignored) {
        }
        setupWebView();
        applyZoom();
        forceDarkCookie();
        // Chỉ dọn nền trên TV box; không đụng tới các app đang chạy ngầm trên điện thoại
        if (CLEAN_BACKGROUND && !touchMode()) cleanBackground();
        web.loadUrl(HOME);
        web.requestFocus();
    }

    private void setupSimple() {
        simple = new TvSimple(this, root, web, readAsset("light.js"), qIdx() == 0 ? "medium" : "large");
        simple.addButton("Tìm kiếm", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showNativeSearch();
            }
        });
        simple.addButton("Trang chủ", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                web.loadUrl(HOME);
            }
        });
        simple.addButton("Cài đặt", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSettings();
            }
        });
    }

    // ---------- Giao diện tối ----------

    /** Đặt cookie PREF của YouTube để luôn dùng giao diện tối (f6=400). */
    private void forceDarkCookie() {
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            String all = cm.getCookie("https://m.youtube.com");
            String pref = "";
            if (all != null) {
                for (String part : all.split(";")) {
                    part = part.trim();
                    if (part.startsWith("PREF=")) pref = part.substring(5);
                }
            }
            StringBuilder sb = new StringBuilder();
            boolean found = false;
            if (pref.length() > 0) {
                for (String kv : pref.split("&")) {
                    if (kv.length() == 0) continue;
                    if (sb.length() > 0) sb.append('&');
                    if (kv.startsWith("f6=")) {
                        sb.append("f6=400");
                        found = true;
                    } else {
                        sb.append(kv);
                    }
                }
            }
            if (!found) {
                if (sb.length() > 0) sb.append('&');
                sb.append("f6=400");
            }
            cm.setCookie("https://www.youtube.com",
                    "PREF=" + sb + "; Domain=.youtube.com; Path=/; Max-Age=31536000; Secure");
            if (Build.VERSION.SDK_INT >= 21) cm.flush();
        } catch (Exception ignored) {
        }
    }

    // ---------- Cài đặt ----------

    private int qIdx() {
        int def = Build.VERSION.SDK_INT < 21 ? 1 : DEFAULT_Q; // Android 4.4 mặc định 480p
        int i = prefs.getInt("q", def);
        return (i < 0 || i >= Q_VALS.length) ? def : i;
    }

    private int zIdx() {
        int i = prefs.getInt("z", 0);
        return (i < 0 || i >= ZOOMS.length) ? 0 : i;
    }

    /** Máy yếu (RAM thấp / ít nhân) thì bật chế độ nhẹ mặc định; người dùng vẫn đổi được trong Cài đặt. */
    private boolean liteDefault() {
        if (Build.VERSION.SDK_INT < 21) return true; // Android 4.4: WebView cũ, luôn bật chế độ nhẹ
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                if (Build.VERSION.SDK_INT >= 19 && am.isLowRamDevice()) return true;
                if (am.getMemoryClass() <= 96) return true;
            }
        } catch (Exception ignored) {
        }
        return Runtime.getRuntime().availableProcessors() <= 2;
    }

    private int inputMode() {
        int m = prefs.getInt("mode", 0);
        return (m < 0 || m > 2) ? 0 : m;
    }

    /** TV box / thiết bị dùng remote: giao diện TV, nhận phím mũi tên. */
    private boolean isTvDevice() {
        try {
            if ((getResources().getConfiguration().uiMode & Configuration.UI_MODE_TYPE_MASK)
                    == Configuration.UI_MODE_TYPE_TELEVISION) return true;
            PackageManager pm = getPackageManager();
            // Đã từng nhận phím mũi tên của remote
            if (prefs.getBoolean("dpadSeen", false)) return true;
            if (pm.hasSystemFeature("android.software.leanback")) return true;
            // Nhiều box cũ khai báo giả là có cảm ứng: không có sóng di động lẫn cảm biến xoay thì coi là box
            if (!pm.hasSystemFeature("android.hardware.telephony")
                    && !pm.hasSystemFeature("android.hardware.sensor.accelerometer")) return true;
            if (!pm.hasSystemFeature("android.hardware.touchscreen")) return true;
            // Box có remote thường khai báo điều khiển bằng D-pad; điện thoại thì không
            return getResources().getConfiguration().navigation == Configuration.NAVIGATION_DPAD;
        } catch (Exception e) {
            return true;
        }
    }

    private boolean touchMode() {
        int m = inputMode();
        if (m == 1) return true;
        if (m == 2) return false;
        return !isTvDevice();
    }

    private String cfgJs() {
        return "window.__YT480_CFG={q:'" + Q_VALS[qIdx()] + "'"
                + ",shorts:" + prefs.getBoolean("shorts", true)
                + ",home:" + prefs.getBoolean("home", false)
                + ",autoNext:" + prefs.getBoolean("autonext", false)
                + ",ads:" + prefs.getBoolean("ads", true)
                + ",touch:" + touchMode()
                + ",lite:" + prefs.getBoolean("lite", liteDefault())
                + "};";
    }

    private void pushCfg() {
        web.evaluateJavascript(cfgJs()
                + "window.__yt480api&&window.__yt480api.setCfg(window.__YT480_CFG);", null);
    }

    private void applyZoom() {
        web.getSettings().setTextZoom(ZOOMS[zIdx()]);
    }

    private String onOff(String key, boolean def) {
        return prefs.getBoolean(key, def) ? "Bật" : "Tắt";
    }

    private ArrayList<String> labels() {
        ArrayList<String> l = new ArrayList<String>();
        l.add("Tìm kiếm (bàn phím hệ thống)");
        l.add("Chất lượng video: " + Q_NAMES[qIdx()]);
        l.add("Chặn quảng cáo: " + onOff("ads", true));
        l.add("Ẩn Shorts: " + onOff("shorts", true));
        l.add("Ẩn video đề xuất ở trang chủ: " + onOff("home", false));
        l.add("Tự phát video kế tiếp: " + onOff("autonext", false));
        l.add("Cỡ chữ: " + ZOOMS[zIdx()] + "%");
        l.add("Chế độ nhẹ (máy yếu): " + onOff("lite", liteDefault()));
        l.add("Chế độ điều khiển: " + MODE_NAMES[inputMode()]
                + (inputMode() == 0 ? (touchMode() ? " (cảm ứng)" : " (TV)") : ""));
        l.add("Tải lại trang");
        l.add("Thoát ứng dụng");
        return l;
    }

    private void toggle(String key, boolean def) {
        prefs.edit().putBoolean(key, !prefs.getBoolean(key, def)).apply();
    }

    private void onSettingClick(int pos) {
        switch (pos) {
            case 0:
                if (settings != null) settings.dismiss();
                showNativeSearch();
                return;
            case 1:
                prefs.edit().putInt("q", (qIdx() + 1) % Q_VALS.length).apply();
                break;
            case 2:
                toggle("ads", true);
                break;
            case 3:
                toggle("shorts", true);
                break;
            case 4:
                toggle("home", false);
                break;
            case 5:
                toggle("autonext", false);
                break;
            case 6:
                prefs.edit().putInt("z", (zIdx() + 1) % ZOOMS.length).apply();
                applyZoom();
                break;
            case 7:
                // Chế độ nhẹ: giới hạn 30 khung hình/giây, 720p, bớt việc nền. Cần tải lại trang để áp dụng cho video
                toggle("lite", liteDefault());
                pushCfg();
                web.reload();
                return;
            case 8:
                // Đổi chế độ điều khiển: tải lại trang để giao diện áp dụng đúng
                prefs.edit().putInt("mode", (inputMode() + 1) % MODE_NAMES.length).apply();
                web.reload();
                return;
            case 9:
                // Một số thay đổi (chặn quảng cáo) có hiệu lực đầy đủ sau khi tải lại trang
                pushCfg();
                web.reload();
                if (settings != null) settings.dismiss();
                return;
            case 10:
                finish();
                return;
            default:
                return;
        }
        pushCfg();
    }

    // ---------- Tìm kiếm dự phòng (bàn phím hệ thống / bàn phím Bluetooth / giọng nói) ----------

    private void showNativeSearch() {
        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setHint("Nhập từ khóa tìm kiếm");
        et.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        AlertDialog.Builder b = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK);
        b.setTitle("Tìm kiếm");
        b.setView(et);
        b.setPositiveButton("Tìm", null);
        b.setNegativeButton("Hủy", null);
        final AlertDialog d = b.create();
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface x) {
                web.requestFocus();
            }
        });
        d.show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runSearch(et.getText().toString(), d);
            }
        });
        et.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent ev) {
                runSearch(v.getText().toString(), d);
                return true;
            }
        });
        et.requestFocus();
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT);
        } catch (Exception ignored) {
        }
    }

    private void runSearch(String text, AlertDialog d) {
        String q = text == null ? "" : text.trim();
        if (q.length() == 0) return;
        d.dismiss();
        web.loadUrl(HOME + "results?search_query=" + Uri.encode(q));
    }

    /** Mở bàn phím ảo trong trang; nếu trang chưa sẵn sàng (hoặc đang xem video) thì mở hộp tìm kiếm dự phòng. */
    private void openSearch() {
        web.evaluateJavascript("window.__yt480api&&window.__yt480api.openSearch?window.__yt480api.openSearch():false",
                new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String v) {
                        if (!"true".equals(v)) showNativeSearch();
                    }
                });
    }

    private void showSettings() {
        if (settings != null && settings.isShowing()) return;
        final ListView lv = new ListView(this);
        final ArrayAdapter<String> ad = new ArrayAdapter<String>(
                this, android.R.layout.simple_list_item_1, labels());
        lv.setAdapter(ad);
        lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                onSettingClick(pos);
                ad.clear();
                ad.addAll(labels());
                lv.setSelection(pos);
            }
        });
        AlertDialog.Builder b = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK);
        b.setTitle("Cài đặt - bản 4.0" + (simple == null ? "" : " (Android 4.4: " + simple.status + ")"));
        b.setView(lv);
        b.setPositiveButton("Đóng", null);
        settings = b.create();
        settings.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                web.requestFocus();
            }
        });
        settings.show();
        lv.requestFocus();
    }

    // ---------- Phím remote ----------

    private String dpadName(int k) {
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_UP:
                return "up";
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return "down";
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return "left";
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return "right";
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                return "ok";
            default:
                return null;
        }
    }

    private String mediaKeyName(int k) {
        switch (k) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                return "playpause";
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                return "play";
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                return "pause";
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                return "ff";
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                return "rw";
            default:
                return null;
        }
    }

    private void sendKey(String name, int repeat) {
        web.evaluateJavascript("window.__yt480api&&window.__yt480api.key('"
                + name + "'," + repeat + ")", null);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;

        // Nút MENU trên remote: mở cài đặt
        if (k == KeyEvent.KEYCODE_MENU) {
            if (down && e.getRepeatCount() == 0) showSettings();
            return true;
        }
        // Nút SEARCH / micro trên remote
        if (k == KeyEvent.KEYCODE_SEARCH) {
            if (down && e.getRepeatCount() == 0) openSearch();
            return true;
        }
        if (customView != null) return super.dispatchKeyEvent(e);
        if (simple != null) return simple.key(e) || super.dispatchKeyEvent(e);

        // Chế độ tự động đang đoán là cảm ứng mà lại có phím remote -> đây là TV box, chuyển chế độ và tải lại
        if (down && !webTyping && k >= KeyEvent.KEYCODE_DPAD_UP && k <= KeyEvent.KEYCODE_DPAD_CENTER
                && inputMode() == 0 && touchMode()) {
            prefs.edit().putBoolean("dpadSeen", true).apply();
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            pushCfg();
            web.reload();
            return true;
        }

        // Phím media của remote
        String m = mediaKeyName(k);
        if (m != null) {
            if (down) sendKey(m, e.getRepeatCount());
            return true;
        }

        // Mũi tên/OK: chuyển cho trang xử lý (chọn video, bàn phím ảo, tua...)
        if (!webTyping) {
            String n = dpadName(k);
            if (n != null) {
                if (down) sendKey(n, e.getRepeatCount());
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    // ---------- Dọn nền ----------

    /**
     * Giải phóng RAM: yêu cầu hệ thống tắt tiến trình nền của các ứng dụng cài thêm.
     * Bỏ qua: chính app này, ứng dụng hệ thống, bàn phím đang dùng và màn hình chính.
     * Android có thể tự khởi động lại một số app, nên hiệu quả mang tính tạm thời.
     */
    private void cleanBackground() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
                    PackageManager pm = getPackageManager();
                    String self = getPackageName();

                    String ime = "";
                    try {
                        String cur = Settings.Secure.getString(getContentResolver(),
                                Settings.Secure.DEFAULT_INPUT_METHOD);
                        if (cur != null) ime = cur.split("/")[0];
                    } catch (Exception ignored) {
                    }

                    String launcher = "";
                    try {
                        Intent h = new Intent(Intent.ACTION_MAIN);
                        h.addCategory(Intent.CATEGORY_HOME);
                        ResolveInfo ri = pm.resolveActivity(h, PackageManager.MATCH_DEFAULT_ONLY);
                        if (ri != null && ri.activityInfo != null) launcher = ri.activityInfo.packageName;
                    } catch (Exception ignored) {
                    }

                    List<ApplicationInfo> apps = pm.getInstalledApplications(0);
                    for (ApplicationInfo a : apps) {
                        if ((a.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
                        String p = a.packageName;
                        if (p.equals(self) || p.equals(ime) || p.equals(launcher)) continue;
                        am.killBackgroundProcesses(p);
                    }
                } catch (Exception ignored) {
                }
            }
        }).start();
    }

    // ---------- WebView ----------

    private void setupWebView() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setSaveFormData(false);
        s.setGeolocationEnabled(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.addJavascriptInterface(new Bridge(), "YT480");
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0
                && Build.VERSION.SDK_INT >= 19) {
            WebView.setWebContentsDebuggingEnabled(true); // chrome://inspect để xem lỗi trang
        }

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= 21) cm.setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return !allowed(url); // chặn chuyển sang trang/ứng dụng ngoài
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                webTyping = false; // trang mới: ô nhập cũ không còn
                super.onPageStarted(view, url, favicon);
                inject();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                // Android 6+: chỉ xử lý lỗi của trang chính (mất mạng...)
                if (Build.VERSION.SDK_INT >= 23 && req != null && req.isForMainFrame()) scheduleRetry();
            }

            @Override
            @SuppressWarnings("deprecation")
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                // Android 4.4 - 5.1: chữ ký cũ
                if (Build.VERSION.SDK_INT < 23 && failingUrl != null && failingUrl.equals(view.getUrl())) {
                    scheduleRetry();
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // WebView bị hệ thống thu hồi (thiếu RAM): dựng lại màn hình thay vì sập app
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        recreate();
                    }
                });
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                retries = 0;
                super.onPageFinished(view, url);
                inject();
                // Tải trang xong thì tự chọn sẵn video đầu tiên
                web.evaluateJavascript(
                        "window.__yt480api&&window.__yt480api.autoFocus()", null);
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                if (!touchMode()) {
                    // TV: trang đã có toàn màn hình giả nhận phím remote; toàn màn hình thật che trang và mất điều khiển
                    final CustomViewCallback cb = callback;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            cb.onCustomViewHidden();
                        }
                    });
                    return;
                }
                customView = view;
                customCallback = callback;
                web.setVisibility(View.GONE);
                if (touchMode()) setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                root.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                enterImmersive();
            }

            @Override
            public void onHideCustomView() {
                hideCustom();
            }

            @Override
            public Bitmap getDefaultVideoPoster() {
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            }
        });
    }

    /** Mất mạng: báo và tự thử lại sau 5 giây (tối đa 6 lần). */
    private void scheduleRetry() {
        if (retries >= 6) return;
        retries++;
        Toast.makeText(this, "Không có kết nối mạng, đang thử lại...", Toast.LENGTH_SHORT).show();
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (web != null) web.reload();
            }
        }, 5000);
    }

    private boolean allowed(String url) {
        try {
            Uri u = Uri.parse(url);
            String scheme = u.getScheme();
            String host = u.getHost();
            if (scheme == null || host == null) return false;
            if (!scheme.equals("http") && !scheme.equals("https")) return false;
            host = host.toLowerCase();
            for (String a : ALLOWED) {
                if (host.equals(a) || host.endsWith("." + a)) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private void inject() {
        if (simple != null) {
            simple.inject();
            return;
        }
        if (injectJs.length() > 0) web.evaluateJavascript(cfgJs() + injectJs, null);
    }

    private String readAsset(String name) {
        try {
            InputStream in = getAssets().open(name);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            return bo.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private void enterImmersive() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private void hideCustom() {
        if (customView == null) return;
        root.removeView(customView);
        customView = null;
        if (touchMode()) setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
        web.setVisibility(View.VISIBLE);
        web.requestFocus();
        enterImmersive();
        if (customCallback != null) {
            customCallback.onCustomViewHidden();
            customCallback = null;
        }
    }

    private boolean isHomeUrl(String u) {
        if (u == null) return true;
        try {
            String path = Uri.parse(u).getPath();
            return path == null || path.length() == 0 || "/".equals(path);
        } catch (Exception e) {
            return true;
        }
    }

    private boolean isVideoPageUrl(String u) {
        if (u == null) return false;
        try {
            String path = Uri.parse(u).getPath();
            return path != null && (path.startsWith("/watch") || path.startsWith("/shorts"));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Số bước lùi (âm) tới trang gần nhất KHÔNG phải trang xem video, bỏ qua about:blank và các lần chuyển hướng
     * lặp của trang chủ; 0 nếu không có. Tránh lùi vào các video đã tự phát trước đó.
     */
    private int backDelta() {
        try {
            WebBackForwardList l = web.copyBackForwardList();
            int cur = l.getCurrentIndex();
            String now = web.getUrl();
            for (int i = cur - 1; i >= 0; i--) {
                if (l.getItemAtIndex(i) == null) continue;
                String u = l.getItemAtIndex(i).getUrl();
                if (u == null || !(u.startsWith("http://") || u.startsWith("https://"))) continue;
                if (isVideoPageUrl(u)) continue;
                if (isHomeUrl(now) && isHomeUrl(u)) continue;
                return i - cur;
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    /**
     * Back khi trang không tự xử lý: lùi tới trang trước (không phải video) nếu có; không có thì về trang chủ;
     * đang ở trang chủ thì phải bấm Back 2 lần liền (trong 2 giây) mới thoát app.
     */
    private void goBackOrExit() {
        int d = backDelta();
        if (d != 0) {
            web.goBackOrForward(d);
            return;
        }
        if (!isHomeUrl(web.getUrl())) {
            web.loadUrl(HOME);
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastExitBack < 2000) {
            finish();
            return;
        }
        lastExitBack = now;
        Toast.makeText(this, "Bấm Back lần nữa để thoát", Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onBackPressed() {
        if (customView != null) {
            hideCustom();
            // TV: Back = rời video luôn, không dừng lại ở trang xem phía sau
            if (!touchMode()) handleBack();
        } else {
            handleBack();
        }
    }

    private void handleBack() {
        final boolean typing = webTyping;
        // Hỏi trang trước: đóng bàn phím ảo / rời video / thoát ô nhập; trả về true nếu trang đã tự xử lý
        web.evaluateJavascript(
                "window.__yt480api?window.__yt480api.back(" + typing + "):false",
                new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String v) {
                        if ("true".equals(v)) {
                            webTyping = false;
                            return;
                        }
                        if (typing) {
                            // trang không phản hồi nhưng đang ở ô nhập: Back chỉ thoát khỏi ô nhập
                            webTyping = false;
                            web.evaluateJavascript(
                                    "document.activeElement&&document.activeElement.blur&&document.activeElement.blur()", null);
                            return;
                        }
                        goBackOrExit();
                    }
                });
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enterImmersive();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (simple != null) simple.stop();
        web.onPause();
        web.pauseTimers(); // dừng JS nền khi app không hiện: đỡ tốn CPU/RAM
        releaseWifiLock();
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        web.resumeTimers();
        if (simple != null) simple.start();
        enterImmersive();
        acquireWifiLock();
    }

    /**
     * Giữ Wi-Fi ở chế độ hiệu năng cao khi app đang hiện. Mặc định Wi-Fi của box hay "ngủ" ngắn quãng để tiết kiệm điện
     * làm gói tin đến trễ nửa giây, khiến video đứng hình chờ tải rồi chạy tiếp.
     */
    @SuppressWarnings("deprecation")
    private void acquireWifiLock() {
        try {
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                if (wm == null) return;
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "yt480:wifi");
                wifiLock.setReferenceCounted(false);
            }
            if (!wifiLock.isHeld()) wifiLock.acquire();
        } catch (Exception ignored) {
        }
    }

    private void releaseWifiLock() {
        try {
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
