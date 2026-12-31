package com.rahmat.esmfamil;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.speech.RecognizerIntent;
import android.util.Base64;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;

/** بازی را از سایت می‌گیرد تا همیشه تازه باشد؛ بدون انترنت نسخهٔ داخل برنامه را باز می‌کند. */
public class MainActivity extends Activity {
    private static final String HOME = "https://rhmtgldydwrany-eng.github.io/RAHMAT-ESM-FAMIL/";
    private static final String OFFLINE = "file:///android_asset/index.html";
    private static final int PICK = 1, VOICE = 2, MIC = 3, PORT = 8765;
    private PermissionRequest waiting;
    private LanServer lan;
    private int lanPort;
    private WebView web;
    private ValueCallback<Uri[]> chooser;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        web = new WebView(this);
        web.setBackgroundColor(0xFF14102E);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        web.addJavascriptInterface(new Bridge(), "AndroidApp");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.startsWith(HOME) || url.startsWith(OFFLINE)) return false;
                open(new Intent(Intent.ACTION_VIEW, request.getUrl()));
                return true;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame() && request.getUrl().toString().startsWith(HOME)) view.loadUrl(OFFLINE);
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            /** فقط مایک، و فقط برای خود بازی. */
            @Override
            public void onPermissionRequest(PermissionRequest request) {
                String origin = String.valueOf(request.getOrigin());
                if (!(origin.startsWith("https://rhmtgldydwrany-eng.github.io") || origin.startsWith("file:"))
                        || !Arrays.asList(request.getResources()).contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) {
                    request.deny();
                    return;
                }
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    allowMic(request);
                } else if (waiting == null) {
                    waiting = request;
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC);
                } else {
                    request.deny();
                }
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (chooser != null) chooser.onReceiveValue(null);
                chooser = callback;
                try {
                    startActivityForResult(params.createIntent(), PICK);
                } catch (Exception e) {
                    chooser = null;
                    return false;
                }
                return true;
            }
        });
        web.loadUrl(HOME);
    }

    private void allowMic(PermissionRequest request) {
        request.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (code != MIC || waiting == null) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) allowMic(waiting);
        else waiting.deny();
        waiting = null;
    }

    private void open(Intent intent) {
        try {
            startActivity(intent);
        } catch (Exception e) {
            toast("برنامه‌ای برای این کار پیدا نشد.");
        }
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    private void voice(String json) {
        web.evaluateJavascript("window.androidVoice && window.androidVoice(" + json + ")", null);
    }

    // ---------- بازی بدون انترنت با هات‌سپات ----------

    private void openLan(String address, boolean host, String name, String avatar) {
        web.loadUrl(OFFLINE + "?lan=" + address + "&me=" + (host ? "1" : "0")
                + "&n=" + Uri.encode(name) + "&a=" + Uri.encode(avatar));
    }

    private byte[] asset() throws java.io.IOException {
        try (InputStream in = getAssets().open("index.html")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] part = new byte[16384];
            int n;
            while ((n = in.read(part)) > 0) out.write(part, 0, n);
            return out.toByteArray();
        }
    }

    /** نشانی‌های این موبایل در شبکهٔ هات‌سپات، تا موبایل دوم بنویسد. */
    private String addresses() {
        ArrayList<String> list = new ArrayList<>();
        try {
            for (NetworkInterface net : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String name = net.getName();
                if (!net.isUp() || net.isLoopback() || name.startsWith("rmnet") || name.startsWith("ccmni")
                        || name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("dummy")) continue;
                for (InetAddress a : Collections.list(net.getInetAddresses()))
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) list.add(a.getHostAddress() + ":" + lanPort);
            }
        } catch (Exception ignored) {
        }
        return new JSONArray(list).toString();
    }

    /** موبایل دوم: نشانی موبایلِ هات‌سپات همان دروازهٔ وای‌فای است. */
    private String hotspot() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        for (Network network : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            LinkProperties link = cm.getLinkProperties(network);
            if (caps == null || link == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
            for (RouteInfo route : link.getRoutes()) {
                InetAddress gateway = route.getGateway();
                if (route.isDefaultRoute() && gateway instanceof Inet4Address && !gateway.isAnyLocalAddress()) {
                    // حتی اگر دیتای موبایل روشن باشد، از وای‌فای برود
                    cm.bindProcessToNetwork(network);
                    return gateway.getHostAddress() + ":" + PORT;
                }
            }
        }
        return null;
    }

    private void leaveLan() {
        if (lan != null) lan.stop();
        lan = null;
        ((ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE)).bindProcessToNetwork(null);
    }

    private class Bridge {
        /** نشان می‌دهد این برنامه اجازهٔ مایک برای گفتگو دارد. */
        @JavascriptInterface
        public boolean canTalk() {
            return true;
        }

        @JavascriptInterface
        public void hostLan(String name, String avatar) {
            runOnUiThread(() -> {
                try {
                    leaveLan();
                    lan = new LanServer(asset());
                    lanPort = lan.start(PORT);
                    openLan("127.0.0.1:" + lanPort, true, name, avatar);
                } catch (Exception e) {
                    toast("میزبانی شروع نشد. برنامه را ببندید و دوباره باز کنید.");
                }
            });
        }

        @JavascriptInterface
        public void joinLan(String name, String avatar, String typed) {
            runOnUiThread(() -> {
                leaveLan();
                String address = typed.trim();
                if (address.isEmpty()) address = hotspot();
                else if (address.matches("[0-9.]{7,15}")) address += ":" + PORT;
                if (address == null || !address.matches("[0-9.]{7,15}:[0-9]{2,5}")) {
                    toast("اول به هات‌سپاتِ دوست‌تان وصل شوید.");
                    return;
                }
                openLan(address, false, name, avatar);
            });
        }

        @JavascriptInterface
        public String lanAddresses() {
            return addresses();
        }

        @JavascriptInterface
        public void online() {
            runOnUiThread(() -> {
                leaveLan();
                web.loadUrl(HOME);
            });
        }

        @JavascriptInterface
        public void listen() {
            listenIn("fa-IR");
        }

        @JavascriptInterface
        public void listenIn(String wanted) {
            final String lang = "en-US".equals(wanted) ? "en-US" : "fa-IR";
            runOnUiThread(() -> {
                Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang);
                i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
                i.putExtra(RecognizerIntent.EXTRA_PROMPT, "واژه را بگویید");
                try {
                    startActivityForResult(i, VOICE);
                } catch (Exception e) {
                    toast("برای نوشتن با صدا، برنامهٔ Google را در گوشی فعال کنید.");
                    voice("null");
                }
            });
        }

        @JavascriptInterface
        public void share(String text) {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_TEXT, text);
                open(Intent.createChooser(i, "فرستادن"));
            });
        }

        @JavascriptInterface
        public void shareImage(String base64) {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT < 29) {
                    toast("برای فرستادن نتیجه، از صفحه عکس بگیرید.");
                    return;
                }
                try {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.Images.Media.DISPLAY_NAME, "esm-famil-" + System.currentTimeMillis() + ".png");
                    v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                    Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        out.write(Base64.decode(base64, Base64.DEFAULT));
                    }
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType("image/png");
                    i.putExtra(Intent.EXTRA_STREAM, uri);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    open(Intent.createChooser(i, "فرستادن نتیجه"));
                } catch (Exception e) {
                    toast("عکس ساخته نشد.");
                }
            });
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request == PICK && chooser != null) {
            chooser.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            chooser = null;
        }
        if (request == VOICE) {
            ArrayList<String> words = data == null ? null : data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            voice(result == RESULT_OK && words != null ? new JSONArray(words).toString() : "null");
        }
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        leaveLan();
        web.destroy();
        super.onDestroy();
    }
}
