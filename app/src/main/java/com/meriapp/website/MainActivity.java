package com.meriapp.website;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.http.SslError;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.*;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.google.android.gms.tasks.Task;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.android.gms.auth.api.signin.GoogleSignInClient;
import com.google.android.gms.auth.api.signin.GoogleSignInOptions;
import com.google.android.gms.common.api.ApiException;
import com.google.firebase.auth.AuthCredential;
import com.google.firebase.auth.AuthResult;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.GoogleAuthProvider;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

public class MainActivity extends AppCompatActivity {
    private WebView webView;
    private ProgressBar pageProgressBar;
    private volatile byte[] cachedNativeAuthModule;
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
    private boolean pushInitStarted = false;
    private boolean fcmTokenFetchInProgress = false;
    private FrameLayout rootLayout;
    private LinearLayout diagnosticPanel;
    private TextView diagnosticTitle;
    private TextView diagnosticDetails;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Runnable pageLoadWatchdog;
    private Runnable splashWatchdog;
    private Runnable authOperationWatchdog;
    private Runnable diagnosticHideRunnable;
    private Runnable diagnosticRepeatRunnable;
    private int navigationGeneration = 0;
    private boolean pageFinished = false;
    private boolean hardNavigationError = false;
    private boolean diagnosticRepeatActive = false;
    private String currentNavigationUrl = SITE_URL;
    private String lastDiagnosticTitle = "";
    private String lastDiagnosticMessage = "";
    private static final long PAGE_LOAD_TIMEOUT_MS = 25000L;
    private static final long STARTUP_TIMEOUT_MS = 20000L;
    private static final long ERROR_BANNER_VISIBLE_MS = 4000L;
    private static final long ERROR_BANNER_REPEAT_MS = 12000L;

    // Website se aane wale login clicks ko yahan pakadte hain
    public class AppBridge {
        @JavascriptInterface
        public void startGoogleSignIn() {
            runOnUiThread(() -> { if (isTrustedSite()) startNativeGoogleSignIn(); });
        }
        @JavascriptInterface
        public void onSessionSaved() {
            // Session website ke IndexedDB mein save ho gaya — page reload karo,
            // website khud login user ko pehchan kar dashboard khol degi
            runOnUiThread(() -> {
                if (!isTrustedSite()) return;
                clearAuthOperationWatchdog();
                hideDiagnostic();
                if (webView != null) webView.reload();
            });
        }
        // Website ko app ka FCM token do taake woh user ke account mein save kare.
        // Sirf app mein hoga — browser mein AndroidApp mojood hi nahi hota.
        @JavascriptInterface
        public String getFcmToken() {
            try {
                return getSharedPreferences("push_prefs", MODE_PRIVATE).getString("fcm_token", "");
            } catch (Exception e) {
                return "";
            }
        }
        @JavascriptInterface
        public void onSessionError(String msg) {
            runOnUiThread(() -> notifyLoginError("Session save nahi hua: " + msg));
        }
        @JavascriptInterface
        public void reportWebError(String msg) {
            if (msg != null && msg.toLowerCase().contains("auth/internal-error")) return;
            runOnUiThread(() -> showDiagnostic("Website JavaScript error", msg));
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
            scheduleAuthOperationTimeout("Google login timed out",
                    "Google account picker se 60 seconds mein response nahi mila. Retry dabakar dobara koshish karein.", 60000L);
            startActivityForResult(intent, GOOGLE_REQ);
        } catch (Exception e) {
            notifyLoginError("Google sign-in shuru nahi hua: " + e.getMessage());
        }
    }

    private void notifyLoginError(String msg) {
        clearAuthOperationWatchdog();
        if ("cancelled".equals(msg)) return;
        final String safeMessage = msg != null ? msg : "Login fail hua, lekin detail nahi mili.";
        runOnUiThread(() -> {
            try {
                if (webView != null) {
                    String js = "if(window.__nativeLoginError){window.__nativeLoginError("
                            + JSONObject.quote(safeMessage) + ");}";
                    webView.evaluateJavascript(js, null);
                }
            } catch (Exception ignored) {}
            showDiagnostic("Google/Firebase login error", safeMessage);
        });
    }

