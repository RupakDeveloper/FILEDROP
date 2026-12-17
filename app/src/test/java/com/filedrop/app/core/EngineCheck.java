package com.filedrop.app.core;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;

/** End-to-end checks over real TCP/UDP sockets. No Android or JUnit needed: run main(). */
public class EngineCheck {
    static int failures = 0;
    static void ok(boolean c, String what) {
        System.out.println((c ? "  PASS  " : "  FAIL  ") + what);
        if (!c) failures++;
    }
    static Source src(File f, String name) {
        return new Source() {
            public String name() { return name; }
            public long size() { return f.length(); }
            public long modified() { return f.lastModified(); }
            public InputStream open() throws IOException { return new FileInputStream(f); }
        };
    }
    static File make(File dir, String name, int size) throws IOException {
        File f = new File(dir, name);
        byte[] b = new byte[size];
        new Random(size).nextBytes(b);
        Files.write(f.toPath(), b);
        return f;
    }
    static boolean same(File a, File b) throws IOException {
        return b.exists() && Arrays.equals(Files.readAllBytes(a.toPath()), Files.readAllBytes(b.toPath()));
    }
    static class L implements Receiver.Listener {
        volatile boolean accept = true; volatile Transfer last; volatile boolean qr; volatile String code;
        public boolean approve(Transfer t, boolean viaQr) { last = t; qr = viaQr; code = t.code; return accept; }
        public void finished(Transfer t) {}
    }
    static Transfer start(Receiver r, String fp, String token, List<Source> files) {
        Transfer t = new Transfer(true);
        new Thread(() -> Sender.run(t, List.of("127.0.0.1"), r.port(), fp, token, "Test sender", files)).start();
        return t;
    }
    static void await(Transfer t) throws Exception {
        for (int i = 0; i < 1200 && !t.finished(); i++) Thread.sleep(50);
    }
    /** Delegates to a file but stalls or breaks after a byte threshold. */
    static Source hooked(File f, long at, Runnable hook, boolean slow) {
        return new Source() {
            int opens = 0;
            public String name() { return f.getName(); }
            public long size() { return f.length(); }
            public long modified() { return f.lastModified(); }
            public InputStream open() throws IOException {
                final boolean data = ++opens > 1; // first open is for the file id
                return new FilterInputStream(new FileInputStream(f)) {
                    long n = 0; boolean fired = false;
                    public int read(byte[] b, int o, int l) throws IOException {
                        if (data && !fired && n >= at) { fired = true; hook.run(); }
                        if (data && slow) try { Thread.sleep(15); } catch (InterruptedException e) {}
                        int r = super.read(b, o, l);
                        if (r > 0) n += r;
                        return r;
                    }
                };
            }
        };
    }
    public static void main(String[] a) throws Exception {
        File root = Files.createTempDirectory("filedrop").toFile();
        File in = new File(root, "in"), out = new File(root, "out");
        in.mkdirs(); out.mkdirs();
        L l = new L();
        Receiver r = new Receiver(out, 0, l);

        System.out.println("1. multiple files, QR pairing");
        String[] names = {"photo.jpg", "video.mp4", "song.mp3", "doc.pdf", "sheet.xlsx", "a.zip", "app.apk", "empty.txt", "हिंदी फ़ाइल.bin"};
        List<Source> all = new ArrayList<>();
        for (int i = 0; i < names.length; i++) all.add(src(make(in, names[i], names[i].equals("empty.txt") ? 0 : 300000 + i * 7919), names[i]));
        Transfer t = start(r, r.fingerprint, r.token, all); await(t);
        ok(t.state == Transfer.State.COMPLETED, "sender completed " + t.error);
        Thread.sleep(300);
        ok(l.last.state == Transfer.State.COMPLETED, "receiver completed");
        for (String n : names) ok(same(new File(in, n), new File(out, n)), "byte-identical: " + n);
        ok(l.qr, "receiver recognised the QR token");
        ok(t.code.matches("\\d{6}") && t.code.equals(l.code), "same 6-digit code on both sides");

        System.out.println("2. rejection");
        l.accept = false;
        t = start(r, null, null, List.of(src(make(in, "no.bin", 5000), "no.bin"))); await(t);
        ok(t.state == Transfer.State.REJECTED, "sender sees REJECTED");
        ok(!new File(out, "no.bin").exists(), "nothing written without approval");
        ok(!l.qr, "unknown device is not marked as QR-paired");
        l.accept = true; Thread.sleep(300);

        System.out.println("3. wrong QR fingerprint (impostor)");
        t = start(r, "00".repeat(32), r.token, List.of(all.get(0))); await(t);
        ok(t.state == Transfer.State.FAILED && t.error.contains("does not match"), "connection refused: " + t.error);
        Thread.sleep(300);

        System.out.println("4. path traversal + name collision");
        File evil = make(in, "evil", 4000);
        t = start(r, null, null, List.of(src(evil, "../../escape.txt"))); await(t);
        ok(t.state == Transfer.State.COMPLETED && same(evil, new File(out, "escape.txt")), "../../ confined to receive folder");
        ok(!new File(root.getParentFile(), "escape.txt").exists(), "nothing outside the folder");
        Thread.sleep(300);
        t = start(r, null, null, List.of(all.get(0))); await(t);
        ok(same(new File(in, "photo.jpg"), new File(out, "photo (1).jpg")), "duplicate saved as photo (1).jpg");
        Thread.sleep(300);

        System.out.println("5. pause and resume");
        File p = make(in, "pause.bin", 12 << 20);
        Transfer[] box = new Transfer[1];
        Transfer pt = new Transfer(true); box[0] = pt;
        Source ps = hooked(p, 3 << 20, () -> box[0].pause(), false);
        new Thread(() -> Sender.run(pt, List.of("127.0.0.1"), r.port(), null, null, "x", List.of(ps))).start();
        for (int i = 0; i < 200 && pt.state != Transfer.State.PAUSED; i++) Thread.sleep(50);
        ok(pt.state == Transfer.State.PAUSED, "enters PAUSED");
        long frozen = pt.done; Thread.sleep(1500);
        ok(pt.done == frozen && frozen < p.length(), "no bytes move while paused");
        pt.resume(); await(pt);
        ok(pt.state == Transfer.State.COMPLETED && same(p, new File(out, "pause.bin")), "resumes and finishes intact");
        Thread.sleep(300);

        System.out.println("6. sender cancels mid-transfer");
        File c = make(in, "cancel.bin", 30 << 20);
        Transfer ct = new Transfer(true);
        Source cs = hooked(c, 5 << 20, ct::cancel, true);
        new Thread(() -> Sender.run(ct, List.of("127.0.0.1"), r.port(), null, null, "x", List.of(cs))).start();
        await(ct); Thread.sleep(2500);
        ok(ct.state == Transfer.State.CANCELLED, "sender CANCELLED");
        ok(l.last.state == Transfer.State.CANCELLED, "receiver CANCELLED (got " + l.last.state + " " + l.last.error + ")");
        ok(!new File(out, "cancel.bin").exists(), "incomplete file is not published");

        System.out.println("7. receiver cancels mid-transfer");
        File rc = make(in, "rcancel.bin", 30 << 20);
        Transfer rt = new Transfer(true);
        Source rs = hooked(rc, 5 << 20, () -> l.last.cancel(), true);
        new Thread(() -> Sender.run(rt, List.of("127.0.0.1"), r.port(), null, null, "x", List.of(rs))).start();
        await(rt); Thread.sleep(2500);
        ok(rt.state == Transfer.State.CANCELLED, "sender told it was cancelled (got " + rt.state + " " + rt.error + ")");
        ok(l.last.state == Transfer.State.CANCELLED, "receiver CANCELLED");

        System.out.println("8. interrupted, then recovered");
        File big = make(in, "big.bin", 40 << 20);
        Transfer it = new Transfer(true);
        Source is = hooked(big, 20 << 20, () -> it.channel.close(), true);
        new Thread(() -> Sender.run(it, List.of("127.0.0.1"), r.port(), null, null, "x", List.of(is))).start();
        await(it); Thread.sleep(1500);
        ok(it.state == Transfer.State.FAILED, "sender FAILED on dropped connection");
        ok(l.last.state == Transfer.State.FAILED, "receiver FAILED on dropped connection");
        long partial = 0;
        for (File f : new File(out, ".filedrop-partial").listFiles()) if (f.length() > partial && f.length() > (10 << 20) && f.length() < big.length()) partial = f.length();
        ok(partial > 0, "partial kept on disk: " + (partial >> 20) + " MB");
        t = start(r, null, null, List.of(src(big, "big.bin"))); await(t);
        ok(t.state == Transfer.State.COMPLETED && same(big, new File(out, "big.bin")), "retry resumed; final file byte-identical");
        Thread.sleep(300);

        System.out.println("9. tampered ciphertext");
        try (ServerSocket proxy = new ServerSocket(0)) {
            Thread mitm = new Thread(() -> {
                try (Socket cl = proxy.accept(); Socket up = new Socket("127.0.0.1", r.port())) {
                    Thread back = new Thread(() -> { try { up.getInputStream().transferTo(cl.getOutputStream()); } catch (IOException e) {} });
                    back.start();
                    InputStream ci = cl.getInputStream(); OutputStream uo = up.getOutputStream();
                    byte[] b = new byte[4096]; long seen = 0; int n;
                    while ((n = ci.read(b)) > 0) {
                        if (seen < 100000 && seen + n >= 100000) b[(int) (99999 - seen)] ^= 1;
                        seen += n; uo.write(b, 0, n);
                    }
                } catch (IOException e) {}
            });
            mitm.start();
            File tf = make(in, "tamper.bin", 2 << 20);
            Transfer tt = new Transfer(true);
            Sender.run(tt, List.of("127.0.0.1"), proxy.getLocalPort(), null, null, "x", List.of(src(tf, "tamper.bin")));
            Thread.sleep(800);
            ok(tt.state == Transfer.State.FAILED, "sender FAILED");
            ok(!new File(out, "tamper.bin").exists(), "altered data was never saved as a file");
        }

        System.out.println("10. discovery over UDP");
        try (Discovery.Responder d = new Discovery.Responder(48777, r.port(), "Rupak's phone")) {
            List<Discovery.Peer> peers = Discovery.scan(48777, 1500, List.of(InetAddress.getByName("127.0.0.1")));
            ok(peers.stream().anyMatch(x -> x.port == r.port() && x.name.equals("Rupak's phone")), "receiver found by name and port");
        }

        System.out.println("11. unreachable device");
        t = new Transfer(true);
        Sender.run(t, List.of("127.0.0.1"), 1, null, null, "x", List.of(all.get(0)));
        ok(t.state == Transfer.State.FAILED && t.error.startsWith("Could not reach"), "clear error message");

        r.close();
        System.out.println(failures == 0 ? "\nALL CHECKS PASSED" : "\n" + failures + " CHECK(S) FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
