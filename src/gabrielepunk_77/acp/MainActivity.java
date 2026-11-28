/*
 * Gabrielepunk 77 ACP (Android Control Panel): a full-screen WebView that shows the live
 * Gabrielepunk 77 WCP (Web Control Panel).
 *
 * Nothing of the WCP is bundled in the app: every page, script and style comes from the
 * server each time, so when the site changes the app shows the new version on its own.
 * The app only adds what a browser tab would otherwise give: uploads (first asking whether
 * to pick a photo in the gallery or a file in the file manager), downloads (saved where the
 * user chooses, see DownloadService), the back button, an error screen when the WCP can't be
 * reached, and system bars colored like the page. It also hands the login session to NotifyService, which shows
 * phone notifications while the app is closed, and opens the page a notification points to.
 */
package gabrielepunk_77.acp;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.CookieManager;
import android.webkit.MimeTypeMap;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedDispatcher;

import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MainActivity extends Activity {

    /** The WCP's public address. Only this host is opened inside the app. */
    private static final String HOST = NotifyService.HOST;
    private static final String HOME = NotifyService.HOME;

    private static final int FILE_REQUEST = 1;
    private static final int SAVE_REQUEST = 2;
    private static final int NOTIFY_REQUEST = 3;
    private static final long COLOR_POLL_MS = 1000;
    private static final String UI_PREFS = "ui"; // what the user was already asked
    /** What a notification may open (see NotifyService): a chat, the board and/or a page of the WCP. */
    private static final Pattern OPEN = Pattern.compile("(\\?(chat=([a-z0-9][a-z0-9_.-]{0,31})?|board=1))?(#/[a-z]{1,20})?");

    /**
     * Returns "r,g,b|r,g,b": the colors the page shows at its top and bottom edge
     * (translucent layers blended over the first opaque one), or "" for an edge without one.
     */
    private static final String COLORS_JS = "(function(){"
            + "function parse(c){var m=/^color\\(srgb ([^)]+)\\)/.exec(c);if(m){var f=m[1].split(/[ \\/]+/).map(parseFloat);"
            + "return [f[0]*255,f[1]*255,f[2]*255,f.length>3?f[3]:1];}"
            + "m=/^rgba?\\(([^)]+)\\)/.exec(c);if(!m)return null;var p=m[1].split(/[ ,\\/]+/).filter(Boolean).map(parseFloat);"
            + "return [p[0],p[1],p[2],p.length>3?p[3]:1];}"
            + "function at(y){var els=document.elementsFromPoint(innerWidth/2,y),layers=[];"
            + "for(var i=0;i<els.length;i++){var c=parse(getComputedStyle(els[i]).backgroundColor);"
            + "if(!c||!(c[3]>0))continue;layers.push(c);if(c[3]>=1)break;}"
            + "if(!layers.length||layers[layers.length-1][3]<1)return '';var r=[0,0,0];"
            + "for(var j=layers.length-1;j>=0;j--){var a=layers[j][3];for(var k=0;k<3;k++)r[k]=layers[j][k]*a+r[k]*(1-a);}"
            + "return r.map(Math.round).join(',');}"
            + "return at(0)+'|'+at(innerHeight-1);})()";

    /** Asks the page whether it handled the back button itself (a cancelable "appback" event). */
    private static final String BACK_JS = "(function(){var e=new Event('appback',{cancelable:true});"
            + "dispatchEvent(e);return e.defaultPrevented;})()";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable colorPoll = this::pollColors;

    private LinearLayout root;
    private View topBar;
    private View bottomBar;
    private WebView web;
    private View errorView;

    private boolean resumed;
    private boolean loadFailed;
    private int topColor;
    private int bottomColor;
    private ValueCallback<Uri[]> fileCallback;
    private String[] pendingDownload; // url, user agent, type, name: waiting for the user to choose where

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        buildLayout();
        setupSystemBars();
        setupWebView();
        setupBackButton();

        if (state != null) pendingDownload = state.getStringArray("pendingDownload");
        String target = openTarget(getIntent());
        if (state == null && target != null) web.loadUrl(target);
        else if (state == null || web.restoreState(state) == null) web.loadUrl(HOME);
    }

    /** A notification was tapped while the app was already open. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String target = openTarget(intent);
        if (target != null) web.loadUrl(target);
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        resumed = true;
        NotifyService.setAppVisible(true);
        NotifyService.start(this); // in case the system ended it
        handler.post(colorPoll);
    }

    @Override
    protected void onPause() {
        resumed = false;
        NotifyService.setAppVisible(false);
        handler.removeCallbacks(colorPoll);
        web.onPause();
        CookieManager.getInstance().flush(); // keep the login after the app is closed
        syncSession(web.getUrl());
        if (Widgets.any(this)) Widgets.refresh(this, true, null); // something may have changed in the app
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        web.saveState(state);
        state.putStringArray("pendingDownload", pendingDownload);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(colorPoll);
        if (fileCallback != null) fileCallback.onReceiveValue(null);
        web.destroy();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ layout

    /** Top bar space, page (WebView + error screen) and bottom bar space, stacked vertically. */
    private void buildLayout() {
        int background = getColor(R.color.background);
        topColor = bottomColor = background;

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(background);

        topBar = new View(this);
        bottomBar = new View(this);
        topBar.setBackgroundColor(background);
        bottomBar.setBackgroundColor(background);

        web = new WebView(this);
        web.setBackgroundColor(background); // no white flash before the page paints in dark mode
        errorView = buildErrorView();
        errorView.setVisibility(View.GONE);

        FrameLayout page = new FrameLayout(this);
        page.addView(web, new FrameLayout.LayoutParams(-1, -1));
        page.addView(errorView, new FrameLayout.LayoutParams(-1, -1));

        root.addView(topBar, new LinearLayout.LayoutParams(-1, 0));
        root.addView(page, new LinearLayout.LayoutParams(-1, 0, 1f));
        root.addView(bottomBar, new LinearLayout.LayoutParams(-1, 0));
        setContentView(root);
    }

    /** Shown over the page when the WCP can't be loaded. */
    private View buildErrorView() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(getColor(R.color.background));
        int pad = dp(32);
        box.setPadding(pad, pad, pad, pad);
        box.setClickable(true); // the WebView's own error page underneath stays untouchable

        TextView title = new TextView(this);
        title.setText(R.string.error_title);
        title.setTextColor(getColor(R.color.text));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        title.setGravity(Gravity.CENTER);

        TextView text = new TextView(this);
        text.setText(R.string.error_text);
        text.setTextColor(getColor(R.color.text_secondary));
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        text.setGravity(Gravity.CENTER);
        text.setPadding(0, dp(10), 0, dp(24));

        Button retry = new Button(this);
        retry.setText(R.string.retry);
        retry.setOnClickListener(v -> retry());

        box.addView(title, new LinearLayout.LayoutParams(-2, -2));
        box.addView(text, new LinearLayout.LayoutParams(-2, -2));
        box.addView(retry, new LinearLayout.LayoutParams(-2, -2));
        return box;
    }

    private void retry() {
        String url = web.getUrl();
        if (url == null || !isPanel(Uri.parse(url))) web.loadUrl(HOME);
        else web.reload();
    }

    // ------------------------------------------------------------------ system bars

    /**
     * Android 11+: the page is drawn edge to edge (forced from Android 15) and the bars'
     * space is filled by topBar/bottomBar, which also grow with the keyboard.
     * Older versions: the system keeps the page between the bars and resizes it for the keyboard.
     * The Window calls below are deprecated in Android 15+ (where they do nothing) but still
     * needed on Android 11-14.
     */
    @SuppressWarnings("deprecation")
    private void setupSystemBars() {
        Window window = getWindow();
        if (Build.VERSION.SDK_INT < 30) {
            applyColors(topColor, bottomColor, true);
            return;
        }
        window.setDecorFitsSystemWindows(false);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        window.setStatusBarContrastEnforced(false);
        window.setNavigationBarContrastEnforced(false);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            Insets ime = insets.getInsets(WindowInsets.Type.ime());
            setHeight(topBar, bars.top);
            setHeight(bottomBar, Math.max(bars.bottom, ime.bottom));
            v.setPadding(bars.left, 0, bars.right, 0);
            return WindowInsets.CONSUMED;
        });
        applyColors(topColor, bottomColor, true);
    }

    private static void setHeight(View view, int height) {
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp.height == height) return;
        lp.height = height;
        view.setLayoutParams(lp);
    }

    /** Reads the page's edge colors every second while the app is open (theme changes, dialogs...). */
    private void pollColors() {
        handler.removeCallbacks(colorPoll);
        if (!resumed) return;
        if (errorView.getVisibility() != View.VISIBLE) {
            web.evaluateJavascript(COLORS_JS, this::onColors);
        }
        handler.postDelayed(colorPoll, COLOR_POLL_MS);
    }

    private void onColors(String result) {
        if (result == null || result.length() < 2 || result.charAt(0) != '"') return;
        String[] parts = result.substring(1, result.length() - 1).split("\\|", -1);
        if (parts.length != 2) return;
        int top = parseColor(parts[0], topColor);
        int bottom = parseColor(parts[1], bottomColor);
        if (top != topColor || bottom != bottomColor) applyColors(top, bottom, false);
    }

    private static int parseColor(String rgb, int fallback) {
        String[] c = rgb.split(",");
        if (c.length != 3) return fallback;
        try {
            return Color.rgb(clamp(Integer.parseInt(c[0])), clamp(Integer.parseInt(c[1])), clamp(Integer.parseInt(c[2])));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(255, v));
    }

    private static boolean isLight(int color) {
        return Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114 > 160000;
    }

    /** Paints the bars' space and picks dark or light bar icons so they stay readable. */
    @SuppressWarnings("deprecation")
    private void applyColors(int top, int bottom, boolean force) {
        if (!force && top == topColor && bottom == bottomColor) return;
        topColor = top;
        bottomColor = bottom;
        topBar.setBackgroundColor(top);
        bottomBar.setBackgroundColor(bottom);
        root.setBackgroundColor(bottom);

        Window window = getWindow();
        boolean lightTop = isLight(top);
        boolean lightBottom = isLight(bottom);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController bars = window.getInsetsController();
            if (bars == null) return;
            int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            int wanted = (lightTop ? WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS : 0)
                    | (lightBottom ? WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS : 0);
            bars.setSystemBarsAppearance(wanted, light);
            return;
        }
        window.setStatusBarColor(top);
        int flags = window.getDecorView().getSystemUiVisibility()
                & ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        if (lightTop) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Build.VERSION.SDK_INT >= 26) {
            window.setNavigationBarColor(bottom);
            if (lightBottom) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        } else {
            // Android 7 can't show dark navigation icons: keep the bar dark if the page is light.
            window.setNavigationBarColor(lightBottom ? Color.BLACK : bottom);
        }
        window.getDecorView().setSystemUiVisibility(flags);
    }

    // ------------------------------------------------------------------ WebView

    private void setupWebView() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true); // language/theme choices of the WCP
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setCacheMode(WebSettings.LOAD_DEFAULT); // the server's cache headers decide (static files: no-cache)
        s.setUserAgentString(s.getUserAgentString() + " Gabrielepunk77ACP");

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(web, false);

        web.setWebViewClient(new PanelClient());
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                return chooseFiles(callback, params);
            }
        });
        web.setDownloadListener((url, agent, disposition, mime, length) -> download(url, agent, disposition, mime));
    }

    private static boolean isPanel(Uri uri) {
        return "https".equals(uri.getScheme()) && HOST.equalsIgnoreCase(uri.getHost());
    }

    private final class PanelClient extends WebViewClient {

        /** WCP pages stay in the app; every other link opens in its own app (browser, mail...). */
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (isPanel(uri)) return false;
            openExternally(uri);
            return true;
        }

        @Override
        public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
            loadFailed = false;
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (!loadFailed) errorView.setVisibility(View.GONE);
            handler.post(colorPoll);
            syncSession(url);
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame()) showError();
        }

        /** Tailscale answers 502 when the WCP is stopped: show the same error screen. */
        @Override
        public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
            if (request.isForMainFrame() && response.getStatusCode() >= 500) showError();
        }

        /** The page renderer crashed or was killed to free memory: start again instead of closing. */
        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            recreate();
            return true;
        }
    }

    private void showError() {
        loadFailed = true;
        errorView.setVisibility(View.VISIBLE);
        int background = getColor(R.color.background);
        applyColors(background, background, false);
    }

    private void openExternally(Uri uri) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException e) {
            toast(getString(R.string.no_app));
        }
    }

    // ------------------------------------------------------------------ notifications

    /** The address a notification asks for (only the forms NotifyService builds), or null. */
    private static String openTarget(Intent intent) {
        String open = intent == null ? null : intent.getStringExtra(NotifyService.EXTRA_OPEN);
        if (open == null || open.isEmpty() || !OPEN.matcher(open).matches()) return null;
        return HOME + open;
    }

    /** Gives NotifyService the current login: signed out = no notifications, signed in = start them. */
    private void syncSession(String url) {
        if (url == null || !isPanel(Uri.parse(url))) return;
        String cookie = CookieManager.getInstance().getCookie(HOME);
        if (cookie == null || !cookie.contains(NotifyService.SESSION_COOKIE)) {
            NotifyService.saveSession(this, null);
            return;
        }
        if ("/login".equals(Uri.parse(url).getPath())) return; // signing in or choosing a password: not yet
        NotifyService.saveSession(this, cookie);
        if (resumed) askForNotifications();
        NotifyService.start(this);
    }

    private SharedPreferences uiPrefs() {
        return getSharedPreferences(UI_PREFS, MODE_PRIVATE);
    }

    /** Android 13+: notifications need the user's permission, asked once (it can be given later in Settings). */
    private void askForNotifications() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            if (uiPrefs().getBoolean("asked_notifications", false)) return;
            uiPrefs().edit().putBoolean("asked_notifications", true).apply();
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, NOTIFY_REQUEST);
            return;
        }
        askForBackground();
    }

    /** Asks once to leave the app out of battery optimization, so the notifications keep coming while the
     *  phone sleeps and the service can start again by itself. */
    private void askForBackground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (nm == null || !nm.areNotificationsEnabled() || pm == null
                || pm.isIgnoringBatteryOptimizations(getPackageName()) || uiPrefs().getBoolean("asked_background", false)) {
            return;
        }
        uiPrefs().edit().putBoolean("asked_background", true).apply();
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
            toast(getString(R.string.background_why));
        } catch (ActivityNotFoundException e) {
            // some phones have no such screen
        }
    }

    // ------------------------------------------------------------------ back button

    /** Back: the page first (if it handles "appback"), then the page history, then leave the app. */
    private void setupBackButton() {
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::goBack);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() { // Android 12 and older
        goBack();
    }

    private void goBack() {
        if (errorView.getVisibility() == View.VISIBLE) {
            leave();
            return;
        }
        web.evaluateJavascript(BACK_JS, handled -> {
            if ("true".equals(handled)) return;
            if (web.canGoBack()) web.goBack();
            else leave();
        });
    }

    /** Like the home button: the app keeps its page and login for next time. */
    private void leave() {
        moveTaskToBack(true);
    }

    // ------------------------------------------------------------------ uploads

    /**
     * The page asks for files: first "Photo or file?" (the gallery app or the file manager), unless the page only
     * takes files that cannot be photos (e.g. plugins). Cancelling gives the page nothing.
     */
    private boolean chooseFiles(ValueCallback<Uri[]> callback, WebChromeClient.FileChooserParams params) {
        if (fileCallback != null) fileCallback.onReceiveValue(null);
        fileCallback = callback;
        boolean multiple = params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE;
        String[] types = mimeTypes(params.getAcceptTypes());
        if (!takesPhotos(types)) {
            openFiles(types, multiple);
            return true;
        }
        new AlertDialog.Builder(this, R.style.ConfirmDialog)
                .setTitle(R.string.upload_title)
                .setItems(new CharSequence[] {getString(R.string.upload_photo), getString(R.string.upload_file)},
                        (dialog, which) -> {
                            if (which == 0) openPhotos(multiple);
                            else openFiles(types, multiple);
                        })
                .setOnCancelListener(dialog -> giveFiles(null))
                .show();
        return true;
    }

    /** The MIME types of the page's accept list (".jar" -> its type), or null when it takes anything. */
    private static String[] mimeTypes(String[] accept) {
        List<String> types = new ArrayList<>();
        for (String entry : accept == null ? new String[0] : accept) {
            for (String part : entry.split(",")) {
                String t = part.trim().toLowerCase(Locale.ROOT);
                if (t.startsWith(".")) t = MimeTypeMap.getSingleton().getMimeTypeFromExtension(t.substring(1));
                if (t != null && t.contains("/") && !types.contains(t)) types.add(t);
            }
        }
        return types.isEmpty() || types.contains("*/*") ? null : types.toArray(new String[0]);
    }

    private static boolean takesPhotos(String[] types) {
        if (types == null) return true;
        for (String t : types) {
            if (t.startsWith("image/")) return true;
        }
        return false;
    }

    private static boolean takesNonImages(String[] types) {
        for (String t : types) {
            if (!t.startsWith("image/")) return true;
        }
        return false;
    }

    /** The default gallery app (Gallery on LineageOS); without one, the system's picker of pictures. */
    private void openPhotos(boolean multiple) {
        Intent gallery = new Intent(Intent.ACTION_PICK).setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*");
        Intent picker = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
        if (multiple) {
            gallery.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            picker.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        if (!startForFiles(gallery) && !startForFiles(picker)) {
            giveFiles(null);
            toast(getString(R.string.no_app));
        }
    }

    /** The system file manager. Only pictures are filtered there (other types are often unknown to it, e.g. .jar). */
    private void openFiles(String[] types, boolean multiple) {
        boolean onlyImages = types != null && !takesNonImages(types);
        Intent files = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(onlyImages ? "image/*" : "*/*");
        if (multiple) files.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        if (!startForFiles(files)) {
            giveFiles(null);
            toast(getString(R.string.no_app));
        }
    }

    private boolean startForFiles(Intent intent) {
        try {
            startActivityForResult(intent, FILE_REQUEST);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            return false;
        }
    }

    private void giveFiles(Uri[] files) {
        if (fileCallback != null) fileCallback.onReceiveValue(files); // null = cancelled
        fileCallback = null;
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request == SAVE_REQUEST) {
            saveChosen(result == RESULT_OK && data != null ? data.getData() : null);
            return;
        }
        if (request != FILE_REQUEST || fileCallback == null) {
            super.onActivityResult(request, result, data);
            return;
        }
        Uri[] files = null;
        if (result == RESULT_OK && data != null) {
            if (data.getClipData() != null && data.getClipData().getItemCount() > 0) {
                files = new Uri[data.getClipData().getItemCount()];
                for (int i = 0; i < files.length; i++) files[i] = data.getClipData().getItemAt(i).getUri();
            } else if (data.getData() != null) {
                files = new Uri[] {data.getData()};
            }
        }
        giveFiles(files);
    }

    // ------------------------------------------------------------------ downloads

    /** A WCP download: first the system file manager asks where to save it and with which name. */
    private void download(String url, String agent, String disposition, String mime) {
        Uri uri = Uri.parse(url);
        if (!isPanel(uri)) { // blob:, data: or another site: nothing we can fetch safely
            toast(getString(R.string.download_failed));
            return;
        }
        String name = fileName(url, disposition, mime);
        String type = saveType(name, mime);
        pendingDownload = new String[] {url, agent, type, name};
        Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(type).putExtra(Intent.EXTRA_TITLE, name);
        try {
            startActivityForResult(save, SAVE_REQUEST);
        } catch (ActivityNotFoundException e) {
            pendingDownload = null;
            toast(getString(R.string.no_app));
        }
    }

    /** The user chose where (target) or cancelled (null): the download starts in DownloadService. */
    private void saveChosen(Uri target) {
        String[] d = pendingDownload;
        pendingDownload = null;
        if (target == null || d == null) return;
        try { // keep writing (and opening it from the notification) after this screen is gone
            getContentResolver().takePersistableUriPermission(target,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException e) {
            // not persistable here: it still works while the app runs
        }
        try {
            DownloadService.start(this, d[0], CookieManager.getInstance().getCookie(d[0]), d[1], target, d[3], d[2]);
            toast(getString(R.string.download_started, d[3]));
        } catch (RuntimeException e) {
            toast(getString(R.string.download_failed));
        }
    }

    /**
     * The type given to the file manager: the real one only if it matches the name's extension, otherwise a
     * generic one, because the file manager would add the extension of the type (server.properties.txt).
     */
    private static String saveType(String name, String mime) {
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        String clean = mime == null ? "" : mime.split(";")[0].trim().toLowerCase(Locale.ROOT);
        String known = clean.isEmpty() ? null : MimeTypeMap.getSingleton().getExtensionFromMimeType(clean);
        return !ext.isEmpty() && ext.equals(known) ? clean : "application/octet-stream";
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        if (request == NOTIFY_REQUEST && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            askForBackground();
            NotifyService.start(this);
        }
    }

    private static final Pattern NAME_UTF8 = Pattern.compile("filename\\*\\s*=\\s*UTF-8''([^;\\s]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NAME_PLAIN = Pattern.compile("filename\\s*=\\s*(\"([^\"]*)\"|[^;\\s]+)", Pattern.CASE_INSENSITIVE);

    /** The file name the server gave (Content-Disposition), kept as it is, without folders. */
    private static String fileName(String url, String disposition, String mime) {
        String name = null;
        if (disposition != null) {
            Matcher m = NAME_UTF8.matcher(disposition);
            if (m.find()) {
                try {
                    name = URLDecoder.decode(m.group(1).replace("+", "%2B"), "UTF-8");
                } catch (Exception ignored) {
                    name = null;
                }
            }
            if (name == null) {
                m = NAME_PLAIN.matcher(disposition);
                if (m.find()) name = m.group(2) != null ? m.group(2) : m.group(1);
            }
        }
        if (name != null) name = name.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", "_").trim();
        if (name == null || name.isEmpty() || name.equals(".") || name.equals("..")) {
            name = URLUtil.guessFileName(url, disposition, mime);
        }
        return name;
    }

    // ------------------------------------------------------------------ helpers

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
