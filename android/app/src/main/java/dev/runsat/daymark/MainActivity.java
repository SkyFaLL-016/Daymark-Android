package dev.runsat.daymark;

import android.os.Bundle;
import android.webkit.WebSettings;
import android.webkit.WebView;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

    @Override
    public void onCreate(Bundle savedInstanceState) {

        registerPlugin(DaymarkBars.class);

        super.onCreate(savedInstanceState);
    }

    @Override
    protected void load() {

        super.load();

        if (getBridge() == null) {
            return;
        }

        WebView webView = getBridge().getWebView();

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