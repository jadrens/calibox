package dev.mihomod.bridge;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import dev.mihomod.bridge.app.MainActivity;

public final class PanelActivity extends Activity {
    public static final String EXTRA_URL = "com.calimoe.calibox.PANEL_URL";
    private static final String STATE_URL = "panel_url";

    private WebView web;
    private String loadedUrl;

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        // The dashboard is usually served over HTTPS while the controller is plain HTTP.
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        web.setWebViewClient(new WebViewClient());
        // WebView lets content scroll under its own padding, so insets go on a wrapper
        // and are consumed there; otherwise the page also gets them as CSS safe-area insets.
        FrameLayout root = new FrameLayout(this);
        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.setOnApplyWindowInsetsListener(this::applyInsets);
        setContentView(root);

        if (state != null && web.restoreState(state) != null) {
            loadedUrl = state.getString(STATE_URL);
        } else {
            load(getIntent());
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        load(intent);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        web.saveState(state);
        state.putString(STATE_URL, loadedUrl);
    }

    // Opened from the app, back returns to it; opened alone from the launcher shortcut, the
    // panel stays loaded in the background instead.
    @Override public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else if (isTaskRoot()) moveTaskToBack(true);
        else finish();
    }

    @Override protected void onDestroy() {
        web.destroy();
        super.onDestroy();
    }

    // Reopening keeps the current page unless the panel address changed. The launcher shortcut
    // carries no URL, so it is resolved the same way the app does.
    private void load(Intent intent) {
        String url = intent == null ? null : intent.getStringExtra(EXTRA_URL);
        if (url == null) url = MainActivity.webPanelUrl(this);
        if (url.equals(loadedUrl)) return;
        loadedUrl = url;
        web.loadUrl(url);
    }

    private WindowInsets applyInsets(View view, WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        }
        view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
        return insets.consumeSystemWindowInsets();
    }
}
