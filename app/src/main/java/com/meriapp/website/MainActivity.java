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
import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.android.gms.auth.api.signin.GoogleSignInClient;
import com.google.android.gms.auth.api.signin.GoogleSignInOptions;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.tasks.Task;
import com.google.firebase.auth.AuthCredential;
import com.google.firebase.auth.AuthResult;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.GoogleAuthProvider;
import org.json.JSONObject;

public class MainActivity extends AppCompatActivity {
    private WebView webView;
    private WebView popupWebView;
    private ValueCallback<Uri[]> uploadCallback;
    private ValueCallback<Uri[]> popupUploadCallback;
    private static final int FILE_REQ = 1001;
    private static final int POPUP_FILE_REQ = 1002;
    private static final int PERM_REQ = 1003;
    private static final int GOOGLE_REQ = 1004;
    private static final String SITE_URL = "https://khan-group-usai.netlify.app/";
    private static final String WEB_CLIENT_ID = "936320013602-fv2o7looid0okt08di7i0919huvtsoc7.apps.googleusercontent.com";
    private GoogleSignInClient googleClient;

    // Website se aane wale login clicks ko yahan pakadte hain
    public class AppBridge {
        @JavascriptInterface
        public void startGoogleSignIn() {
            runOnUiThread(() -> startNativeGoogleSignIn());
        }
    }

    private void startNativeGoogleSignIn() {
        try {
            GoogleSignInOptions opts = new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                    .requestIdToken(WEB_CLIENT_ID)
                    .requestEmail()
                    .build();
            googleClient = GoogleSignIn.getClient(this, opts);
            Intent intent = googleClient.getSignInIntent();
            startActivityForResult(intent, GOOGLE_REQ);
        } catch (Exception e) {
            notifyLoginError("Google sign-in shuru nahi hua: " + e.getMessage());
        }
    }

    private void notifyLoginError(String msg) {
        try {
            String js = "if(window.__nativeLoginError){window.__nativeLoginError("
                    + JSONObject.quote(msg) + ");}";
            webView.evaluateJavascript(js, null);
        } catch (Exception ignored) {}
    }

    private void handleGoogleResult(Intent data) {
        try {
            Task<GoogleSignInAccount> task = GoogleSignIn.getSignedInAccountFromIntent(data);
            GoogleSignInAccount account = task.getResult(ApiException.class);
            if (account == null || account.getIdToken() == null) {
                notifyLoginError("Google se token nahi mila. Dobara try karo.");
                return;
            }
            AuthCredential credential = GoogleAuthProvider.getCredential(account.getIdToken(), null);
            FirebaseAuth.getInstance().signInWithCredential(credential)
                    .addOnCompleteListener(this, (com.google.android.gms.tasks.OnCompleteListener<AuthResult>) result -> {
                        if (result.isSuccessful() && result.getResult() != null && result.getResult().getUser() != null) {
                            result.getResult().getUser().getIdToken(true).addOnCompleteListener(tokenTask -> {
                                if (tokenTask.isSuccessful() && tokenTask.getResult() != null) {
                                    String token = tokenTask.getResult().getToken();
                                    String js = "if(window.__nativeLoginSuccess){window.__nativeLoginSuccess("
                                            + JSONObject.quote(token) + ");}";
                                    webView.evaluateJavascript(js, null);
                                } else {
                                    notifyLoginError("Login token nahi mila. Dobara try karo.");
                                }
                            });
                        } else {
                            String msg = "Firebase login fail ho gaya.";
                            if (result.getException() != null && result.getException().getMessage() != null) {
                                msg += " " + result.getException().getMessage();
                            }
                            notifyLoginError(msg);
                        }
                    });
        } catch (ApiException e) {
            // User ne cancel kiya ya koi aur masla — website ko bata do taake button wapas ON ho jaye
            if (e.getStatusCode() != 12501) {
                notifyLoginError("Google sign-in fail (" + e.getStatusCode() + "). Dobara try karo.");
            } else {
                notifyLoginError("cancelled");
            }
        } catch (Exception e) {
            notifyLoginError("Login mein masla: " + e.getMessage());
        }
    }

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
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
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
                if (!isPopup) injectLoginBridge();
                if (isPopup && url != null && url.contains("khan-group-usai.netlify.app")) {
                    closePopup();
                    if (webView != null) webView.reload();
                }
            }
        };
    }

    // Website ke "Continue with Google" button ko asal Gmail picker se jod do
    private void injectLoginBridge() {
        String js = "(function(){"
                + "if(window.__nativeBridgeInstalled) return; window.__nativeBridgeInstalled=true;"
                + "window.__nativeLoginSuccess=function(token){"
                + "try{"
                + "if(window.__nativePendingResolve){var r=window.__nativePendingResolve;window.__nativePendingResolve=null;window.__nativePendingReject=null;r(token);}"
                + "}catch(e){}};"
                + "window.__nativeLoginError=function(msg){"
                + "try{"
                + "if(window.__nativePendingReject){var rj=window.__nativePendingReject;window.__nativePendingResolve=null;window.__nativePendingReject=null;rj(new Error(msg||'Login failed'));}"
                + "}catch(e){}};"
                + "document.addEventListener('click',function(ev){"
                + "var t=ev.target; var b=t&&t.closest?t.closest('button, a, [role=button]'):null;"
                + "if(!b) return;"
                + "var txt=(b.textContent||'').toLowerCase();"
                + "if(txt.indexOf('continue with google')===-1 && txt.indexOf('google')===-1) return;"
                + "if(window.__nativeLoginInProgress) return;"
                + "window.__nativeLoginInProgress=true;"
                + "ev.preventDefault(); ev.stopPropagation(); ev.stopImmediatePropagation();"
                + "var orig=b.innerHTML; b.disabled=true; b.innerHTML='Connecting...';"
                + "window.__nativePendingResolve=function(token){"
                + "window.__nativeLoginInProgress=false;"
                + "import('https://www.gstatic.com/firebasejs/10.12.0/firebase-auth.js').then(function(m){"
                + "return import('https://khan-group-usai.netlify.app/APIbase64.js').then(function(api){"
                + "var cred=m.GoogleAuthProvider.credential(null,token);"
                + "return m.signInWithCredential(api.auth,cred);"
                + "});"
                + "}).catch(function(err){console.error('Native login error:',err); b.disabled=false; b.innerHTML=orig; var e=document.getElementById('authErr'); if(e){e.textContent=(err&&err.message)||'Login failed'; e.classList.add('show');}});"
                + "};"
                + "window.__nativePendingReject=function(err){"
                + "window.__nativeLoginInProgress=false; b.disabled=false; b.innerHTML=orig;"
                + "if(err && err.message && err.message!=='cancelled'){var e=document.getElementById('authErr'); if(e){e.textContent=err.message; e.classList.add('show');}}"
                + "};"
                + "try{AndroidApp.startGoogleSignIn();}catch(e){window.__nativePendingReject(e);}"
                + "},true);"
                + "})();";
        try { webView.evaluateJavascript(js, null); } catch (Exception ignored) {}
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
        try { webView.addJavascriptInterface(new AppBridge(), "AndroidApp"); } catch (Exception ignored) {}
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
        if (req == GOOGLE_REQ) {
            handleGoogleResult(data);
            return;
        }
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
