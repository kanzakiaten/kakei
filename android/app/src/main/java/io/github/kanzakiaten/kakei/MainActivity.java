package io.github.kanzakiaten.kakei;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import java.io.OutputStream;
import java.util.Collections;

/**
 * 家計ポケット（GitHub Pages版）を表示するアプリ。
 * 画面はGitHubの最新版を読み込み、圏外のときはservice workerの保存分を使う。
 */
public class MainActivity extends Activity {
    private static final String HOST = "kanzakiaten.github.io";
    private static final String START = "https://kanzakiaten.github.io/kakei/index.html";
    private static final int REQ_FILE = 1, REQ_SAVE = 2;

    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private byte[] pendingBytes;
    private long lastBack;

    /** ダウンロード用のリンクを押したとき、ファイルを端末に保存する。 */
    private static final String DOWNLOAD_HOOK =
        "(function(){if(window.__kakeiApk)return;window.__kakeiApk=1;" +
        "var blobs=new Map(),oc=URL.createObjectURL.bind(URL);" +
        "URL.createObjectURL=function(b){var u=oc(b);try{blobs.set(u,b)}catch(e){}return u};" +
        "var clk=HTMLAnchorElement.prototype.click;" +
        "HTMLAnchorElement.prototype.click=function(){var h=this.href||'',b=blobs.get(h);" +
        "if(this.hasAttribute('download')&&b){var name=this.getAttribute('download')||'kakei-export.json';" +
        "var r=new FileReader();r.onload=function(){KakeiApk.saveFile(String(r.result),name,b.type||'application/octet-stream')};r.readAsDataURL(b);return}" +
        "return clk.apply(this,arguments)};})();";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setSupportMultipleWindows(false);
        s.setTextZoom(100);

        web.addJavascriptInterface(new Bridge(), "KakeiApk");
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(web, DOWNLOAD_HOOK, Collections.singleton("https://" + HOST));
        }

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if ("https".equals(u.getScheme()) && HOST.equals(u.getHost())) return false;
                openExternal(u);
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    view.evaluateJavascript(DOWNLOAD_HOOK, null);
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) showOffline();
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                try {
                    startActivityForResult(i, REQ_FILE);
                } catch (ActivityNotFoundException e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });

        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl(START);
    }

    private void showOffline() {
        String html = "<html><head><meta name=viewport content='width=device-width,initial-scale=1'></head>" +
            "<body style='font-family:sans-serif;background:#f3f4fa;color:#161d33;padding:40px 24px;text-align:center'>" +
            "<h2>家計ポケットを読み込めません</h2><p style='color:#5b6580;line-height:1.8'>はじめて開くときは、インターネットへの接続が必要です。<br>接続を確認してから、もう一度お試しください。</p>" +
            "<p><a href='" + START + "' style='display:inline-block;padding:14px 28px;border-radius:16px;background:#4a5cf0;color:#fff;text-decoration:none'>もう一度読み込む</a></p></body></html>";
        web.loadDataWithBaseURL("https://" + HOST + "/kakei/offline", html, "text/html", "utf-8", null);
    }

    private void openExternal(Uri u) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, u));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "開けるアプリがありません", Toast.LENGTH_SHORT).show();
        }
    }

    private class Bridge {
        @JavascriptInterface
        public void saveFile(String dataUrl, String name, String mime) {
            int comma = dataUrl.indexOf(',');
            if (comma < 0) return;
            final byte[] bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT);
            final String safeName = name.replaceAll("[\\\\/:*?\"<>|]", "_");
            final String type = mime.split(";")[0];
            runOnUiThread(() -> {
                pendingBytes = bytes;
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType(type.isEmpty() ? "application/octet-stream" : type);
                i.putExtra(Intent.EXTRA_TITLE, safeName);
                try {
                    startActivityForResult(i, REQ_SAVE);
                } catch (ActivityNotFoundException e) {
                    pendingBytes = null;
                    Toast.makeText(MainActivity.this, "保存先を選べません", Toast.LENGTH_SHORT).show();
                }
            });
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE) {
            if (fileCallback != null) {
                Uri u = resultCode == RESULT_OK && data != null ? data.getData() : null;
                fileCallback.onReceiveValue(u != null ? new Uri[]{u} : null);
                fileCallback = null;
            }
        } else if (requestCode == REQ_SAVE) {
            byte[] bytes = pendingBytes;
            pendingBytes = null;
            if (resultCode != RESULT_OK || data == null || data.getData() == null || bytes == null) return;
            try (OutputStream out = getContentResolver().openOutputStream(data.getData())) {
                if (out == null) throw new Exception("no stream");
                out.write(bytes);
                Toast.makeText(this, "ファイルを保存しました", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "ファイルを保存できませんでした", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    public void onBackPressed() {
        String js = "(function(){var home=document.querySelector('[data-tab=\"home\"][aria-current=\"page\"]');" +
            "if(!document.querySelector('.overlay')&&home&&!document.body.classList.contains('writing'))return 'exit';" +
            "if(window.Kakei&&Kakei.back){Kakei.back();return 'ok'}return 'exit'})()";
        web.evaluateJavascript(js, result -> {
            if (result != null && result.contains("exit")) {
                long now = System.currentTimeMillis();
                if (now - lastBack < 2000) {
                    finish();
                } else {
                    lastBack = now;
                    Toast.makeText(this, "もう一度押すと閉じます", Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        web.saveState(outState);
    }

    @Override
    protected void onPause() {
        super.onPause();
        web.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
    }
}
