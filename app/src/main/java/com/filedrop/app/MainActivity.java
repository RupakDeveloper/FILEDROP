package com.filedrop.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Hosts the local UI and exposes a narrow bridge to the native engine. */
public class MainActivity extends Activity {
    private static final int PICK = 100;
    private WebView web;
    private Engine engine;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        engine = Engine.get(this);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setAllowContentAccess(false);
        s.setBlockNetworkLoads(true);
        web.setBackgroundColor(0xFF0B0D10);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return true; // the UI never navigates away from its own page
            }
        });
        web.addJavascriptInterface(new Bridge(), "Native");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
        Permissions.requestNotifications(this);
    }

    @Override public void onBackPressed() {
        web.evaluateJavascript("window.handleBack ? handleBack() : false", handled -> {
            if (!"true".equals(handled)) moveTaskToBack(true);
        });
    }

    @Override protected void onDestroy() {
        web.destroy();
        super.onDestroy();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req == PICK) {
            if (res != RESULT_OK || data == null) return;
            final List<Uri> uris = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null) for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
            else if (data.getData() != null) uris.add(data.getData());
            new Thread(() -> { for (Uri u : uris) engine.addUri(u); }).start();
            return;
        }
        IntentResult qr = IntentIntegrator.parseActivityResult(req, res, data);
        if (qr != null) { if (qr.getContents() != null) pair(qr.getContents()); return; }
        super.onActivityResult(req, res, data);
    }

    private void pair(String text) {
        try {
            Uri u = Uri.parse(text);
            String h = u.getQueryParameter("h"), f = u.getQueryParameter("f"), t = u.getQueryParameter("t");
            int port = Integer.parseInt(u.getQueryParameter("p"));
            if (!"filedrop".equals(u.getScheme()) || !"pair".equals(u.getAuthority())
                    || h == null || f == null || !f.matches("[0-9a-f]{64}") || t == null || !t.matches("[0-9a-f]{32}")
                    || port < 1 || port > 65535) throw new IllegalArgumentException();
            if (h.isEmpty()) { engine.say("The other phone is not on Wi-Fi or a hotspot"); return; }
            List<String> hosts = Arrays.asList(h.split(","));
            for (String x : hosts) if (!isLocal(x)) throw new IllegalArgumentException();
            engine.sendTo(hosts, port, f, t);
        } catch (RuntimeException e) {
            engine.say("That is not a valid FILEDROP code");
        }
    }

    static boolean isLocal(String ip) {
        if (!ip.matches("\\d{1,3}(\\.\\d{1,3}){3}")) return false;
        String[] p = ip.split("\\.");
        int a = Integer.parseInt(p[0]), b = Integer.parseInt(p[1]);
        for (String x : p) if (Integer.parseInt(x) > 255) return false;
        return a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168) || (a == 169 && b == 254);
    }

    private void ui(Runnable r) { runOnUiThread(r); }

    private void system(String action) {
        try { startActivity(new Intent(action)); }
        catch (RuntimeException e) { startActivity(new Intent(Settings.ACTION_SETTINGS)); }
    }

    final class Bridge {
        @JavascriptInterface public String state() { return engine.snapshot(); }

        @JavascriptInterface public void pick(String mime) {
            ui(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(mime).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try { startActivityForResult(i, PICK); }
                catch (RuntimeException e) { engine.say("No file picker is available"); }
            });
        }
        @JavascriptInterface public void remove(int i) { engine.removeSelected(i); }
        @JavascriptInterface public void clearSelection() { engine.clearSelection(); }
        @JavascriptInterface public String thumb(int i) {
            Uri u = engine.selectedUri(i);
            return u == null ? "" : FileOps.thumbnail(MainActivity.this, u);
        }
        @JavascriptInterface public String fileThumb(String path) {
            if (!Permissions.hasStorage(MainActivity.this)) return "";
            return FileOps.thumbnail(MainActivity.this, Uri.fromFile(new File(path)));
        }

        @JavascriptInterface public void scanQr() {
            ui(() -> new IntentIntegrator(MainActivity.this)
                    .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                    .setPrompt("Point at the code on the receiving phone")
                    .setBeepEnabled(false).setOrientationLocked(false).initiateScan());
        }
        @JavascriptInterface public void findDevices() { engine.scan(); }
        @JavascriptInterface public void sendTo(String host, int port) {
            String h = host.trim();
            if (!isLocal(h) || port < 1 || port > 65535) { engine.say("Enter a valid local IP address and port"); return; }
            engine.sendTo(Arrays.asList(h), port, null, null);
        }

        @JavascriptInterface public void startReceive() { engine.startReceive(); }
        @JavascriptInterface public void stopReceive() { engine.stopReceive(); }
        @JavascriptInterface public void decide(boolean accept) { engine.decide(accept); }

        @JavascriptInterface public void pause() { if (engine.current() != null) engine.current().pause(); }
        @JavascriptInterface public void resume() { if (engine.current() != null) engine.current().resume(); }
        @JavascriptInterface public void cancel() { if (engine.current() != null) engine.current().cancel(); }
        @JavascriptInterface public void retry() { engine.retry(); }
        @JavascriptInterface public void dismiss() { engine.dismiss(); }

        @JavascriptInterface public String history() { return engine.history().json(); }
        @JavascriptInterface public void clearHistory() { engine.history().clear(); }

        @JavascriptInterface public String list(String path) { return FileOps.list(path); }
        @JavascriptInterface public String rename(String path, String name) { return FileOps.rename(path, name); }
        @JavascriptInterface public String del(String path) { return FileOps.delete(path); }
        @JavascriptInterface public String open(String path) { return FileOps.open(MainActivity.this, path); }

        @JavascriptInterface public void setName(String n) { engine.setName(n); }
        @JavascriptInterface public void setTheme(String t) {
            engine.setTheme(t);
            ui(() -> {
                int c = "light".equals(t) ? 0xFF5B6470 : 0xFF0B0D10;
                getWindow().setStatusBarColor(c);
                getWindow().setNavigationBarColor(c);
            });
        }
        @JavascriptInterface public void grantStorage() { ui(() -> Permissions.requestStorage(MainActivity.this)); }
        @JavascriptInterface public void openSponsor() { ui(() -> Ads.open(MainActivity.this, engine)); }
        @JavascriptInterface public void wifiSettings() { ui(() -> system(Settings.ACTION_WIFI_SETTINGS)); }
        @JavascriptInterface public void hotspotSettings() { ui(() -> system(Settings.ACTION_WIRELESS_SETTINGS)); }
    }
}
