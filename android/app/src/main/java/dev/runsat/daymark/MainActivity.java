package dev.runsat.daymark;

import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.WindowManager;
import android.webkit.WebResourceRequest;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import com.getcapacitor.BridgeActivity;
import com.getcapacitor.BridgeWebViewClient;

public class MainActivity extends BridgeActivity {

    @Override
    public void onCreate(Bundle savedInstanceState) {
        Uri callback = stripCallback(getIntent());
        registerPlugin(DaymarkBars.class);
        registerPlugin(DaymarkWorkspace.class);
        super.onCreate(savedInstanceState);
        retireHostedSession();
        if (Build.VERSION.SDK_INT >= 33) {
            setRecentsScreenshotEnabled(false);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
        DaymarkWorkspace.receiveLink(this, callback);
        DaymarkSyncWorker.start(this);
    }

    private void retireHostedSession() {
        android.content.SharedPreferences upgrade = getSharedPreferences("daymark-upgrade", MODE_PRIVATE);
        if (upgrade.getBoolean("hosted-session-cleared", false)) return;
        WebStorage.getInstance().deleteOrigin("https://daymark.runs-at.dev");
        CookieManager cookies = CookieManager.getInstance();
        cookies.removeAllCookies(removed -> {
            cookies.flush();
            upgrade.edit().putBoolean("hosted-session-cleared", true).apply();
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        Uri callback = stripCallback(intent);
        super.onNewIntent(intent);
        DaymarkWorkspace.receiveLink(this, callback);
    }

    @Override
    public void onResume() {
        super.onResume();
        DaymarkSyncWorker.schedule(this);
    }

    private static Uri stripCallback(Intent intent) {
        if (intent == null) return null;
        Uri uri = intent.getData();
        intent.setData(null);
        return uri;
    }

    private static boolean local(Uri uri) {
        return "https".equals(uri.getScheme()) && "localhost".equals(uri.getHost()) && uri.getPort() == -1;
    }

    @Override
    protected void load() {

        super.load();

        if (getBridge() == null) {
            return;
        }

        WebView webView = getBridge().getWebView();
        getBridge().setWebViewClient(new BridgeWebViewClient(getBridge()) {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !request.isForMainFrame() || !local(request.getUrl()) || super.shouldOverrideUrlLoading(view, request);
            }
        });

        // Remove the unrestricted legacy JavaScript interface.
        webView.removeJavascriptInterface("androidBridge");

        WebSettings settings = webView.getSettings();

        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);

        settings.setMixedContentMode(
            WebSettings.MIXED_CONTENT_NEVER_ALLOW
        );

        settings.setGeolocationEnabled(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);

        WebView.setWebContentsDebuggingEnabled(false);
    }
}
