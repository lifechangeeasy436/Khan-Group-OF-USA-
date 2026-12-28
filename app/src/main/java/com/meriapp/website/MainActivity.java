package com.meriapp.website;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.*;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

public class MainActivity extends AppCompatActivity {
    private WebView webView;
    private ValueCallback<Uri[]> uploadCallback;
    private static final int FILE_REQ = 1001;
    private static final int PERM_REQ = 1002;
    private static final String SITE_URL = "https://khan-group-usai.netlify.app/";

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
        if (Build.VERSION.SDK_INT >= 21) s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        askPermissions();
        webView.setWebChromeClient(new WebChromeClient(){
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params){
                uploadCallback = cb;
                try { Intent intent = params.createIntent(); intent.addCategory(Intent.CATEGORY_OPENABLE); startActivityForResult(intent, FILE_REQ); }
                catch (Exception ex) { uploadCallback = null; return false; }
                return true;
            }
            @Override public void onPermissionRequest(PermissionRequest request){ runOnUiThread(() -> request.grant(request.getResources())); }
        });
        webView.loadUrl(SITE_URL);
    }
    private void askPermissions(){
        String[] perms = {Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.READ_EXTERNAL_STORAGE};
        for (String p : perms) { if (ContextCompat.checkSelfPermission(this,p) != PackageManager.PERMISSION_GRANTED) ActivityCompat.requestPermissions(this, perms, PERM_REQ); }
    }
    @Override protected void onActivityResult(int req, int res, Intent data){
        super.onActivityResult(req,res,data);
        if (req==FILE_REQ && uploadCallback!=null){
            Uri[] results = null;
            if (res==Activity.RESULT_OK && data!=null){
                if (data.getClipData()!=null){ int c=data.getClipData().getItemCount(); results=new Uri[c]; for(int i=0;i<c;i++) results[i]=data.getClipData().getItemAt(i).getUri(); }
                else if (data.getData()!=null) results=new Uri[]{data.getData()};
            }
            uploadCallback.onReceiveValue(results); uploadCallback=null;
        }
    }
    @Override public void onBackPressed(){ if (webView!=null && webView.canGoBack()) webView.goBack(); else super.onBackPressed(); }
}
