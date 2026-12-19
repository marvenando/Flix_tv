package pk.cinejoy.tv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.UiModeManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

public class MainActivity extends Activity {

    private static final String TAG = "CineJoyTV";
    private static final String DEFAULT_HOME_URL = "https://cinejoy.pk/";
    private static final String PREFS_NAME = "cinejoy_prefs";
    private static final String KEY_TV_MODE_OVERRIDE = "tv_mode_override"; // -1 = auto, 0 = phone, 1 = tv
    private static final String KEY_HOME_URL = "custom_home_url";
    private static final String KEY_USE_NATIVE_PLAYER = "use_native_player";
    private static final String KEY_UI_LANG = "ui_lang"; // "id" or "en"
    private static final String KEY_DOH_BYPASS = "doh_bypass";
    private static final int REQ_NATIVE_PLAYER = 2001;

    private static final Set<String> BLOCKED_AD_DOMAINS = new HashSet<String>(Arrays.asList(
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "adservice.google.com", "pagead2.googlesyndication.com",
            "popads.net", "popcash.net", "propellerads.com", "adsterra.com",
            "effectivegatecpm.com", "highperformanceformat.com", "monetag.com",
            "exoclick.com", "exosrv.com", "juicyads.com", "trafficjunky.net",
            "adskeeper.com", "mgid.com", "taboola.com", "outbrain.com",
            "histats.com", "mc.yandex.ru", "acscdn.com", "onclkds.com",
            "clksite.com", "dtscout.com", "a-ads.com", "hilltopads.net",
            "clickadu.com", "admaven.com", "pushame.com", "richpush.co",
            "ad-maven.com", "pemsrv.com", "tsyndicate.com", "realsrv.com",
            "server2.wing.st", "imdb2.wing.st", "trailers.wing.st", "a.wing.st"
    ));

    private String currentHomeUrl = DEFAULT_HOME_URL;
    private String allowedHost = "cinejoy.pk";

    private static final String DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private FrameLayout rootLayout;
    private WebView webView;
    private ProgressBar progressBar;
    private CursorOverlayView cursorOverlay;
    private FrameLayout fullscreenContainer;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;

    private LinearLayout quickMenuOverlay;
    private LinearLayout quickMenuCard;
    private LinearLayout quickMenuBody;
    private TextView quickMenuTitleView;
    private TextView phoneMenuButton;
    private LinearLayout splashOverlay;
    private LinearLayout errorOverlay;
    private TextView errorTitleView;
    private TextView errorMessageView;
    private Button btnRetryError;
    private Button btnErrorChangeUrl;
    private Button btnCursorToggle;
    private Button btnModeToggle;
    private Button btnLangToggle;
    private Button btnDohToggle;
    private Button btnSendToTv;
    private Button btnSyncHistory;
    private Button btnReloadMenu;
    private Button btnHomeMenu;
    private Button btnUrlMenu;
    private Button btnClearCache;
    private Button btnCheckUpdate;
    private Button btnCloseMenu;
    private Button btnExitMenu;

    private boolean isTvMode = false;
    private boolean isNativeTvDevice = false;
    private boolean isEnglishUi = false;
    private boolean useNativePlayer = true;
    private final Object playerLaunchLock = new Object();
    private volatile boolean nativePlayerActive = false;
    private volatile long cachedAppCacheMb = -1L;
    private volatile boolean pendingSpaHomeNav = false;
    private volatile boolean dohBypassActive = false;
    private volatile boolean dohAutoRetried = false;
    private LanSyncManager lanSyncManager;
    private volatile String lastLaunchedWatchPage = "";
    private volatile String webFallbackWatchPage = "";
    private volatile String latestPageUrl = DEFAULT_HOME_URL;
    private volatile String latestPageTitle = "CineJoy TV";
    private volatile String latestPosterUrl = "";
    private String tvNavScript = "";
    private String perfBoostScript = "";
    private String cwHistoryScript = "";

    private long lastBackPressTime = 0L;
    private boolean backLongPressed = false;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable backLongPressRunnable = new Runnable() {
        @Override
        public void run() {
            backLongPressed = true;
            toggleQuickMenu();
        }
    };

    private float cursorStepMultiplier = 1f;
    private long lastDpadMoveTime = 0L;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Keep TV/Phone screen on while watching
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        isNativeTvDevice = detectTvDevice();
        isTvMode = resolveTvMode();
        isEnglishUi = "en".equals(getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getString(KEY_UI_LANG, "id"));
        dohBypassActive = getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(KEY_DOH_BYPASS, false);
        useNativePlayer = true;
        loadSavedHomeUrl();
        tvNavScript = loadAssetText("tv_nav.js");
        perfBoostScript = loadAssetText("perf_boost.js");
        cwHistoryScript = loadAssetText("cw_history.js");

