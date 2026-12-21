package com.linptech.theme;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocketFactory;

/**
 * 领普 S2 触屏开关换背景（安卓版）
 *
 * 结构与网页/本地版一致：界面是 assets/index.html（裁剪 + 自动压缩在 JS 里完成），
 * 原生层通过 JavascriptInterface 提供与本地 server.py 相同的 /api 语义：
 * status / auth_url / login / devices / theme / push。
 * 登录取消了「粘贴网址」：WebView 拦截 homeassistant.local 跳转直接取 code。
 * 主题文件由本机 8443 自签 HTTPS 服务给开关拉取（assets/server.p12 为一次性自签证书，
 * 开关不校验证书名称/链，实测）。
 * token 只存在本机 SharedPreferences（allowBackup=false，不外传）。
 */
public class MainActivity extends Activity {
    private static final String TAG = "LinptechTheme";
    private static final int REQ_FILE = 42;
    private WebView webView;
    private ValueCallback<Uri[]> fileCallback;
    private final ExecutorService bg = Executors.newCachedThreadPool();
    private XiaomiCloud cloud;
    private ThemeServer themeServer;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        cloud = new XiaomiCloud(this);
        themeServer = ThemeServer.get(this);
        // 启动即监听 8443：开关拉取时 App 进程需存活；push 时也会再调 start()（幂等）
        new Thread(() -> {
            try { themeServer.start(); } catch (Exception e) { Log.e(TAG, "theme server start failed", e); }
        }).start();

