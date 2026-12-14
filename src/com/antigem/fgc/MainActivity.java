package com.antigem.fgc;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.TimePicker;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Free Games Claimer for Android — a WebView port of vogler/free-games-claimer.
 *
 * The original drives Firefox with Playwright. Android WebView has no Playwright,
 * so each store flow is a small JS state machine (assets/automation.js) that the
 * native engine resumes after every page load. The visible WebView doubles as the
 * login surface: captchas, OTPs and account linking stay solvable by the user.
 */
public class MainActivity extends Activity {

    private static final String TAG = "Fgc";
    private static final String UA_DESKTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final int REQ_NOTIFICATIONS = 501;

    // ------------------------------------------------------------- ui fields
    private FrameLayout root;
    private ScrollView homeScroll;
    private LinearLayout homeContent;
    private LinearLayout runView;
    private LinearLayout settingsView;
    private LinearLayout settingsContent;
    private FrameLayout webHolder;
    private WebView web;
    private String defaultUa;

    private TextView runTitle;
    private TextView runSubtitle;
    private TextView runStatusText;
    private TextView stopBtn;
    private TextView bannerText;
    private TextView bannerAction;
    private LinearLayout bannerBox;
    private ProgressBar spinner;
    private TextView logText;
    private TextView logCount;
    private TextView logToggle;
    private ScrollView logScroll;

    // -------------------------------------------------------------- run state
    private static class Run {
        Store store;
        String phase = "start";
        String pendingPhase;
        String pendingPayload;
        /** Last payload, reused when the page navigates (the JS context resets). */
        String payload;
        String currentUrl;
        JSONArray external;
        int externalIndex;
        /** Epic freebies are claimed one checkout at a time, mirroring upstream. */
        List<EpicApi.Offer> epicQueue;
        int epicIndex;
        final List<String> epicOutcomes = new ArrayList<>();
        boolean finished;
        boolean awaitingLogin;
        long startedAt;
    }

    private Run run;
    private final List<String> resultLines = new ArrayList<>();
    private String lastPageUrl;
    private long lastPageAt;
    private boolean logCollapsed;
    private StringBuilder logBuffer = new StringBuilder();
    private int logLines;
    private int notifId = 100;
    private Dialog resultDialog;
    private String bannerMode = "";

    // --------------------------------------------------------------- helpers
    private AppDb db;
    private String automationJs;
    /** Random per page load; the bridge ignores calls without it (iframe hardening). */
    private volatile String bridgeToken = "";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    // =====================================================================
    // Lifecycle
    // =====================================================================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        db = AppDb.get(this);
        automationJs = readAsset("automation.js");
        if (automationJs == null) automationJs = "/* automation.js missing */";

        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        setContentView(root);
        setupWindow();

        buildHome();
        buildRunView();
        buildSettings();

