package com.abdozakaria.lanwebapp;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.HttpAuthHandler;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Full-screen WebView that shows a web page served on the local network
 * (default: http://192.168.1.2:8300/). The address can be changed from the
 * floating menu button (drag it anywhere you like).
 */
public class MainActivity extends Activity {

    private static final String PREFS = "lanwebapp";
    private static final String KEY_URL = "url";
    private static final String KEY_KEEP_ON = "keep_screen_on";
    private static final String DEFAULT_URL = "http://192.168.1.2:8300/";

    private static final int REQ_FILE = 1001;
    private static final int REQ_STORAGE = 1002;
    private static final long RETRY_DELAY_MS = 5000L;

    private static final int MENU_REFRESH = 1;
    private static final int MENU_ADDRESS = 2;
    private static final int MENU_BROWSER = 3;
    private static final int MENU_CACHE = 4;
    private static final int MENU_KEEP_ON = 5;
    private static final int MENU_EXIT = 6;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private SharedPreferences prefs;
    private FrameLayout root;
    private WebView webView;
    private AppChromeClient chromeClient;
    private ProgressBar progressBar;
    private TextView menuButton;
    private LinearLayout errorView;
    private TextView errorUrlText;
    private TextView errorMessageText;

    private boolean hadError;
    private boolean clearHistoryWhenLoaded;
    private boolean backPressedOnce;

    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private ValueCallback<Uri[]> fileCallback;

    private String pendingUrl;
    private String pendingUserAgent;
    private String pendingDisposition;
    private String pendingMime;

    private final Runnable retryRunnable = new Runnable() {
        @Override
        public void run() {
            if (errorView != null && errorView.getVisibility() == View.VISIBLE) {
                loadSavedUrl();
            }
        }
    };

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);

        webView = new WebView(this);
        root.addView(webView, matchParent());

        buildErrorView();
        buildProgressBar();
        buildMenuButton();

        setContentView(root);
        setupWebView();
        applyKeepScreenOn();

        loadSavedUrl();
    }

    @Override
    protected void onResume() {
        super.onResume();
        webView.onResume();
        if (errorView.getVisibility() == View.VISIBLE) {
            handler.removeCallbacks(retryRunnable);
            handler.postDelayed(retryRunnable, RETRY_DELAY_MS);
        }
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(retryRunnable);
        webView.onPause();
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (fileCallback != null) {
            fileCallback.onReceiveValue(null);
            fileCallback = null;
        }
        root.removeAllViews();
        webView.destroy();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ UI building

    private void buildErrorView() {
        errorView = new LinearLayout(this);
        errorView.setOrientation(LinearLayout.VERTICAL);
        errorView.setGravity(Gravity.CENTER);
        errorView.setBackgroundColor(Color.WHITE);
        errorView.setPadding(dp(24), dp(24), dp(24), dp(24));
        errorView.setClickable(true); // swallow touches so they never reach the WebView below
        errorView.setVisibility(View.GONE);

        TextView title = new TextView(this);
        title.setText("تعذّر فتح الصفحة");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTextColor(Color.parseColor("#0D47A1"));
        title.setGravity(Gravity.CENTER);
        errorView.addView(title, matchWidth());

        errorUrlText = new TextView(this);
        errorUrlText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        errorUrlText.setTextColor(Color.parseColor("#1565C0"));
        errorUrlText.setGravity(Gravity.CENTER);
        errorUrlText.setTextDirection(View.TEXT_DIRECTION_LTR);
        errorUrlText.setPadding(0, dp(10), 0, dp(6));
        errorView.addView(errorUrlText, matchWidth());

        errorMessageText = new TextView(this);
        errorMessageText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        errorMessageText.setTextColor(Color.DKGRAY);
        errorMessageText.setGravity(Gravity.CENTER);
        errorMessageText.setPadding(0, dp(6), 0, dp(20));
        errorView.addView(errorMessageText, matchWidth());

        Button retry = new Button(this);
        retry.setText("إعادة المحاولة");
        retry.setOnClickListener(v -> loadSavedUrl());
        errorView.addView(retry, buttonParams());

        Button change = new Button(this);
        change.setText("تغيير العنوان");
        change.setOnClickListener(v -> showChangeUrlDialog());
        errorView.addView(change, buttonParams());

        root.addView(errorView, matchParent());
    }

    private void buildProgressBar() {
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setIndeterminate(false);
        progressBar.setProgressTintList(ColorStateList.valueOf(Color.parseColor("#FF9800")));
        progressBar.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
        lp.gravity = Gravity.TOP;
        root.addView(progressBar, lp);
    }

    @SuppressLint("ClickableViewAccessibility")
    private void buildMenuButton() {
        menuButton = new TextView(this);
        menuButton.setText("\u22EE");
        menuButton.setTextColor(Color.WHITE);
        menuButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        menuButton.setGravity(Gravity.CENTER);
        menuButton.setContentDescription("القائمة");
        menuButton.setFocusable(true);
        menuButton.setAlpha(0.55f);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.parseColor("#1565C0"));
        menuButton.setBackground(bg);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(44), dp(44));
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        lp.setMargins(dp(12), dp(12), dp(12), dp(28));
        root.addView(menuButton, lp);

        // keyboard / remote-control activation
        menuButton.setOnClickListener(v -> showMenu());

        // touch: tap opens the menu, drag moves the button
        menuButton.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float downY;
            private float startTx;
            private float startTy;
            private boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        startTx = v.getTranslationX();
                        startTy = v.getTranslationY();
                        moved = false;
                        v.setAlpha(1f);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = e.getRawX() - downX;
                        float dy = e.getRawY() - downY;
                        if (!moved && Math.hypot(dx, dy) > dp(8)) {
                            moved = true;
                        }
                        if (moved) {
                            float nx = startTx + dx;
                            float ny = startTy + dy;
                            nx = Math.max(-v.getLeft(), Math.min(root.getWidth() - v.getWidth() - v.getLeft(), nx));
                            ny = Math.max(-v.getTop(), Math.min(root.getHeight() - v.getHeight() - v.getTop(), ny));
                            v.setTranslationX(nx);
                            v.setTranslationY(ny);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                        v.setAlpha(0.55f);
                        if (!moved) {
                            showMenu();
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        v.setAlpha(0.55f);
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    // ------------------------------------------------------------------ WebView setup

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebView() {
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(webView, true);

        chromeClient = new AppChromeClient();
        webView.setWebViewClient(new AppWebViewClient());
        webView.setWebChromeClient(chromeClient);
        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) ->
                startDownload(url, userAgent, contentDisposition, mimeType));
    }

    private class AppWebViewClient extends WebViewClient {

        @Override
        @SuppressWarnings("deprecation")
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return handleUrl(Uri.parse(url));
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return handleUrl(request.getUrl());
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            hadError = false;
            progressBar.setVisibility(View.VISIBLE);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            progressBar.setVisibility(View.GONE);
            if (!hadError) {
                hideError();
                if (clearHistoryWhenLoaded) {
                    clearHistoryWhenLoaded = false;
                    view.clearHistory();
                }
            }
        }

        // Called for main-frame failures on every Android version.
        @Override
        @SuppressWarnings("deprecation")
        public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
            hadError = true;
            showError(description, failingUrl);
        }

        @Override
        public void onReceivedSslError(WebView view, final SslErrorHandler sslHandler, SslError error) {
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("شهادة الأمان غير موثوقة")
                    .setMessage("شهادة HTTPS الخاصة بالعنوان ده مش موثوقة. تكمّل برضه؟")
                    .setPositiveButton("متابعة", (d, w) -> sslHandler.proceed())
                    .setNegativeButton("إلغاء", (d, w) -> sslHandler.cancel())
                    .setOnCancelListener(d -> sslHandler.cancel())
                    .show();
        }

        @Override
        public void onReceivedHttpAuthRequest(WebView view, final HttpAuthHandler authHandler,
                                              String host, String realm) {
            LinearLayout box = new LinearLayout(MainActivity.this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(20), dp(8), dp(20), 0);

            final EditText user = new EditText(MainActivity.this);
            user.setHint("اسم المستخدم");
            user.setInputType(InputType.TYPE_CLASS_TEXT);
            user.setSingleLine(true);
            user.setTextDirection(View.TEXT_DIRECTION_LTR);
            box.addView(user, matchWidth());

            final EditText pass = new EditText(MainActivity.this);
            pass.setHint("كلمة المرور");
            pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            pass.setSingleLine(true);
            pass.setTextDirection(View.TEXT_DIRECTION_LTR);
            box.addView(pass, matchWidth());

            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("تسجيل الدخول")
                    .setMessage(host)
                    .setView(box)
                    .setPositiveButton("دخول", (d, w) ->
                            authHandler.proceed(user.getText().toString(), pass.getText().toString()))
                    .setNegativeButton("إلغاء", (d, w) -> authHandler.cancel())
                    .setOnCancelListener(d -> authHandler.cancel())
                    .show();
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            // The WebView renderer died (usually low memory): rebuild the screen instead of crashing.
            runOnUiThread(() -> recreate());
            return true;
        }
    }

    private class AppChromeClient extends WebChromeClient {

        @Override
        public void onProgressChanged(WebView view, int newProgress) {
            progressBar.setProgress(newProgress);
            progressBar.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                         FileChooserParams params) {
            if (fileCallback != null) {
                fileCallback.onReceiveValue(null);
            }
            fileCallback = callback;
            try {
                startActivityForResult(params.createIntent(), REQ_FILE);
            } catch (ActivityNotFoundException e) {
                fileCallback = null;
                return false;
            }
            return true;
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (customView != null) {
                callback.onCustomViewHidden();
                return;
            }
            customView = view;
            customViewCallback = callback;
            menuButton.setVisibility(View.GONE);
            root.addView(view, matchParent());
            enterImmersive();
        }

        @Override
        public void onHideCustomView() {
            if (customView == null) {
                return;
            }
            root.removeView(customView);
            customView = null;
            if (customViewCallback != null) {
                customViewCallback.onCustomViewHidden();
                customViewCallback = null;
            }
            menuButton.setVisibility(View.VISIBLE);
            exitImmersive();
        }
    }

    /** Returns true when the app handled the URL itself (non web links). */
    private boolean handleUrl(Uri uri) {
        String scheme = uri.getScheme();
        if (scheme == null) {
            return false;
        }
        scheme = scheme.toLowerCase();
        if (scheme.equals("http") || scheme.equals("https") || scheme.equals("about")
                || scheme.equals("data") || scheme.equals("blob") || scheme.equals("javascript")) {
            return false; // WebView loads it
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (Exception e) {
            Toast.makeText(this, "مفيش تطبيق يفتح الرابط ده", Toast.LENGTH_SHORT).show();
        }
        return true;
    }

    // ------------------------------------------------------------------ loading / errors

    private String getSavedUrl() {
        return prefs.getString(KEY_URL, DEFAULT_URL);
    }

    private void loadSavedUrl() {
        handler.removeCallbacks(retryRunnable);
        clearHistoryWhenLoaded = true;
        webView.loadUrl(getSavedUrl());
    }

    private void showError(String description, String failingUrl) {
        errorUrlText.setText(failingUrl != null ? failingUrl : getSavedUrl());
        errorMessageText.setText(
                (description != null ? description + "\n\n" : "")
                        + "اتأكد إن الكمبيوتر شغّال وإن البرنامج اللي بيعرض الصفحة شغّال، "
                        + "وإن الموبايل متوصّل بنفس شبكة الواي فاي.\n"
                        + "التطبيق بيحاول تاني تلقائي كل كام ثانية.");
        errorView.setVisibility(View.VISIBLE);
        handler.removeCallbacks(retryRunnable);
        handler.postDelayed(retryRunnable, RETRY_DELAY_MS);
    }

    private void hideError() {
        handler.removeCallbacks(retryRunnable);
        if (errorView.getVisibility() == View.VISIBLE) {
            errorView.setVisibility(View.GONE);
        }
    }

    private String normalizeUrl(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) {
            return DEFAULT_URL;
        }
        if (!s.contains("://")) {
            s = "http://" + s;
        }
        return s;
    }

    // ------------------------------------------------------------------ menu / dialogs

    private void showMenu() {
        PopupMenu popup = new PopupMenu(this, menuButton);
        Menu menu = popup.getMenu();
        menu.add(0, MENU_REFRESH, 0, "تحديث الصفحة");
        menu.add(0, MENU_ADDRESS, 1, "تغيير العنوان");
        menu.add(0, MENU_BROWSER, 2, "فتح في المتصفح");
        menu.add(0, MENU_CACHE, 3, "مسح الكاش");
        MenuItem keepOn = menu.add(0, MENU_KEEP_ON, 4, "إبقاء الشاشة شغّالة");
        keepOn.setCheckable(true);
        keepOn.setChecked(prefs.getBoolean(KEY_KEEP_ON, false));
        menu.add(0, MENU_EXIT, 5, "خروج");

        popup.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case MENU_REFRESH:
                    if (errorView.getVisibility() == View.VISIBLE) {
                        loadSavedUrl();
                    } else {
                        webView.reload();
                    }
                    return true;
                case MENU_ADDRESS:
                    showChangeUrlDialog();
                    return true;
                case MENU_BROWSER:
                    openInBrowser();
                    return true;
                case MENU_CACHE:
                    webView.clearCache(true);
                    Toast.makeText(this, "اتمسح الكاش", Toast.LENGTH_SHORT).show();
                    if (errorView.getVisibility() == View.VISIBLE) {
                        loadSavedUrl();
                    } else {
                        webView.reload();
                    }
                    return true;
                case MENU_KEEP_ON:
                    prefs.edit().putBoolean(KEY_KEEP_ON, !item.isChecked()).apply();
                    applyKeepScreenOn();
                    return true;
                case MENU_EXIT:
                    finish();
                    return true;
                default:
                    return false;
            }
        });
        popup.show();
    }

    private void showChangeUrlDialog() {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setTextDirection(View.TEXT_DIRECTION_LTR);
        input.setText(getSavedUrl());
        input.setSelection(input.getText().length());

        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(input, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this)
                .setTitle("عنوان الصفحة")
                .setMessage("اكتب عنوان السيرفر، مثال: 192.168.1.2:8300")
                .setView(box)
                .setPositiveButton("حفظ وفتح", (d, w) -> {
                    prefs.edit().putString(KEY_URL, normalizeUrl(input.getText().toString())).apply();
                    loadSavedUrl();
                })
                .setNeutralButton("الافتراضي", (d, w) -> {
                    prefs.edit().putString(KEY_URL, DEFAULT_URL).apply();
                    loadSavedUrl();
                })
                .setNegativeButton("إلغاء", null)
                .show();
    }

    private void openInBrowser() {
        String url = webView.getUrl();
        if (url == null || !url.startsWith("http")) {
            url = getSavedUrl();
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "مفيش متصفح متاح", Toast.LENGTH_SHORT).show();
        }
    }

    private void applyKeepScreenOn() {
        if (prefs.getBoolean(KEY_KEEP_ON, false)) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    // ------------------------------------------------------------------ full-screen video

    @SuppressWarnings("deprecation")
    private void enterImmersive() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @SuppressWarnings("deprecation")
    private void exitImmersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        applyKeepScreenOn();
    }

    // ------------------------------------------------------------------ downloads / files

    private void startDownload(String url, String userAgent, String disposition, String mime) {
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            Toast.makeText(this, "نوع التحميل ده مش مدعوم", Toast.LENGTH_LONG).show();
            return;
        }
        if (Build.VERSION.SDK_INT <= 28
                && checkCallingOrSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
                && Build.VERSION.SDK_INT >= 23) {
            pendingUrl = url;
            pendingUserAgent = userAgent;
            pendingDisposition = disposition;
            pendingMime = mime;
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
            return;
        }
        try {
            String name = URLUtil.guessFileName(url, disposition, mime);
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            if (mime != null && !mime.isEmpty()) {
                request.setMimeType(mime);
            }
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null) {
                request.addRequestHeader("Cookie", cookie);
            }
            if (userAgent != null) {
                request.addRequestHeader("User-Agent", userAgent);
            }
            request.setTitle(name);
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            dm.enqueue(request);
            Toast.makeText(this, "بدأ التحميل: " + name, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "فشل بدء التحميل", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted && pendingUrl != null) {
                startDownload(pendingUrl, pendingUserAgent, pendingDisposition, pendingMime);
            } else {
                Toast.makeText(this, "محتاج صلاحية التخزين عشان التحميل", Toast.LENGTH_LONG).show();
            }
            pendingUrl = null;
            pendingUserAgent = null;
            pendingDisposition = null;
            pendingMime = null;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE) {
            if (fileCallback != null) {
                fileCallback.onReceiveValue(
                        WebChromeClient.FileChooserParams.parseResult(resultCode, data));
                fileCallback = null;
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    // ------------------------------------------------------------------ keys

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            showMenu();
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (customView != null) {
            chromeClient.onHideCustomView();
            return;
        }
        if (errorView.getVisibility() != View.VISIBLE && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        if (backPressedOnce) {
            super.onBackPressed();
            return;
        }
        backPressedOnce = true;
        Toast.makeText(this, "اضغط رجوع مرة تانية للخروج", Toast.LENGTH_SHORT).show();
        handler.postDelayed(() -> backPressedOnce = false, 2000L);
    }

    // ------------------------------------------------------------------ helpers

    private int dp(int value) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    private FrameLayout.LayoutParams matchParent() {
        return new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private LinearLayout.LayoutParams matchWidth() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams buttonParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                dp(240), ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = dp(8);
        return lp;
    }
}
