package com.tvremote.lg;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Environment;
import android.provider.Settings;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.RecognizerIntent;
import android.util.Base64;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/**
 * The whole remote UI lives in assets/index.html. This activity only gives that page what a web page
 * can't do on its own:
 *  - WebSockets to the TV (LG TVs use a self-signed certificate on port 3001, which a WebView refuses)
 *  - voice typing through Android's speech recognizer
 *  - finding LG TVs on the Wi-Fi (SSDP) and Wake-on-LAN to turn the TV on
 *  - the phone's volume keys and Back button, and vibration
 */
public class MainActivity extends Activity {
    private static final int REQ_VOICE = 41;

    private WebView web;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, WebSocket> sockets = new ConcurrentHashMap<>();
    private final Map<String, Long> sockTokens = new ConcurrentHashMap<>();
    private final AtomicLong sockSeq = new AtomicLong(0);
    private final AtomicLong kaSeq = new AtomicLong(0);
    private OkHttpClient http;
    private OkHttpClient netHttp;
    private volatile boolean volumeKeys = true;
    private volatile boolean keepAliveOn = false;
    private ConnectivityManager.NetworkCallback netCb;
    private static volatile MainActivity activeInstance;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        activeInstance = this;
        http = buildClient();
        netHttp = new OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .followRedirects(true)
                .build();

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#08090D"));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        s.setTextZoom(100);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "Native");
        setContentView(web);
        boolean isNight = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        applyNativeTheme(!isNight);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        registerNetworkWatch();
        web.loadUrl("file:///android_asset/index.html");
    }

    private void registerNetworkWatch() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;
            netCb = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) { js("__resume", "net"); }
            };
            cm.registerDefaultNetworkCallback(netCb);
        } catch (Exception ignored) { }
    }

    @SuppressWarnings("deprecation")
    private void applyNativeTheme(boolean light) {
        int bg = Color.parseColor(light ? "#EDF1F7" : "#08090D");
        if (web != null) web.setBackgroundColor(bg);
        Window w = getWindow();
        w.setStatusBarColor(bg);
        w.setNavigationBarColor(bg);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(light ? mask : 0, mask);
            }
        } else {
            View d = w.getDecorView();
            int flags = d.getSystemUiVisibility();
            int mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            d.setSystemUiVisibility(light ? (flags | mask) : (flags & ~mask));
        }
    }

    // LG's TV certificate is self-signed and issued for the TV itself, so it can't be checked.
    // This client is only ever used for connections to the TV on the local network.
    private static OkHttpClient buildClient() {
        try {
            X509TrustManager trustAll = new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] c, String a) {}
                @Override public void checkServerTrusted(X509Certificate[] c, String a) {}
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            };
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{trustAll}, new SecureRandom());
            SSLSocketFactory f = ctx.getSocketFactory();
            HostnameVerifier anyHost = (h, sess) -> true;
            return new OkHttpClient.Builder()
                    .sslSocketFactory(f, trustAll)
                    .hostnameVerifier(anyHost)
                    .connectTimeout(4, TimeUnit.SECONDS)
                    .readTimeout(0, TimeUnit.MILLISECONDS)
                    .pingInterval(15, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(true)
                    .build();
        } catch (Exception e) {
            return new OkHttpClient();
        }
    }

    /** Runs a JS function on the page: fn(arg1, arg2, ...) with every argument JSON-quoted. */
    private void js(String fn, Object... args) {
        StringBuilder b = new StringBuilder("window.").append(fn).append(" && window.").append(fn).append('(');
        for (int i = 0; i < args.length; i++) {
            if (i > 0) b.append(',');
            Object a = args[i];
            if (a == null) b.append("null");
            else if (a instanceof Number || a instanceof Boolean) b.append(a);
            else if (a instanceof JSONArray || a instanceof JSONObject) b.append(a.toString());
            else b.append(JSONObject.quote(a.toString()));
        }
        b.append(')');
        final String code = b.toString();
        main.post(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    private class Bridge {
        @JavascriptInterface
        public void open(final String id, String url) {
            final long tok = sockSeq.incrementAndGet();
            sockTokens.put(id, tok);
            WebSocket old = sockets.remove(id);
            if (old != null) old.cancel();
            Request req = new Request.Builder().url(url).build();
            WebSocket ws = http.newWebSocket(req, new WebSocketListener() {
                private boolean current() { return Long.valueOf(tok).equals(sockTokens.get(id)); }
                @Override public void onOpen(WebSocket w, Response r) { if (current()) js("__ws", id, "open", ""); }
                @Override public void onMessage(WebSocket w, String text) { if (current()) js("__ws", id, "msg", text); }
                @Override public void onClosed(WebSocket w, int code, String reason) {
                    if (current()) {
                        sockets.remove(id, w);
                        js("__ws", id, "close", reason == null ? "" : reason);
                    }
                }
                @Override public void onFailure(WebSocket w, Throwable t, Response r) {
                    if (current()) {
                        sockets.remove(id, w);
                        if ("main".equals(id)) try { http.connectionPool().evictAll(); } catch (Exception ignored) { }
                        js("__ws", id, "error", t == null ? "error" : String.valueOf(t.getMessage()));
                    }
                }
            });
            if (Long.valueOf(tok).equals(sockTokens.get(id))) sockets.put(id, ws);
            else ws.cancel();
        }

        @JavascriptInterface
        public boolean send(String id, String text) {
            WebSocket w = sockets.get(id);
            return w != null && w.send(text);
        }

        @JavascriptInterface
        public void close(String id) {
            sockTokens.remove(id);
            WebSocket w = sockets.remove(id);
            if (w != null) w.close(1000, "bye");
        }

        @JavascriptInterface
        public void voice(String prompt) {
            main.post(() -> {
                Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag());
                i.putExtra(RecognizerIntent.EXTRA_PROMPT, prompt == null || prompt.isEmpty() ? "Speak to type on the TV" : prompt);
                i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
                try {
                    startActivityForResult(i, REQ_VOICE);
                } catch (ActivityNotFoundException e) {
                    js("__voice", null, "No voice typing on this phone. Install or update the Google app.");
                }
            });
        }

        @JavascriptInterface
        public void vibrate(int ms) {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(Math.max(1, ms), VibrationEffect.DEFAULT_AMPLITUDE));
            else v.vibrate(ms);
        }

        @JavascriptInterface
        public void setVolumeKeys(boolean on) { volumeKeys = on; }

        @JavascriptInterface
        public void setTheme(boolean light) { main.post(() -> applyNativeTheme(light)); }

        @JavascriptInterface
        public void setKeepAlive(boolean on, String tvName) {
            keepAliveOn = on;
            main.post(() -> updateKeepAliveService(on, tvName));
        }

        @JavascriptInterface
        public void discover() { new Thread(MainActivity.this::ssdpSearch, "ssdp").start(); }

        @JavascriptInterface
        public void wake(String mac, String ip) { new Thread(() -> wakeOnLan(mac, ip), "wol").start(); }

        /** Downloads an app logo from the TV and hands it to the page as a data: URL (null if it failed). */
        @JavascriptInterface
        public void fetchImage(final String id, String url) {
            Request req;
            try { req = new Request.Builder().url(url).build(); } catch (Exception e) { js("__img", id, null); return; }
            http.newCall(req).enqueue(new Callback() {
                @Override public void onFailure(Call c, IOException e) { js("__img", id, null); }
                @Override public void onResponse(Call c, Response r) {
                    try (Response res = r) {
                        if (!res.isSuccessful() || res.body() == null) { js("__img", id, null); return; }
                        byte[] bytes = res.body().bytes();
                        String type = res.header("Content-Type", "image/png");
                        if (type == null || !type.startsWith("image/")) type = "image/png";
                        js("__img", id, "data:" + type + ";base64," + Base64.encodeToString(bytes, Base64.NO_WRAP));
                    } catch (Exception e) {
                        js("__img", id, null);
                    }
                }
            });
        }

        @JavascriptInterface
        public void exitApp() { main.post(MainActivity.this::finish); }

        @JavascriptInterface
        public String version() {
            try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public void update(String url) { main.post(() -> startUpdate(url)); }

        @JavascriptInterface
        public void checkUpdate() { checkLatestRelease(); }
    }

    private void updateKeepAliveService(boolean on, String tvName) {
        try {
            if (on) {
                Intent i = new Intent(this, KeepAliveService.class)
                        .setAction(KeepAliveService.ACTION_START)
                        .putExtra(KeepAliveService.EXTRA_TV_NAME, tvName == null ? "LG TV" : tvName);
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
                else startService(i);
            } else {
                stopService(new Intent(this, KeepAliveService.class));
            }
        } catch (Exception ignored) { }
    }

    static void nativeKeepAliveTick() {
        MainActivity a = activeInstance;
        if (a == null || !a.keepAliveOn) return;
        WebSocket w = a.sockets.get("main");
        if (w != null) {
            String msg = "{\"type\":\"request\",\"id\":\"ka_" + a.kaSeq.incrementAndGet() + "\",\"uri\":\"ssap://audio/getVolume\"}";
            if (!w.send(msg)) {
                a.sockets.remove("main", w);
                try { a.http.connectionPool().evictAll(); } catch (Exception ignored) { }
                a.js("__resume", "ka");
            }
        } else {
            try { a.http.connectionPool().evictAll(); } catch (Exception ignored) { }
            a.js("__resume", "ka");
        }
    }

    static void onUserDisconnect() {
        MainActivity a = activeInstance;
        if (a == null) return;
        a.keepAliveOn = false;
        a.js("__userDisconnect");
    }

    private static int parseIntSafe(String s) {
        try { return Integer.parseInt(s.replaceAll("[^0-9]", "")); } catch (Exception e) { return 0; }
    }

    private static int compareVersions(String a, String b) {
        String[] pa = a.split("\\."), pb = b.split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? parseIntSafe(pa[i]) : 0;
            int vb = i < pb.length ? parseIntSafe(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    /** Checks the public GitHub release page directly (avoids the 60/hr unauthenticated api.github.com limit). */
    private void checkLatestRelease() {
        String cur = "";
        try { cur = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) { }
        final String current = cur == null ? "" : cur;
        Request req = new Request.Builder()
                .url("https://github.com/seanaragon/lg-tv-remote/releases/latest")
                .header("User-Agent", "TV-Remote-Android/" + current)
                .header("Cache-Control", "no-cache")
                .build();
        netHttp.newCall(req).enqueue(new Callback() {
            @Override public void onFailure(Call c, IOException e) { js("__updateCheck", null, current); }
            @Override public void onResponse(Call c, Response r) {
                try (Response res = r) {
                    if (!res.isSuccessful() || res.body() == null) { js("__updateCheck", null, current); return; }
                    String body = res.body().string();
                    Matcher m = Pattern.compile("TV Remote\\s+(\\d+\\.\\d+\\.\\d+)").matcher(body);
                    if (!m.find()) { js("__updateCheck", null, current); return; }
                    String latest = m.group(1);
                    js("__updateCheck", compareVersions(latest, current) > 0 ? latest : "", current);
                } catch (Exception e) {
                    js("__updateCheck", null, current);
                }
            }
        });
    }

    // ---- in-app update: download the new APK and hand it to Android's installer ----
    private long updateId = -1;
    private BroadcastReceiver updateDone;

    private void startUpdate(String url) {
        if (!url.startsWith("https://github.com/seanaragon/lg-tv-remote/")) return;
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            js("__update", "allow");
            try { startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()))); }
            catch (ActivityNotFoundException ignored) { }
            return;
        }
        DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
        if (dm == null) { js("__update", "error"); return; }
        java.io.File old = new java.io.File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "TV-Remote.apk");
        if (old.exists()) old.delete();
        DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url))
                .setTitle("TV Remote update")
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, "TV-Remote.apk");
        if (updateDone == null) {
            updateDone = new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    long id = i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                    if (id != updateId) return;
                    Uri apk = dm.getUriForDownloadedFile(id);
                    if (apk == null) { js("__update", "error"); return; }
                    js("__update", "install");
                    Intent in = new Intent(Intent.ACTION_VIEW).setDataAndType(apk, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { startActivity(in); } catch (ActivityNotFoundException e) { js("__update", "error"); }
                }
            };
            IntentFilter f = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(updateDone, f, Context.RECEIVER_EXPORTED);
            else registerReceiver(updateDone, f);
        }
        updateId = dm.enqueue(r);
        js("__update", "downloading");
    }

    // ---- find LG TVs: SSDP search for the webOS second-screen service ----
    private void ssdpSearch() {
        WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock lock = null;
        JSONArray found = new JSONArray();
        Set<String> seen = new HashSet<>();
        try {
            if (wifi != null) { lock = wifi.createMulticastLock("tvremote"); lock.setReferenceCounted(false); lock.acquire(); }
            DatagramSocket sock = new DatagramSocket();
            sock.setSoTimeout(700);
            String[] targets = {"urn:lge-com:service:webos-second-screen:1", "urn:schemas-upnp-org:device:MediaRenderer:1"};
            InetAddress group = InetAddress.getByName("239.255.255.250");
            long end = System.currentTimeMillis() + 3500;
            int round = 0;
            while (System.currentTimeMillis() < end) {
                if (round++ < 3) {
                    for (String st : targets) {
                        String msg = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: " + st + "\r\n\r\n";
                        byte[] d = msg.getBytes("UTF-8");
                        sock.send(new DatagramPacket(d, d.length, group, 1900));
                    }
                }
                byte[] buf = new byte[2048];
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    sock.receive(p);
                } catch (SocketTimeoutException t) {
                    continue;
                }
                String text = new String(p.getData(), 0, p.getLength(), "UTF-8");
                String low = text.toLowerCase(Locale.ROOT);
                if (!(low.contains("lge") || low.contains("webos") || low.contains("lg electronics"))) continue;
                String ip = p.getAddress().getHostAddress();
                if (!seen.add(ip)) continue;
                JSONObject tv = new JSONObject();
                tv.put("ip", ip);
                tv.put("name", friendlyName(text, ip));
                found.put(tv);
                js("__found", found);
            }
            sock.close();
        } catch (Exception e) {
            js("__foundError", String.valueOf(e.getMessage()));
        } finally {
            if (lock != null) lock.release();
        }
        js("__foundDone", found);
    }

    /** Reads the TV's name from the UPnP description the SSDP answer points to. Falls back to "LG TV". */
    private String friendlyName(String ssdp, String ip) {
        Matcher m = Pattern.compile("(?im)^location:\\s*(\\S+)").matcher(ssdp);
        if (m.find()) {
            try (Response r = http.newCall(new Request.Builder().url(m.group(1)).build()).execute()) {
                if (r.body() != null) {
                    Matcher n = Pattern.compile("<friendlyName>([^<]+)</friendlyName>").matcher(r.body().string());
                    if (n.find()) return n.group(1).trim();
                }
            } catch (Exception ignored) { }
        }
        return "LG TV (" + ip + ")";
    }

    // ---- Wake-on-LAN: the TV must have "Turn on via Wi-Fi" / "Mobile TV On" switched on ----
    private void wakeOnLan(String mac, String ip) {
        try {
            String hex = mac.replaceAll("[^0-9A-Fa-f]", "");
            if (hex.length() != 12) { js("__wake", false, "That MAC address doesn't look right."); return; }
            byte[] m = new byte[6];
            for (int i = 0; i < 6; i++) m[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            byte[] pkt = new byte[6 + 16 * 6];
            for (int i = 0; i < 6; i++) pkt[i] = (byte) 0xff;
            for (int i = 6; i < pkt.length; i += 6) System.arraycopy(m, 0, pkt, i, 6);
            ArrayList<String> hosts = new ArrayList<>();
            hosts.add("255.255.255.255");
            if (ip != null && ip.matches("\\d+\\.\\d+\\.\\d+\\.\\d+")) {
                hosts.add(ip.substring(0, ip.lastIndexOf('.')) + ".255");
                hosts.add(ip);
            }
            DatagramSocket s = new DatagramSocket();
            s.setBroadcast(true);
            for (int round = 0; round < 3; round++) {
                for (String h : hosts) {
                    for (int port : new int[]{9, 7}) {
                        try { s.send(new DatagramPacket(pkt, pkt.length, new InetSocketAddress(h, port))); } catch (Exception ignored) { }
                    }
                }
                Thread.sleep(120);
            }
            s.close();
            js("__wake", true, "");
        } catch (Exception e) {
            js("__wake", false, String.valueOf(e.getMessage()));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_VOICE) return;
        if (resultCode == RESULT_OK && data != null) {
            ArrayList<String> r = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            js("__voice", r != null && !r.isEmpty() ? r.get(0) : "", null);
        } else {
            js("__voice", "", null);
        }
    }

    // Phone volume keys change the TV's volume while the app is open (can be turned off in Settings).
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (volumeKeys && (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) js("__hwVol", k == KeyEvent.KEYCODE_VOLUME_UP ? 1 : -1);
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    // Back closes an open panel in the page first; the page calls Native.exitApp() when nothing is open.
    @Override
    public void onBackPressed() {
        if (web != null) web.evaluateJavascript("window.__back && window.__back()", v -> {
            if (!"true".equals(v)) finish();
        });
        else super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) { web.onResume(); web.resumeTimers(); }
        js("__resume", "resume");
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) js("__resume", "focus");
    }

    @Override
    protected void onDestroy() {
        keepAliveOn = false;
        if (activeInstance == this) activeInstance = null;
        try { stopService(new Intent(this, KeepAliveService.class)); } catch (Exception ignored) { }
        if (netCb != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) cm.unregisterNetworkCallback(netCb);
            } catch (Exception ignored) { }
            netCb = null;
        }
        sockTokens.clear();
        for (WebSocket w : sockets.values()) w.cancel();
        sockets.clear();
        if (web != null) { web.destroy(); web = null; }
        if (updateDone != null) { try { unregisterReceiver(updateDone); } catch (Exception ignored) { } updateDone = null; }
        super.onDestroy();
    }
}