        applyOrientationForMode();
        applyImmersiveUi();

        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.parseColor("#0A0A0A"));
        setContentView(rootLayout);

        // 1. WebView (keep default LAYER_TYPE_NONE so hardware video SurfaceView never flickers green!)
        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#0A0A0A"));
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        }
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        rootLayout.addView(webView);

        // 2. Top thin loading bar
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        FrameLayout.LayoutParams pbParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (int) (3 * getResources().getDisplayMetrics().density));
        pbParams.gravity = Gravity.TOP;
        progressBar.setLayoutParams(pbParams);
        progressBar.setVisibility(View.GONE);
        rootLayout.addView(progressBar);

        // 3. Fullscreen video container
        fullscreenContainer = new FrameLayout(this);
        fullscreenContainer.setBackgroundColor(Color.BLACK);
        fullscreenContainer.setVisibility(View.GONE);
        fullscreenContainer.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        rootLayout.addView(fullscreenContainer);

        // 4. Hidden emergency virtual cursor overlay
        cursorOverlay = new CursorOverlayView(this);
        cursorOverlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        rootLayout.addView(cursorOverlay);

        // 4b. Lightweight startup splash (prevents blank screen while SvelteKit hydrates on Android 7 TV)
        buildSplashOverlay();

        // 5. Offline / Network Error overlay (D-Pad friendly)
        buildErrorOverlay();

        // 6. Quick Menu overlay (D-Pad + Touch friendly)
        buildQuickMenu();

        // 7. Subtle floating menu button on Phones/Tablets only (hidden on native Android TV)
        if (!isNativeTvDevice) {
            addPhoneMenuButton();
        }

        // Auto-trim WebView cache on startup if > 25 MB (preserves localStorage / Watch History / Cookies)
        trimCacheIfNeededAsync(25L * 1024L * 1024L);

        configureWebView();
        syncLanServerState();
        AppUpdater.cleanupOldApkAsync(this);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && !isDestroyed()) {
                    AppUpdater.checkForUpdate(MainActivity.this, isEnglishUi, true);
                }
            }
        }, 4500);
        webView.loadUrl(currentHomeUrl);
    }

    private void loadSavedHomeUrl() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String saved = prefs.getString(KEY_HOME_URL, DEFAULT_HOME_URL);
        applyHomeUrlInternal(saved);
    }

    private void applyHomeUrlInternal(String rawUrl) {
        String url = (rawUrl == null) ? "" : rawUrl.trim();
        if (url.length() == 0) {
            url = DEFAULT_HOME_URL;
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "https://" + url;
        }
        Uri parsed = Uri.parse(url);
        String host = (parsed != null) ? parsed.getHost() : null;
        if (host == null || host.trim().length() == 0) {
            url = DEFAULT_HOME_URL;
            host = "cinejoy.pk";
        }
        String cleanHost = host.toLowerCase();
        if (cleanHost.startsWith("www.")) {
            cleanHost = cleanHost.substring(4);
        }
        currentHomeUrl = url;
        allowedHost = cleanHost;
    }

    private void saveAndLoadHomeUrl(String rawUrl) {
        applyHomeUrlInternal(rawUrl);
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        prefs.edit().putString(KEY_HOME_URL, currentHomeUrl).apply();
        Toast.makeText(this, t("Domain aktif: ", "Active domain: ") + allowedHost, Toast.LENGTH_SHORT).show();
        webView.loadUrl(currentHomeUrl);
    }

    private boolean isAllowedHostUri(Uri uri) {
        if (uri == null) return false;
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return false;
        String host = uri.getHost();
        if (host == null || host.trim().length() == 0) return false;
        String lowerHost = host.toLowerCase();
        return lowerHost.equals(allowedHost) || lowerHost.endsWith("." + allowedHost);
    }

    private boolean isBlockedAdHost(String lowerHost) {
        if (lowerHost == null || lowerHost.length() == 0) return false;
        if (lowerHost.equals(allowedHost) || lowerHost.endsWith("." + allowedHost)) return false;
        for (String blocked : BLOCKED_AD_DOMAINS) {
            if (lowerHost.equals(blocked) || lowerHost.endsWith("." + blocked)) {
                return true;
            }
        }
        return false;
    }

    private boolean detectTvDevice() {
        UiModeManager uiModeManager = (UiModeManager) getSystemService(Context.UI_MODE_SERVICE);
        if (uiModeManager != null && uiModeManager.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) {
            return true;
        }
        return getPackageManager().hasSystemFeature("android.software.leanback");
    }

    private boolean resolveTvMode() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        int override = prefs.getInt(KEY_TV_MODE_OVERRIDE, -1);
        if (override == 1) return true;
        if (override == 0) return false;
        return isNativeTvDevice;
    }

    private void setTvModeOverride(boolean enableTv) {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        prefs.edit().putInt(KEY_TV_MODE_OVERRIDE, enableTv ? 1 : 0).apply();
        isTvMode = enableTv;
        cursorOverlay.setCursorVisible(false);
        if (!isTvMode) {
            // Snap back to Portrait immediately when switching from TV Mode -> Phone Mode
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!isTvMode && customView == null) {
                        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                    }
                }
            }, 600);
        } else {
            applyOrientationForMode();
        }
        applyImmersiveUi();
        updateWebViewUserAgent();
        applyTvViewportScale();
        syncLanServerState();
        updateQuickMenuLabels();
        hideQuickMenu();
        webView.reload();
        Toast.makeText(this, isTvMode ? t("Mode TV (Netflix D-Pad) aktif", "TV Mode (Netflix D-Pad) enabled") : t("Mode HP (Sentuh) aktif", "Phone Mode (Touch) enabled"), Toast.LENGTH_SHORT).show();
    }

    private void applyOrientationForMode() {
        if (isTvMode) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }
    }

    private void applyImmersiveUi() {
        if (isTvMode || customView != null) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            );
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView() {
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setSupportMultipleWindows(false); // Block popup windows / ad tabs
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            s.setOffscreenPreRaster(false);
        }

        updateWebViewUserAgent();
        applyTvViewportScale();

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleNavigation(request.getUrl());
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleNavigation(Uri.parse(url));
            }

            private boolean handleNavigation(Uri uri) {
                if (uri == null) return true;
                String scheme = uri.getScheme();
                if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                    // Block intent://, market://, mailto:// ad redirects
                    Log.d(TAG, "Blocked non-http redirect: " + uri);
                    return true;
                }
                String host = uri.getHost();
                if (host == null) return true;
                String lowerHost = host.toLowerCase();
                if (lowerHost.equals(allowedHost) || lowerHost.endsWith("." + allowedHost)) {
                    return false; // Allow navigation inside WebView
                }
                // Block external top-level ad/redirect domains
                Log.d(TAG, "Blocked external redirect: " + uri);
                Toast.makeText(MainActivity.this, t("Redirect luar diblokir: ", "External redirect blocked: ") + lowerHost, Toast.LENGTH_SHORT).show();
                return true;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri != null && uri.getHost() != null) {
                    String h = uri.getHost().toLowerCase();
                    if (isBlockedAdHost(h)) {
                        return new WebResourceResponse("text/plain", "utf-8",
                                new ByteArrayInputStream(new byte[0]));
                    }
                    String urlStr = uri.toString();
                    // On TV mode, skip heavy external Google Fonts & Service Worker to keep Android 7 TV fast & low-RAM
                    if (isTvMode) {
                        if (h.equals("fonts.googleapis.com") || h.equals("fonts.gstatic.com")) {
                            return new WebResourceResponse("text/css", "utf-8",
                                    new ByteArrayInputStream(new byte[0]));
                        }
                        if (urlStr.endsWith("/service-worker.js")) {
                            return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                                    null, new ByteArrayInputStream(new byte[0]));
                        }
                    }
                    if (useNativePlayer && !nativePlayerActive && urlStr.contains(".m3u8")) {
                        // Prioritize master/variant HLS playlists while ignoring audio-only & subtitle playlists
                        String lowerUrl = urlStr.toLowerCase();
                        boolean isAudioOrSub = lowerUrl.contains("audio-") || lowerUrl.contains("subtitle")
                                || lowerUrl.contains("/subs/") || lowerUrl.contains(".vtt");
                        boolean onWatchPage = latestPageUrl != null && latestPageUrl.contains("/watch/");
                        boolean isKnownPlaylist = lowerUrl.contains("master.m3u8") || lowerUrl.contains("playlist.m3u8")
                                || lowerUrl.contains("index.m3u8") || lowerUrl.contains("stream.m3u8")
                                || lowerUrl.contains("720p.m3u8") || lowerUrl.contains("1080p.m3u8")
                                || lowerUrl.contains("480p.m3u8");
                        if (!isAudioOrSub && (isKnownPlaylist || onWatchPage)) {
                            tryLaunchNativePlayer(urlStr);
                        }
                    }
                    if (dohBypassActive && (h.equals(allowedHost) || h.endsWith("." + allowedHost))) {
                        WebResourceResponse dohResp = DohResolver.fetchForWebView(MainActivity.this, request);
                        if (dohResp != null) {
                            return dohResp;
                        }
                    }
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                super.doUpdateVisitedHistory(view, url, isReload);
                if (url != null) {
                    latestPageUrl = url;
                    if (!url.contains("/watch/")) {
                        lastLaunchedWatchPage = "";
                        webFallbackWatchPage = "";
                        // Cache poster/backdrop from detail page before user clicks Play; clear on Home so stale posters never leak
                        if (url.contains("/movie/") || url.contains("/series/")) {
                            latestPosterUrl = "";
                            handler.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    if (webView == null) return;
                                    webView.evaluateJavascript(
                                            "(function(){var imgs=document.querySelectorAll('img[src*=\"image.tmdb.org\"]');for(var i=0;i<imgs.length;i++){if(imgs[i].src&&imgs[i].src.indexOf('/w')!==-1){return imgs[i].src;}}return '';})()",
                                            new ValueCallback<String>() {
                                                @Override
                                                public void onReceiveValue(String val) {
                                                    if (val != null) {
                                                        String clean = val.replace("\"", "").trim();
                                                        if (clean.startsWith("http")) {
                                                            latestPosterUrl = clean;
                                                        }
                                                    }
                                                }
                                            });
                                }
                            }, 700);
                        } else {
                            latestPosterUrl = "";
                        }
                    }
                }
            }

            @Override
            public void onPageCommitVisible(WebView view, String url) {
                super.onPageCommitVisible(view, url);
                hideSplashOverlay();
                if (url != null && !url.contains("/watch/") && view.getVisibility() != View.VISIBLE) {
                    view.setVisibility(View.VISIBLE);
                }
                if (perfBoostScript.length() > 0) {
                    view.evaluateJavascript(perfBoostScript, null);
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                dohAutoRetried = false;
                progressBar.setVisibility(View.GONE);
                hideSplashOverlay();
                if (url != null && !url.contains("/watch/") && view.getVisibility() != View.VISIBLE) {
                    view.setVisibility(View.VISIBLE);
                }
                if (perfBoostScript.length() > 0) {
                    view.evaluateJavascript(perfBoostScript, null);
                }
                if (cwHistoryScript.length() > 0) {
                    view.evaluateJavascript(cwHistoryScript, null);
                }
                if (isTvMode && tvNavScript.length() > 0) {
                    view.evaluateJavascript(tvNavScript, null);
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request != null && request.isForMainFrame()) {
                    CharSequence desc = (error != null) ? error.getDescription() : t("Koneksi terputus", "Connection lost");
                    String descStr = (desc != null) ? desc.toString().toUpperCase() : "";
                    int code = (error != null) ? error.getErrorCode() : 0;
                    boolean isConnOrDns = code == -6 || code == -2 || code == -8 || code == -7
                            || descStr.contains("REFUSED") || descStr.contains("NAME_NOT_RESOLVED")
                            || descStr.contains("TIMED_OUT") || descStr.contains("RESET")
                            || descStr.contains("ADDRESS_UNREACHABLE");
                    if (!dohBypassActive && !dohAutoRetried && isConnOrDns) {
                        dohBypassActive = true;
                        dohAutoRetried = true;
                        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putBoolean(KEY_DOH_BYPASS, true).apply();
                        final String retryUrl = (request.getUrl() != null) ? request.getUrl().toString() : currentHomeUrl;
                        Toast.makeText(MainActivity.this,
                                t("DNS diblokir ISP — mengaktifkan DoH otomatis...", "ISP DNS block detected — enabling auto DoH..."),
                                Toast.LENGTH_SHORT).show();
                        // Wait briefly so Chromium finishes committing its internal error page before reloading via DoH
                        if (splashOverlay != null) {
                            splashOverlay.setAlpha(1f);
                            splashOverlay.setVisibility(View.VISIBLE);
                        }
                        handler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (webView != null && !isFinishing()) {
                                    webView.stopLoading();
                                    webView.loadUrl(retryUrl);
                                }
                            }
                        }, 280);
                        return;
                    }
                    hideSplashOverlay();
                    String errMsg = t("Gagal memuat ", "Failed to load ") + allowedHost + "\n(" + desc + ")";
                    if (dohBypassActive) {
                        String dohErr = DohResolver.getLastError();
                        if (dohErr != null && dohErr.length() > 0) {
                            errMsg += "\n" + dohErr;
                        }
                        errMsg += "\n[DoH=ON, API=" + Build.VERSION.SDK_INT + "]";
                    } else {
                        errMsg += "\n[DoH=OFF, API=" + Build.VERSION.SDK_INT + "]";
                    }
                    showErrorOverlay(errMsg);
                }
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler sslHandler, SslError error) {
                sslHandler.cancel();
                String url = (error != null) ? error.getUrl() : "";
                Uri errUri = (url != null && url.length() > 0) ? Uri.parse(url) : null;
                if (isAllowedHostUri(errUri)) {
                    if (!dohBypassActive && !dohAutoRetried) {
                        dohBypassActive = true;
                        dohAutoRetried = true;
                        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putBoolean(KEY_DOH_BYPASS, true).apply();
                        final String retryUrl = url.startsWith("http") ? url : currentHomeUrl;
                        Toast.makeText(MainActivity.this,
                                t("Blokir DNS ISP terdeteksi — mengaktifkan DoH otomatis...", "ISP DNS block detected — enabling auto DoH..."),
                                Toast.LENGTH_SHORT).show();
                        if (splashOverlay != null) {
                            splashOverlay.setAlpha(1f);
                            splashOverlay.setVisibility(View.VISIBLE);
                        }
                        handler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (webView != null && !isFinishing()) {
                                    webView.stopLoading();
                                    webView.loadUrl(retryUrl);
                                }
                            }
                        }, 280);
                        return;
                    }
                    hideSplashOverlay();
                    showErrorOverlay(t("Sertifikat SSL ditolak untuk ", "SSL certificate rejected for ") + allowedHost
                            + t("\nPeriksa tanggal/jam Smart TV atau update Android System WebView.", "\nCheck your Smart TV date/time or update Android System WebView."));
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                Log.w(TAG, "WebView render process gone, recovering...");
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (customView != null) {
                                exitFullscreenVideo();
                            }
                            nativePlayerActive = false;
                            if (webView != null && rootLayout != null) {
                                int idx = rootLayout.indexOfChild(webView);
                                rootLayout.removeView(webView);
                                webView.destroy();
                                webView = new WebView(MainActivity.this);
                                webView.setBackgroundColor(Color.parseColor("#0A0A0A"));
                                webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
                                }
                                webView.setLayoutParams(new FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT));
                                rootLayout.addView(webView, Math.max(0, idx));
                                configureWebView();
                                webView.loadUrl((latestPageUrl != null && latestPageUrl.startsWith("http")) ? latestPageUrl : currentHomeUrl);
                            }
                        } catch (Exception ignored) {}
                    }
                });
                return true;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onReceivedTitle(WebView view, String title) {
                super.onReceivedTitle(view, title);
                if (title != null && title.trim().length() > 0) {
                    latestPageTitle = title;
                }
            }

            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (newProgress < 100) {
                    progressBar.setVisibility(View.VISIBLE);
                    progressBar.setProgress(newProgress);
                } else {
                    progressBar.setVisibility(View.GONE);
                }
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customView = view;
                customViewCallback = callback;
                fullscreenContainer.removeAllViews();
                fullscreenContainer.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                fullscreenContainer.setVisibility(View.VISIBLE);
                webView.setVisibility(View.GONE);
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                applyImmersiveUi();
            }

            @Override
            public void onHideCustomView() {
                exitFullscreenVideo();
            }
        });
    }

    private void updateWebViewUserAgent() {
        WebSettings s = webView.getSettings();
        if (isTvMode) {
            s.setUserAgentString(DESKTOP_UA);
        } else {
            s.setUserAgentString(WebSettings.getDefaultUserAgent(this));
        }
    }

    private void applyTvViewportScale() {
        if (isTvMode) {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            int landscapeWidthPx = Math.max(dm.widthPixels, dm.heightPixels);
            int scalePercent = Math.max(25, (int) Math.floor((landscapeWidthPx * 100.0) / 1280.0));
            webView.setInitialScale(scalePercent);
        } else {
            webView.setInitialScale(0);
        }
    }

    private void exitFullscreenVideo() {
        if (customView == null) return;
        fullscreenContainer.removeAllViews();
        fullscreenContainer.setVisibility(View.GONE);
        webView.setVisibility(View.VISIBLE);
        customView = null;
        if (customViewCallback != null) {
            customViewCallback.onCustomViewHidden();
            customViewCallback = null;
        }
        applyOrientationForMode();
        applyImmersiveUi();
    }

    private void buildQuickMenu() {
        float d = getResources().getDisplayMetrics().density;

        quickMenuOverlay = new LinearLayout(this);
        quickMenuOverlay.setOrientation(LinearLayout.VERTICAL);
        quickMenuOverlay.setGravity(Gravity.CENTER);
        quickMenuOverlay.setBackgroundColor(Color.parseColor("#CC000000"));
        quickMenuOverlay.setVisibility(View.GONE);
        quickMenuOverlay.setClickable(true);
        quickMenuOverlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        quickMenuOverlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideQuickMenu();
            }
        });

        LinearLayout card = new LinearLayout(this);
        quickMenuCard = card;
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (14 * d);
        card.setPadding(pad, (int) (12 * d), pad, (int) (12 * d));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.parseColor("#141814"));
        cardBg.setCornerRadius(14 * d);
        cardBg.setStroke((int) (1.5f * d), Color.parseColor("#95FF50"));
        card.setBackground(cardBg);

        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                (int) (320 * d),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        card.setLayoutParams(cardParams);

        quickMenuTitleView = new TextView(this);
        quickMenuTitleView.setText(t("CineJoy TV v3.4 - Menu Cepat", "CineJoy TV v3.4 - Quick Menu"));
        quickMenuTitleView.setTextColor(Color.parseColor("#95FF50"));
        quickMenuTitleView.setTextSize(15.5f);
        quickMenuTitleView.setTypeface(null, android.graphics.Typeface.BOLD);
        quickMenuTitleView.setPadding(0, 0, 0, (int) (8 * d));
        quickMenuTitleView.setGravity(Gravity.CENTER);
        card.addView(quickMenuTitleView);

        quickMenuBody = new LinearLayout(this);
        quickMenuBody.setOrientation(LinearLayout.VERTICAL);
        quickMenuBody.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(quickMenuBody);

        btnCursorToggle = createMenuButton("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean next = !cursorOverlay.isCursorVisible();
                cursorOverlay.setCursorVisible(next);
                updateQuickMenuLabels();
                hideQuickMenu();
                Toast.makeText(MainActivity.this,
                        next ? t("Kursor Darurat AKTIF (OK = klik)", "Virtual Cursor ON (OK = click)")
                             : t("Kembali ke Navigasi Netflix (D-Pad)", "Back to Netflix Navigation (D-Pad)"),
                        Toast.LENGTH_SHORT).show();
            }
        });
        card.addView(btnCursorToggle);

        btnModeToggle = createMenuButton("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setTvModeOverride(!isTvMode);
            }
        });
        card.addView(btnModeToggle);

        btnLangToggle = createMenuButton("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                isEnglishUi = !isEnglishUi;
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                        .edit().putString(KEY_UI_LANG, isEnglishUi ? "en" : "id").apply();
                updateQuickMenuLabels();
                Toast.makeText(MainActivity.this,
                        t("Bahasa UI: Indonesia", "UI Language: English"),
                        Toast.LENGTH_SHORT).show();
            }
        });
        card.addView(btnLangToggle);

        btnDohToggle = createMenuButton("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dohBypassActive = !dohBypassActive;
                dohAutoRetried = false;
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                        .edit().putBoolean(KEY_DOH_BYPASS, dohBypassActive).apply();
                updateQuickMenuLabels();
                hideQuickMenu();
                Toast.makeText(MainActivity.this,
                        dohBypassActive
                                ? t("Auto DoH AKTIF (Bypass DNS ISP)", "Auto DoH ON (Bypass ISP DNS)")
                                : t("Auto DoH MATI (DNS Standar)", "Auto DoH OFF (Standard DNS)"),
                        Toast.LENGTH_SHORT).show();
                webView.reload();
            }
        });
        card.addView(btnDohToggle);

        btnSendToTv = createMenuButton("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideQuickMenu();
                triggerSendToTv();
            }
        });
        card.addView(btnSendToTv);

        btnSyncHistory = createMenuButton("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideQuickMenu();
                triggerSyncHistoryWithTv();
            }
        });
        card.addView(btnSyncHistory);

        btnClearCache = createMenuButton("Bersihkan Cache", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearWebViewCacheNow();
                updateQuickMenuLabels();
                hideQuickMenu();
            }
        });
        card.addView(btnClearCache);

        btnReloadMenu = createMenuButton(t("Muat Ulang (Reload)", "Reload Page"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideQuickMenu();
                webView.reload();
            }
        });
        card.addView(btnReloadMenu);

        btnHomeMenu = createMenuButton(t("Beranda (Home)", "Home"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideQuickMenu();
                webView.loadUrl(currentHomeUrl);
            }
        });
        card.addView(btnHomeMenu);

        btnUrlMenu = createMenuButton(t("Ganti URL / Domain", "Change URL / Domain"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideQuickMenu();
                showChangeUrlDialog();
            }
        });
        card.addView(btnUrlMenu);

        btnCheckUpdate = createMenuButton(t("Cek Update (v3.4)", "Check Update (v3.4)"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideQuickMenu();
                AppUpdater.checkForUpdate(MainActivity.this, isEnglishUi, false);
            }
        });
        card.addView(btnCheckUpdate);

        btnCloseMenu = createMenuButton(t("Tutup Menu", "Close Menu"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideQuickMenu();
            }
        });
        card.addView(btnCloseMenu);

        btnExitMenu = createMenuButton(t("Keluar Aplikasi", "Exit App"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        card.addView(btnExitMenu);

        android.widget.ScrollView scrollWrap = new android.widget.ScrollView(this);
        scrollWrap.setFillViewport(false);
        scrollWrap.setVerticalScrollBarEnabled(true);
        int margin = (int) (14 * d);
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        scrollParams.gravity = Gravity.CENTER;
        scrollParams.setMargins(margin, margin, margin, margin);
        scrollWrap.setLayoutParams(scrollParams);
        scrollWrap.addView(card);

        quickMenuOverlay.addView(scrollWrap);
        rootLayout.addView(quickMenuOverlay);
        updateQuickMenuLabels();
        relayoutQuickMenuButtons();
    }

    private void relayoutQuickMenuButtons() {
        if (quickMenuBody == null || quickMenuCard == null) return;
        float d = getResources().getDisplayMetrics().density;
        int wPx = getResources().getDisplayMetrics().widthPixels;
        int hPx = getResources().getDisplayMetrics().heightPixels;
        boolean isLand = wPx > hPx;

        // Detach all menu buttons from previous parents
        Button[] allBtns = new Button[] {
                btnCursorToggle, btnModeToggle, btnLangToggle, btnDohToggle,
                btnSendToTv, btnSyncHistory, btnClearCache, btnReloadMenu,
                btnHomeMenu, btnUrlMenu, btnCheckUpdate, btnCloseMenu, btnExitMenu
        };
        java.util.List<Button> visibleBtns = new java.util.ArrayList<Button>();
        for (Button b : allBtns) {
            if (b == null) continue;
            if (b.getParent() instanceof ViewGroup) {
                ((ViewGroup) b.getParent()).removeView(b);
            }
            if (b.getVisibility() == View.VISIBLE) {
                visibleBtns.add(b);
            }
        }
        quickMenuBody.removeAllViews();

        // Update card width: 2-column compact card in landscape so ALL items fit cleanly on screen
        int cardW = isLand ? Math.min((int) (560 * d), (int) (wPx * 0.88f)) : Math.min((int) (316 * d), (int) (wPx * 0.90f));
        ViewGroup.LayoutParams clp = quickMenuCard.getLayoutParams();
        if (clp != null) {
            clp.width = cardW;
            quickMenuCard.setLayoutParams(clp);
        }

        if (isLand) {
            int gap = (int) (8 * d);
            for (int i = 0; i < visibleBtns.size(); i += 2) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.topMargin = (int) (5 * d);
                row.setLayoutParams(rlp);

                Button left = visibleBtns.get(i);
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                llp.topMargin = 0;
                if (i + 1 < visibleBtns.size()) {
                    llp.rightMargin = gap / 2;
                }
                left.setLayoutParams(llp);
                row.addView(left);

                if (i + 1 < visibleBtns.size()) {
                    Button right = visibleBtns.get(i + 1);
                    LinearLayout.LayoutParams rblp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    rblp.topMargin = 0;
                    rblp.leftMargin = gap / 2;
                    right.setLayoutParams(rblp);
                    row.addView(right);
                }
                quickMenuBody.addView(row);
            }
        } else {
            for (Button b : visibleBtns) {
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                blp.topMargin = (int) (5 * d);
                b.setLayoutParams(blp);
                quickMenuBody.addView(b);
            }
        }
    }

    private Button createMenuButton(String text, View.OnClickListener listener) {
        final float d = getResources().getDisplayMetrics().density;
        final Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(13.5f);
        btn.setSingleLine(true);
        btn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        btn.setGravity(Gravity.CENTER);
        btn.setIncludeFontPadding(true);
        btn.setMinHeight(0);
        btn.setMinimumHeight(0);
        btn.setPadding((int) (12 * d), (int) (8 * d), (int) (12 * d), (int) (8 * d));
        btn.setFocusable(true);
        btn.setFocusableInTouchMode(false);
        btn.setStateListAnimator(null);

        final GradientDrawable normalBg = new GradientDrawable();
        normalBg.setColor(Color.parseColor("#222822"));
        normalBg.setCornerRadius(8 * d);

        final GradientDrawable focusBg = new GradientDrawable();
        focusBg.setColor(Color.parseColor("#2B4022"));
        focusBg.setCornerRadius(8 * d);
        focusBg.setStroke((int) (2.5f * d), Color.parseColor("#95FF50"));

        btn.setBackground(normalBg);
        btn.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                btn.setBackground(hasFocus ? focusBg : normalBg);
                btn.setTextColor(hasFocus ? Color.parseColor("#95FF50") : Color.WHITE);
            }
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (5 * d);
        btn.setLayoutParams(lp);
        btn.setOnClickListener(listener);
        return btn;
    }

    private String t(String id, String en) {
        return isEnglishUi ? en : id;
    }

    private void updateQuickMenuLabels() {
        if (quickMenuTitleView != null) {
            quickMenuTitleView.setText(t("CineJoy TV v3.4 - Menu Cepat", "CineJoy TV v3.4 - Quick Menu"));
        }
        if (phoneMenuButton != null) {
            // On Phones/Tablets, ALWAYS keep the floating ≡ button accessible even in TV Preview Mode
            // so the user can easily switch back to Phone Mode without a physical TV remote Menu key!
            phoneMenuButton.setVisibility(View.VISIBLE);
            phoneMenuButton.setAlpha(isTvMode ? 0.65f : 1.0f);
        }
        if (btnCursorToggle != null) {
            btnCursorToggle.setVisibility(isTvMode ? View.VISIBLE : View.GONE);
            btnCursorToggle.setText(cursorOverlay.isCursorVisible()
                    ? t("Kursor Darurat: AKTIF (Matikan)", "Virtual Cursor: ON (Disable)")
                    : t("Kursor Darurat: MATI (Aktifkan)", "Virtual Cursor: OFF (Enable)"));
        }
        if (btnModeToggle != null) {
            btnModeToggle.setText(isTvMode
                    ? t("Mode Tampilan: TV (Ganti ke HP)", "Display Mode: TV (Switch to Phone)")
                    : t("Mode Tampilan: HP (Simulasi TV)", "Display Mode: Phone (TV Preview)"));
        }
        if (btnLangToggle != null) {
            btnLangToggle.setText(isEnglishUi
                    ? "UI Language: English (Switch to ID)"
                    : "Bahasa UI: Indonesia (Ganti ke EN)");
        }
        if (btnDohToggle != null) {
            btnDohToggle.setText(dohBypassActive
                    ? t("Auto DoH: AKTIF (Bypass ISP)", "Auto DoH: ON (ISP Bypass)")
                    : t("Auto DoH: MATI (DNS Standar)", "Auto DoH: OFF (Standard DNS)"));
        }
        if (btnSendToTv != null) {
            btnSendToTv.setVisibility(isTvMode ? View.GONE : View.VISIBLE);
            btnSendToTv.setText(t("Kirim Halaman Ini ke TV", "Send This Page to TV"));
        }
        if (btnSyncHistory != null) {
            btnSyncHistory.setVisibility(isTvMode ? View.GONE : View.VISIBLE);
            btnSyncHistory.setText(t("Sinkron Riwayat (HP <-> TV)", "Sync Watch History (Phone <-> TV)"));
        }
        if (btnClearCache != null) {
            if (cachedAppCacheMb >= 0L) {
                btnClearCache.setText(t("Bersihkan Cache (" + cachedAppCacheMb + " MB)", "Clear Cache (" + cachedAppCacheMb + " MB)"));
            } else {
                btnClearCache.setText(t("Bersihkan Cache (...)", "Clear Cache (...)"));
            }
            refreshCacheSizeAsync();
        }
        if (btnReloadMenu != null) btnReloadMenu.setText(t("Muat Ulang (Reload)", "Reload Page"));
        if (btnHomeMenu != null) btnHomeMenu.setText(t("Beranda (Home)", "Home"));
        if (btnUrlMenu != null) btnUrlMenu.setText(t("Ganti URL / Domain", "Change URL / Domain"));
        if (btnCheckUpdate != null) btnCheckUpdate.setText(t("Cek Update (v3.4)", "Check Update (v3.4)"));
        if (btnCloseMenu != null) btnCloseMenu.setText(t("Tutup Menu", "Close Menu"));
        if (btnExitMenu != null) btnExitMenu.setText(t("Keluar Aplikasi", "Exit App"));
        if (errorTitleView != null) errorTitleView.setText(t("Tidak Dapat Terhubung", "Connection Failed"));
        if (btnRetryError != null) btnRetryError.setText(t("Coba Lagi (Reload)", "Retry (Reload)"));
        if (btnErrorChangeUrl != null) btnErrorChangeUrl.setText(t("Ganti URL / Domain", "Change URL / Domain"));
    }

    private long getAppCacheBytes(Context appCtx) {
        long total = folderSize(appCtx.getCacheDir());
        java.io.File webviewDir = appCtx.getDir("webview", MODE_PRIVATE);
        total += folderSize(new java.io.File(webviewDir, "Cache"));
        total += folderSize(new java.io.File(webviewDir, "Default/Cache"));
        total += folderSize(new java.io.File(webviewDir, "Code Cache"));
        total += folderSize(new java.io.File(webviewDir, "Default/Code Cache"));
        return total;
    }

    private void refreshCacheSizeAsync() {
        final Context appCtx = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final long mb = Math.max(0L, getAppCacheBytes(appCtx) / (1024L * 1024L));
                    cachedAppCacheMb = mb;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (btnClearCache != null && !isFinishing() && !isDestroyed()) {
                                btnClearCache.setText(t("Bersihkan Cache (" + mb + " MB)", "Clear Cache (" + mb + " MB)"));
                            }
                        }
                    });
                } catch (Exception ignored) {}
            }
        }).start();
    }

    private long folderSize(java.io.File dir) {
        if (dir == null || !dir.exists()) return 0L;
        if (dir.isFile()) return dir.length();
        long sum = 0L;
        java.io.File[] files = dir.listFiles();
        if (files != null) {
            for (java.io.File f : files) {
                sum += folderSize(f);
            }
        }
        return sum;
    }

    private void deleteFolderContents(java.io.File dir) {
        if (dir == null || !dir.exists()) return;
        java.io.File[] files = dir.listFiles();
        if (files != null) {
            for (java.io.File f : files) {
                if (f.isDirectory()) {
                    deleteFolderContents(f);
                }
                f.delete();
            }
        }
    }

    private void clearWebViewCacheNow() {
        try {
            if (webView != null) {
                webView.clearCache(true);
            }
        } catch (Exception ignored) {}
        cachedAppCacheMb = 0L;
        final Context appCtx = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                // Only manually delete app-owned cacheDir (doh_immutable, etc.); let Chromium manage its own Cache safely
                deleteFolderContents(appCtx.getCacheDir());
                refreshCacheSizeAsync();
            }
        }).start();
        Toast.makeText(this, t("Cache dibersihkan (Watch History tetap aman)", "Cache cleared (Watch History preserved)"), Toast.LENGTH_SHORT).show();
    }

    private void trimCacheIfNeededAsync(final long maxBytes) {
        final Context appCtx = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (folderSize(appCtx.getCacheDir()) > maxBytes) {
                        deleteFolderContents(appCtx.getCacheDir());
                    }
                } catch (Exception ignored) {}
            }
        }).start();
    }

    private void toggleQuickMenu() {
        if (quickMenuOverlay.getVisibility() == View.VISIBLE) {
            hideQuickMenu();
        } else {
            updateQuickMenuLabels();
            relayoutQuickMenuButtons();
            quickMenuOverlay.setVisibility(View.VISIBLE);
            if (isTvMode && btnCursorToggle.getVisibility() == View.VISIBLE) {
                btnCursorToggle.requestFocus();
            } else {
                btnModeToggle.requestFocus();
            }
        }
    }

    private void hideQuickMenu() {
        quickMenuOverlay.setVisibility(View.GONE);
        webView.requestFocus();
    }

    private void showChangeUrlDialog() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setText(currentHomeUrl);
        input.setSelection(input.getText().length());
        input.setSingleLine(true);

        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(pad, pad / 2, pad, 0);
        wrap.addView(input);

        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(t("Ganti URL / Domain", "Change URL / Domain"))
                .setMessage(t("Masukkan alamat baru jika domain berubah (misal: cinejoy.to):", "Enter a new domain if the site moves (e.g. cinejoy.to):"))
                .setView(wrap)
                .setPositiveButton(t("Simpan", "Save"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        saveAndLoadHomeUrl(input.getText().toString());
                    }
                })
                .setNeutralButton("Reset Default", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        saveAndLoadHomeUrl(DEFAULT_HOME_URL);
                    }
                })
                .setNegativeButton(t("Batal", "Cancel"), null)
                .show();
    }

    private void buildSplashOverlay() {
        float d = getResources().getDisplayMetrics().density;
        splashOverlay = new LinearLayout(this);
        splashOverlay.setOrientation(LinearLayout.VERTICAL);
        splashOverlay.setGravity(Gravity.CENTER);
        splashOverlay.setBackgroundColor(Color.BLACK);
        splashOverlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        android.widget.ImageView logo = new android.widget.ImageView(this);
        logo.setImageResource(R.drawable.tv_banner);
        logo.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams((int) (240 * d), (int) (135 * d));
        logo.setLayoutParams(lp);
        logo.setAlpha(0f);
        logo.setScaleX(0.92f);
        logo.setScaleY(0.92f);
        logo.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(320).start();
        splashOverlay.addView(logo);

        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#95FF50")));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams((int) (150 * d), (int) (4 * d));
        sp.topMargin = (int) (12 * d);
        bar.setLayoutParams(sp);
        splashOverlay.addView(bar);

        rootLayout.addView(splashOverlay);
        // Safety fallback: auto-hide splash after 8s even on slow networks
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                hideSplashOverlay();
            }
        }, 8000);
    }

    private void hideSplashOverlay() {
        if (splashOverlay != null && splashOverlay.getVisibility() == View.VISIBLE) {
            splashOverlay.animate().alpha(0f).setDuration(220).withEndAction(new Runnable() {
                @Override
                public void run() {
                    if (splashOverlay != null) {
                        splashOverlay.setVisibility(View.GONE);
                    }
                }
            }).start();
        }
    }

    private void buildErrorOverlay() {
        float d = getResources().getDisplayMetrics().density;
        errorOverlay = new LinearLayout(this);
        errorOverlay.setOrientation(LinearLayout.VERTICAL);
        errorOverlay.setGravity(Gravity.CENTER);
        errorOverlay.setBackgroundColor(Color.parseColor("#F20A0D0A"));
        errorOverlay.setVisibility(View.GONE);
        errorOverlay.setClickable(true);
        errorOverlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * d);
        card.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#141814"));
        bg.setCornerRadius(14 * d);
        bg.setStroke((int) (1.5f * d), Color.parseColor("#95FF50"));
        card.setBackground(bg);
        card.setLayoutParams(new LinearLayout.LayoutParams((int) (320 * d), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        errorTitleView = title;
        title.setText(t("Tidak Dapat Terhubung", "Connection Failed"));
        title.setTextColor(Color.parseColor("#95FF50"));
        title.setTextSize(18f);
        title.setGravity(Gravity.CENTER);
        card.addView(title);

        errorMessageView = new TextView(this);
        errorMessageView.setTextColor(Color.parseColor("#CCCCCC"));
        errorMessageView.setTextSize(13f);
        errorMessageView.setGravity(Gravity.CENTER);
        errorMessageView.setPadding(0, (int) (8 * d), 0, (int) (12 * d));
        card.addView(errorMessageView);

        btnRetryError = createMenuButton(t("Coba Lagi (Reload)", "Retry (Reload)"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideErrorOverlay();
                dohAutoRetried = false;
                DohResolver.invalidate(MainActivity.this, allowedHost);
                DohResolver.clearLastError();
                webView.loadUrl(currentHomeUrl);
            }
        });
        card.addView(btnRetryError);

        btnErrorChangeUrl = createMenuButton(t("Ganti URL / Domain", "Change URL / Domain"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideErrorOverlay();
                showChangeUrlDialog();
            }
        });
        card.addView(btnErrorChangeUrl);

        errorOverlay.addView(card);
        rootLayout.addView(errorOverlay);
    }

    private void showErrorOverlay(String msg) {
        if (errorMessageView != null) errorMessageView.setText(msg);
        if (errorOverlay != null) {
            errorOverlay.setVisibility(View.VISIBLE);
            if (btnRetryError != null) btnRetryError.requestFocus();
        }
    }

    private void hideErrorOverlay() {
        if (errorOverlay != null) {
            errorOverlay.setVisibility(View.GONE);
        }
    }

    private void addPhoneMenuButton() {
        float d = getResources().getDisplayMetrics().density;
        TextView btn = new TextView(this);
        btn.setText("≡");
        btn.setTextColor(Color.parseColor("#B395FF50"));
        btn.setTextSize(16f);
        btn.setGravity(Gravity.CENTER);
        btn.setFocusable(false);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.parseColor("#AA121612"));
        bg.setStroke((int) (1.2f * d), Color.parseColor("#AA95FF50"));
        btn.setBackground(bg);

        int size = (int) (36 * d);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        lp.rightMargin = (int) (12 * d);
        lp.bottomMargin = (int) (88 * d);
        btn.setLayoutParams(lp);
        phoneMenuButton = btn;
        btn.setVisibility(View.VISIBLE);
        btn.setAlpha(isTvMode ? 0.65f : 1.0f);
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleQuickMenu();
            }
        });
        // Add below quickMenuOverlay so menu covers it when open
        int menuIdx = rootLayout.indexOfChild(quickMenuOverlay);
        rootLayout.addView(btn, menuIdx >= 0 ? menuIdx : rootLayout.getChildCount());
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode();
        int action = event.getAction();

        // Menu / Info key always toggles Quick Menu
        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_INFO) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                toggleQuickMenu();
            }
            return true;
        }

        // Long-press Back opens Quick Menu (works on remotes without Menu button + on Phones)
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    backLongPressed = false;
                    handler.postDelayed(backLongPressRunnable, 600);
                }
                return true;
            } else if (action == KeyEvent.ACTION_UP) {
                handler.removeCallbacks(backLongPressRunnable);
                if (!backLongPressed && !event.isCanceled()) {
                    handleShortBackPress();
                }
                return true;
            }
        }

        // If Quick Menu or Error Overlay is open, let native Android D-Pad focus handle buttons
        if (quickMenuOverlay.getVisibility() == View.VISIBLE
                || (errorOverlay != null && errorOverlay.getVisibility() == View.VISIBLE)) {
            return super.dispatchKeyEvent(event);
        }

        // Media playback remote keys (work in both TV and Phone modes)
        if (action == KeyEvent.ACTION_DOWN) {
            if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                    || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY
                    || keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                evalJs("window.__cjNav && window.__cjNav.media('playpause')");
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MEDIA_REWIND) {
                evalJs("window.__cjNav && window.__cjNav.media('rewind')");
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
                evalJs("window.__cjNav && window.__cjNav.media('forward')");
                return true;
            }
        }

        // TV Mode D-Pad navigation
        if (isTvMode) {
            // Emergency Virtual Cursor mode
            if (cursorOverlay.isCursorVisible()) {
                if (handleCursorKey(keyCode, action)) {
                    return true;
                }
            } else {
                // Netflix-style Spatial Navigation mode
                if (action == KeyEvent.ACTION_DOWN) {
                    String dir = null;
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP) dir = "up";
                    else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) dir = "down";
                    else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) dir = "left";
                    else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) dir = "right";

                    if (dir != null) {
                        evalJs("window.__cjNav && window.__cjNav.move('" + dir + "')");
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                        webView.evaluateJavascript("window.__cjNav ? window.__cjNav.ok() : ''", new ValueCallback<String>() {
                            @Override
                            public void onReceiveValue(String value) {
                                if (value == null) return;
                                String clean = value.replace("\"", "").trim();
                                if (clean.startsWith("input:")) {
                                    // Trigger real touch + IME so Android TV Leanback keyboard pops up reliably!
                                    try {
                                        String[] parts = clean.substring(6).split(",");
                                        float rx = Float.parseFloat(parts[0]);
                                        float ry = Float.parseFloat(parts[1]);
                                        float px = rx * webView.getWidth();
                                        float py = ry * webView.getHeight();
                                        webView.requestFocus();
                                        simulateTouchClick(px, py);
                                        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                                        if (imm != null) {
                                            imm.showSoftInput(webView, InputMethodManager.SHOW_IMPLICIT);
                                        }
                                    } catch (Exception ignored) {}
                                } else if (clean.equals("blur")) {
                                    InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                                    if (imm != null) {
                                        imm.hideSoftInputFromWindow(webView.getWindowToken(), 0);
                                    }
                                }
                            }
                        });
                        return true;
                    }
                } else if (action == KeyEvent.ACTION_UP) {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP
                            || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                            || keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                            || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                            || keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                            || keyCode == KeyEvent.KEYCODE_ENTER) {
                        return true;
                    }
                }
            }
        }

        return super.dispatchKeyEvent(event);
    }

    private boolean handleCursorKey(int keyCode, int action) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP
                || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                || keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (action == KeyEvent.ACTION_DOWN) {
                long now = SystemClock.uptimeMillis();
                if (now - lastDpadMoveTime < 180) {
                    cursorStepMultiplier = Math.min(3.5f, cursorStepMultiplier + 0.35f);
                } else {
                    cursorStepMultiplier = 1f;
                }
                lastDpadMoveTime = now;

                float baseStep = 18f * getResources().getDisplayMetrics().density * cursorStepMultiplier;
                float dx = 0f, dy = 0f;
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) dx = -baseStep;
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) dx = baseStep;
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) dy = -baseStep;
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) dy = baseStep;

                cursorOverlay.moveBy(dx, dy);

                // Edge auto-scroll
                int h = cursorOverlay.getHeight();
                if (cursorOverlay.getCursorY() > h - 60 && dy > 0) {
                    evalJs("window.scrollBy(0, 140)");
                } else if (cursorOverlay.getCursorY() < 60 && dy < 0) {
                    evalJs("window.scrollBy(0, -140)");
                }
            }
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (action == KeyEvent.ACTION_DOWN) {
                cursorOverlay.flashClick();
                simulateTouchClick(cursorOverlay.getCursorX(), cursorOverlay.getCursorY());
            }
            return true;
        }
        return false;
    }

    private void simulateTouchClick(float x, float y) {
        long downTime = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent up = MotionEvent.obtain(downTime, downTime + 45, MotionEvent.ACTION_UP, x, y, 0);
        View target = (customView != null) ? fullscreenContainer : webView;
        target.dispatchTouchEvent(down);
        target.dispatchTouchEvent(up);
        down.recycle();
        up.recycle();
    }

    private void handleShortBackPress() {
        if (quickMenuOverlay.getVisibility() == View.VISIBLE) {
            hideQuickMenu();
            return;
        }
        if (errorOverlay != null && errorOverlay.getVisibility() == View.VISIBLE) {
            hideErrorOverlay();
            return;
        }
        if (customView != null) {
            exitFullscreenVideo();
            return;
        }
        // Always check web modals / SPA route first (works in both TV and Phone modes!)
        final boolean useSpaHomeLink = pendingSpaHomeNav;
        pendingSpaHomeNav = false;
        String jsCheckBack = "(function(){"
                + "if(window.__cjNav && window.__cjNav.back()==='handled') return 'handled';"
                + "var dlg = document.querySelector('[role=\"dialog\"], [aria-modal=\"true\"]');"
                + "if(dlg){ var cb = dlg.querySelector('button[aria-label=\"Close\"], button[aria-label=\"close\"]');"
                + "  if(cb){ cb.click(); return 'handled'; }"
                + "  try{ document.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',code:'Escape',keyCode:27,bubbles:true})); return 'handled'; }catch(e){}"
                + "}"
                + "var p = location.pathname || '/';"
                + "var isHome = (p === '/' || p === '' || p === '/index.html') && (!location.search || location.search === '');"
                + "if (!isHome) {"
                + (useSpaHomeLink
                    ? "  var hl = document.querySelector('a.nav-item[href=\"/\"], a[href=\"/\"]');"
                      + "  if (hl && (p.indexOf('/movie/') === 0 || p.indexOf('/series/') === 0)) { hl.click(); setTimeout(function(){if(window.__cjRenderContinueWatching)window.__cjRenderContinueWatching();}, 450); return 'nav_back'; }"
                    : "")
                + "  var before = location.href;"
                + "  if (window.history.length > 1) { window.history.back(); }"
                + "  setTimeout(function(){ if(location.href === before) { location.href = '/'; } }, 350);"
                + "  return 'nav_back';"
                + "}"
                + "return 'at_home';"
                + "})()";

        webView.evaluateJavascript(jsCheckBack, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                if (value != null && (value.contains("handled") || value.contains("nav_back"))) {
                    return;
                }
                // Only allow exiting the app when truly on the Home screen!
                long now = System.currentTimeMillis();
                if (now - lastBackPressTime < 2000) {
                    finish();
                } else {
                    lastBackPressTime = now;
                    Toast.makeText(MainActivity.this,
                            t("Tekan Back sekali lagi untuk keluar", "Press Back again to exit"),
                            Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    private void tryLaunchNativePlayer(final String streamUrl) {
        synchronized (playerLaunchLock) {
            if (nativePlayerActive) {
                return;
            }
            final String page = latestPageUrl;
            if (page != null && page.equals(webFallbackWatchPage)) {
                return; // User/auto fallback requested WebView player for this page
            }
            if (page != null && page.equals(lastLaunchedWatchPage)) {
                return; // Already launched native player for this watch page
            }
            nativePlayerActive = true;
            lastLaunchedWatchPage = (page != null) ? page : streamUrl;
        }

        handler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (webView == null || isFinishing()) {
                        nativePlayerActive = false;
                        return;
                    }
                    String liveUrl = webView.getUrl();
                    if (liveUrl != null && liveUrl.length() > 0) {
                        latestPageUrl = liveUrl;
                        lastLaunchedWatchPage = liveUrl;
                    }
                    String liveTitle = webView.getTitle();
                    if (liveTitle != null && liveTitle.trim().length() > 0) {
                        latestPageTitle = liveTitle;
                    }
                    // Stop WebView video & JS timers immediately so slow TV CPU/RAM goes 100% to ExoPlayer
                    webView.evaluateJavascript(
                            "(function(){var vs=document.querySelectorAll('video');for(var i=0;i<vs.length;i++){try{vs[i].pause();vs[i].removeAttribute('src');vs[i].load();}catch(e){}}})()",
                            null);
                    webView.onPause();
                    webView.pauseTimers();

                    Intent intent = new Intent(MainActivity.this, NativePlayerActivity.class);
                    intent.putExtra(NativePlayerActivity.EXTRA_STREAM_URL, streamUrl);
                    intent.putExtra(NativePlayerActivity.EXTRA_PAGE_URL, latestPageUrl);
                    intent.putExtra(NativePlayerActivity.EXTRA_TITLE, latestPageTitle);
                    intent.putExtra(NativePlayerActivity.EXTRA_REFERER, currentHomeUrl);
                    intent.putExtra("is_tv_mode", isTvMode);
                    intent.putExtra("doh_bypass", dohBypassActive);
                    startActivityForResult(intent, REQ_NATIVE_PLAYER);
                } catch (Exception e) {
                    nativePlayerActive = false;
                    Log.e(TAG, "Failed launching NativePlayerActivity", e);
                }
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_NATIVE_PLAYER) {
            if (webView != null) {
                webView.resumeTimers();
                webView.onResume();
                final String current = (webView.getUrl() != null) ? webView.getUrl() : latestPageUrl;
                long posSec = (data != null) ? data.getLongExtra(NativePlayerActivity.EXTRA_WATCHED_POS_SEC, 0L) : 0L;
                long durSec = (data != null) ? data.getLongExtra(NativePlayerActivity.EXTRA_WATCHED_DUR_SEC, 0L) : 0L;
                final String nextEpUrl = (data != null) ? data.getStringExtra("next_episode_url") : null;

                if (current != null && current.contains("/watch/")) {
                    // Keep nativePlayerActive=true & lastLaunchedWatchPage locked while leaving /watch/
                    // so the resumed WebView cannot re-trigger NativePlayerActivity in a loop!
                    lastLaunchedWatchPage = current;
                    webView.setVisibility(View.INVISIBLE);

                    final String targetDetail = buildDetailUrlFromWatch(current);
                    final boolean goingToNextEp = (nextEpUrl != null && nextEpUrl.startsWith("http"));
                    final String destUrl = goingToNextEp
                            ? nextEpUrl
                            : ((targetDetail != null) ? targetDetail : currentHomeUrl);
                    final Runnable navigateAfterSave = new Runnable() {
                        private boolean navigated = false;
                        @Override
                        public void run() {
                            if (navigated || webView == null) return;
                            navigated = true;
                            webView.stopLoading();
                            if (goingToNextEp) {
                                lastLaunchedWatchPage = "";
                            }
                            nativePlayerActive = false;
                            webView.loadUrl(destUrl);
                            // Safety fallback: ensure visible after 3.5s even on slow network
                            handler.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    if (webView != null && webView.getVisibility() != View.VISIBLE) {
                                        webView.setVisibility(View.VISIBLE);
                                    }
                                }
                            }, 3500);
                        }
                    };

                    // Write watched progress to localStorage["Cinejoy::Progress"] and ONLY navigate after JS callback confirms write!
                    String jsSave = (posSec > 5 && durSec > 30)
                            ? buildCinejoyProgressJs(current, latestPageTitle, posSec, durSec)
                            : null;
                    if (jsSave != null) {
                        pendingSpaHomeNav = true;
                        webView.evaluateJavascript(jsSave, new ValueCallback<String>() {
                            @Override
                            public void onReceiveValue(String value) {
                                navigateAfterSave.run();
                            }
                        });
                        // Safety fallback if evaluateJavascript callback is delayed
                        handler.postDelayed(navigateAfterSave, 500);
                    } else {
                        handler.postDelayed(navigateAfterSave, 80);
                    }
                } else {
                    nativePlayerActive = false;
                    lastLaunchedWatchPage = "";
                }
            } else {
                nativePlayerActive = false;
                lastLaunchedWatchPage = "";
            }
            webFallbackWatchPage = "";
        }
    }

    private String buildCinejoyProgressJs(String watchUrl, String rawTitle, long posSec, long durSec) {
        if (watchUrl == null) return null;
        String cleanTitle = (rawTitle == null) ? "" : rawTitle
                .replace(" - Cinejoy", "")
                .replace(" | Cinejoy", "")
                .replace(" - Watch Free", "")
                .trim();
        String quotedTitle = org.json.JSONObject.quote(cleanTitle);
        String quotedPoster = org.json.JSONObject.quote(latestPosterUrl == null ? "" : latestPosterUrl);

        java.util.regex.Matcher mMovie = java.util.regex.Pattern.compile("/watch/movie/(\\d+)").matcher(watchUrl);
        java.util.regex.Matcher mTv = java.util.regex.Pattern.compile("/watch/(?:tv|series)/(\\d+)[^/]*/(\\d+)/(\\d+)").matcher(watchUrl);

        String tmdbId = null;
        boolean isTv = false;
        int seasonNum = 0;
        int epNum = 0;

        if (mMovie.find()) {
            tmdbId = mMovie.group(1);
        } else if (mTv.find()) {
            tmdbId = mTv.group(1);
            isTv = true;
            seasonNum = Integer.parseInt(mTv.group(2));
            epNum = Integer.parseInt(mTv.group(3));
        } else {
            return null;
        }

        return "(function(){"
                + "try{"
                + "var key='Cinejoy::Progress';"
                + "var store=null;"
                + "try{store=JSON.parse(localStorage.getItem(key)||'null');}catch(e){}"
                + "if(!store||typeof store!=='object'){store={state:{items:{}},syncedKeys:[],pending:[],hidden:{},pendingHidden:[],version:0};}"
                + "if(!store.state)store.state={items:{}};"
                + "if(!store.state.items)store.state.items={};"
                + "if(store.hidden&&store.hidden['" + tmdbId + "']){delete store.hidden['" + tmdbId + "'];}"
                + "var now=Date.now();"
                + "var prev=store.state.items['" + tmdbId + "']||{};"
                + "var og=document.querySelector('meta[property=\"og:image\"]');"
                + "var img=document.querySelector('img[src*=\"image.tmdb.org\"]');"
                + "var cachedImg=" + quotedPoster + ";"
                + "var ogUrl=(og&&og.content&&og.content.indexOf('image.tmdb.org')!==-1)?og.content:null;"
                + "var domImgUrl=(img&&img.src&&img.src.indexOf('image.tmdb.org')!==-1)?img.src:null;"
                + "var fallbackImg=(cachedImg.length>0)?cachedImg:(ogUrl||domImgUrl);"
                + "var poster=prev.poster||fallbackImg;"
                + "var backdrop=prev.backdrop||fallbackImg;"
                + "var title=prev.title||" + quotedTitle + ";"
                + "var year=(typeof prev.year==='number')?prev.year:null;"
                + (isTv
                    ? "var sKey='s" + seasonNum + "';var eKey='s" + seasonNum + "e" + epNum + "';"
                      + "var seasons=prev.seasons||{};"
                      + "if(!seasons[sKey]){seasons[sKey]={id:sKey,number:" + seasonNum + ",title:'Season " + seasonNum + "',tmdbId:null};}"
                      + "var episodes=prev.episodes||{};"
                      + "var prevEp=episodes[eKey]||{};"
                      + "episodes[eKey]={id:eKey,number:" + epNum + ",title:prevEp.title||'Episode " + epNum + "',seasonId:sKey,tmdbId:prevEp.tmdbId||null,updatedAt:now,progress:{duration:" + durSec + ",watched:" + posSec + "}};"
                      + "store.state.items['" + tmdbId + "']={type:'show',title:title,year:year,poster:poster,backdrop:backdrop,updatedAt:now,seasons:seasons,episodes:episodes};"
                    : "store.state.items['" + tmdbId + "']={type:'movie',title:title,year:year,poster:poster,backdrop:backdrop,updatedAt:now,progress:{duration:" + durSec + ",watched:" + posSec + "}};"
                )
                + "localStorage.setItem(key,JSON.stringify(store));"
                + "try{window.dispatchEvent(new StorageEvent('storage',{key:key,newValue:JSON.stringify(store)}));}catch(e){}"
                + "}catch(e){}"
                + "})();";
    }

    private String buildDetailUrlFromWatch(String watchUrl) {
        if (watchUrl == null) return null;
        try {
            Uri u = Uri.parse(watchUrl);
            String base = u.getScheme() + "://" + u.getHost() + ((u.getPort() > 0) ? (":" + u.getPort()) : "");
            java.util.regex.Matcher mMovie = java.util.regex.Pattern.compile("/watch/movie/(\\d+)").matcher(watchUrl);
            if (mMovie.find()) {
                return base + "/movie/" + mMovie.group(1);
            }
            java.util.regex.Matcher mTv = java.util.regex.Pattern.compile("/watch/(?:tv|series)/(\\d+)").matcher(watchUrl);
            if (mTv.find()) {
                return base + "/series/" + mTv.group(1);
            }
        } catch (Exception e) {}
        return null;
    }

    private void evalJs(String js) {
        if (webView != null) {
            webView.evaluateJavascript(js, null);
        }
    }

    private String loadAssetText(String filename) {
        StringBuilder sb = new StringBuilder();
        try {
            InputStream is = getAssets().open(filename);
            BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            br.close();
        } catch (Exception e) {
            Log.e(TAG, "Failed to read asset: " + filename, e);
        }
        return sb.toString();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveUi();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.resumeTimers();
            webView.onResume();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyImmersiveUi();
        applyTvViewportScale();
        relayoutQuickMenuButtons();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(backLongPressRunnable);
        super.onPause();
        try { CookieManager.getInstance().flush(); } catch (Exception ignored) {}
        if (webView != null) webView.onPause();
    }

    private void syncLanServerState() {
        if (isTvMode) {
            if (lanSyncManager == null) {
                lanSyncManager = new LanSyncManager();
            }
            lanSyncManager.startTvServer(new LanSyncManager.TvServerCallback() {
                @Override
                public boolean isAllowedUrl(String url) {
                    if (url == null) return false;
                    return isAllowedHostUri(Uri.parse(url));
                }

                @Override
                public void onOpenUrl(final String url) {
                    if (url == null || !isAllowedHostUri(Uri.parse(url))) return;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (webView == null) return;
                            hideQuickMenu();
                            Toast.makeText(MainActivity.this,
                                    t("Membuka kiriman dari HP...", "Opening link from Phone..."),
                                    Toast.LENGTH_SHORT).show();
                            webView.loadUrl(url);
                        }
                    });
                }

                @Override
                public String getLocalHistoryJson() {
                    final String[] holder = new String[] { "{}" };
                    final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (webView == null) {
                                latch.countDown();
                                return;
                            }
                            webView.evaluateJavascript("(function(){return localStorage.getItem('Cinejoy::Progress')||'{}';})()", new ValueCallback<String>() {
                                @Override
                                public void onReceiveValue(String value) {
                                    holder[0] = unquoteJsJson(value);
                                    latch.countDown();
                                }
                            });
                        }
                    });
                    try { latch.await(2000, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (Exception ignored) {}
                    return holder[0];
                }

                @Override
                public void onApplyMergedHistory(final String mergedJson) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            applyProgressJsonToWebView(mergedJson);
                            Toast.makeText(MainActivity.this,
                                    t("Riwayat tontonan tersinkron dari HP", "Watch history synced from Phone"),
                                    Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            });
        } else {
            if (lanSyncManager != null) {
                lanSyncManager.stopTvServer();
            }
        }
    }

    private String unquoteJsJson(String raw) {
        if (raw == null || raw.equals("null")) return "{}";
        try {
            return new org.json.JSONArray("[" + raw + "]").getString(0);
        } catch (Exception e) {
            return "{}";
        }
    }

    private void applyProgressJsonToWebView(String json) {
        if (webView == null || json == null || !json.trim().startsWith("{")) return;
        String quoted = org.json.JSONObject.quote(json);
        String js = "(function(){try{var v=" + quoted + ";localStorage.setItem('Cinejoy::Progress',v);"
                + "try{window.dispatchEvent(new StorageEvent('storage',{key:'Cinejoy::Progress',newValue:v}));}catch(e){}"
                + "}catch(e){}})();";
        webView.evaluateJavascript(js, null);
        if (cwHistoryScript != null && cwHistoryScript.length() > 0) {
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (webView != null) webView.evaluateJavascript(cwHistoryScript, null);
                }
            }, 250);
        }
    }

    private void triggerSendToTv() {
        final String urlToSend = (webView != null && webView.getUrl() != null && webView.getUrl().startsWith("http"))
                ? webView.getUrl() : latestPageUrl;
        Toast.makeText(this, t("Mencari CineJoy TV di Wi-Fi...", "Searching for CineJoy TV on Wi-Fi..."), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final LanSyncManager.TvDevice tv = LanSyncManager.discoverTv(2000);
                if (tv == null) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(MainActivity.this,
                                    t("TV tidak ditemukan. Pastikan CineJoy TV terbuka di Wi-Fi yang sama.",
                                      "TV not found. Make sure CineJoy TV is open on the same Wi-Fi."),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                    return;
                }
                final boolean ok = LanSyncManager.sendUrlToTv(tv, urlToSend);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(MainActivity.this,
                                ok ? t("Terkirim ke " + tv.name + "!", "Sent to " + tv.name + "!")
                                   : t("Gagal mengirim ke TV.", "Failed to send to TV."),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }).start();
    }

    private void triggerSyncHistoryWithTv() {
        if (webView == null) return;
        Toast.makeText(this, t("Menyinkronkan riwayat dengan TV...", "Syncing history with TV..."), Toast.LENGTH_SHORT).show();
        webView.evaluateJavascript("(function(){return localStorage.getItem('Cinejoy::Progress')||'{}';})()", new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                final String localJson = unquoteJsJson(value);
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final LanSyncManager.TvDevice tv = LanSyncManager.discoverTv(2000);
                        if (tv == null) {
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    Toast.makeText(MainActivity.this,
                                            t("TV tidak ditemukan di Wi-Fi yang sama.",
                                              "TV not found on the same Wi-Fi."),
                                            Toast.LENGTH_LONG).show();
                                }
                            });
                            return;
                        }
                        String tvJson = LanSyncManager.fetchTvHistory(tv);
                        final String merged = LanSyncManager.mergeProgressJson(localJson, tvJson);
                        final boolean pushed = LanSyncManager.pushTvHistory(tv, merged);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                applyProgressJsonToWebView(merged);
                                Toast.makeText(MainActivity.this,
                                        pushed ? t("Riwayat tersinkron dengan " + tv.name + "!", "History synced with " + tv.name + "!")
                                               : t("Riwayat TV diambil, gagal kirim balik.", "Fetched TV history, push failed."),
                                        Toast.LENGTH_SHORT).show();
                            }
                        });
                    }
                }).start();
            }
        });
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW && webView != null) {
            try { webView.clearCache(false); } catch (Exception ignored) {}
        }
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        if (webView != null) {
            try { webView.clearCache(false); } catch (Exception ignored) {}
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        try { CookieManager.getInstance().flush(); } catch (Exception ignored) {}
        if (lanSyncManager != null) {
            lanSyncManager.stopTvServer();
        }
        trimCacheIfNeededAsync(25L * 1024L * 1024L);
        if (webView != null) {
            try {
                if (rootLayout != null) rootLayout.removeView(webView);
                webView.stopLoading();
                webView.loadUrl("about:blank");
                webView.destroy();
            } catch (Exception ignored) {}
            webView = null;
        }
        super.onDestroy();
    }
}
