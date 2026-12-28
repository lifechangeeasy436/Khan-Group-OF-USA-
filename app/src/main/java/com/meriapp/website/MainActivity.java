package com.meriapp.website;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.ViewGroup;
import android.webkit.*;
import android.widget.FrameLayout;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

public class MainActivity extends AppCompatActivity {
    private WebView webView;
    private WebView popupWebView;
    private ValueCallback<Uri[]> uploadCallback;
    private ValueCallback<Uri[]> popupUploadCallback;
    private static final int FILE_REQ = 1001;
    private static final int POPUP_FILE_REQ = 1002;
    private static final int PERM_REQ = 1003;
    private static final String SITE_URL = "https://khan-group-usai.netlify.app/";

    // WebView ki settings jo Firebase / Google login ke liye zaroori hain
    private void configureWebView(WebView wv) {
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        // Popup windows ki ijazat — iske baghair Firebase popup band ho jata hai
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        // User-Agent se "; wv" hata do taake Google isay asal browser samjhe.
        // Warna Google WebView mein login rok kar "Create account" par bhej deta hai.
        try {
            String ua = s.getUserAgentString();
            if (ua != null) s.setUserAgentString(ua.replace("; wv", ""));
        } catch (Exception ignored) {}
        if (Build.VERSION.SDK_INT >= 21) s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        try { CookieManager.getInstance().setAcceptCookie(true); } catch (Exception ignored) {}
        try { CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true); } catch (Exception ignored) {}
    }

    // Sirf http/https links WebView ke andar kholo, baqi (tel, intent waghera) system ko do
    private boolean handleScheme(String url) {
        if (url == null) return false;
        if (url.startsWith("http://") || url.startsWith("https://")) return false;
        try {
            Intent intent;
            if (url.startsWith("intent://")) {
                intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
            } else {
                intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            }
            startActivity(intent);
            return true;
        } catch (Exception ignored) {
            return true;
        }
    }

    private WebViewClient makeClient(final boolean isPopup) {
        return new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleScheme(url);
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleScheme(request.getUrl().toString());
            }
            @Override public void onPageFinished(WebView v, String url) {
                try { CookieManager.getInstance().flush(); } catch (Exception ignored) {}
                if (isPopup && url != null && url.contains("khan-group-usai.netlify.app")) {
                    // Login mukammal ho gaya — popup band karke main page refresh karo
                    closePopup();
                    if (webView != null) webView.reload();
                }
            }
        };
    }

    private WebChromeClient makeChromeClient(final boolean isPopup) {
        return new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (isPopup) popupUploadCallback = cb; else uploadCallback = cb;
                try {
                    Intent intent = params.createIntent();
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(intent, isPopup ? POPUP_FILE_REQ : FILE_REQ);
                } catch (Exception ex) {
                    if (isPopup) popupUploadCallback = null; else uploadCallback = null;
                    return false;
                }
                return true;
            }
            @Override public void onPermissionRequest(PermissionRequest request) {
                runOnUiThread(() -> request.grant(request.getResources()));
            }
            @Override public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, android.os.Message resultMsg) {
                // Firebase / Google login nayi window (popup) kholta hai.
                // Usay app ke andar hi ek alag WebView mein kholo taake login app se bahar na jaye.
                popupWebView = new WebView(MainActivity.this);
                configureWebView(popupWebView);
                popupWebView.setWebChromeClient(makeChromeClient(true));
                popupWebView.setWebViewClient(makeClient(true));
                FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                addContentView(popupWebView, params);
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(popupWebView);
                resultMsg.sendToTarget();
                return true;
            }
            @Override public void onCloseWindow(WebView window) {
                closePopup();
            }
        };
    }

    private void closePopup() {
        if (popupWebView != null) {
            try {
                ViewGroup parent = (ViewGroup) popupWebView.getParent();
                if (parent != null) parent.removeView(popupWebView);
            } catch (Exception ignored) {}
            popupWebView.destroy();
            popupWebView = null;
        }
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        webView = new WebView(this);
        setContentView(webView);
        configureWebView(webView);
        askPermissions();
        webView.setWebChromeClient(makeChromeClient(false));
        webView.setWebViewClient(makeClient(false));
        webView.loadUrl(SITE_URL);
    }

    private void askPermissions() {
        String[] perms = {Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.READ_EXTERNAL_STORAGE};
        for (String p : perms) {
            if (ContextCompat.checkSelfPermission(this, p) != PackageManager.PERMISSION_GRANTED)
                ActivityCompat.requestPermissions(this, perms, PERM_REQ);
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        ValueCallback<Uri[]> cb = null;
        if (req == FILE_REQ) cb = uploadCallback;
        else if (req == POPUP_FILE_REQ) cb = popupUploadCallback;
        if (cb != null) {
            Uri[] results = null;
            if (res == Activity.RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int c = data.getClipData().getItemCount();
                    results = new Uri[c];
                    for (int i = 0; i < c; i++) results[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) results = new Uri[]{data.getData()};
            }
            cb.onReceiveValue(results);
            if (req == FILE_REQ) uploadCallback = null; else popupUploadCallback = null;
        }
    }

    @Override public void onBackPressed() {
        if (popupWebView != null && popupWebView.canGoBack()) popupWebView.goBack();
        else if (popupWebView != null) closePopup();
        else if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }
}