        Notify.ensureChannel(this);
        if (Settings.reminder(this)) ReminderScheduler.schedule(this);
        showHome();
    }

    private void setupWindow() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (Build.VERSION.SDK_INT >= 35) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars()
                                | WindowInsets.Type.displayCutout()
                                | WindowInsets.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onDestroy() {
        if (resultDialog != null) {
            resultDialog.dismiss();
            resultDialog = null;
        }
        io.shutdownNow();
        if (web != null) {
            try {
                webHolder.removeView(web);
                web.stopLoading();
                web.destroy();
            } catch (Exception ignored) { }
            web = null;
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (settingsView != null && settingsView.getVisibility() == View.VISIBLE) {
            showHome();
            return;
        }
        if (run != null) {
            confirmStop();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIFICATIONS) {
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (!granted) addLog("warn", "Notifications are disabled for this app.");
        }
    }

    // =====================================================================
    // Home screen
    // =====================================================================

    private void buildHome() {
        homeScroll = new ScrollView(this);
        homeScroll.setFillViewport(true);
        homeScroll.setBackgroundColor(Ui.BG);
        homeScroll.setVerticalScrollBarEnabled(false);
        homeContent = Ui.column(this);
        homeContent.setPadding(dp(20), dp(14), dp(20), dp(28));
        homeScroll.addView(homeContent, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(homeScroll, match());
    }

    private void refreshHome() {
        homeContent.removeAllViews();

        // Header
        LinearLayout header = Ui.row(this);
        TextView logo = Ui.text(this, "F", 21, 0xFF061A10, true);
        logo.setGravity(Gravity.CENTER);
        int logoSize = dp(48);
        logo.setLayoutParams(new LinearLayout.LayoutParams(logoSize, logoSize));
        logo.setBackground(Ui.bg(Ui.EPIC, 15, this));

        LinearLayout titles = Ui.column(this);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titles.setLayoutParams(titleLp);
        titles.setPadding(dp(12), 0, dp(8), 0);
        titles.addView(Ui.text(this, "Free Games Claimer", 21, Ui.TEXT, true));
        TextView sub = Ui.text(this, "Epic · Prime Gaming · GOG", 12, Ui.MUTED, false);
        sub.setPadding(0, dp(2), 0, 0);
        titles.addView(sub);
        header.addView(logo);
        header.addView(titles);

        TextView settings = Ui.button(this, "Settings", Ui.TEXT_DIM, Ui.CARD_HI, 999, 13, 8);
        settings.setOnClickListener(v -> showSettings());
        header.addView(settings);
        homeContent.addView(header);

        homeContent.addView(Ui.spacer(this, 18));

        // Intro card
        LinearLayout intro = Ui.column(this);
        intro.setPadding(dp(16), dp(14), dp(16), dp(14));
        intro.setBackground(Ui.bg(Ui.CARD, 18, Ui.BORDER, 0.8f, this));
        LinearLayout introRow = Ui.row(this);
        TextView gift = Ui.text(this, "\uD83C\uDF81", 22, Ui.TEXT, false);
        gift.setPadding(0, 0, dp(12), 0);
        introRow.addView(gift);
        LinearLayout introCol = Ui.column(this);
        introCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        introCol.addView(Ui.text(this,
                "Sign in once per store. Each run claims everything that is currently free.",
                13, Ui.TEXT_DIM, false));
        TextView hint = Ui.text(this,
                "The store pages stay visible, so OTPs, captchas and account linking remain possible.",
                11.5f, Ui.FAINT, false);
        hint.setPadding(0, dp(4), 0, 0);
        introCol.addView(hint);
        introRow.addView(introCol);
        intro.addView(introRow);
        homeContent.addView(intro);

        homeContent.addView(Ui.spacer(this, 22));

        TextView storeLabel = Ui.label(this, "STORES", 10.5f, Ui.MUTED);
        storeLabel.setLetterSpacing(0.16f);
        homeContent.addView(storeLabel);
        homeContent.addView(Ui.spacer(this, 10));

        for (Store store : Store.values()) addStoreCard(store);

        homeContent.addView(Ui.spacer(this, 12));

        LinearLayout historyHeader = Ui.row(this);
        TextView histLabel = Ui.label(this, "RECENT CLAIMS", 10.5f, Ui.MUTED);
        histLabel.setLetterSpacing(0.16f);
        histLabel.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        historyHeader.addView(histLabel);
        homeContent.addView(historyHeader);
        homeContent.addView(Ui.spacer(this, 8));

        JSONArray recent = db.recent(6);
        if (recent.length() == 0) {
            LinearLayout empty = Ui.column(this);
            empty.setPadding(dp(16), dp(18), dp(16), dp(18));
            empty.setBackground(Ui.bg(Ui.BG_ELEVATED, 16, Ui.BORDER, 0.8f, this));
            empty.addView(Ui.text(this, "No claims yet.", 13, Ui.TEXT_DIM, false));
            TextView e2 = Ui.text(this,
                    "Pick a store above. The first run opens its sign-in page.",
                    11.5f, Ui.FAINT, false);
            e2.setPadding(0, dp(4), 0, 0);
            empty.addView(e2);
            homeContent.addView(empty);
        } else {
            for (int i = 0; i < recent.length(); i++) {
                JSONObject entry = recent.optJSONObject(i);
                if (entry != null) addHistoryRow(entry);
            }
        }

        homeContent.addView(Ui.spacer(this, 20));

        LinearLayout footerActions = Ui.row(this);
        TextView export = Ui.button(this, "Export data", Ui.TEXT_DIM, Ui.CARD_HI, 999, 14, 9);
        export.setOnClickListener(v -> exportData());
        footerActions.addView(export);
        TextView about = Ui.button(this, "About this port", Ui.TEXT_DIM, Ui.CARD_HI, 999, 14, 9);
        android.widget.LinearLayout.LayoutParams aboutLp = new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aboutLp.leftMargin = dp(8);
        about.setLayoutParams(aboutLp);
        about.setOnClickListener(v -> showAbout());
        footerActions.addView(about);
        homeContent.addView(footerActions);

        TextView legal = Ui.text(this,
                "Unofficial Android port of vogler/free-games-claimer (AGPL-3.0). "
                        + "Sessions and history stay on this device.",
                10.5f, Ui.FAINT, false);
        legal.setPadding(0, dp(14), 0, 0);
        homeContent.addView(legal);
    }

    private void addStoreCard(Store store) {
        JSONObject acc = db.account(store);
        boolean hasLogin = acc.has("login");
        boolean loggedIn = acc.optBoolean("login", false);
        String user = acc.optString("user", "");

        LinearLayout card = Ui.column(this);
        card.setPadding(dp(15), dp(14), dp(15), dp(14));
        card.setBackground(Ui.bg(Ui.CARD, 20, Ui.BORDER, 0.8f, this));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(11);
        card.setLayoutParams(cardLp);

        LinearLayout top = Ui.row(this);

        TextView badge = Ui.text(this, store.letter, 19, 0xFF08110C, true);
        badge.setGravity(Gravity.CENTER);
        int badgeSize = dp(46);
        badge.setLayoutParams(new LinearLayout.LayoutParams(badgeSize, badgeSize));
        badge.setBackground(Ui.bg(store.accent, 15, this));
        top.addView(badge);

        LinearLayout info = Ui.column(this);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        infoLp.leftMargin = dp(12);
        info.setLayoutParams(infoLp);
        info.addView(Ui.text(this, store.label, 16, Ui.TEXT, true));

        String stateText;
        int stateColor;
        if (!hasLogin) {
            stateText = "Tap Claim to sign in and claim";
            stateColor = Ui.MUTED;
        } else if (loggedIn) {
            stateText = user.isEmpty() ? "Signed in" : "Signed in as " + user;
            stateColor = Ui.GREEN;
        } else {
            stateText = "Not signed in";
            stateColor = Ui.AMBER;
        }
        TextView state = Ui.text(this, stateText, 11.5f, stateColor, false);
        state.setPadding(0, dp(2), 0, 0);
        info.addView(state);
        top.addView(info);

        TextView claim = Ui.pill(this, "Claim", 0xFF07130C, store.accent);
        claim.setOnClickListener(v -> startRun(store));
        top.addView(claim);

        card.addView(top);

        long last = acc.optLong("lastRun", 0);
        if (last > 0) {
            String msg = acc.optString("lastMessage", "");
            if (msg.length() > 110) msg = msg.substring(0, 110) + "\u2026";
            String status = acc.optString("lastStatus", "");
            TextView lastRun = Ui.text(this,
                    "Last run " + AppDb.formatTime(last) + (msg.isEmpty() ? "" : " \u2014 " + msg),
                    11, Ui.FAINT, false);
            lastRun.setPadding(dp(58), dp(9), 0, 0);
            if ("failed".equals(status)) lastRun.setTextColor(Ui.RED);
            card.addView(lastRun);
        }

        homeContent.addView(card);
    }

    private void addHistoryRow(JSONObject entry) {
        String storeKey = entry.optString("store");
        Store store = Store.fromKey(storeKey);
        String title = entry.optString("title");
        String status = entry.optString("status");
        long ts = entry.optLong("ts");

        LinearLayout row = Ui.row(this);
        row.setPadding(dp(12), dp(9), dp(12), dp(9));
        row.setBackground(Ui.bg(Ui.BG_ELEVATED, 13, this));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        row.setLayoutParams(lp);

        View dot = new View(this);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.rightMargin = dp(10);
        dot.setLayoutParams(dotLp);
        dot.setBackground(Ui.bg(statusColor(status), 999, this));
        row.addView(dot);

        LinearLayout textCol = Ui.column(this);
        textCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView t = Ui.text(this, title.isEmpty() ? "Unknown game" : title, 12.5f, Ui.TEXT, false);
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        textCol.addView(t);

        String meta = (store == null ? storeKey : store.label) + " · "
                + AppDb.formatTime(ts) + " · " + statusLabel(status);
        TextView m = Ui.text(this, meta, 10.5f, statusColor(status), false);
        m.setPadding(0, dp(2), 0, 0);
        textCol.addView(m);
        row.addView(textCol);

        homeContent.addView(row);
    }

    private int statusColor(String status) {
        if (status == null) return Ui.MUTED;
        if (status.startsWith("claimed")) return Ui.GREEN;
        if (status.startsWith("existed")) return Ui.MUTED;
        if (status.startsWith("failed")) return Ui.RED;
        if (status.startsWith("manual")) return Ui.AMBER;
        return Ui.MUTED;
    }

    private String statusLabel(String status) {
        if (status == null) return "";
        switch (status) {
            case "claimed": return "claimed";
            case "existed": return "already owned";
            case "no-games": return "nothing free";
            case "failed": return "failed";
            case "manual": return "needs attention";
            default: return status;
        }
    }

    // =====================================================================
    // Run screen
    // =====================================================================

    private void buildRunView() {
        runView = Ui.column(this);
        runView.setBackgroundColor(Ui.BG);
        runView.setVisibility(View.GONE);
        root.addView(runView, match());

        LinearLayout toolbar = Ui.row(this);
        toolbar.setPadding(dp(10), dp(9), dp(14), dp(9));
        toolbar.setBackgroundColor(Ui.BG);

        TextView back = Ui.text(this, "\u2039", 32, Ui.TEXT_DIM, false);
        back.setGravity(Gravity.CENTER);
        back.setPadding(dp(8), 0, dp(8), dp(4));
        back.setOnClickListener(v -> onBackPressed());
        toolbar.addView(back);

        LinearLayout titles = Ui.column(this);
        titles.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        runTitle = Ui.text(this, "Store", 16, Ui.TEXT, true);
        runTitle.setMaxLines(1);
        runTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titles.addView(runTitle);
        runSubtitle = Ui.text(this, "Starting\u2026", 11, Ui.MUTED, false);
        runSubtitle.setMaxLines(1);
        runSubtitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titles.addView(runSubtitle);
        toolbar.addView(titles);

        spinner = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        spLp.rightMargin = dp(10);
        spinner.setLayoutParams(spLp);
        toolbar.addView(spinner);

        stopBtn = Ui.button(this, "Stop", Ui.RED, 0xFF2A1518, 999, 15, 8);
        stopBtn.setOnClickListener(v -> confirmStop());
        toolbar.addView(stopBtn);

        runView.addView(toolbar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View line = new View(this);
        line.setBackgroundColor(Ui.BORDER);
        runView.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.7f))));

        // Login / notice banner
        bannerBox = Ui.row(this);
        bannerBox.setPadding(dp(14), dp(9), dp(10), dp(9));
        bannerBox.setBackground(Ui.bg(0xFF241F13, 0, 0xFF4A3B1C, 0.8f, this));
        bannerBox.setVisibility(View.GONE);
        bannerText = Ui.text(this, "", 12, Ui.TEXT_DIM, false);
        bannerText.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bannerBox.addView(bannerText);
        bannerAction = Ui.pill(this, "Continue", 0xFF171207, Ui.AMBER);
        bannerAction.setOnClickListener(v -> onBannerAction());
        bannerBox.addView(bannerAction);
        runView.addView(bannerBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        webHolder = new FrameLayout(this);
        webHolder.setBackgroundColor(0xFF10131A);
        LinearLayout.LayoutParams webLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        runView.addView(webHolder, webLp);

        // Activity log
        LinearLayout logPanel = Ui.column(this);
        logPanel.setPadding(dp(12), dp(4), dp(12), dp(8));
        logPanel.setBackgroundColor(0xFF0D1016);

        LinearLayout logHeader = Ui.row(this);
        logHeader.setPadding(0, dp(2), 0, dp(2));
        TextView logLabel = Ui.label(this, "ACTIVITY LOG", 9.5f, Ui.MUTED);
        logLabel.setLetterSpacing(0.14f);
        logLabel.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        logHeader.addView(logLabel);
        logCount = Ui.text(this, "0", 10, Ui.FAINT, false);
        logCount.setPadding(0, 0, dp(12), 0);
        logHeader.addView(logCount);
        logToggle = Ui.text(this, "Hide", 10.5f, Ui.TEXT_DIM, true);
        logToggle.setPadding(dp(8), dp(2), dp(4), dp(2));
        logToggle.setOnClickListener(v -> toggleLog());
        logHeader.addView(logToggle);
        logPanel.addView(logHeader);

        logScroll = new ScrollView(this);
        logScroll.setBackground(Ui.bg(Ui.BG_ELEVATED, 10, this));
        logScroll.setPadding(dp(9), dp(6), dp(9), dp(6));
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(122));
        logLp.topMargin = dp(4);
        logScroll.setLayoutParams(logLp);
        logText = Ui.text(this, "", 9.5f, Ui.TEXT_DIM, false);
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setTextIsSelectable(true);
        logScroll.addView(logText, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        logPanel.addView(logScroll);

        runView.addView(logPanel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void toggleLog() {
        logCollapsed = !logCollapsed;
        if (logCollapsed) {
            logScroll.setVisibility(View.GONE);
            logToggle.setText("Show");
        } else {
            logScroll.setVisibility(View.VISIBLE);
            logToggle.setText("Hide");
        }
    }

    private void ensureWeb() {
        if (web != null) return;
        web = new WebView(this);
        web.setBackgroundColor(0xFF10131A);
        web.setLayoutParams(match());
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setGeolocationEnabled(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setSupportMultipleWindows(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (Build.VERSION.SDK_INT >= 26) s.setSafeBrowsingEnabled(true);
        defaultUa = s.getUserAgentString();
        applyUserAgent();

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(web, true);

        web.addJavascriptInterface(new Bridge(), "FGCBridge");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                if (run == null) return;
                hideBanner();
                setStatus("Loading\u2026");
                if (spinner != null) spinner.setVisibility(View.VISIBLE);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (spinner != null) spinner.setVisibility(View.GONE);
                // onPageFinished also fires for sub-frames; ignore third-party ones.
                String main = view.getUrl();
                if (main != null && url != null && !sameHost(main, url)) return;
                onAutomationPage(url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrl(Uri.parse(url));
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (!request.isForMainFrame()) return;
                Log.w(TAG, "load error " + request.getUrl() + ": " + error.getDescription());
                addLog("error", "Page failed to load: " + error.getDescription());
                setStatus("Network error");
                showBanner("The page could not be loaded. Check your connection and try again.", "Retry", "retry");
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                Log.w(TAG, "WebView renderer gone, crashed=" + detail.didCrash());
                addLog("error", "The embedded browser restarted.");
                String url = run == null ? null : run.currentUrl;
                String phase = run == null ? null : run.phase;
                webHolder.removeView(view);
                try { view.destroy(); } catch (Exception ignored) { }
                web = null;
                ensureWeb();
                if (url != null) {
                    run.phase = phase;
                    loadPhase(phase, url, null);
                }
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    addLog("warn", "JS: " + m.message());
                }
                return true;
            }

            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (spinner != null && run != null) {
                    spinner.setVisibility(newProgress < 100 ? View.VISIBLE : View.GONE);
                }
            }
        });

        webHolder.addView(web);
    }

    private boolean handleUrl(Uri uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
        if (scheme.equals("http") || scheme.equals("https") || scheme.equals("about")) {
            return false;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException e) {
            addLog("warn", "No app can open " + scheme + " link.");
        }
        return true;
    }

    private void applyUserAgent() {
        if (web == null) return;
        String ua;
        if (Settings.desktopUa(this)) {
            ua = UA_DESKTOP;
        } else {
            ua = defaultUa == null ? UA_DESKTOP : defaultUa;
            ua = ua.replace("; wv)", ")").replaceAll("Version/\\d+(\\.\\d+)* ", "");
        }
        web.getSettings().setUserAgentString(ua);
    }

    // =====================================================================
    // Run engine
    // =====================================================================

    private void startRun(Store store) {
        if (run != null) stopRun(false);
        ensureWeb();
        applyUserAgent();

        run = new Run();
        run.store = store;
        run.startedAt = System.currentTimeMillis();
        run.phase = "start";
        resultLines.clear();
        logBuffer.setLength(0);
        logLines = 0;
        logText.setText("");
        logCount.setText("0");
        if (logCollapsed) toggleLog();
        if (resultDialog != null) {
            resultDialog.dismiss();
            resultDialog = null;
        }

        runTitle.setText(store.label);
        runSubtitle.setText("Starting\u2026");
        setStatus("Starting\u2026");
        hideBanner();
        homeScroll.setVisibility(View.GONE);
        settingsView.setVisibility(View.GONE);
        runView.setVisibility(View.VISIBLE);
        if (spinner != null) spinner.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        if (Settings.notifications(this)) Notify.requestPermission(this);

        addLog("info", "Started a " + store.label + " run.");
        if (store == Store.EPIC) setEpicCookies();

        loadPhase("start", store.homeUrl, null);
    }

    private void loadPhase(String phase, String url, String payload) {
        if (run == null) return;
        run.phase = phase;
        run.pendingPhase = phase;
        if (payload != null) run.payload = payload;
        run.pendingPayload = payload == null ? (run.payload == null ? "{}" : run.payload) : payload;
        hideBanner();
        setStatus("Loading\u2026");
        if (spinner != null) spinner.setVisibility(View.VISIBLE);
        run.currentUrl = url;
        web.loadUrl(url);
    }

    private void onAutomationPage(String url) {
        if (run == null || run.finished) return;
        if (url == null) return;
        if (url.startsWith("about:")) return;
        if (!run.store.isTrusted(url)) {
            addLog("warn", "Waiting on " + prettyUrl(url) + " (not automated).");
            return;
        }

        long now = System.currentTimeMillis();
        if (url.equals(lastPageUrl) && now - lastPageAt < 700) return;
        lastPageUrl = url;
        lastPageAt = now;
        run.currentUrl = url;

        addLog("info", "\u2192 " + prettyUrl(url));

        String phase = run.pendingPhase != null ? run.pendingPhase : run.phase;
        String payload = run.pendingPayload != null ? run.pendingPayload
                : (run.payload != null ? run.payload : "{}");
        run.pendingPhase = null;
        run.pendingPayload = null;
        run.phase = phase;

        final String fPhase = phase;
        final String fPayload = payload;
        final String token = java.util.UUID.randomUUID().toString();
        bridgeToken = token;
        web.evaluateJavascript("window.__FGC_TOKEN=" + JSONObject.quote(token) + ";\n" + automationJs, ignored -> {
            if (run == null || run.finished) return;
            String call = "window.FGC&&window.FGC.begin("
                    + JSONObject.quote(run.store.key) + ","
                    + JSONObject.quote(fPhase) + ","
                    + fPayload + ");";
            web.evaluateJavascript(call, null);
        });
    }

    private void onBannerAction() {
        if (run == null) {
            hideBanner();
            return;
        }
        if ("retry".equals(bannerMode)) {
            hideBanner();
            if (run.currentUrl != null) {
                String phase = run.currentUrl.contains("/purchase") ? "checkout" : "start";
                loadPhase(phase, run.currentUrl, null);
            }
            return;
        }
        if ("notice".equals(bannerMode)) {
            hideBanner();
            return;
        }
        // Login mode: reload so the flow re-checks the session.
        hideBanner();
        String url;
        String phase = "start";
        Store store = run.store;
        if (store == Store.EPIC) {
            String cur = web.getUrl();
            if (cur != null && cur.contains("/purchase")) {
                url = "https://www.epicgames.com/id/login?lang=en-US&noHostRedirect=true&redirectUrl="
                        + Uri.encode(cur);
                phase = "checkout";
            } else if (cur != null && cur.contains("/id/login")) {
                url = "https://store.epicgames.com/en-US/free-games";
            } else {
                url = store.loginUrl.isEmpty()
                        ? "https://store.epicgames.com/en-US/free-games" : store.loginUrl;
            }
        } else if (store == Store.GOG) {
            String cur = web.getUrl();
            if (cur != null && cur.contains("login.gog.com")) {
                url = store.homeUrl;
            } else {
                url = store.loginUrl;
            }
        } else {
            url = store.homeUrl;
        }
        addLog("info", "Re-checking the session\u2026");
        loadPhase(phase, url, null);
    }

    private void fetchEpicOffers() {
        if (run == null || run.store != Store.EPIC) return;
        setStatus("Looking up free games\u2026");
        addLog("info", "Fetching Epic's free games feed\u2026");
        final Run current = run;
        io.execute(() -> {
            EpicApi.Result result = EpicApi.fetchFreeGames();
            ui.post(() -> {
                if (run != current || run.finished) return;
                if (!result.ok()) {
                    addLog("error", result.error);
                    handleDone("{\"status\":\"failed\",\"message\":"
                            + JSONObject.quote("Could not read Epic's free games feed: " + result.error) + "}");
                    return;
                }
                if (result.offers.isEmpty()) {
                    handleDone("{\"status\":\"no-games\",\"message\":\"No free games on the Epic store right now.\"}");
                    return;
                }

                StringBuilder names = new StringBuilder();
                for (EpicApi.Offer offer : result.offers) {
                    if (names.length() > 0) names.append(", ");
                    names.append(offer.title);
                }
                addLog("info", "Free now: " + names);
                setStatus(result.offers.size() + " game(s) queued");
                runSubtitle.setText(result.offers.size() + " game(s) queued");

                run.epicQueue = result.offers;
                run.epicIndex = 0;
                run.epicOutcomes.clear();
                loadNextEpicOffer();
            });
        });
    }

    /** Loads the checkout page for the next queued Epic freebie. */
    private void loadNextEpicOffer() {
        if (run == null || run.finished) return;
        if (run.epicQueue == null || run.epicIndex >= run.epicQueue.size()) {
            finishEpic();
            return;
        }
        EpicApi.Offer offer = run.epicQueue.get(run.epicIndex);
        int number = run.epicIndex + 1;
        int total = run.epicQueue.size();
        setStatus("Claiming " + offer.title + " (" + number + "/" + total + ")");
        runSubtitle.setText("Game " + number + " of " + total);
        addLog("info", "Checkout for " + offer.title + " (" + number + "/" + total + ")\u2026");

        List<EpicApi.Offer> one = new ArrayList<>();
        one.add(offer);
        try {
            JSONArray games = new JSONArray();
            games.put(offer.toJson());
            JSONObject payload = new JSONObject();
            payload.put("games", games);
            loadPhase("checkout", EpicApi.checkoutUrl(one), payload.toString());
        } catch (Exception e) {
            run.epicOutcomes.add("failed");
            run.epicIndex++;
            loadNextEpicOffer();
        }
    }

    private void finishEpic() {
        if (run == null) return;
        int claimed = 0, existed = 0, manual = 0, failed = 0;
        for (String s : run.epicOutcomes) {
            if ("claimed".equals(s)) claimed++;
            else if ("existed".equals(s)) existed++;
            else if ("manual".equals(s)) manual++;
            else failed++;
        }
        String status;
        if (claimed > 0) status = "claimed";
        else if (manual > 0) status = "manual";
        else if (failed > 0) status = "failed";
        else if (existed > 0) status = "existed";
        else status = "no-games";

        StringBuilder msg = new StringBuilder();
        if (claimed > 0) msg.append(claimed).append(claimed == 1 ? " game added" : " games added")
                .append(" to your Epic library");
        if (existed > 0) {
            if (msg.length() > 0) msg.append(", ");
            msg.append(existed).append(" already owned");
        }
        if (manual > 0) {
            if (msg.length() > 0) msg.append(", ");
            msg.append(manual).append(" need attention");
        }
        if (failed > 0) {
            if (msg.length() > 0) msg.append(", ");
            msg.append(failed).append(" failed");
        }
        if (msg.length() == 0) msg.append("No free games were claimed.");
        msg.append('.');

        try {
            JSONObject o = new JSONObject();
            o.put("status", status);
            o.put("message", msg.toString());
            handleDone(o.toString(), false);
        } catch (Exception e) {
            handleDone("{\"status\":\"failed\",\"message\":\"Epic run finished unexpectedly.\"}", false);
        }
    }

    private void handleDone(String json) {
        handleDone(json, true);
    }

    private void handleDone(String json, boolean record) {
        if (run == null || run.finished) return;
        JSONObject o;
        try {
            o = new JSONObject(json);
        } catch (Exception e) {
            o = new JSONObject();
        }
        String status = o.optString("status", "failed");
        String message = o.optString("message", "");
        JSONArray games = o.optJSONArray("games");

        // Epic checkout is one game per page; continue the queue instead of
        // finishing the whole run after the first result.
        if (record && run.store == Store.EPIC && "checkout".equals(run.phase)
                && run.epicQueue != null && !run.epicQueue.isEmpty()) {
            recordGames(games, status);
            run.epicOutcomes.add(status);
            run.epicIndex++;
            if (!"manual".equals(status) && run.epicIndex < run.epicQueue.size()) {
                addLog("info", "Next free game\u2026");
                loadNextEpicOffer();
                return;
            }
            // A manual finish (captcha, unknown prompt) stops the queue: the page
            // is left open so the user can complete it by hand, and the rest are
            // recorded as needing attention.
            while (run.epicIndex < run.epicQueue.size()) {
                EpicApi.Offer skipped = run.epicQueue.get(run.epicIndex++);
                run.epicOutcomes.add("manual");
                JSONArray one = new JSONArray();
                one.put(skipped.toJson());
                recordGames(one, "manual");
            }
            finishEpic();
            return;
        }

        if (record) recordGames(games, status);
        run.finished = true;
        db.setLastRun(run.store, status, message);
        addLog(status.startsWith("failed") || "manual".equals(status) ? "error" : "info", message);
        setStatus(message.isEmpty() ? "Finished" : message);

        if (spinner != null) spinner.setVisibility(View.GONE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        String noteTitle = notificationTitle(status);
        Notify.post(this, notifId++, noteTitle, run.store.label + ": " + message);

        showResult(status, message);
    }

    private void recordGames(JSONArray games, String fallbackStatus) {
        if (games == null) return;
        for (int i = 0; i < games.length(); i++) {
            JSONObject g = games.optJSONObject(i);
            if (g == null) continue;
            String title = g.optString("title", "");
            String url = g.optString("url", "");
            String status = g.optString("status", fallbackStatus);
            String code = g.optString("code", "");
            if (title.isEmpty() && url.isEmpty()) continue;
            if (status.isEmpty()) status = fallbackStatus;
            db.addGame(run.store, title, url, status, code);
            String symbol = status.startsWith("claimed") ? "\u2713"
                    : status.startsWith("failed") ? "\u2717"
                    : status.startsWith("manual") ? "!"
                    : "\u2013";
            resultLines.add(symbol + " " + (title.isEmpty() ? url : title)
                    + (code.isEmpty() ? "" : "  [" + code + "]"));
        }
    }

    // Prime external offers: after the games grid is handled, Java walks the
    // queue one URL at a time so navigation never destroys the JS state.
    private void handlePrimeNext(String json) {
        if (run == null) return;
        JSONObject o;
        try {
            o = new JSONObject(json);
        } catch (Exception e) {
            handleDone("{\"status\":\"failed\",\"message\":\"Invalid Prime response.\"}");
            return;
        }

        JSONArray games = o.optJSONArray("games");
        recordGames(games, "claimed");

        run.external = o.optJSONArray("external");
        run.externalIndex = 0;

        if (run.external == null || run.external.length() == 0) {
            finishPrime();
            return;
        }
        addLog("info", run.external.length() + " external Prime offer(s) to open.");
        loadNextPrimeOffer();
    }

    private void loadNextPrimeOffer() {
        if (run == null) return;
        if (run.external == null || run.externalIndex >= run.external.length()) {
            finishPrime();
            return;
        }
        JSONObject offer = run.external.optJSONObject(run.externalIndex++);
        if (offer == null) {
            loadNextPrimeOffer();
            return;
        }
        String url = offer.optString("url", "");
        String title = offer.optString("title", "Prime offer");
        if (url.isEmpty()) {
            addLog("warn", "Skipping offer without a URL: " + title);
            loadNextPrimeOffer();
            return;
        }
        addLog("info", "Opening external offer: " + title);
        try {
            JSONObject payload = new JSONObject();
            payload.put("offer", offer);
            loadPhase("offer", url, payload.toString());
        } catch (Exception e) {
            loadNextPrimeOffer();
        }
    }

    private void handleOfferDone(String json) {
        if (run == null) return;
        JSONObject o;
        try {
            o = new JSONObject(json);
        } catch (Exception e) {
            o = new JSONObject();
        }
        JSONArray one = new JSONArray();
        one.put(o);
        recordGames(one, o.optString("status", "manual"));
        addLog("info", o.optString("message", "Offer finished."));
        loadNextPrimeOffer();
    }

    private void finishPrime() {
        if (run == null) return;
        boolean claimed = false;
        boolean manual = false;
        boolean failed = false;
        for (String line : resultLines) {
            if (line.startsWith("\u2713")) claimed = true;
            else if (line.startsWith("!")) manual = true;
            else if (line.startsWith("\u2717")) failed = true;
        }
        String status = claimed ? "claimed" : manual ? "manual" : failed ? "failed" : "no-games";
        String message = claimed
                ? "Prime Gaming run finished. " + resultLines.size() + " offer(s) handled."
                : manual
                ? "Some Prime offers need manual attention (account linking or a code)."
                : failed
                ? "Prime Gaming: some offers could not be claimed. Check the activity log."
                : "Prime Gaming: nothing new to claim.";
        handleDone("{\"status\":" + JSONObject.quote(status)
                + ",\"message\":" + JSONObject.quote(message) + "}");
    }

    private String notificationTitle(String status) {
        switch (status) {
            case "claimed": return "Free games claimed";
            case "existed": return "Already in your library";
            case "no-games": return "Nothing free right now";
            default: return "Claim run needs attention";
        }
    }

    private void showResult(String status, String message) {
        if (resultDialog != null) {
            resultDialog.dismiss();
            resultDialog = null;
        }

        LinearLayout box = Ui.column(this);
        box.setPadding(dp(22), dp(20), dp(22), dp(18));
        box.setBackground(Ui.bg(Ui.CARD, 22, Ui.BORDER, 0.8f, this));

        int color = "claimed".equals(status) ? Ui.GREEN
                : "existed".equals(status) ? Ui.TEXT_DIM
                : "no-games".equals(status) ? Ui.TEXT_DIM
                : Ui.RED;
        TextView title = Ui.text(this,
                "claimed".equals(status) ? "Claim complete"
                        : "no-games".equals(status) ? "Nothing to claim"
                        : "existed".equals(status) ? "Already owned"
                        : "Run needs attention",
                19, color, true);
        box.addView(title);

        if (message != null && !message.isEmpty()) {
            TextView msg = Ui.text(this, message, 12.5f, Ui.TEXT_DIM, false);
            msg.setPadding(0, dp(8), 0, 0);
            box.addView(msg);
        }

        if (!resultLines.isEmpty()) {
            TextView list = Ui.text(this, android.text.TextUtils.join("\n", resultLines), 11.5f, Ui.MUTED, false);
            list.setPadding(0, dp(12), 0, 0);
            list.setLineSpacing(dp(3), 1f);
            box.addView(list);
        }

        LinearLayout actions = Ui.row(this);
        actions.setPadding(0, dp(18), 0, 0);
        TextView done = Ui.pill(this, "Done", 0xFF07130C, Ui.EPIC);
        done.setOnClickListener(v -> {
            if (resultDialog != null) {
                resultDialog.dismiss();
                resultDialog = null;
            }
            returnHome();
        });
        actions.addView(done);

        TextView log = Ui.button(this, "Keep page open", Ui.TEXT_DIM, Ui.CARD_HI, 999, 14, 9);
        android.widget.LinearLayout.LayoutParams logLp = new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        logLp.leftMargin = dp(10);
        log.setLayoutParams(logLp);
        log.setOnClickListener(v -> {
            if (resultDialog != null) {
                resultDialog.dismiss();
                resultDialog = null;
            }
            runSubtitle.setText("Finished \u2014 page left open");
        });
        actions.addView(log);
        box.addView(actions);

        resultDialog = new Dialog(this);
        resultDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        resultDialog.setContentView(box);
        resultDialog.setCanceledOnTouchOutside(false);
        Window w = resultDialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(dp(330), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.6f;
            w.setAttributes(lp);
        }
        try {
            resultDialog.show();
        } catch (Exception e) {
            Log.w(TAG, "Could not show result dialog", e);
            returnHome();
        }
    }

    private void returnHome() {
        if (web != null) {
            try {
                web.stopLoading();
                web.loadUrl("about:blank");
                web.clearHistory();
            } catch (Exception ignored) { }
        }
        run = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideBanner();
        if (spinner != null) spinner.setVisibility(View.GONE);
        showHome();
    }

    private void confirmStop() {
        if (run == null) return;
        LinearLayout box = Ui.column(this);
        box.setPadding(dp(22), dp(20), dp(22), dp(18));
        box.setBackground(Ui.bg(Ui.CARD, 22, Ui.BORDER, 0.8f, this));
        box.addView(Ui.text(this, "Stop this run?", 18, Ui.TEXT, true));
        TextView msg = Ui.text(this,
                "The embedded browser will close. Sign-ins and history are kept.",
                12.5f, Ui.TEXT_DIM, false);
        msg.setPadding(0, dp(8), 0, 0);
        box.addView(msg);

        LinearLayout actions = Ui.row(this);
        actions.setPadding(0, dp(18), 0, 0);
        TextView stop = Ui.pill(this, "Stop run", 0xFF1A0709, Ui.RED);
        final Dialog[] holder = new Dialog[1];
        stop.setOnClickListener(v -> {
            if (holder[0] != null) holder[0].dismiss();
            stopRun(true);
        });
        actions.addView(stop);
        TextView keep = Ui.button(this, "Keep running", Ui.TEXT_DIM, Ui.CARD_HI, 999, 14, 9);
        android.widget.LinearLayout.LayoutParams kLp = new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        kLp.leftMargin = dp(10);
        keep.setLayoutParams(kLp);
        keep.setOnClickListener(v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        actions.addView(keep);
        box.addView(actions);

        Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setContentView(box);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(dp(320), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.6f;
            w.setAttributes(lp);
        }
        holder[0] = d;
        d.show();
    }

    private void stopRun(boolean toast) {
        if (run != null) {
            db.setLastRun(run.store, "failed", "Stopped by user.");
            addLog("warn", "Run stopped.");
        }
        if (web != null) {
            try {
                web.stopLoading();
                web.loadUrl("about:blank");
            } catch (Exception ignored) { }
        }
        run = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideBanner();
        if (spinner != null) spinner.setVisibility(View.GONE);
        if (toast) Toast.makeText(this, "Run stopped", Toast.LENGTH_SHORT).show();
        showHome();
    }

    // =====================================================================
    // Banner / status / log
    // =====================================================================

    private void showBanner(String text, String action, String mode) {
        if (bannerBox == null) return;
        bannerMode = mode == null ? "" : mode;
        bannerText.setText(text == null ? "" : text);
        bannerAction.setText(action == null ? "Continue" : action);
        bannerBox.setVisibility(View.VISIBLE);
    }

    private void hideBanner() {
        if (bannerBox != null) bannerBox.setVisibility(View.GONE);
        bannerMode = "";
    }

    private void setStatus(String text) {
        if (runStatusText == null) {
            // status is shown in the toolbar subtitle
        }
        if (runSubtitle != null && text != null) runSubtitle.setText(text);
    }

    private void addLog(String level, String message) {
        if (message == null) return;
        String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String prefix = "error".equals(level) ? "\u2717 " : "warn".equals(level) ? "! " : "\u00b7 ";
        logBuffer.append(time).append("  ").append(prefix).append(message).append('\n');
        while (logBuffer.length() > 24000) {
            int nl = logBuffer.indexOf("\n");
            if (nl < 0) break;
            logBuffer.delete(0, nl + 1);
        }
        logLines++;
        if (logText != null) logText.setText(logBuffer.toString());
        if (logCount != null) logCount.setText(String.valueOf(logLines));
        if (logScroll != null) logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        Log.d(TAG, prefix + message);
    }

    private String prettyUrl(String url) {
        try {
            Uri u = Uri.parse(url);
            String path = u.getPath();
            if (path == null) path = "";
            if (path.length() > 48) path = path.substring(0, 48) + "\u2026";
            return (u.getHost() == null ? "" : u.getHost()) + path;
        } catch (Exception e) {
            return url;
        }
    }

    private static boolean sameHost(String a, String b) {
        if (a == null || b == null) return true;
        try {
            String ha = Uri.parse(a).getHost();
            String hb = Uri.parse(b).getHost();
            if (ha == null || hb == null) return true;
            return ha.equalsIgnoreCase(hb);
        } catch (Exception e) {
            return true;
        }
    }

    private void setEpicCookies() {
        try {
            CookieManager cm = CookieManager.getInstance();
            String accepted = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
                    .format(new Date(System.currentTimeMillis() - 5L * 24 * 60 * 60 * 1000));
            cm.setCookie("https://store.epicgames.com",
                    "OptanonAlertBoxClosed=" + accepted + "; Path=/; Domain=.epicgames.com");
            cm.setCookie("https://store.epicgames.com",
                    "HasAcceptedAgeGates=USK:9007199254740991,general:18,EPIC SUGGESTED RATING:18; "
                            + "Path=/; Domain=store.epicgames.com");
            cm.flush();
        } catch (Exception ignored) { }
    }

    // =====================================================================
    // Settings screen
    // =====================================================================

    private void buildSettings() {
        settingsView = Ui.column(this);
        settingsView.setBackgroundColor(Ui.BG);
        settingsView.setVisibility(View.GONE);
        root.addView(settingsView, match());

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        settingsContent = Ui.column(this);
        settingsContent.setPadding(dp(20), dp(14), dp(20), dp(28));
        scroll.addView(settingsContent, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        settingsView.addView(scroll, match());
    }

    private void showSettings() {
        homeScroll.setVisibility(View.GONE);
        runView.setVisibility(View.GONE);
        settingsView.setVisibility(View.VISIBLE);
        settingsContent.removeAllViews();

        LinearLayout header = Ui.row(this);
        TextView back = Ui.text(this, "\u2039", 32, Ui.TEXT_DIM, false);
        back.setGravity(Gravity.CENTER);
        back.setPadding(dp(4), 0, dp(14), dp(4));
        back.setOnClickListener(v -> showHome());
        header.addView(back);
        header.addView(Ui.text(this, "Settings", 22, Ui.TEXT, true));
        settingsContent.addView(header);
        settingsContent.addView(Ui.spacer(this, 16));

        section("BROWSER");
        Switch desktop = switchRow("Desktop website mode",
                "Sites see a desktop Chrome user agent. Needed for the same checkout flow as the original tool.",
                Settings.desktopUa(this), checked -> {
                    Settings.setDesktopUa(this, checked);
                    applyUserAgent();
                });
        settingsContent.addView(desktop);

        settingsContent.addView(Ui.spacer(this, 10));
        section("NOTIFICATIONS");
        Switch notify = switchRow("Notify when a run finishes",
                "A local notification summarising claimed games or errors.",
                Settings.notifications(this), checked -> {
                    Settings.setNotifications(this, checked);
                    if (checked) Notify.requestPermission(this);
                });
        settingsContent.addView(notify);

        Switch reminder = switchRow("Daily reminder",
                "A once-a-day nudge at the time below. Claims still run in the foreground.",
                Settings.reminder(this), checked -> {
                    Settings.setReminder(this, checked,
                            Settings.reminderHour(this), Settings.reminderMinute(this));
                    if (checked) ReminderScheduler.schedule(this);
                    else ReminderScheduler.cancel(this);
                });
        settingsContent.addView(reminder);

        settingsContent.addView(reminderTimeRow());
        settingsContent.addView(Ui.spacer(this, 10));
        section("DATA");
        actionRow("Clear store sign-ins", "Removes cookies and site storage for all three stores.", true,
                this::confirmClearSessions);
        actionRow("Reset claim history", "Deletes the local claims and activity log.", true,
                this::confirmClearHistory);
        settingsContent.addView(Ui.spacer(this, 10));
        section("ABOUT");
        infoCard();
    }

    private Switch switchRow(String title, String subtitle, boolean checked,
                             final SwitchListener listener) {
        LinearLayout row = Ui.row(this);
        row.setPadding(dp(14), dp(12), dp(10), dp(12));
        row.setBackground(Ui.bg(Ui.CARD, 16, this));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(7);
        row.setLayoutParams(lp);

        LinearLayout col = Ui.column(this);
        col.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(Ui.text(this, title, 14, Ui.TEXT, false));
        TextView sub = Ui.text(this, subtitle, 10.5f, Ui.MUTED, false);
        sub.setPadding(0, dp(3), dp(10), 0);
        col.addView(sub);
        row.addView(col);

        Switch sw = new Switch(this);
        sw.setChecked(checked);
        sw.setPadding(0, 0, dp(2), 0);
        tintSwitch(sw);
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
            tintSwitch((Switch) buttonView);
            listener.onChanged(isChecked);
        });
        row.addView(sw);
        return sw;
    }

    private void tintSwitch(Switch sw) {
        if (Build.VERSION.SDK_INT >= 23) {
            int track = sw.isChecked() ? Ui.EPIC : 0xFF3A4150;
            sw.setThumbTintList(ColorStateList.valueOf(sw.isChecked() ? Ui.EPIC : 0xFFB8C0CC));
            sw.setTrackTintList(ColorStateList.valueOf(track));
        }
    }

    private interface SwitchListener {
        void onChanged(boolean checked);
    }

    private View reminderTimeRow() {
        LinearLayout row = Ui.row(this);
        row.setPadding(dp(14), dp(13), dp(14), dp(13));
        row.setBackground(Ui.bg(Ui.CARD, 16, this));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(7);
        row.setLayoutParams(lp);
        LinearLayout col = Ui.column(this);
        col.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(Ui.text(this, "Reminder time", 14, Ui.TEXT, false));
        TextView value = Ui.text(this, timeString(), 12, Ui.MUTED, false);
        value.setPadding(0, dp(3), 0, 0);
        col.addView(value);
        row.addView(col);

        TextView edit = Ui.button(this, "Change", Ui.TEXT_DIM, Ui.CARD_HI, 999, 12, 7);
        edit.setOnClickListener(v -> {
            TimePickerDialogCompat.show(this, Settings.reminderHour(this), Settings.reminderMinute(this),
                    (hour, minute) -> {
                        Settings.setReminder(this, Settings.reminder(this), hour, minute);
                        if (Settings.reminder(this)) ReminderScheduler.schedule(this);
                        showSettings();
                    });
        });
        row.addView(edit);
        return row;
    }

    private String timeString() {
        return String.format(Locale.getDefault(), "%02d:%02d",
                Settings.reminderHour(this), Settings.reminderMinute(this));
    }

    private void section(String label) {
        TextView t = Ui.label(this, label, 10, Ui.MUTED);
        t.setLetterSpacing(0.16f);
        t.setPadding(dp(2), dp(7), 0, dp(7));
        settingsContent.addView(t);
    }

    private void actionRow(String title, String subtitle, boolean danger, Runnable action) {
        LinearLayout row = Ui.column(this);
        row.setPadding(dp(14), dp(13), dp(14), dp(13));
        row.setBackground(Ui.bg(Ui.CARD, 16, this));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(7);
        row.setLayoutParams(lp);
        row.addView(Ui.text(this, title, 14, danger ? Ui.RED : Ui.TEXT, false));
        TextView sub = Ui.text(this, subtitle, 10.5f, Ui.MUTED, false);
        sub.setPadding(0, dp(3), 0, 0);
        row.addView(sub);
        row.setOnClickListener(v -> action.run());
        settingsContent.addView(row);
    }

    private void infoCard() {
        LinearLayout card = Ui.column(this);
        card.setPadding(dp(14), dp(13), dp(14), dp(13));
        card.setBackground(Ui.bg(Ui.CARD, 16, this));
        card.addView(Ui.text(this, "Free Games Claimer 1.0.0", 13, Ui.TEXT, true));
        TextView body = Ui.text(this,
                "Unofficial Android port of vogler/free-games-claimer 1.4.0 (AGPL-3.0). "
                        + "The claiming logic is a WebView re-implementation of the original Playwright flows "
                        + "for Epic Games, Prime Gaming and GOG.",
                11, Ui.MUTED, false);
        body.setPadding(0, dp(6), 0, dp(8));
        card.addView(body);
        TextView link = Ui.text(this, "View the original project \u2197", 11.5f, Ui.EPIC, true);
        link.setPadding(0, dp(4), 0, 0);
        link.setOnClickListener(v -> openUrl("https://github.com/vogler/free-games-claimer"));
        card.addView(link);
        TextView license = Ui.text(this, "This port is distributed under the AGPL-3.0 as well.",
                10, Ui.FAINT, false);
        license.setPadding(0, dp(6), 0, 0);
        card.addView(license);
        settingsContent.addView(card);
    }

    private void confirmClearSessions() {
        confirmDialog("Clear all sign-ins?",
                "Cookies and site storage for Epic, Amazon and GOG will be removed. You will need to sign in again on the next run.",
                "Clear sign-ins", () -> {
                    CookieManager cm = CookieManager.getInstance();
                    cm.removeAllCookies(value -> { });
                    if (Build.VERSION.SDK_INT >= 21 && web != null) {
                        web.clearFormData();
                        web.clearHistory();
                        android.webkit.WebStorage.getInstance().deleteAllData();
                    }
                    db.clearAccounts();
                    cm.flush();
                    Toast.makeText(this, "Sign-ins cleared", Toast.LENGTH_SHORT).show();
                    showSettings();
                });
    }

    private void confirmClearHistory() {
        confirmDialog("Reset claim history?",
                "The local activity log and per-store claim records will be deleted. Sign-ins are kept.",
                "Reset history", () -> {
                    db.clearHistory();
                    Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show();
                    showSettings();
                });
    }

    private void confirmDialog(String title, String message, String action, Runnable onConfirm) {
        LinearLayout box = Ui.column(this);
        box.setPadding(dp(22), dp(20), dp(22), dp(18));
        box.setBackground(Ui.bg(Ui.CARD, 22, Ui.BORDER, 0.8f, this));
        box.addView(Ui.text(this, title, 18, Ui.TEXT, true));
        TextView msg = Ui.text(this, message, 12.5f, Ui.TEXT_DIM, false);
        msg.setPadding(0, dp(8), 0, 0);
        box.addView(msg);

        LinearLayout actions = Ui.row(this);
        actions.setPadding(0, dp(18), 0, 0);
        final Dialog[] holder = new Dialog[1];
        TextView go = Ui.pill(this, action, 0xFF1A0709, Ui.RED);
        go.setOnClickListener(v -> {
            if (holder[0] != null) holder[0].dismiss();
            onConfirm.run();
        });
        actions.addView(go);
        TextView cancel = Ui.button(this, "Cancel", Ui.TEXT_DIM, Ui.CARD_HI, 999, 14, 9);
        android.widget.LinearLayout.LayoutParams cLp = new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.leftMargin = dp(10);
        cancel.setLayoutParams(cLp);
        cancel.setOnClickListener(v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        actions.addView(cancel);
        box.addView(actions);

        Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setContentView(box);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(dp(320), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.6f;
            w.setAttributes(lp);
        }
        holder[0] = d;
        d.show();
    }

    private void showAbout() {
        openUrl("https://github.com/vogler/free-games-claimer");
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No browser available", Toast.LENGTH_SHORT).show();
        }
    }

    private void exportData() {
        String data = db.export();
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Free Games Claimer data", data));
            Toast.makeText(this, "JSON copied to clipboard", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent share = new Intent(Intent.ACTION_SEND);
        share.setType("text/plain");
        share.putExtra(Intent.EXTRA_TEXT, data);
        startActivity(Intent.createChooser(share, "Export data"));
    }

    private void showHome() {
        if (homeScroll == null) return;
        homeScroll.setVisibility(View.VISIBLE);
        if (runView != null) runView.setVisibility(View.GONE);
        if (settingsView != null) settingsView.setVisibility(View.GONE);
        refreshHome();
    }

    // =====================================================================
    // Bridge from automation.js
    // =====================================================================

    private class Bridge {
        private boolean ok(String token) {
            return token != null && token.length() > 0 && token.equals(bridgeToken);
        }

        @JavascriptInterface
        public void log(String token, String level, String message) {
            if (!ok(token)) return;
            ui.post(() -> addLog(level, message));
        }

        @JavascriptInterface
        public void progress(String token, String message) {
            if (!ok(token)) return;
            ui.post(() -> {
                if (run != null && !run.finished) setStatus(message);
            });
        }

        @JavascriptInterface
        public void state(String token, String json) {
            if (!ok(token)) return;
            ui.post(() -> handleState(json));
        }

        @JavascriptInterface
        public void needLogin(String token, String message) {
            if (!ok(token)) return;
            ui.post(() -> {
                if (run == null || run.finished) return;
                run.awaitingLogin = true;
                addLog("warn", message);
                setStatus("Waiting for sign-in");
                showBanner(message, "Continue", "login");
            });
        }

        @JavascriptInterface
        public void notice(String token, String message) {
            if (!ok(token)) return;
            ui.post(() -> {
                if (run == null || run.finished) return;
                addLog("warn", message);
                showBanner(message, "Got it", "notice");
            });
        }

        @JavascriptInterface
        public void done(String token, String json) {
            if (!ok(token)) return;
            ui.post(() -> handleDone(json));
        }

        @JavascriptInterface
        public void doneOffer(String token, String json) {
            if (!ok(token)) return;
            ui.post(() -> handleOfferDone(json));
        }

        @JavascriptInterface
        public void gotoUrl(String token, String url, String phase) {
            if (!ok(token)) return;
            ui.post(() -> {
                if (run == null || run.finished) return;
                if (!run.store.isTrusted(url)) {
                    addLog("warn", "Blocked navigation outside " + run.store.label + ".");
                    return;
                }
                loadPhase(phase, url, null);
            });
        }

        @JavascriptInterface
        public void epicOffers(String token) {
            if (!ok(token)) return;
            ui.post(() -> fetchEpicOffers());
        }

        /**
         * The Epic purchase UI is normally embedded in a cross-origin iframe.
         * Loading that iframe's own URL as the top-level document lets the
         * in-page automation reach the order buttons.
         */
        @JavascriptInterface
        public void epicIframe(String token, String url) {
            if (!ok(token)) return;
            ui.post(() -> {
                if (run == null || run.finished || run.store != Store.EPIC) return;
                if (url == null || !url.startsWith("http")) return;
                if (!run.store.isTrusted(url)) {
                    addLog("warn", "Blocked an untrusted checkout frame.");
                    return;
                }
                if (url.equals(web.getUrl())) return;
                String payload = run.payload == null ? "{}" : run.payload;
                try {
                    JSONObject o = new JSONObject(payload);
                    o.put("iframeHop", true);
                    payload = o.toString();
                } catch (Exception ignored) { }
                addLog("info", "Opening the purchase frame directly\u2026");
                loadPhase("checkout", url, payload);
            });
        }

        @JavascriptInterface
        public void primeNext(String token, String json) {
            if (!ok(token)) return;
            ui.post(() -> handlePrimeNext(json));
        }
    }

    private void handleState(String json) {
        if (run == null) return;
        try {
            JSONObject o = new JSONObject(json);
            boolean login = o.optBoolean("login", false);
            String user = o.optString("user", "");
            db.setLogin(run.store, login, user);
            if (login) {
                run.awaitingLogin = false;
                runSubtitle.setText(user.isEmpty() ? "Signed in" : "Signed in as " + user);
                if ("login".equals(bannerMode)) hideBanner();
            } else {
                runSubtitle.setText("Not signed in");
            }
        } catch (Exception e) {
            Log.w(TAG, "bad state json", e);
        }
    }

    // =====================================================================
    // Small utilities
    // =====================================================================

    private LinearLayout.LayoutParams match() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private int dp(float value) {
        return Ui.dp(this, value);
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            Log.w(TAG, "Could not read " + name, e);
            return null;
        }
    }

    /** Tiny wrapper so the time picker stays readable on the dark theme. */
    private static final class TimePickerDialogCompat {
        interface Listener {
            void onPicked(int hour, int minute);
        }

        static void show(Activity activity, int hour, int minute, Listener listener) {
            android.app.TimePickerDialog dialog = new android.app.TimePickerDialog(
                    activity,
                    (view, h, m) -> listener.onPicked(h, m),
                    hour, minute, true);
            dialog.show();
        }
    }
}