    private void handleGoogleResult(Intent data) {
        clearAuthOperationWatchdog();
        try {
            Task<GoogleSignInAccount> task = GoogleSignIn.getSignedInAccountFromIntent(data);
            GoogleSignInAccount account = task.getResult(ApiException.class);
            if (account == null || account.getIdToken() == null) {
                notifyLoginError("Google se token nahi mila. Dobara try karo.");
                return;
            }
            // Asal Google ID token ko Firebase REST se exchange karke
            // Firebase ID token + refresh token lo, phir website mein session banao.
            // (signInWithCredential wala rasta WebView mein "Invalid Value" de raha tha.)
            final String googleIdToken = account.getIdToken();
            scheduleAuthOperationTimeout("Firebase login exchange timed out",
                    "Google se response mil gaya, lekin Firebase token exchange 45 seconds mein complete nahi hua.", 45000L);
            new Thread(() -> {
                try {
                    JSONObject resp = exchangeGoogleToken(googleIdToken);
                    String fbIdToken = resp.optString("idToken", "");
                    String refreshToken = resp.optString("refreshToken", "");
                    String localId = resp.optString("localId", "");
                    String email = resp.optString("email", account.getEmail() != null ? account.getEmail() : "");
                    long expiresInSec = 3600;
                    try { expiresInSec = Long.parseLong(resp.optString("expiresIn", "3600")); } catch (Exception ignored) {}
                    if (fbIdToken.isEmpty() || refreshToken.isEmpty() || localId.isEmpty()) {
                        runOnUiThread(() -> notifyLoginError("Firebase se login token nahi mila. Dobara try karo."));
                        return;
                    }
                    long expirationTime = System.currentTimeMillis() + expiresInSec * 1000L;
                    String displayName = account.getDisplayName() != null ? account.getDisplayName() : "";
                    String photoUrl = (account.getPhotoUrl() != null) ? account.getPhotoUrl().toString() : "";
                    String sessionJson = buildSessionJson(localId, email, displayName, photoUrl,
                            fbIdToken, refreshToken, expirationTime);
                    runOnUiThread(() -> {
                        scheduleAuthOperationTimeout("Firebase session save timed out",
                                "Login token mil gaya, lekin website session 15 seconds mein save/reload nahi hui.", 15000L);
                        injectSession(sessionJson);
                    });
                } catch (Exception e) {
                    final String m = e.getMessage() != null ? e.getMessage() : "namaloom error";
                    runOnUiThread(() -> notifyLoginError("Login exchange fail: " + m));
                }
            }).start();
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

    // Google ID token -> Firebase tokens (REST accounts:signInWithIdp)
    private JSONObject exchangeGoogleToken(String googleIdToken) throws Exception {
        String postBody = "id_token=" + Uri.encode(googleIdToken) + "&providerId=google.com";
        JSONObject body = new JSONObject();
        body.put("postBody", postBody);
        body.put("requestUri", "http://localhost");
        body.put("returnSecureToken", true);
        URL url = new URL("https://identitytoolkit.googleapis.com/v1/accounts:signInWithIdp?key=AIzaSyAp3_foVCGrpOEm_bTfLHjzs-f5bsYelO4");
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("Content-Type", "application/json");
        try (OutputStream os = conn.getOutputStream()) {
            os.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        BufferedReader br = new BufferedReader(new InputStreamReader(
                code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(), StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line);
        br.close();
        JSONObject resp = new JSONObject(sb.toString());
        if (code < 200 || code >= 300) {
            String msg = resp.optJSONObject("error") != null ? resp.optJSONObject("error").optString("message", "") : sb.toString();
            throw new Exception("HTTP " + code + " " + msg);
        }
        return resp;
    }

    // Firebase Web SDK (10.12) ke UserImpl.toJSON() jaisa session object
    private String buildSessionJson(String uid, String email, String displayName, String photoUrl,
                                    String fbIdToken, String refreshToken, long expirationTime) throws Exception {
        JSONObject sts = new JSONObject();
        sts.put("refreshToken", refreshToken);
        sts.put("accessToken", fbIdToken);
        sts.put("expirationTime", expirationTime);
        JSONObject provider = new JSONObject();
        provider.put("providerId", "google.com");
        provider.put("uid", email);
        if (displayName != null && !displayName.isEmpty()) provider.put("displayName", displayName);
        if (email != null && !email.isEmpty()) provider.put("email", email);
        provider.put("phoneNumber", JSONObject.NULL);
        if (photoUrl != null && !photoUrl.isEmpty()) provider.put("photoURL", photoUrl);
        JSONObject user = new JSONObject();
        user.put("uid", uid);
        if (email != null && !email.isEmpty()) user.put("email", email);
        user.put("emailVerified", true);
        if (displayName != null && !displayName.isEmpty()) user.put("displayName", displayName);
        user.put("isAnonymous", false);
        if (photoUrl != null && !photoUrl.isEmpty()) user.put("photoURL", photoUrl);
        user.put("phoneNumber", JSONObject.NULL);
        user.put("tenantId", JSONObject.NULL);
        org.json.JSONArray providers = new org.json.JSONArray();
        providers.put(provider);
        user.put("providerData", providers);
        user.put("stsTokenManager", sts);
        long now = System.currentTimeMillis();
        user.put("createdAt", String.valueOf(now));
        user.put("lastLoginAt", String.valueOf(now));
        user.put("apiKey", "AIzaSyAp3_foVCGrpOEm_bTfLHjzs-f5bsYelO4");
        user.put("appName", "[DEFAULT]");
        return user.toString();
    }

    // Session ko website ke IndexedDB (firebaseLocalStorageDb) mein likho, phir reload
    private void injectSession(String sessionJson) {
        String key = "firebase:authUser:AIzaSyAp3_foVCGrpOEm_bTfLHjzs-f5bsYelO4:[DEFAULT]";
        String js = "(function(){"
                + "var user=" + sessionJson + ";"
                + "var key=" + JSONObject.quote(key) + ";"
                + "function put(db){return new Promise(function(res,rej){"
                + "try{var tx=db.transaction(['firebaseLocalStorage'],'readwrite');"
                + "var store=tx.objectStore('firebaseLocalStorage');"
                + "var req=store.put({fbase_key:key,value:user});"
                + "req.onerror=function(){rej(req.error||new Error('IndexedDB write failed'));};"
                + "tx.oncomplete=function(){try{db.close();}catch(e){} res(true);};"
                + "tx.onerror=function(){try{db.close();}catch(e){} rej(tx.error||new Error('IndexedDB transaction failed'));};"
                + "tx.onabort=function(){try{db.close();}catch(e){} rej(tx.error||new Error('IndexedDB transaction aborted'));};"
                + "}catch(e){rej(e);}});}"
                + "function openDb(){return new Promise(function(res,rej){"
                + "try{var r=indexedDB.open('firebaseLocalStorageDb',1);"
                + "r.onupgradeneeded=function(){try{var db=r.result;if(!db.objectStoreNames.contains('firebaseLocalStorage')){db.createObjectStore('firebaseLocalStorage',{keyPath:'fbase_key'});}}catch(e){}};"
                + "r.onsuccess=function(){res(r.result);}; r.onerror=function(){rej(r.error);};"
                + "}catch(e){rej(e);}});}"
                + "openDb().then(function(db){return put(db);}).then(function(){"
                + "try{AndroidApp.onSessionSaved();}catch(e){location.reload();}"
                + "}).catch(function(err){"
                + "try{AndroidApp.onSessionError(String(err&&err.message||err));}catch(e){}"
                + "});"
                + "})();";
        try { webView.evaluateJavascript(js, null); } catch (Exception e) {
            notifyLoginError("Session save nahi hua: " + e.getMessage());
        }
    }

    // WebView ki settings jo Firebase / Google login ke liye zaroori hain
    private void configureWebView(WebView wv) {
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        try {
            String ua = s.getUserAgentString();
            if (ua != null) s.setUserAgentString(ua.replace("; wv", "") + " KhanGroupAndroid/1.9.9");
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
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                WebResourceResponse nativeResponse = interceptNativeAuthModule(request.getUrl().toString());
                return nativeResponse != null ? nativeResponse : super.shouldInterceptRequest(view, request);
            }

            @SuppressWarnings("deprecation")
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                WebResourceResponse nativeResponse = interceptNativeAuthModule(url);
                return nativeResponse != null ? nativeResponse : super.shouldInterceptRequest(view, url);
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleScheme(url);
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleScheme(request.getUrl().toString());
            }
            @Override public void onPageStarted(WebView v, String url, android.graphics.Bitmap favicon) {
                if (!isPopup) {
                    currentNavigationUrl = url;
                    hardNavigationError = false;
                    showPageProgress();
                    beginPageWatchdog(v);
                }
            }
            @Override public void onPageFinished(WebView v, String url) {
                try { CookieManager.getInstance().flush(); } catch (Exception ignored) {}
                if (!isPopup) {
                    pageFinished = true;
                    hidePageProgress();
                    if (pageLoadWatchdog != null) mainHandler.removeCallbacks(pageLoadWatchdog);
                    if (!hardNavigationError) hideDiagnostic();
                    if (isTrustedUrl(url)) {
                        injectLoginBridge();
                        injectAndroidMenuStabilityStyles(v);
                        startSplashWatchdog(v);
                        v.postDelayed(() -> initializePushServices(), 2000);
                    }
                }
                if (isPopup && url != null && url.contains("khan-group-usai.netlify.app")) {
                    closePopup();
                    if (webView != null) webView.reload();
                }
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (!isPopup && request.isForMainFrame()) {
                    hardNavigationError = true;
                    hidePageProgress();
                    boolean networkError = isNetworkError(error.getErrorCode());
                    showDiagnostic(networkError ? "Network issue" : "Server-side issue",
                            "WebView error code " + error.getErrorCode() + ": " + error.getDescription());
                }
            }
            @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
                if (!isPopup && request.isForMainFrame()) {
                    hardNavigationError = true;
                    hidePageProgress();
                    showDiagnostic("Server-side issue", "Server ne HTTP " + response.getStatusCode()
                            + " return kiya. Host: " + safeHost(request.getUrl().toString()));
                }
            }
            @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel();
                if (!isPopup) {
                    hardNavigationError = true;
                    hidePageProgress();
                    showDiagnostic("Server-side issue", "Certificate check fail hua. Host: "
                            + safeHost(error.getUrl()) + ", SSL error code: " + error.getPrimaryError()
                            + ". Security ke liye unsafe connection allow nahi kiya gaya.");
                }
            }
        };
    }

