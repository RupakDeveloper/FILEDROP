package com.filedrop.app;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.util.Log;

import androidx.core.content.ContextCompat;

import com.filedrop.app.core.*;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Process-wide owner of all transfer state. The UI and the service both talk to this. */
public final class Engine implements Receiver.Listener {
    private static Engine instance;
    public static synchronized Engine get(Context c) {
        if (instance == null) instance = new Engine(c.getApplicationContext());
        return instance;
    }

    static final int TCP_PORT = 48556;
    private final Context ctx;
    private final SharedPreferences prefs;
    private final History history;
    private final ExecutorService io = Executors.newCachedThreadPool();

    private final List<UriSource> selection = new ArrayList<>();
    private volatile List<Discovery.Peer> peers = Collections.emptyList();
    private volatile boolean scanning;
    private volatile Transfer transfer;
    private volatile int transferId;
    private Receiver receiver;
    private Discovery.Responder responder;
    private volatile String qrImage = "";
    private volatile String message = "";
    private volatile int messageId;

    private volatile Transfer pending;
    private volatile boolean pendingQr, decision;
    private volatile CountDownLatch latch;

    // Kept so a failed send can be retried (and resumed) with one tap.
    private List<String> lastHosts;
    private int lastPort;
    private String lastFp, lastToken;
    private List<Source> lastFiles;

    private Engine(Context c) {
        ctx = c;
        prefs = c.getSharedPreferences("filedrop", Context.MODE_PRIVATE);
        history = new History(new File(c.getFilesDir(), "history.json"));
    }

    static File receiveDir() {
        return new File(Environment.getExternalStorageDirectory(), "FILEDROP");
    }

    String deviceName() {
        String n = prefs.getString("name", "");
        return n.isEmpty() ? (Build.MANUFACTURER + " " + Build.MODEL).trim() : n;
    }
    void setName(String n) {
        n = n.trim();
        prefs.edit().putString("name", n.length() > 40 ? n.substring(0, 40) : n).apply();
    }
    void setTheme(String t) { prefs.edit().putString("theme", "light".equals(t) ? "light" : "dark").apply(); }
    History history() { return history; }

    void say(String m) { message = m; messageId++; }