        webView = new WebView(this);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowContentAccess(true);
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            WebView.setWebContentsDebuggingEnabled(true);
        }
        webView.addJavascriptInterface(new Bridge(), "AndroidBridge");
        // 状态栏由 Theme.Linptech 的常规不透明样式处理（非沉浸式），页面底色与窗口背景一致避免闪白边
        webView.setBackgroundColor(android.graphics.Color.parseColor("#edf1f6"));
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView wv, ValueCallback<Uri[]> cb,
                                             FileChooserParams params) {
                fileCallback = cb;
                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("image/*");
                try {
                    startActivityForResult(Intent.createChooser(intent, "选择图片"), REQ_FILE);
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                String url = req.getUrl().toString();
                return handleIntercept(url);
            }

            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleIntercept(url);
            }

            private boolean handleIntercept(String url) {
                if (url.startsWith("http://homeassistant.local")) {
                    String code = null;
                    try {
                        Uri u = Uri.parse(url);
                        code = u.getQueryParameter("code");
                    } catch (Exception ignored) {
                    }
                    if (code != null && !code.isEmpty()) {
                        final String c = code;
                        bg.execute(() -> {
                            try {
                                cloud.getTokenByCode(c);
                                runOnUiThread(() -> {
                                    webView.loadUrl("file:///android_asset/index.html");
                                    webView.evaluateJavascript(
                                            "window._ocLoggedIn=true;"
                                                    + "var e=document.getElementById('ocLoginState');"
                                                    + "if(e)e.textContent='✓ 已登录米家';"
                                                    + "if(window.ocLoadDevices)ocLoadDevices();", null);
                                    Toast.makeText(MainActivity.this, "米家登录成功", Toast.LENGTH_SHORT).show();
                                });
                            } catch (Exception e) {
                                Log.e(TAG, "login by intercept failed", e);
                                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                                        "登录失败: " + e.getMessage(), Toast.LENGTH_LONG).show());
                            }
                        });
                    }
                    return true; // 不让 WebView 真去解析 homeassistant.local
                }
                return false;
            }
        });
        setContentView(webView);
        webView.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE && fileCallback != null) {
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                results = new Uri[]{data.getData()};
            }
            fileCallback.onReceiveValue(results);
            fileCallback = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (webView != null) webView.destroy();
        super.onDestroy();
    }

    // ---------------- JS Bridge：与本地 server.py 相同的 /api 语义 ----------------
    class Bridge {
        @JavascriptInterface
        public void api(String action, String payloadJson, String cbId) {
            bg.execute(() -> {
                JSONObject result;
                try {
                    JSONObject payload = (payloadJson == null || payloadJson.isEmpty())
                            ? new JSONObject() : new JSONObject(payloadJson);
                    result = handle(action, payload);
                } catch (Exception e) {
                    Log.e(TAG, "bridge " + action + " failed", e);
                    result = new JSONObject();
                    try { result.put("error", String.valueOf(e.getMessage())); } catch (Exception ignored) {}
                }
                final String js = "window.__ocBridge && window.__ocBridge("
                        + JSONObject.quote(cbId) + "," + JSONObject.quote(result.toString()) + ")";
                runOnUiThread(() -> webView.evaluateJavascript(js, null));
            });
        }

        private JSONObject handle(String action, JSONObject payload) throws Exception {
            JSONObject out = new JSONObject();
            switch (action) {
                case "status": {
                    String ip = lanIp();
                    out.put("mode", "android");
                    out.put("logged_in", cloud.hasToken());
                    out.put("has_theme", themeServer.hasTheme());
                    out.put("theme_size", themeServer.size());
                    out.put("lan_ip", ip);
                    out.put("theme_url", "https://" + ip + ":8443/theme.bin");
                    return out;
                }
                case "auth_url":
                    out.put("url", cloud.buildAuthUrl());
                    return out;
                case "login": {
                    String text = payload.optString("code_url", payload.optString("code", ""));
                    String code = XiaomiCloud.extractCode(text);
                    if (code == null) throw new IllegalStateException("no_code");
                    cloud.getTokenByCode(code);
                    out.put("ok", true);
                    return out;
                }
                case "devices": {
                    if (!cloud.hasToken()) throw new IllegalStateException("not_logged_in");
                    JSONArray panels = cloud.listPanels();
                    out.put("devices", panels);
                    out.put("total_all", cloud.lastTotalAll);
                    return out;
                }
                case "theme": {
                    String b64 = payload.optString("base64", "");
                    byte[] data = Base64.decode(b64, Base64.DEFAULT);
                    if (data.length < 100) throw new IllegalStateException("theme_too_small");
                    themeServer.setTheme(data);
                    out.put("ok", true);
                    out.put("size", data.length);
                    return out;
                }
                case "push": {
                    if (!cloud.hasToken()) throw new IllegalStateException("not_logged_in");
                    JSONArray dids = payload.optJSONArray("dids");
                    if (dids == null || dids.length() == 0) throw new IllegalStateException("no_devices");
                    if (!themeServer.hasTheme()) throw new IllegalStateException("no_theme_upload_first");
                    themeServer.start();
                    String url = "https://" + lanIp() + ":8443/theme.bin";
                    // 同地址重复推送时开关不会重新下载（值没变），故先切到官方主题确认落地，再切回本机地址强制重拉
                    final String OFFICIAL_THEME = "https://s2dw.ks3-cn-shanghai.ksyuncs.com/v1/hy/theme.bin";
                    JSONArray results = new JSONArray();
                    for (int i = 0; i < dids.length(); i++) {
                        String did = dids.optString(i);
                        JSONObject e = new JSONObject();
                        e.put("did", did);
                        e.put("url", url);
                        try {
                            String cur = null;
                            try { cur = cloud.getTheme(did); } catch (Exception ignored) {}
                            if (url.equals(cur)) {
                                e.put("note", "同地址强制刷新（切换官方主题后重推）");
                                try {
                                    cloud.setProp(did, OFFICIAL_THEME);
                                    for (int k = 0; k < 5; k++) {
                                        Thread.sleep(2000);
                                        if (OFFICIAL_THEME.equals(cloud.getTheme(did))) break;
                                    }
                                } catch (Exception ignored) {
                                    // 切官方失败也继续直推本机地址
                                }
                            }
                            cloud.setProp(did, url);
                            String last = null;
                            boolean confirmed = false;
                            for (int k = 0; k < 6; k++) {
                                Thread.sleep(3000);
                                last = cloud.getTheme(did);
                                if (url.equals(last)) { confirmed = true; break; }
                            }
                            e.put("ok", confirmed);
                            e.put("final_value", last == null ? "" : last);
                            if (!confirmed) e.put("detail", "设备回滚了主题地址（多为文件超约 100KB 上限）");
                        } catch (Exception ex) {
                            e.put("ok", false);
                            e.put("detail", String.valueOf(ex.getMessage()));
                        }
                        results.put(e);
                    }
                    out.put("ok", true);
                    out.put("results", results);
                    return out;
                }
                default:
                    throw new IllegalStateException("unknown_action:" + action);
            }
        }
    }

    static String lanIp() {
        // 优先 Wi-Fi IPv4
        try {
            List<NetworkInterface> ifaces = Collections.list(NetworkInterface.getNetworkInterfaces());
            for (NetworkInterface ni : ifaces) {
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                String name = ni.getName().toLowerCase();
                if (!name.contains("wlan") && !name.contains("eth")) continue;
                for (java.net.InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress addr = ia.getAddress();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        try {
            List<NetworkInterface> ifaces = Collections.list(NetworkInterface.getNetworkInterfaces());
            for (NetworkInterface ni : ifaces) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (java.net.InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress addr = ia.getAddress();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "127.0.0.1";
    }

    // ---------------- 主题 HTTPS 服务（开关拉取，监听 8443） ----------------
    static class ThemeServer {
        // 进程级单例：Activity 重建（退出重进、配置变化）时复用同一实例，
        // 避免第二个实例重复绑定 8443 报 Address already in use，
        // 也保证各实例看到的 themeBytes 一致（旧代码下新实例写入后旧实例仍发旧字节）。
        private static ThemeServer shared;

        static synchronized ThemeServer get(Context ctx) {
            if (shared == null) shared = new ThemeServer(ctx.getApplicationContext());
            return shared;
        }

        private final Context ctx;
        private volatile byte[] themeBytes;
        private ServerSocket serverSocket;
        private boolean started;

        ThemeServer(Context ctx) {
            this.ctx = ctx;
            File f = new File(ctx.getFilesDir(), "theme.bin");
            if (f.exists()) {
                try (InputStream in = new FileInputStream(f)) {
                    themeBytes = readAll(in);
                } catch (Exception ignored) {
                }
            }
        }

        boolean hasTheme() { return themeBytes != null && themeBytes.length > 0; }
        int size() { return themeBytes == null ? 0 : themeBytes.length; }

        void setTheme(byte[] data) throws IOException {
            themeBytes = data;
            try (OutputStream out = new FileOutputStream(new File(ctx.getFilesDir(), "theme.bin"))) {
                out.write(data);
            }
        }

        synchronized void start() throws Exception {
            if (started) return;
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (InputStream in = ctx.getAssets().open("server.p12")) {
                ks.load(in, "linp1234".toCharArray());
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, "linp1234".toCharArray());
            SSLContext ssl = SSLContext.getInstance("TLS");
            ssl.init(kmf.getKeyManagers(), null, null);
            SSLServerSocketFactory factory = ssl.getServerSocketFactory();
            try {
                serverSocket = (javax.net.ssl.SSLServerSocket) factory.createServerSocket();
                serverSocket.setReuseAddress(true);
                serverSocket.bind(new java.net.InetSocketAddress(8443));
            } catch (java.net.BindException be) {
                // 兜底：已有实例在服务时探测连通后复用，绝不让推送因重复绑定失败
                if (probeServing()) {
                    started = true;
                    Log.i(TAG, "theme https already serving on 8443, reuse");
                    return;
                }
                throw be;
            }
            started = true;
            Thread t = new Thread(this::serveLoop);
            t.setDaemon(true);
            t.start();
            Log.i(TAG, "theme https server on 8443");
        }

        private boolean probeServing() {
            try (Socket s = new Socket()) {
                s.connect(new java.net.InetSocketAddress("127.0.0.1", 8443), 800);
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        private void serveLoop() {
            while (!serverSocket.isClosed()) {
                try {
                    Socket s = serverSocket.accept();
                    Thread t = new Thread(() -> {
                        try { handle(s); } catch (Exception e) {
                            Log.e(TAG, "theme handle failed", e);
                            try { s.close(); } catch (Exception ignored) {}
                        }
                    });
                    t.setDaemon(true);
                    t.start();
                } catch (Exception e) {
                    if (!serverSocket.isClosed()) Log.e(TAG, "theme accept failed", e);
                }
            }
        }

        private void handle(Socket s) throws IOException {
            // 读请求行+头（到空行），只回应 /theme.bin
            InputStream in = s.getInputStream();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int b;
            int newlines = 0;
            while ((b = in.read()) != -1) {
                head.write(b);
                if (b == '\n') { newlines++; if (newlines == 2) break; }
                else if (b != '\r') newlines = 0;
                if (head.size() > 8192) break;
            }
            String req = head.toString("UTF-8");
            OutputStream out = s.getOutputStream();
            byte[] data = themeBytes;
            if (req.startsWith("GET /theme.bin") && data != null) {
                String respHead = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: "
                        + data.length + "\r\nConnection: close\r\n\r\n";
                out.write(respHead.getBytes(StandardCharsets.UTF_8));
                out.write(data);
                Log.i(TAG, "theme served " + data.length + "B");
            } else {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            }
            out.flush();
            s.close();
        }

        static byte[] readAll(InputStream in) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    // ---------------- 小米云（复刻官方 ha_xiaomi_home 的 OAuth2 + prop 接口） ----------------
    static class XiaomiCloud {
        private static final String CLIENT_ID = "2882303761520251711";
        private static final String REDIRECT_URI = "http://homeassistant.local:8123";
        private static final String AUTH_URL = "https://account.xiaomi.com/oauth2/authorize";
        private static final String API_HOST = "ha.api.io.mi.com";
        private final SharedPreferences prefs;
        int lastTotalAll = 0;

        XiaomiCloud(Context ctx) {
            prefs = ctx.getSharedPreferences("tokens", Context.MODE_PRIVATE);
        }

        boolean hasToken() { return prefs.contains("refresh_token"); }

        private String deviceId() {
            String d = prefs.getString("device_id", null);
            if (d == null) {
                d = "ha." + UUID.randomUUID();
                prefs.edit().putString("device_id", d).apply();
            }
            return d;
        }

        private String state() {
            try {
                java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
                byte[] h = md.digest(("d=" + deviceId()).getBytes(StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                for (byte x : h) sb.append(String.format("%02x", x));
                return sb.toString();
            } catch (Exception e) {
                return "state";
            }
        }

        String buildAuthUrl() {
            return AUTH_URL + "?redirect_uri=" + URLEncoder.encode(REDIRECT_URI, StandardCharsets.UTF_8)
                    + "&client_id=" + CLIENT_ID + "&response_type=code&device_id=" + deviceId()
                    + "&state=" + state() + "&skip_confirm=True";
        }

        static String extractCode(String text) {
            if (text == null) return null;
            text = text.trim();
            if (text.contains("code=")) {
                Uri u = Uri.parse(text);
                String c = u.getQueryParameter("code");
                if (c != null) return c;
            }
            return text.isEmpty() ? null : text.split("\\s+")[0];
        }

        private JSONObject getToken(JSONObject data) throws Exception {
            String url = "https://" + API_HOST + "/app/v2/ha/oauth/get_token?data="
                    + URLEncoder.encode(data.toString(), StandardCharsets.UTF_8);
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", UA());
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(30000);
            String body = readBody(conn);
            JSONObject obj = new JSONObject(body);
            if (obj.optInt("code", -1) != 0 || !obj.has("result")) {
                throw new IllegalStateException("get_token failed: " + body);
            }
            JSONObject res = obj.getJSONObject("result");
            prefs.edit()
                    .putString("access_token", res.optString("access_token"))
                    .putString("refresh_token", res.optString("refresh_token"))
                    .putLong("expires_ts", System.currentTimeMillis() / 1000
                            + (long) (res.optLong("expires_in", 0) * 0.7))
                    .apply();
            return res;
        }

        void getTokenByCode(String code) throws Exception {
            JSONObject data = new JSONObject();
            data.put("client_id", Long.parseLong(CLIENT_ID));
            data.put("redirect_uri", REDIRECT_URI);
            data.put("code", code);
            data.put("device_id", deviceId());
            getToken(data);
        }

        private String accessToken() throws Exception {
            long exp = prefs.getLong("expires_ts", 0);
            if (exp < System.currentTimeMillis() / 1000) {
                JSONObject data = new JSONObject();
                data.put("client_id", Long.parseLong(CLIENT_ID));
                data.put("redirect_uri", REDIRECT_URI);
                data.put("refresh_token", prefs.getString("refresh_token", ""));
                getToken(data);
            }
            return prefs.getString("access_token", "");
        }

        private String UA() {
            return "ha_xiaomi_home/v0.5.0  client/" + deviceId();
        }

        Object post(String path, JSONObject data) throws Exception {
            HttpURLConnection conn = (HttpURLConnection) new URL("https://" + API_HOST + path).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("Host", API_HOST);
            conn.setRequestProperty("X-Client-BizId", "haapi");
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Authorization", "Bearer" + accessToken());
            conn.setRequestProperty("X-Client-AppId", CLIENT_ID);
            conn.setRequestProperty("User-Agent", UA());
            try (OutputStream out = conn.getOutputStream()) {
                out.write(data.toString().getBytes(StandardCharsets.UTF_8));
            }
            String body = readBody(conn);
            JSONObject obj = new JSONObject(body);
            if (obj.optInt("code", -1) != 0) {
                throw new IllegalStateException(path + " code=" + obj.optInt("code", -1)
                        + " msg=" + obj.optString("message", ""));
            }
            return obj.opt("result");
        }

        private static String readBody(HttpURLConnection conn) throws Exception {
            InputStream in = conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) return "";
            try (BufferedReader r = new BufferedReader(new java.io.InputStreamReader(in, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
                return sb.toString();
            }
        }

        private static List<String> keysOf(JSONObject o) {
            List<String> ks = new ArrayList<>();
            if (o != null) { java.util.Iterator<String> it = o.keys(); while (it.hasNext()) ks.add(it.next()); }
            return ks;
        }

        private JSONObject deviceListPage(JSONArray dids, String startDid) throws Exception {
            JSONObject data = new JSONObject();
            data.put("limit", 200);
            data.put("get_split_device", true);
            data.put("get_third_device", true);
            data.put("dids", dids);
            if (startDid != null) data.put("start_did", startDid);
            JSONObject res = (JSONObject) post("/app/v2/home/device_list_page", data);
            JSONObject out = new JSONObject();
            JSONArray list = res.optJSONArray("list");
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject d = list.optJSONObject(i);
                    if (d != null && d.has("did")) out.put(d.getString("did"), d);
                }
            }
            if (res.optBoolean("has_more") && res.has("next_start_did")) {
                JSONObject more = deviceListPage(dids, res.getString("next_start_did"));
                for (String k : keysOf(more)) out.put(k, more.get(k));
            }
            return out;
        }

        JSONArray listPanels() throws Exception {
            JSONObject homeData = new JSONObject();
            homeData.put("limit", 150);
            homeData.put("fetch_share", true);
            homeData.put("fetch_share_dev", true);
            homeData.put("plat_form", 0);
            homeData.put("app_ver", 9);
            JSONObject hi = (JSONObject) post("/app/v2/homeroom/gethome", homeData);
            List<String> didList = new ArrayList<>();
            for (String src : new String[]{"homelist", "share_home_list"}) {
                JSONArray homes = hi.optJSONArray(src);
                if (homes == null) continue;
                for (int i = 0; i < homes.length(); i++) {
                    JSONObject home = homes.optJSONObject(i);
                    if (home == null) continue;
                    JSONArray ds = home.optJSONArray("dids");
                    if (ds != null) for (int j = 0; j < ds.length(); j++) didList.add(ds.optString(j));
                    JSONArray rooms = home.optJSONArray("roomlist");
                    if (rooms != null) for (int r = 0; r < rooms.length(); r++) {
                        JSONObject room = rooms.optJSONObject(r);
                        JSONArray rd = room == null ? null : room.optJSONArray("dids");
                        if (rd != null) for (int j = 0; j < rd.length(); j++) didList.add(rd.optString(j));
                    }
                }
            }
            Collections.sort(didList);
            JSONObject all = new JSONObject();
            for (int i = 0; i < didList.size(); i += 150) {
                JSONArray chunk = new JSONArray();
                for (int j = i; j < Math.min(i + 150, didList.size()); j++) chunk.put(didList.get(j));
                JSONObject page = deviceListPage(chunk, null);
                for (String k : keysOf(page)) all.put(k, page.get(k));
            }
            try {
                JSONObject shared = deviceListPage(new JSONArray(), null);
                for (String k : keysOf(shared)) if (!all.has(k)) all.put(k, shared.get(k));
            } catch (Exception ignored) {
            }
            lastTotalAll = all.length();

            JSONArray panels = new JSONArray();
            List<String> dids = keysOf(all);
            Collections.sort(dids);
            for (String did : dids) {
                JSONObject d = all.optJSONObject(did);
                if (d == null) continue;
                String model = d.optString("model", "");
                String name = d.optString("name", "");
                boolean isPanel = model.equals("linp.switch.s2dw3") || model.contains("s2dw")
                        || (model.startsWith("linp") && name.contains("触屏开关"));
                if (!isPanel) continue;
                JSONObject p = new JSONObject();
                p.put("did", did);
                p.put("name", name);
                p.put("model", model);
                p.put("localip", d.optString("localip", ""));
                p.put("mac", d.optString("mac", ""));
                p.put("online", d.optBoolean("isOnline", false));
                p.put("rssi", d.optString("rssi", ""));
                JSONObject extra = d.optJSONObject("extra");
                p.put("fw_version", extra == null ? "" : extra.optString("fw_version", ""));
                try { p.put("current_theme", getTheme(did)); } catch (Exception ignored) { p.put("current_theme", ""); }
                panels.put(p);
            }
            return panels;
        }

        String getTheme(String did) throws Exception {
            JSONArray params = new JSONArray();
            JSONObject q = new JSONObject();
            q.put("did", did); q.put("siid", 11); q.put("piid", 7);
            params.put(q);
            JSONObject data = new JSONObject();
            data.put("datasource", 1); data.put("params", params);
            JSONArray r = (JSONArray) post("/app/v2/miotspec/prop/get", data);
            if (r != null && r.length() > 0) return r.optJSONObject(0) != null ? r.optJSONObject(0).optString("value", "") : "";
            return "";
        }

        void setProp(String did, String url) throws Exception {
            JSONArray params = new JSONArray();
            JSONObject q = new JSONObject();
            q.put("did", did); q.put("siid", 11); q.put("piid", 7); q.put("value", url);
            params.put(q);
            JSONObject data = new JSONObject();
            data.put("params", params);
            post("/app/v2/miotspec/prop/set", data);
        }
    }
}