    // Native Google sign-in ke baad website ka redirect flow dobara na chale.
    // WebView mein getRedirectResult() Android 11 par auth/internal-error deta hai;
    // normal Chrome/website par original APIbase64.js bilkul unchanged rehta hai.
    private WebResourceResponse interceptNativeAuthModule(String url) {
        if (url == null || !url.startsWith("https://khan-group-usai.netlify.app/")) return null;
        if (!url.endsWith("/APIbase64.js") && !url.contains("/APIbase64.js?")) return null;
        byte[] cachedModule = cachedNativeAuthModule;
        if (cachedModule != null) {
            return new WebResourceResponse("application/javascript", "UTF-8",
                    new ByteArrayInputStream(cachedModule));
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("Accept-Encoding", "identity");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            InputStream input = conn.getInputStream();
            BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
            StringBuilder source = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) source.append(line).append('\n');
            reader.close();
            String original = source.toString();
            String marker = "export async function checkGoogleRedirect() {";
            String replacement = marker
                    + "\n  if (navigator.userAgent.indexOf('KhanGroupAndroid/') !== -1) return null;";
            if (!original.contains(marker)) return null;
            String patched = original.replace(marker, replacement);
            String nativeSignInGuard = "export async function signInWithGoogle() {"
                    + "\n  if (navigator.userAgent.indexOf('KhanGroupAndroid/') !== -1) {"
                    + "\n    if (window.__nativeLoginInProgress) return null;"
                    + "\n    window.__nativeLoginInProgress = true;"
                    + "\n    AndroidApp.startGoogleSignIn();"
                    + "\n    return null;"
                    + "\n  }";
            patched = patched.replace("export async function signInWithGoogle() {", nativeSignInGuard);
            patched = patched.replace(
                    "  getAuth,\n",
                    "  getAuth,\n  initializeAuth,\n  indexedDBLocalPersistence,\n  browserLocalPersistence,\n");
            patched = patched.replace(
                    "export const auth = getAuth(app);",
                    "export const auth = navigator.userAgent.indexOf('KhanGroupAndroid/') !== -1"
                            + " ? initializeAuth(app, { persistence: [indexedDBLocalPersistence, browserLocalPersistence], popupRedirectResolver: null })"
                            + " : getAuth(app);");
            byte[] patchedBytes = patched.getBytes(StandardCharsets.UTF_8);
            cachedNativeAuthModule = patchedBytes;
            return new WebResourceResponse("application/javascript", "UTF-8",
                    new ByteArrayInputStream(patchedBytes));
        } catch (Exception ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // Website ke "Continue with Google" button ko asal Gmail picker se jod do
    private void injectLoginBridge() {
        String js = "(function(){"
                + "if(window.__nativeBridgeInstalled) return; window.__nativeBridgeInstalled=true;"
                + "window.addEventListener('error',function(e){try{AndroidApp.reportWebError((e.message||'JavaScript error')+' (line '+(e.lineno||'?')+')');}catch(x){}});"
                + "window.addEventListener('unhandledrejection',function(e){try{var r=e.reason;AndroidApp.reportWebError('Unhandled promise rejection: '+(r&&r.message||r||'unknown'));}catch(x){}});"
                + "window.__nativeLoginSuccess=function(token){"
                + "try{"
                + "/* session seedha IndexedDB mein save hota hai, token wala purana rasta band */"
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
                + "window.__nativePendingReject=function(err){"
                + "window.__nativeLoginInProgress=false; b.disabled=false; b.innerHTML=orig;"
                + "if(err && err.message && err.message!=='cancelled'){var e=document.getElementById('authErr'); if(e){e.textContent=err.message; e.classList.add('show');}}"
                + "};"
                + "try{AndroidApp.startGoogleSignIn();}catch(e){window.__nativePendingReject(e);}"
                + "},true);"
                + "})();";
        try { webView.evaluateJavascript(js, null); } catch (Exception ignored) {}
    }

    // Android WebView compatibility: menu overlay ki compositing flicker ko band karo.
    private void injectAndroidMenuStabilityStyles(WebView target) {
        String css = "#menuOverlay{background:rgba(3,3,9,.84)!important;-webkit-backdrop-filter:none!important;backdrop-filter:none!important;transition:none!important;}"
                + "#menuOverlay.show{opacity:1!important;}"
                + "#menuOverlay .menu-panel,#menuOverlay.show .menu-panel{transform:none!important;opacity:1!important;transition:none!important;will-change:auto!important;}"
                + "#menuOverlay .menu-item,#menuOverlay .menu-item:active{transform:none!important;transition:none!important;}"
                + "#menuOverlay .menu-user-card,#menuOverlay .menu-dp,#menuOverlay .menu-item::before,#menuOverlay .item-badge{animation:none!important;}"
                + "#menuOverlay .menu-item::before{display:none!important;}";
        String js = "(function(){var id='android-menu-stability-fix';var style=document.getElementById(id);"
                + "if(!style){style=document.createElement('style');style.id=id;document.head.appendChild(style);}"
                + "style.textContent=" + JSONObject.quote(css) + ";})();";
        try { target.evaluateJavascript(js, null); } catch (Exception ignored) {}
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
            @Override public boolean onConsoleMessage(ConsoleMessage message) {
                if (!isPopup && message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    String source = message.sourceId() != null ? message.sourceId() : "site script";
                    lastDiagnosticMessage = sanitizeDiagnostic(message.message() + "\nSource: "
                            + source + ", line " + message.lineNumber());
                    showDiagnostic("Website JavaScript error", lastDiagnosticMessage);
                }
                return true;
            }
            @Override public void onProgressChanged(WebView view, int newProgress) {
                if (!isPopup) updatePageProgress(newProgress);
            }
            @Override public void onCloseWindow(WebView window) {
                closePopup();
            }
        };
    }

