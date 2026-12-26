package io.github.kanzakiaten.kakei;

import android.Manifest;
import android.accounts.AccountManager;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.CalendarContract;
import android.provider.MediaStore;
import android.provider.Settings;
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

import androidx.core.content.FileProvider;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.OutputStream;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 家計ポケット（GitHub Pages版）を表示するアプリ。
 * 画面はGitHubの最新版を読み込み、圏外のときはservice workerの保存分を使う。
 */
public class MainActivity extends Activity {
    private static final String HOST = "kanzakiaten.github.io";
    private static final String START = "https://kanzakiaten.github.io/kakei/index.html";
    private static final int REQ_FILE = 1, REQ_SAVE = 2, REQ_CALENDAR = 3, REQ_ACCOUNT = 4;
    /** カレンダーの読み書きは1件ずつ順番に行う。 */
    private static final ExecutorService CALENDAR = Executors.newSingleThreadExecutor();

    private WebView web;
    private CalendarSync calendar;
    private ValueCallback<Uri[]> fileCallback;
    /** カメラで撮った写真の保存先（アプリのキャッシュ内）。レシート読み取りで使う。 */
    private Uri cameraUri;
    private byte[] pendingBytes;
    private long lastBack;
    /** スマホがダークモードか。WebView は AppTheme の明暗を見て「端末に合わせる」を決める。 */
    private boolean night;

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

