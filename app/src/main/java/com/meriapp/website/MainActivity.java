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
                // Firebase / Google login aksar nayi window (popup) mangta hai.
                // Usay app ke andar hi ek chhoti WebView mein kholte hain,
                // taake login app se bahar browser mein na jaye.
                popupWebView = new WebView(MainActivity.this);
                WebSettings ps = popupWebView.getSettings();
                ps.setJavaScriptEnabled(true);
                ps.setDomStorageEnabled(true);
                ps.setAllowFileAccess(true);
                ps.setAllowContentAccess(true);
                if (Build.VERSION.SDK_INT >= 21) ps.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
                popupWebView.setWebChromeClient(makeChromeClient(true));
                popupWebView.setWebViewClient(new WebViewClient() {
                    @Override public void onPageFinished(WebView v, String url) {
                        // Login mukammal ho jaye to popup band karke wapas main page par aa jao
                        if (url != null && (url.contains("khan-group-usai.netlify.app") || url.contains("__/auth/handler"))) {
                            closePopup();
                            if (webView != null) webView.reload();
                        }
                    }
                });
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
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        // Firebase login ko cookies / storage chahiye hoti hai
        try { CookieManager.getInstance().setAcceptCookie(true); } catch (Exception ignored) {}
        try { CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true); } catch (Exception ignored) {}
        if (Build.VERSION.SDK_INT >= 21) s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        askPermissions();
        webView.setWebChromeClient(makeChromeClient(false));
        webView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                // Google / Firebase auth wale links ko app ke andar hi kholo,
                // bahar Chrome mein mat bhejo warna login adhoora reh jata hai
                if (url != null && (url.contains("accounts.google.com")
                        || url.contains("firebaseapp.com")
                        || url.contains("__/auth")
                        || url.contains("identitytoolkit.googleapis.com"))) {
                    view.loadUrl(url);
                    return true;
                }
                return false;
            }
        });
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