    private boolean isTrustedSite() {
        return webView != null && isTrustedUrl(webView.getUrl());
    }

    private boolean isTrustedUrl(String url) {
        try { return "khan-group-usai.netlify.app".equalsIgnoreCase(Uri.parse(url).getHost()); }
        catch (Exception ignored) { return false; }
    }

    private boolean isTrustedHttpsUrl(String url) {
        return url != null && url.regionMatches(true, 0, "https://", 0, 8) && isTrustedUrl(url);
    }

    private boolean isNetworkError(int code) {
        return code == WebViewClient.ERROR_HOST_LOOKUP
                || code == WebViewClient.ERROR_CONNECT
                || code == WebViewClient.ERROR_TIMEOUT
                || code == WebViewClient.ERROR_IO
                || code == WebViewClient.ERROR_PROXY_AUTHENTICATION;
    }

    private String safeHost(String url) {
        try {
            String host = Uri.parse(url).getHost();
            return host != null ? host : "unknown";
        } catch (Exception ignored) { return "unknown"; }
    }

    private String sanitizeDiagnostic(String message) {
        String safe = message != null ? message : "Koi detail available nahi.";
        safe = safe.replaceAll("AIza[0-9A-Za-z_-]{20,}", "[API key hidden]");
        safe = safe.replaceAll("eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}", "[token hidden]");
        safe = safe.replaceAll("(?i)[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}", "[email hidden]");
        safe = safe.replaceAll("https?://[^\\s]+", "[URL hidden]");
        return safe.length() > 1000 ? safe.substring(0, 1000) + "…" : safe;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void createPageProgressBar() {
        pageProgressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pageProgressBar.setMax(100);
        pageProgressBar.setProgress(0);
        pageProgressBar.setVisibility(View.GONE);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3), Gravity.TOP);
        rootLayout.addView(pageProgressBar, params);
    }

    private void showPageProgress() {
        if (pageProgressBar == null) return;
        pageProgressBar.setProgress(4);
        pageProgressBar.setVisibility(View.VISIBLE);
    }

    private void updatePageProgress(int progress) {
        if (pageProgressBar == null) return;
        if (progress < 100) {
            pageProgressBar.setProgress(Math.max(4, progress));
            pageProgressBar.setVisibility(View.VISIBLE);
            return;
        }
        pageProgressBar.setProgress(100);
        final int generation = navigationGeneration;
        pageProgressBar.postDelayed(() -> {
            if (generation == navigationGeneration && pageFinished) hidePageProgress();
        }, 250L);
    }

    private void hidePageProgress() {
        if (pageProgressBar != null) pageProgressBar.setVisibility(View.GONE);
    }

    private void createDiagnosticPanel() {
        diagnosticPanel = new LinearLayout(this);
        diagnosticPanel.setOrientation(LinearLayout.VERTICAL);
        diagnosticPanel.setPadding(dp(14), dp(10), dp(14), dp(8));
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.rgb(255, 239, 237));
        background.setCornerRadius(dp(12));
        background.setStroke(dp(1), Color.rgb(235, 160, 154));
        diagnosticPanel.setBackground(background);
        diagnosticPanel.setElevation(dp(8));
        diagnosticPanel.setClickable(true);
        diagnosticTitle = new TextView(this);
        diagnosticTitle.setTextColor(Color.rgb(150, 30, 30));
        diagnosticTitle.setTextSize(15);
        diagnosticTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        diagnosticTitle.setText("Network ka masla");
        diagnosticPanel.addView(diagnosticTitle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        diagnosticDetails = new TextView(this);
        diagnosticDetails.setTextColor(Color.rgb(55, 45, 45));
        diagnosticDetails.setTextSize(12);
        diagnosticDetails.setMaxLines(2);
        diagnosticDetails.setEllipsize(android.text.TextUtils.TruncateAt.END);
        diagnosticDetails.setPadding(0, dp(3), 0, dp(5));
        diagnosticPanel.addView(diagnosticDetails, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button retry = new Button(this);
        retry.setText("Try again");
        retry.setAllCaps(false);
        retry.setTextSize(12);
        retry.setMinHeight(dp(36));
        retry.setMinimumHeight(dp(36));
        retry.setPadding(dp(10), 0, dp(10), 0);
        retry.setOnClickListener(v -> retryPage());
        Button copy = new Button(this);
        copy.setText("Copy details");
        copy.setAllCaps(false);
        copy.setTextSize(12);
        copy.setMinHeight(dp(36));
        copy.setMinimumHeight(dp(36));
        copy.setPadding(dp(8), 0, dp(8), 0);
        copy.setOnClickListener(v -> copyDiagnostics());
        actions.addView(retry, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams copyParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        copyParams.setMargins(dp(5), 0, 0, 0);
        actions.addView(copy, copyParams);
        diagnosticPanel.addView(actions, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams bannerParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        bannerParams.setMargins(dp(12), dp(10), dp(12), 0);
        rootLayout.addView(diagnosticPanel, bannerParams);
        diagnosticPanel.setVisibility(View.GONE);
    }

    private boolean shouldRepeatDiagnostic(String title) {
        String normalized = title != null ? title.toLowerCase(java.util.Locale.US) : "";
        return normalized.contains("network") || normalized.contains("timeout")
                || normalized.contains("timed out") || normalized.contains("server-side")
                || normalized.contains("http error") || normalized.contains("secure connection")
                || normalized.contains("startup");
    }

    private void scheduleDiagnosticAutoHide() {
        if (diagnosticHideRunnable != null) mainHandler.removeCallbacks(diagnosticHideRunnable);
        diagnosticHideRunnable = () -> {
            if (diagnosticPanel != null) diagnosticPanel.setVisibility(View.GONE);
        };
        mainHandler.postDelayed(diagnosticHideRunnable, ERROR_BANNER_VISIBLE_MS);
    }

    private void showDiagnostic(String title, String message) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runOnUiThread(() -> showDiagnostic(title, message));
            return;
        }
        if (diagnosticPanel == null) return;
        String safe = sanitizeDiagnostic(message);
        lastDiagnosticTitle = title != null ? title : "App technical issue";
        lastDiagnosticMessage = safe;
        String normalized = lastDiagnosticTitle.toLowerCase(java.util.Locale.US);
        boolean networkIssue = normalized.contains("network") || normalized.contains("timeout")
                || normalized.contains("timed out") || normalized.contains("load error");
        boolean serverIssue = normalized.contains("server") || normalized.contains("http")
                || normalized.contains("secure connection") || normalized.contains("startup");
        diagnosticTitle.setText(networkIssue ? "Network ka masla"
                : serverIssue ? "Server/technical masla" : "App ka technical masla");
        String bannerMessage = networkIssue
                ? "Network slow ya unavailable hai. Internet check karein, phir Try again dabayein."
                : serverIssue
                    ? "Website/server se sahi response nahi mila. Thori dair baad Try again karein."
                    : safe;
        if (bannerMessage.length() > 180) bannerMessage = bannerMessage.substring(0, 177) + "…";
        diagnosticDetails.setText(bannerMessage);
        diagnosticPanel.setVisibility(View.VISIBLE);
        if (pageLoadWatchdog != null) mainHandler.removeCallbacks(pageLoadWatchdog);
        if (splashWatchdog != null) mainHandler.removeCallbacks(splashWatchdog);
        clearAuthOperationWatchdog();
        diagnosticRepeatActive = shouldRepeatDiagnostic(lastDiagnosticTitle);
        if (diagnosticRepeatRunnable != null) mainHandler.removeCallbacks(diagnosticRepeatRunnable);
        scheduleDiagnosticAutoHide();
        if (diagnosticRepeatActive) {
            diagnosticRepeatRunnable = new Runnable() {
                @Override public void run() {
                    if (!diagnosticRepeatActive || diagnosticPanel == null) return;
                    diagnosticPanel.setVisibility(View.VISIBLE);
                    scheduleDiagnosticAutoHide();
                    mainHandler.postDelayed(this, ERROR_BANNER_REPEAT_MS);
                }
            };
            mainHandler.postDelayed(diagnosticRepeatRunnable, ERROR_BANNER_REPEAT_MS);
        }
    }

    private void hideDiagnostic() {
        diagnosticRepeatActive = false;
        if (diagnosticHideRunnable != null) mainHandler.removeCallbacks(diagnosticHideRunnable);
        if (diagnosticRepeatRunnable != null) mainHandler.removeCallbacks(diagnosticRepeatRunnable);
        if (diagnosticPanel != null) diagnosticPanel.setVisibility(View.GONE);
    }

    private void copyDiagnostics() {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null && diagnosticDetails != null) {
            String report = "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")\n"
                    + "Site: khan-group-usai.netlify.app\nTitle: " + lastDiagnosticTitle
                    + "\nDetails: " + lastDiagnosticMessage;
            clipboard.setPrimaryClip(ClipData.newPlainText("Khan Group app error", report));
            Toast.makeText(this, "Error details copy ho gayi", Toast.LENGTH_SHORT).show();
        }
    }

    private void retryPage() {
        clearAuthOperationWatchdog();
        hideDiagnostic();
        if (webView != null) {
            String targetUrl = currentNavigationUrl;
            if (!isTrustedHttpsUrl(targetUrl)) targetUrl = webView.getUrl();
            if (!isTrustedHttpsUrl(targetUrl)) targetUrl = SITE_URL;
            webView.stopLoading();
            webView.loadUrl(targetUrl);
        }
    }

    private void beginPageWatchdog(WebView view) {
        navigationGeneration++;
        final int generation = navigationGeneration;
        pageFinished = false;
        lastDiagnosticMessage = "";
        hideDiagnostic();
        if (pageLoadWatchdog != null) mainHandler.removeCallbacks(pageLoadWatchdog);
        if (splashWatchdog != null) mainHandler.removeCallbacks(splashWatchdog);
        clearAuthOperationWatchdog();
        pageLoadWatchdog = () -> {
            if (generation == navigationGeneration && !pageFinished) {
                hidePageProgress();
                showDiagnostic("Network issue",
                        "Android WebView ne 25 seconds mein page load complete nahi kiya. Network/asset error callback na mila ho to bhi yahan timeout dikh raha hai.");
            }
        };
        mainHandler.postDelayed(pageLoadWatchdog, PAGE_LOAD_TIMEOUT_MS);
    }

    private void startSplashWatchdog(WebView view) {
        if (splashWatchdog != null) mainHandler.removeCallbacks(splashWatchdog);
        final int generation = navigationGeneration;
        splashWatchdog = () -> {
            if (generation != navigationGeneration || view != webView) return;
            String probe = "(function(){var e=document.getElementById('splashScreen');return !!(e&&e.classList.contains('show'));})()";
            try {
                view.evaluateJavascript(probe, result -> {
                    if (generation != navigationGeneration || view != webView) return;
                    if ("true".equals(result)) {
                        String detail = "Website ka main page load ho gaya, lekin Device Verify/auth startup 20 seconds baad bhi complete nahi hua.";
                        if (lastDiagnosticMessage != null && !lastDiagnosticMessage.isEmpty())
                            detail += "\n\nAakhri WebView error: " + lastDiagnosticMessage;
                        showDiagnostic("Server-side issue", detail);
                    }
                });
            } catch (Exception e) {
                showDiagnostic("Server-side issue", "Page load hua lekin startup state check nahi ho saki: " + e.getClass().getSimpleName());
            }
        };
        mainHandler.postDelayed(splashWatchdog, STARTUP_TIMEOUT_MS);
    }

    private void scheduleAuthOperationTimeout(String title, String details, long timeoutMs) {
        clearAuthOperationWatchdog();
        authOperationWatchdog = () -> showDiagnostic(title, details);
        mainHandler.postDelayed(authOperationWatchdog, timeoutMs);
    }

    private void clearAuthOperationWatchdog() {
        if (authOperationWatchdog != null) mainHandler.removeCallbacks(authOperationWatchdog);
        authOperationWatchdog = null;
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
        rootLayout = new FrameLayout(this);
        rootLayout.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(rootLayout);
        createPageProgressBar();
        createDiagnosticPanel();
        configureWebView(webView);
        try { webView.addJavascriptInterface(new AppBridge(), "AndroidApp"); } catch (Exception ignored) {}
        askPermissions();
        initializePushServices();
        webView.setWebChromeClient(makeChromeClient(false));
        webView.setWebViewClient(makeClient(false));
        webView.loadUrl(SITE_URL);
    }

    private void initializePushServices() {
        if (!pushInitStarted) {
            pushInitStarted = true;
            try { KhanMessagingService.createChannel(this); } catch (Exception ignored) {}
        }
        fetchFcmToken();
    }

    // FCM token lo aur save karo — website baad mein isay user account se jodegi
    private void fetchFcmToken() {
        if (fcmTokenFetchInProgress) return;
        fcmTokenFetchInProgress = true;
        try {
            FirebaseMessaging.getInstance().getToken()
                    .addOnCompleteListener(task -> {
                        fcmTokenFetchInProgress = false;
                        if (task.isSuccessful() && task.getResult() != null) {
                            try {
                                getSharedPreferences("push_prefs", MODE_PRIVATE)
                                    .edit().putString("fcm_token", task.getResult()).apply();
                            } catch (Exception ignored) {}
                        }
                    });
        } catch (Exception ignored) { fcmTokenFetchInProgress = false; }
    }

    private void askPermissions() {
        String[] perms = {Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.READ_EXTERNAL_STORAGE};
        if (Build.VERSION.SDK_INT >= 33) {
            String[] allPerms = new String[perms.length + 1];
            System.arraycopy(perms, 0, allPerms, 0, perms.length);
            allPerms[perms.length] = Manifest.permission.POST_NOTIFICATIONS;
            perms = allPerms;
        }
        boolean needsRequest = false;
        for (String p : perms)
            if (ContextCompat.checkSelfPermission(this, p) != PackageManager.PERMISSION_GRANTED)
                needsRequest = true;
        if (needsRequest) ActivityCompat.requestPermissions(this, perms, PERM_REQ);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == GOOGLE_REQ) {
            clearAuthOperationWatchdog();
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

    @Override protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        if (popupWebView != null) closePopup();
        super.onDestroy();
    }
}