    /** 画面のテーマ（data-theme）が変わるたびに、上下のバーの色を合わせる。 */
    private static final String THEME_HOOK =
        "(function(){if(window.__kakeiTheme)return;window.__kakeiTheme=1;var r=document.documentElement;" +
        "function f(){var t=r.getAttribute('data-theme');if(t)KakeiApk.setDark(t==='dark')}" +
        "new MutationObserver(f).observe(r,{attributes:true,attributeFilter:['data-theme']});f()})();";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        night = isNight(getResources().getConfiguration());
        calendar = new CalendarSync(this);
        web = new WebView(this);
        setContentView(web);
        applyBars(night);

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
                view.evaluateJavascript(THEME_HOOK, null);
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
                cameraUri = null;
                boolean image = false;
                String[] types = params.getAcceptTypes();
                if (types != null) for (String t : types) if (t != null && t.startsWith("image/")) image = true;
                // 「カメラで撮る」はカメラを直接開き、それ以外はファイルを選ぶ
                Intent i = image && params.isCaptureEnabled() ? cameraIntent() : null;
                if (i == null) i = openIntent(image ? "image/*" : "*/*");
                try {
                    startActivityForResult(i, REQ_FILE);
                } catch (ActivityNotFoundException | SecurityException e) {
                    if (cameraUri != null) {
                        cameraUri = null;
                        try {
                            startActivityForResult(openIntent("image/*"), REQ_FILE);
                            return true;
                        } catch (ActivityNotFoundException e2) {
                            // fall through
                        }
                    }
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });

        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl(START);
    }

    private static boolean isNight(Configuration c) {
        return (c.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (isNight(newConfig) == night) return;
        night = !night;
        // 画面を作り直すと入力中の内容が消えるので、土台のテーマだけ差し替える
        setTheme(R.style.AppTheme);
        getTheme().applyStyle(R.style.AppTheme, true);
        // WebView は設定が変わったときに土台の明暗を見直す。値を戻して見直しだけさせる
        WebSettings s = web.getSettings();
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMediaPlaybackRequiresUserGesture(true);
    }

    /** 上下のバーと読み込み中の背景を、画面の明るさに合わせる。 */
    private void applyBars(boolean dark) {
        int color = getColor(dark ? R.color.base_dark : R.color.base_light);
        web.setBackgroundColor(color);
        getWindow().setStatusBarColor(color);
        getWindow().setNavigationBarColor(color);
        int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Build.VERSION.SDK_INT >= 26) light |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        View decor = getWindow().getDecorView();
        int flags = decor.getSystemUiVisibility();
        decor.setSystemUiVisibility(dark ? flags & ~light : flags | light);
    }

    private Intent openIntent(String type) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(type);
        return i;
    }

    /** 撮った写真をアプリのキャッシュに書いてもらうカメラの呼び出し。写真は読み取り後に次の撮影で上書きする。 */
    private Intent cameraIntent() {
        try {
            File dir = new File(getCacheDir(), "receipts");
            if (!dir.isDirectory() && !dir.mkdirs()) return null;
            File f = new File(dir, "receipt.jpg");
            if (f.exists() && !f.delete()) return null;
            cameraUri = FileProvider.getUriForFile(this, getPackageName() + ".files", f);
            Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            i.putExtra(MediaStore.EXTRA_OUTPUT, cameraUri);
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            return i;
        } catch (Exception e) {
            cameraUri = null;
            return null;
        }
    }

    private void showOffline() {
        String html = "<html><head><meta name=viewport content='width=device-width,initial-scale=1'>" +
            "<style>body{font-family:sans-serif;background:#f3f4fa;color:#161d33;padding:40px 24px;text-align:center}p{color:#5b6580;line-height:1.8}" +
            "@media(prefers-color-scheme:dark){body{background:#0d1118;color:#eef1f7}p{color:#a8b2c4}}</style></head>" +
            "<body><h2>家計ポケットを読み込めません</h2><p>はじめて開くときは、インターネットへの接続が必要です。<br>接続を確認してから、もう一度お試しください。</p>" +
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

    private void calendarChanged() {
        web.evaluateJavascript("window.PocketCalendarChanged&&PocketCalendarChanged()", null);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQ_CALENDAR) calendarChanged();
    }

    private void openCalendarSettings(String target) {
        Intent i;
        switch (target) {
            case "calendar":
                i = new Intent(Intent.ACTION_VIEW, CalendarContract.CONTENT_URI.buildUpon()
                    .appendPath("time").appendPath(String.valueOf(System.currentTimeMillis())).build());
                break;
            case "accounts":
                i = new Intent(Settings.ACTION_SYNC_SETTINGS);
                break;
            case "add":
                i = new Intent(Settings.ACTION_ADD_ACCOUNT).putExtra(Settings.EXTRA_ACCOUNT_TYPES, new String[]{"com.google"});
                break;
            case "app":
                i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
                break;
            case "verify":
                i = AccountManager.newChooseAccountIntent(null, null, new String[]{"com.google"}, null, null, null, null);
                break;
            default:
                return;
        }
        try {
            if (target.equals("verify")) startActivityForResult(i, REQ_ACCOUNT);
            else startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "この端末では開けません", Toast.LENGTH_SHORT).show();
        }
    }

    private class Bridge {
        @JavascriptInterface
        public String calendarStatus() {
            try {
                return calendar.status().toString();
            } catch (JSONException | RuntimeException e) {
                return "{\"enabled\":false,\"permission\":false}";
            }
        }

        @JavascriptInterface
        public void calendarPermission() {
            runOnUiThread(() -> requestPermissions(
                new String[]{Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR}, REQ_CALENDAR));
        }

        @JavascriptInterface
        public void calendarOpenSettings(String target) {
            runOnUiThread(() -> openCalendarSettings(target));
        }

        /** 予定の一覧を受け取り、裏でカレンダーに反映する。受け取れなければ理由を返す。 */
        @JavascriptInterface
        public String saveCalendarPlan(String json) {
            try {
                calendar.savePlan(json);
            } catch (Exception e) {
                return "予定の内容を読み取れませんでした。";
            }
            CALENDAR.execute(() -> {
                try {
                    calendar.sync();
                } catch (Exception e) {
                    // 理由は calendarStatus() の error に残り、連携の画面に出る
                }
            });
            return "";
        }

        @JavascriptInterface
        public void calendarRequest(String id, String action, String json) {
            CALENDAR.execute(() -> {
                JSONObject out = new JSONObject();
                try {
                    try {
                        out.put("data", calendar.run(action, new JSONObject(json))).put("ok", true);
                    } catch (Exception e) {
                        out.put("ok", false).put("message", e.getMessage() == null ? "連携に失敗しました。" : e.getMessage());
                    }
                } catch (JSONException e) {
                    return;
                }
                String js = "(function(f){if(f)f(" + JSONObject.quote(out.toString()) + ")})((window.PocketCallbacks||{})[" + JSONObject.quote(id) + "])";
                runOnUiThread(() -> web.evaluateJavascript(js, null));
            });
        }

        @JavascriptInterface
        public void setDark(final boolean dark) {
            runOnUiThread(() -> applyBars(dark));
        }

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
                Uri u = null;
                if (resultCode == RESULT_OK) {
                    if (data != null && data.getData() != null) u = data.getData();
                    else if (cameraUri != null) u = cameraUri;
                }
                fileCallback.onReceiveValue(u != null ? new Uri[]{u} : null);
                fileCallback = null;
            }
            cameraUri = null;
        } else if (requestCode == REQ_ACCOUNT) {
            if (resultCode == RESULT_OK) calendarChanged();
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