    // ---------- selection ----------
    synchronized void addUri(Uri u) {
        String name = "file";
        long size = -1, modified = 0;
        try (Cursor cur = ctx.getContentResolver().query(u, null, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                int i = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0 && !cur.isNull(i)) name = cur.getString(i);
                i = cur.getColumnIndex(OpenableColumns.SIZE);
                if (i >= 0 && !cur.isNull(i)) size = cur.getLong(i);
                i = cur.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED);
                if (i >= 0 && !cur.isNull(i)) modified = cur.getLong(i);
            }
        } catch (RuntimeException e) { Log.w("FILEDROP", e); }
        try {
            if (size < 0) { // provider did not report a size: count it
                try (InputStream in = ctx.getContentResolver().openInputStream(u)) {
                    if (in == null) throw new IOException();
                    byte[] b = new byte[1 << 16];
                    size = 0;
                    for (int n; (n = in.read(b)) > 0; ) size += n;
                }
            }
        } catch (IOException | RuntimeException e) { say("Could not read " + name); return; }
        for (UriSource s : selection) if (s.uri.equals(u)) return;
        selection.add(new UriSource(u, name, size, modified));
    }
    synchronized void removeSelected(int i) { if (i >= 0 && i < selection.size()) selection.remove(i); }
    synchronized void clearSelection() { selection.clear(); }
    synchronized Uri selectedUri(int i) { return i >= 0 && i < selection.size() ? selection.get(i).uri : null; }

    final class UriSource implements Source {
        final Uri uri; final String name; final long size, modified;
        UriSource(Uri u, String n, long s, long m) { uri = u; name = n; size = s; modified = m; }
        public String name() { return name; }
        public long size() { return size; }
        public long modified() { return modified; }
        public InputStream open() throws IOException {
            try {
                InputStream in = ctx.getContentResolver().openInputStream(uri);
                if (in == null) throw new FileNotFoundException(name);
                return in;
            } catch (SecurityException e) { throw new IOException("Access to " + name + " was revoked. Select it again."); }
        }
    }

    // ---------- network info ----------
    static List<String> localIps() {
        List<String> out = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String n = ni.getName();
                if (!ni.isUp() || ni.isLoopback() || n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("tun")) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses()))
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) out.add(a.getHostAddress());
            }
        } catch (SocketException ignored) {}
        return out;
    }

    void scan() {
        if (scanning) return;
        scanning = true;
        io.execute(() -> {
            try { peers = Discovery.scan(Discovery.PORT, 2500, Collections.<InetAddress>emptyList()); }
            catch (IOException e) { say("Device search failed: " + e.getMessage()); }
            finally { scanning = false; }
        });
    }

    // ---------- receive ----------
    synchronized void startReceive() {
        if (receiver != null) return;
        if (!Permissions.hasStorage(ctx)) { say("Allow file access first"); return; }
        File dir = receiveDir();
        if (!dir.isDirectory() && !dir.mkdirs()) { say("Cannot create the FILEDROP folder"); return; }
        try {
            receiver = new Receiver(dir, TCP_PORT, this);
        } catch (IOException e) { say("Cannot start receiving: " + e.getMessage()); return; }
        try { responder = new Discovery.Responder(Discovery.PORT, receiver.port(), deviceName()); }
        catch (IOException e) { say("Auto-discovery unavailable. Use QR or the IP address."); }
        qrImage = "";
        syncService();
    }

    synchronized void stopReceive() {
        if (receiver != null) receiver.close();
        if (responder != null) responder.close();
        receiver = null; responder = null;
        decide(false);
        syncService();
    }

    private String qrFor(Receiver r, List<String> ips) {
        String payload = new Uri.Builder().scheme("filedrop").authority("pair")
                .appendQueryParameter("h", String.join(",", ips))
                .appendQueryParameter("p", String.valueOf(r.port()))
                .appendQueryParameter("f", r.fingerprint)
                .appendQueryParameter("t", r.token).build().toString();
        try {
            BitMatrix m = new QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 512, 512);
            int[] px = new int[512 * 512];
            for (int y = 0; y < 512; y++)
                for (int x = 0; x < 512; x++) px[y * 512 + x] = m.get(x, y) ? 0xFF000000 : 0xFFFFFFFF;
            Bitmap b = Bitmap.createBitmap(px, 512, 512, Bitmap.Config.ARGB_8888);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
            return "data:image/png;base64," + Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP);
        } catch (Exception e) { return ""; }
    }

    @Override public boolean approve(Transfer t, boolean viaQr) {
        CountDownLatch l = new CountDownLatch(1);
        decision = false; pendingQr = viaQr; latch = l; pending = t;
        TransferService.alertIncoming(ctx, t.peer);
        try {
            for (int i = 0; i < 120 && !t.finished(); i++)
                if (l.await(500, TimeUnit.MILLISECONDS)) break;
        } catch (InterruptedException ignored) {}
        boolean ok = decision;
        pending = null; latch = null;
        TransferService.clearAlert(ctx);
        if (ok) { transfer = t; transferId++; syncService(); watch(t); }
        return ok;
    }

    void decide(boolean accept) {
        CountDownLatch l = latch;
        if (l == null) return;
        decision = accept;
        l.countDown();
    }

    @Override public void finished(Transfer t) {}

    // ---------- send ----------
    void sendTo(List<String> hosts, int port, String fp, String token) {
        List<Source> files;
        synchronized (this) { files = new ArrayList<Source>(selection); }
        if (files.isEmpty()) { say("Choose at least one file first"); return; }
        lastHosts = hosts; lastPort = port; lastFp = fp; lastToken = token; lastFiles = files;
        launch();
    }

    void retry() { if (lastFiles != null) launch(); }

    private synchronized void launch() {
        if (transfer != null && !transfer.finished()) { say("A transfer is already running"); return; }
        final Transfer t = new Transfer(true);
        transfer = t; transferId++;
        final List<String> hosts = lastHosts; final int port = lastPort;
        final String fp = lastFp, token = lastToken; final List<Source> files = lastFiles;
        io.execute(() -> Sender.run(t, hosts, port, fp, token, deviceName(), files));
        syncService();
        watch(t);
    }

    private void watch(Transfer t) {
        io.execute(() -> {
            try { while (!t.finished()) Thread.sleep(300); } catch (InterruptedException ignored) {}
            history.add(t);
            if (t.sending && t.state == Transfer.State.COMPLETED) clearSelection();
            syncService();
        });
    }

    void dismiss() { if (transfer != null && transfer.finished()) transfer = null; }
    Transfer current() { return transfer; }

    synchronized boolean needsService() {
        return receiver != null || (transfer != null && !transfer.finished());
    }

    private void syncService() {
        Intent i = new Intent(ctx, TransferService.class);
        try {
            if (needsService()) ContextCompat.startForegroundService(ctx, i);
            else ctx.stopService(i);
        } catch (RuntimeException e) { Log.w("FILEDROP", "service", e); }
    }

    // ---------- UI snapshot ----------
    String snapshot() {
        try {
            JSONObject o = new JSONObject();
            o.put("name", deviceName());
            o.put("theme", prefs.getString("theme", "dark"));
            o.put("storage", Permissions.hasStorage(ctx));
            o.put("root", Environment.getExternalStorageDirectory().getAbsolutePath());
            o.put("receiveDir", receiveDir().getAbsolutePath());
            o.put("message", message);
            o.put("messageId", messageId);
            o.put("scanning", scanning);
            List<String> ips = localIps();
            o.put("ips", new JSONArray(ips));
            JSONArray ps = new JSONArray();
            for (Discovery.Peer p : peers)
                ps.put(new JSONObject().put("host", p.host).put("port", p.port).put("name", p.name));
            o.put("peers", ps);
            JSONArray sel = new JSONArray();
            synchronized (this) {
                for (UriSource s : selection) sel.put(new JSONObject().put("name", s.name).put("size", s.size));
                if (receiver != null) {
                    String key = receiver.fingerprint + ips;
                    if (!qrImage.startsWith(key + "|")) qrImage = key + "|" + qrFor(receiver, ips);
                    o.put("receive", new JSONObject().put("port", receiver.port())
                            .put("qr", qrImage.substring(qrImage.indexOf('|') + 1)));
                }
            }
            o.put("selection", sel);
            Transfer p = pending;
            if (p != null)
                o.put("pending", new JSONObject().put("peer", p.peer).put("code", p.code).put("qr", pendingQr)
                        .put("count", p.fileCount).put("total", p.total).put("names", names(p, 6)));
            Transfer t = transfer;
            if (t != null)
                o.put("transfer", new JSONObject().put("id", transferId).put("sending", t.sending)
                        .put("state", t.state.name()).put("peer", t.peer).put("code", t.code)
                        .put("error", t.error).put("file", t.currentFile).put("total", t.total)
                        .put("done", t.done).put("count", t.fileCount).put("filesDone", t.filesDone)
                        .put("speed", t.speed()));
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }

    static JSONArray names(Transfer t, int max) {
        JSONArray a = new JSONArray();
        synchronized (t.names) {
            for (int i = 0; i < t.names.size() && i < max; i++) a.put(t.names.get(i));
        }
        return a;
    }
}
