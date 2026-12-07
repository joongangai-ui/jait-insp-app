package com.joongang.insp;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends AppCompatActivity {

    // ★ 앱이 열 모바일 페이지 주소 (http/https 모두 지원). 여기만 바꾸면 됨.
    private static final String START_URL = "https://jaitpms.com/printer-monitor/nas-web/m.php";

    private WebView web;
    private ValueCallback<Uri[]> filePathCallback;
    private Uri cameraImageUri;

    private static final int REQ_FILE = 1001;
    private static final int REQ_PERMS = 2002;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        requestStartupPermissions();

        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(false);
        s.setSupportZoom(false);
        s.setTextZoom(100);            // ★ 시스템 글꼴 크기 무시 → PWA(사파리)와 동일 렌더(글자 뒤틀림 방지)
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        webUA = s.getUserAgentString();   // ★ v1.8.1: 화면(UI) 스레드에서 미리 읽어 둠 — 공유 요청은 다른 스레드에서 오므로 거기서 web 을 건드리면 안 됨

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                String scheme = u.getScheme();
                // http/https 는 앱 내부 WebView 에서, 그 외(tel/mailto/intent 등)는 외부 앱으로
                if (scheme != null && (scheme.equals("http") || scheme.equals("https"))) {
                    return false;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "처리할 앱이 없습니다", Toast.LENGTH_SHORT).show();
                }
                return true;
            }

            // 메인 페이지 로딩 실패(네트워크 끊김 등) → 친절한 오프라인 화면
            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    showOfflinePage();
                }
            }

            // ★ 페이지 로드 끝날 때마다 쿠키를 디스크에 저장 → 앱 껐다 켜도 로그인 유지(90일 지속쿠키가 살아남음)
            @Override
            public void onPageFinished(WebView view, String url) {
                try { CookieManager.getInstance().flush(); } catch (Exception ignored) {}
            }
        });

        // 오프라인 화면의 '다시 시도' → 메인 페이지 재로딩 (신뢰된 자사 페이지에만 노출)
        web.addJavascriptInterface(new Object() {
            @android.webkit.JavascriptInterface
            public void retry() { runOnUiThread(() -> web.loadUrl(START_URL)); }
            // ★ v1.7.0: 웹이 '앱 안 내려받기(로그인 유지)'가 되는 판인지 확인용 — 값만 돌려줌(권한·자료 접근 없음)
            @android.webkit.JavascriptInterface
            public int saveVer() { return 4; }   // 4 = v1.8.3: 사진+문구 공유(shareImages)   // 2 = v1.8.0: 공유(카톡·문자 등) 가능
            // ★ v1.8.0(12-03): 보고서 파일을 앱의 로그인(쿠키)으로 받아 휴대폰 '공유' 창(카톡·문자·메일 등)으로 넘김.
            //   허용: https://jaitpms.com 의 /printer-monitor/ 주소만 · 최대 5개 · 파일당 50MB. 받은 파일은 앱 임시 폴더(남에게 안 보임)에만 둠.
            @android.webkit.JavascriptInterface
            public void shareFiles(String json) { startShare(json); }
            // ★ v1.8.2(12-07): 현장 A/S 보고 문구를 휴대폰 '공유' 창으로 바로 넘김 → 카카오톡 → 보낼 대화방을 직접 고르면 문구가 입력칸에 들어감.
            //   글자만 넘김(파일·권한 접근 없음) · 최대 4000자 · 자사 주소(https://jaitpms.com/printer-monitor/)를 연 상태에서만 동작.
            @android.webkit.JavascriptInterface
            public void shareText(String text) {
                final String t = text == null ? "" : (text.length() > 4000 ? text.substring(0, 4000) : text);
                runOnUiThread(() -> {
                    try {
                        String cur = web.getUrl();
                        if (cur == null || !cur.startsWith("https://jaitpms.com/printer-monitor/")) return;
                        Intent s = new Intent(Intent.ACTION_SEND);
                        s.setType("text/plain");
                        s.putExtra(Intent.EXTRA_TEXT, t);
                        startActivity(Intent.createChooser(s, "보고 문구 보내기"));
                    } catch (Exception e) {
                        Toast.makeText(MainActivity.this, "공유 창을 열지 못했습니다", Toast.LENGTH_SHORT).show();
                    }
                });
            }
            // ★ v1.8.2: 카카오톡 앱만 실행(문구는 웹에서 복사해 둠)
            @android.webkit.JavascriptInterface
            // ★ v1.8.3(12-07): 휴대폰에 있는 현장 사진(웹이 넘겨준 그림 자료)을 문구와 함께 공유 창으로 → 카카오톡 → 대화방 선택 → 보내기.
            //   그림(image/*)만 · 최대 10장 · 장당 10MB · 앱 임시 폴더(cache/share, 남에게 안 보임)에만 둠 · 자사 주소를 연 상태에서만 동작.
            @android.webkit.JavascriptInterface
            public void shareImages(String json) {
                final String js = json == null ? "" : json;
                runOnUiThread(() -> {
                    String cur = web.getUrl();
                    if (cur == null || !cur.startsWith("https://jaitpms.com/printer-monitor/")) return;
                    startShareLocal(js);
                });
            }
            public void openKakao() {
                runOnUiThread(() -> {
                    try {
                        Intent k = getPackageManager().getLaunchIntentForPackage("com.kakao.talk");
                        if (k != null) startActivity(k);
                        else Toast.makeText(MainActivity.this, "카카오톡이 설치되어 있지 않습니다", Toast.LENGTH_SHORT).show();
                    } catch (Exception e) {
                        Toast.makeText(MainActivity.this, "카카오톡을 열지 못했습니다", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }, "JAITApp");

        web.setWebChromeClient(new WebChromeClient() {
            // getUserMedia(카메라/마이크) 권한 자동 허용
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(() -> request.grant(request.getResources()));
            }
            // 파일/사진 첨부 (input type=file, 서명 사진 등)
            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = cb;
                openFileChooser(params);
                return true;
            }
        });

        // ★ v1.7.0(12-03): 내려받기 = 앱의 로그인(쿠키)을 그대로 실어 시스템 다운로드 매니저로 '다운로드/JAIT' 폴더에 저장 → 끝나면 바로 열기.
        //   (예전: 외부 브라우저로 넘김 → 브라우저엔 로그인이 없어 접근 거부(403) — NAS 보고서·첨부파일 내려받기 실패 원인)
        web.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String ua, String cd, String mime, long len) {
                startAppDownload(url, ua, cd, mime);
            }
        });

        // 뒤로가기 = 웹 히스토리 우선
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (web.canGoBack()) web.goBack();
                else finish();
            }
        });

        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl(START_URL);

        // 앱 켤 때 새 버전 있으면 업데이트 안내(백그라운드 확인 · 시작 방해 안 되게 약간 지연)
        web.postDelayed(this::checkForUpdate, 2500);
    }

    /* 네트워크 오류 시 표시할 친절한 오프라인 화면(내장 HTML, 별도 파일 불필요) */
    private void showOfflinePage() {
        String html = "<!DOCTYPE html><html lang='ko'><head><meta charset='utf-8'>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1,user-scalable=no'>"
            + "<style>html,body{margin:0;height:100%}"
            + "body{background:#0f172a;color:#e5edf7;font-family:-apple-system,'Noto Sans KR','Malgun Gothic',sans-serif;"
            + "display:flex;align-items:center;justify-content:center;padding:24px}"
            + ".w{width:100%;max-width:360px;text-align:center}"
            + ".i{width:96px;height:96px;margin:0 auto 22px;border-radius:24px;background:#1e3a5f;"
            + "display:flex;align-items:center;justify-content:center;font-size:46px}"
            + "h1{font-size:20px;margin:0 0 10px;font-weight:800}"
            + "p{font-size:14.5px;line-height:1.6;color:#9fb4cf;margin:0 0 26px}"
            + "button{width:100%;padding:15px 0;border:0;border-radius:14px;background:#0284c7;color:#fff;font-size:16px;font-weight:800}"
            + "</style></head><body><div class='w'>"
            + "<div class='i'>&#128225;</div>"
            + "<h1>인터넷에 연결할 수 없습니다</h1>"
            + "<p>네트워크 상태를 확인한 뒤 다시 시도해주세요.<br>Wi-Fi 또는 모바일 데이터가 켜져 있는지 확인하세요.</p>"
            + "<button onclick=\"try{JAITApp.retry()}catch(e){location.reload()}\">다시 시도</button>"
            + "</div></body></html>";
        web.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
    }

    /* ─────────── 인앱 자동 업데이트 (사이드로드 APK) ─────────── */
    private static final String VERSION_URL = "https://raw.githubusercontent.com/joongangai-ui/jait-insp-app/main/app_version.json";
    private long updDownloadId = -1;
    private BroadcastReceiver updReceiver;

    private void checkForUpdate() {
        new Thread(() -> {
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                        new java.net.URL(VERSION_URL + "?_=" + System.currentTimeMillis()).openConnection();
                c.setConnectTimeout(8000); c.setReadTimeout(8000);
                c.setRequestProperty("Cache-Control", "no-cache");
                if (c.getResponseCode() != 200) return;
                java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(c.getInputStream(), "UTF-8"));
                StringBuilder sb = new StringBuilder(); String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                org.json.JSONObject j = new org.json.JSONObject(sb.toString());
                int serverCode = j.optInt("versionCode", 0);
                String serverName = j.optString("versionName", "");
                String url = j.optString("url", "");
                String notes = j.optString("notes", "");
                int myCode = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
                if (serverCode > myCode && !url.isEmpty()) {
                    runOnUiThread(() -> showUpdateDialog(serverName, notes, url));
                }
            } catch (Exception ignored) {}
        }).start();
    }

    private void showUpdateDialog(String ver, String notes, String url) {
        try {
            new androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("업데이트 있음" + (ver.isEmpty() ? "" : " (v" + ver + ")"))
                    .setMessage((notes.isEmpty() ? "새 버전이 있습니다." : notes) + "\n\n지금 업데이트할까요?\n(앱 내 설치가 안 되면 '브라우저로 받기'를 눌러 받은 뒤 설치하세요.)")
                    .setCancelable(true)
                    .setNegativeButton("나중에", null)
                    .setNeutralButton("브라우저로 받기", (d, w) -> {
                        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
                        catch (Exception e) { Toast.makeText(this, "브라우저를 열 수 없습니다", Toast.LENGTH_SHORT).show(); }
                    })
                    .setPositiveButton("업데이트", (d, w) -> startUpdateDownload(url))
                    .show();
        } catch (Exception ignored) {}
    }

    private void startUpdateDownload(String url) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !getPackageManager().canRequestPackageInstalls()) {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + getPackageName())));
                    Toast.makeText(this, "‘이 출처 설치 허용’을 켠 뒤 다시 업데이트를 눌러주세요", Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(this, "설정에서 ‘알 수 없는 앱 설치’를 허용해주세요", Toast.LENGTH_LONG).show();
                }
                return;
            }
            Toast.makeText(this, "업데이트 다운로드 중…", Toast.LENGTH_SHORT).show();
            File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            File apk = new File(dir, "update.apk");
            if (apk.exists()) apk.delete();
            android.app.DownloadManager dm = (android.app.DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            android.app.DownloadManager.Request req = new android.app.DownloadManager.Request(Uri.parse(url));
            req.setTitle("JAIT PMS 업데이트");
            req.setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, "update.apk");
            req.setMimeType("application/vnd.android.package-archive");
            registerUpdReceiver();
            updDownloadId = dm.enqueue(req);
        } catch (Exception e) {
            Toast.makeText(this, "업데이트 다운로드 실패", Toast.LENGTH_SHORT).show();
        }
    }

    private void registerUpdReceiver() {
        if (updReceiver != null) return;
        updReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent intent) {
                long id = intent.getLongExtra(android.app.DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                if (id != updDownloadId) return;
                try {
                    File apk = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "update.apk");
                    if (!apk.exists()) { Toast.makeText(MainActivity.this, "업데이트 파일을 찾지 못했습니다", Toast.LENGTH_SHORT).show(); return; }
                    Uri uri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", apk);
                    Intent install = new Intent(Intent.ACTION_VIEW);
                    install.setDataAndType(uri, "application/vnd.android.package-archive");
                    install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(install);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "설치를 시작하지 못했습니다", Toast.LENGTH_SHORT).show();
                }
                try { unregisterReceiver(updReceiver); } catch (Exception ignored) {}
                updReceiver = null;
            }
        };
        IntentFilter f = new IntentFilter(android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(updReceiver, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(updReceiver, f);
    }

    /* ★ v1.7.0: 앱 안 내려받기 — 쿠키(로그인)·브라우저 정보를 같이 보내고, 끝나면 그 파일을 바로 연다 */
    private final java.util.Map<Long, String[]> dlJobs = new java.util.HashMap<>();
    private BroadcastReceiver dlReceiver;

    private void startAppDownload(String url, String ua, String cd, String mime) {
        try {
            Uri u = Uri.parse(url);
            String sc = u.getScheme();
            if (sc == null || !(sc.equals("https") || sc.equals("http"))) {
                Toast.makeText(this, "이 파일은 앱에서 바로 받을 수 없습니다(PC에서 받아 주세요)", Toast.LENGTH_LONG).show();
                return;
            }
            String name = safeName(fileNameOf(url, cd, mime));
            String mt = (mime == null || mime.isEmpty()) ? "application/octet-stream" : mime;
            android.app.DownloadManager dm = (android.app.DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            android.app.DownloadManager.Request req = new android.app.DownloadManager.Request(u);
            String ck = CookieManager.getInstance().getCookie(url);   // 같은 주소(도메인)의 쿠키만 나옴
            if (ck != null && !ck.isEmpty()) req.addRequestHeader("Cookie", ck);
            if (ua != null && !ua.isEmpty()) req.addRequestHeader("User-Agent", ua);
            req.setMimeType(mt);
            req.setTitle(name);
            req.setDescription("JAIT PMS 내려받기");
            req.setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            boolean pub = Build.VERSION.SDK_INT >= 29
                || ContextCompat.checkSelfPermission(this, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            if (pub) req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "JAIT/" + name);
            else req.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, name);   // 구형(9 이하) 저장 권한 없을 때: 앱 전용 폴더
            registerDlReceiver();
            long id = dm.enqueue(req);
            synchronized (dlJobs) { dlJobs.put(id, new String[]{name, mt}); }
            Toast.makeText(this, "내려받는 중: " + name, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "내려받기를 시작하지 못했습니다", Toast.LENGTH_LONG).show();
        }
    }

    private void registerDlReceiver() {
        if (dlReceiver != null) return;
        dlReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent intent) {
                long id = intent.getLongExtra(android.app.DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                String[] job; synchronized (dlJobs) { job = dlJobs.remove(id); }
                if (job == null) return;
                android.app.DownloadManager dm = (android.app.DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                int st = -1;
                try (android.database.Cursor c = dm.query(new android.app.DownloadManager.Query().setFilterById(id))) {
                    if (c != null && c.moveToFirst()) st = c.getInt(c.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_STATUS));
                } catch (Exception ignored) {}
                if (st != android.app.DownloadManager.STATUS_SUCCESSFUL) {
                    Toast.makeText(MainActivity.this, "내려받기 실패: " + job[0] + " (다시 로그인 후 시도하거나 PC에서 받아 주세요)", Toast.LENGTH_LONG).show();
                    return;
                }
                try {
                    Uri fu = dm.getUriForDownloadedFile(id);
                    Intent v = new Intent(Intent.ACTION_VIEW);
                    v.setDataAndType(fu, job[1]);
                    v.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(Intent.createChooser(v, job[0]));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "저장됨: 다운로드/JAIT/" + job[0] + " (열 수 있는 앱이 없습니다)", Toast.LENGTH_LONG).show();
                }
            }
        };
        IntentFilter f = new IntentFilter(android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(dlReceiver, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(dlReceiver, f);
    }

    /* ★ v1.8.0: 공유 — 웹에서 [{url,name,mime}] 목록을 받아 로그인 실은 채 앱 임시 폴더로 받고 시스템 공유 창을 띄움 */
    private volatile boolean sharing = false;
    private volatile String webUA = null;
    // ★ v1.8.3: 웹이 넘겨준 사진(base64)을 임시 파일로 만들어 공유 창으로. 문구(text)가 있으면 함께 넘김(카톡이 받는지는 카톡 판단)
    private void startShareLocal(String json) {
        if (sharing) return;
        sharing = true;
        runOnUiThread(() -> Toast.makeText(this, "공유 준비 중…", Toast.LENGTH_SHORT).show());
        new Thread(() -> {
            ArrayList<Uri> uris = new ArrayList<>(); String err = null; String text = "";
            try {
                org.json.JSONObject root = new org.json.JSONObject(json);
                text = root.optString("text", "");
                if (text.length() > 4000) text = text.substring(0, 4000);
                org.json.JSONArray a = root.optJSONArray("items");
                File dir = new File(getCacheDir(), "share");
                if (dir.isDirectory()) { File[] old = dir.listFiles(); if (old != null) for (File f : old) { try { f.delete(); } catch (Exception ignored) {} } }
                if (!dir.isDirectory() && !dir.mkdirs()) throw new Exception("임시 폴더를 만들 수 없습니다");
                for (int i = 0; a != null && i < a.length() && i < 10; i++) {
                    org.json.JSONObject o = a.getJSONObject(i);
                    String mt = o.optString("mime", "image/jpeg");
                    if (!mt.startsWith("image/")) continue;
                    byte[] data = android.util.Base64.decode(o.optString("b64", ""), android.util.Base64.DEFAULT);
                    if (data.length == 0 || data.length > 10L * 1024 * 1024) continue;
                    File out = new File(dir, safeName(o.optString("name", "photo_" + (i + 1) + ".jpg")));
                    try (java.io.FileOutputStream fo = new java.io.FileOutputStream(out)) { fo.write(data); }
                    uris.add(FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", out));
                }
            } catch (Exception e) { err = (e.getMessage() == null ? "자료 오류" : e.getMessage()); }
            final String fe = err; final String ft = text;
            runOnUiThread(() -> {
                sharing = false;
                if (fe != null || uris.isEmpty()) { Toast.makeText(this, "공유 준비 실패: " + (fe == null ? "사진 없음" : fe), Toast.LENGTH_LONG).show(); return; }
                try {
                    Intent si;
                    if (uris.size() == 1) { si = new Intent(Intent.ACTION_SEND); si.putExtra(Intent.EXTRA_STREAM, uris.get(0)); }
                    else { si = new Intent(Intent.ACTION_SEND_MULTIPLE); si.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris); }
                    si.setType("image/*");
                    if (!ft.isEmpty()) si.putExtra(Intent.EXTRA_TEXT, ft);
                    android.content.ClipData cd = android.content.ClipData.newRawUri("", uris.get(0));
                    for (int i = 1; i < uris.size(); i++) cd.addItem(new android.content.ClipData.Item(uris.get(i)));
                    si.setClipData(cd);
                    si.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(si, "보고 보내기"));
                } catch (Exception e) {
                    Toast.makeText(this, "공유 창을 열 수 없습니다", Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    private void startShare(String json) {
        if (sharing) return;
        final List<String[]> items = new ArrayList<>();
        try {
            org.json.JSONArray a = new org.json.JSONArray(json);
            for (int i = 0; i < a.length() && i < 5; i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                String u = o.optString("url", "");
                Uri pu = Uri.parse(u);
                if (!"https".equals(pu.getScheme()) || !"jaitpms.com".equalsIgnoreCase(pu.getHost())
                        || pu.getPath() == null || !pu.getPath().startsWith("/printer-monitor/")) continue;   // 자사 주소만
                String mt = o.optString("mime", "");
                items.add(new String[]{u, safeName(o.optString("name", "")), mt.isEmpty() ? "application/octet-stream" : mt});
            }
        } catch (Exception e) { items.clear(); }
        if (items.isEmpty()) { runOnUiThread(() -> Toast.makeText(this, "공유할 파일이 없습니다", Toast.LENGTH_SHORT).show()); return; }
        sharing = true;
        runOnUiThread(() -> Toast.makeText(this, "공유 준비 중… (" + items.size() + "개)", Toast.LENGTH_SHORT).show());
        final String ua = webUA;   // ★ v1.8.1: 1.8.0 은 여기서 web.getSettings() 를 JavaBridge 스레드에서 불러 예외 → 공유 창이 안 열렸음
        new Thread(() -> {
            ArrayList<Uri> uris = new ArrayList<>(); List<String> types = new ArrayList<>(); String err = null;
            try {
                File dir = new File(getCacheDir(), "share");
                if (dir.isDirectory()) { File[] old = dir.listFiles(); if (old != null) for (File f : old) { try { f.delete(); } catch (Exception ignored) {} } }   // 지난 공유 파일 정리
                if (!dir.isDirectory() && !dir.mkdirs()) throw new Exception("임시 폴더를 만들 수 없습니다");
                for (String[] it : items) {
                    java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(it[0]).openConnection();
                    c.setConnectTimeout(15000); c.setReadTimeout(60000); c.setInstanceFollowRedirects(false);
                    String ck = CookieManager.getInstance().getCookie(it[0]);
                    if (ck != null && !ck.isEmpty()) c.setRequestProperty("Cookie", ck);
                    if (ua != null) c.setRequestProperty("User-Agent", ua);
                    int code = c.getResponseCode();
                    if (code != 200) { c.disconnect(); throw new Exception("서버 응답 " + code + " (다시 로그인 후 시도)"); }
                    String name = it[1];
                    if (name.isEmpty() || name.equals("download")) name = safeName(fileNameOf(it[0], c.getHeaderField("Content-Disposition"), it[2]));
                    File out = new File(dir, name);
                    long total = 0;
                    try (java.io.InputStream in = c.getInputStream(); java.io.FileOutputStream fo = new java.io.FileOutputStream(out)) {
                        byte[] buf = new byte[65536]; int n;
                        while ((n = in.read(buf)) > 0) { total += n; if (total > 50L * 1024 * 1024) throw new Exception("파일이 너무 큽니다"); fo.write(buf, 0, n); }
                    } finally { c.disconnect(); }
                    uris.add(FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", out));
                    types.add(it[2]);
                }
            } catch (Exception e) { err = (e.getMessage() == null ? "연결 오류" : e.getMessage()); }
            final String fe = err;
            runOnUiThread(() -> {
                sharing = false;
                if (fe != null || uris.isEmpty()) { Toast.makeText(this, "공유 준비 실패: " + (fe == null ? "파일 없음" : fe), Toast.LENGTH_LONG).show(); return; }
                try {
                    Intent si;
                    if (uris.size() == 1) {
                        si = new Intent(Intent.ACTION_SEND);
                        si.setType(types.get(0));
                        si.putExtra(Intent.EXTRA_STREAM, uris.get(0));
                    } else {
                        si = new Intent(Intent.ACTION_SEND_MULTIPLE);
                        boolean same = true; for (String t : types) if (!t.equals(types.get(0))) same = false;
                        si.setType(same ? types.get(0) : "*/*");
                        si.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                    }
                    android.content.ClipData cd = android.content.ClipData.newRawUri("", uris.get(0));
                    for (int i = 1; i < uris.size(); i++) cd.addItem(new android.content.ClipData.Item(uris.get(i)));
                    si.setClipData(cd);
                    si.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(si, "보내기"));
                } catch (Exception e) {
                    Toast.makeText(this, "공유 창을 열 수 없습니다", Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    private static String fileNameOf(String url, String cd, String mime) {
        if (cd != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("filename\\*\\s*=\\s*UTF-8''([^;]+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(cd);
            if (m.find()) { try { return java.net.URLDecoder.decode(m.group(1).trim(), "UTF-8"); } catch (Exception ignored) {} }
        }
        return android.webkit.URLUtil.guessFileName(url, cd, mime);
    }

    private static String safeName(String n) {
        if (n == null || n.trim().isEmpty()) n = "download";
        n = n.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", "_").trim();
        if (n.startsWith(".")) n = "_" + n;
        return n.length() > 120 ? n.substring(n.length() - 120) : n;
    }

    private void openFileChooser(WebChromeClient.FileChooserParams params) {
        // 갤러리/문서 선택
        Intent content = new Intent(Intent.ACTION_GET_CONTENT);
        content.addCategory(Intent.CATEGORY_OPENABLE);
        content.setType("*/*");
        String[] accept = params.getAcceptTypes();
        if (accept != null && accept.length > 0 && accept[0] != null && !accept[0].isEmpty()) {
            content.setType(accept[0].contains("image") ? "image/*" : accept[0]);
        } else {
            content.setType("*/*");
        }
        // ★ 웹 input 이 multiple 이면 여러 장 선택 허용(결과는 onActivityResult 의 clipData 로 처리됨)
        if (params != null && params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
            content.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }

        // 카메라 촬영(권한 있을 때만)
        List<Intent> extras = new ArrayList<>();
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            Intent cam = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            if (cam.resolveActivity(getPackageManager()) != null) {
                try {
                    File dir = new File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "");
                    if (!dir.exists()) dir.mkdirs();
                    String name = "IMG_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".jpg";
                    File f = new File(dir, name);
                    cameraImageUri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
                    cam.putExtra(MediaStore.EXTRA_OUTPUT, cameraImageUri);
                    cam.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    extras.add(cam);
                } catch (Exception ignored) {}
            }
        }

        Intent chooser = Intent.createChooser(content, "사진·파일 선택");
        if (!extras.isEmpty()) {
            chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, extras.toArray(new Intent[0]));
        }
        try {
            startActivityForResult(chooser, REQ_FILE);
        } catch (Exception e) {
            if (filePathCallback != null) { filePathCallback.onReceiveValue(null); filePathCallback = null; }
            Toast.makeText(this, "파일 선택을 열 수 없습니다", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE) {
            if (filePathCallback == null) return;
            Uri[] results = null;
            if (resultCode == Activity.RESULT_OK) {
                if (data != null && data.getDataString() != null) {
                    results = new Uri[]{ Uri.parse(data.getDataString()) };
                } else if (data != null && data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    results = new Uri[n];
                    for (int i = 0; i < n; i++) results[i] = data.getClipData().getItemAt(i).getUri();
                } else if (cameraImageUri != null) {
                    results = new Uri[]{ cameraImageUri };
                }
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
            cameraImageUri = null;
        }
    }

    private void requestStartupPermissions() {
        List<String> need = new ArrayList<>();
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            need.add(android.Manifest.permission.CAMERA);
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            need.add(android.Manifest.permission.RECORD_AUDIO);   // 음성 입력(마이크)
        if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                need.add(android.Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!need.isEmpty())
            ActivityCompat.requestPermissions(this, need.toArray(new String[0]), REQ_PERMS);
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        web.saveState(outState);
    }

    // ★ 앱이 백그라운드로 갈 때 쿠키를 디스크에 확실히 저장(프로세스 종료돼도 로그인 유지)
    @Override
    protected void onPause() {
        super.onPause();
        try { CookieManager.getInstance().flush(); } catch (Exception ignored) {}
    }

    @Override
    protected void onDestroy() {
        try { if (dlReceiver != null) unregisterReceiver(dlReceiver); } catch (Exception ignored) {}
        super.onDestroy();
        if (updReceiver != null) { try { unregisterReceiver(updReceiver); } catch (Exception ignored) {} updReceiver = null; }
    }
}
