package com.filedrop.app.core;

import static com.filedrop.app.core.Transfer.*;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

public final class Sender {
    private Sender() {}

    /** Blocking. Call on a worker thread; observe progress through t. */
    public static void run(Transfer t, List<String> hosts, int port, String fingerprint,
                           String token, String myName, List<Source> files) {
        SecureChannel ch = null;
        try {
            Socket sock = connect(t, hosts, port);
            ch = SecureChannel.client(sock, fingerprint);
            t.channel = ch;
            if (t.cancelRequested) throw new Cancelled();
            t.code = ch.code();

            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            DataOutputStream o = new DataOutputStream(buf);
            o.writeUTF(myName);
            o.writeUTF(token == null ? "" : token);
            o.writeInt(files.size());
            long total = 0;
            for (Source s : files) {
                o.write(fileId(s));
                o.writeUTF(s.name());
                o.writeLong(s.size());
                total += s.size();
                t.names.add(s.name());
            }
            t.total = total;
            t.fileCount = files.size();
            ch.send(OFFER, buf.toByteArray());
            t.state = Transfer.State.WAITING;

            ch.timeout(100000);
            byte[] reply = ch.receive();
            if (reply[0] == REJECT) {
                t.error = SecureChannel.text(reply);
                t.state = Transfer.State.REJECTED;
                return;
            }
            if (reply[0] == CANCEL) throw new Cancelled();
            if (reply[0] != ACCEPT) throw new IOException("Unexpected reply from receiver");
            DataInputStream r = new DataInputStream(new ByteArrayInputStream(SecureChannel.payload(reply)));
            long[] offsets = new long[files.size()];
            for (int i = 0; i < offsets.length; i++) {
                offsets[i] = r.readLong();
                if (offsets[i] < 0 || offsets[i] > files.get(i).size()) throw new IOException("Invalid resume offset");
            }

            // Reader thread: acknowledgements, remote cancel, remote errors.
            final LinkedBlockingQueue<byte[]> inbox = new LinkedBlockingQueue<>();
            final SecureChannel c = ch;
            c.timeout(0);
            Thread reader = new Thread(() -> {
                try {
                    while (true) {
                        byte[] f = c.receive();
                        inbox.add(f);
                        if (f[0] == CANCEL || f[0] == ERROR) { c.close(); return; }
                    }
                } catch (IOException e) { inbox.add(new byte[]{0}); }
            });
            reader.setDaemon(true);
            reader.start();

            t.state = Transfer.State.RUNNING;
            byte[] chunk = new byte[CHUNK];
            try {
                for (int i = 0; i < files.size(); i++) {
                    Source s = files.get(i);
                    t.currentFile = s.name();
                    MessageDigest md = Crypto.sha();
                    try (InputStream in = s.open()) {
                        long pos = 0, size = s.size(), off = offsets[i];
                        while (pos < size) {
                            waitIfPaused(t, c);
                            if (t.cancelRequested) throw new Cancelled();
                            long limit = pos < off ? off - pos : size - pos;
                            int n = in.read(chunk, 0, (int) Math.min(CHUNK, limit));
                            if (n < 0) throw new IOException(s.name() + " changed while it was being sent");
                            md.update(chunk, 0, n);
                            if (pos >= off) c.send(DATA, chunk, n);
                            pos += n;
                            t.done += n;
                        }
                    }
                    c.send(FILE_END, md.digest());
                    byte[] ack = inbox.poll(10, TimeUnit.MINUTES);
                    if (ack == null) throw new IOException("Receiver stopped responding");
                    check(ack);
                    t.filesDone++;
                }
            } catch (IOException e) {
                // A write failure is often the echo of a CANCEL/ERROR the peer just sent.
                if (e instanceof Cancelled) throw e;
                byte[] f;
                while ((f = inbox.poll(300, TimeUnit.MILLISECONDS)) != null)
                    if (f[0] == CANCEL || f[0] == ERROR) check(f);
                throw e;
            }
            t.state = Transfer.State.COMPLETED;
        } catch (Cancelled e) {
            t.state = Transfer.State.CANCELLED;
        } catch (Exception e) {
            if (t.cancelRequested) t.state = Transfer.State.CANCELLED;
            else {
                t.error = e.getMessage() == null ? "Connection lost" : e.getMessage();
                t.state = Transfer.State.FAILED;
            }
        } finally {
            if (ch != null && !t.cancelRequested) ch.close();
        }
    }

    static final class Cancelled extends IOException {}

    private static void check(byte[] f) throws IOException {
        switch (f[0]) {
            case FILE_OK: return;
            case CANCEL: throw new Cancelled();
            case ERROR: throw new IOException(SecureChannel.text(f));
            default: throw new IOException("Connection lost");
        }
    }

    private static void waitIfPaused(Transfer t, SecureChannel c) throws Exception {
        if (!t.paused) return;
        t.state = Transfer.State.PAUSED;
        long last = 0;
        while (t.paused && !t.cancelRequested) {
            if (System.currentTimeMillis() - last > 5000) { c.send(PING); last = System.currentTimeMillis(); }
            Thread.sleep(100);
        }
        t.state = Transfer.State.RUNNING;
    }

    private static Socket connect(Transfer t, List<String> hosts, int port) throws IOException {
        for (String h : hosts) {
            if (t.cancelRequested) throw new Cancelled();
            Socket s = new Socket();
            try { s.connect(new InetSocketAddress(h.trim(), port), 4000); return s; }
            catch (IOException e) { s.close(); }
        }
        throw new IOException("Could not reach the device. Check that both phones are on the same Wi-Fi or hotspot and that Receive is open.");
    }

    /** Stable id used to find a partial copy on the receiver after an interruption. */
    static byte[] fileId(Source s) throws IOException {
        MessageDigest md = Crypto.sha();
        md.update((s.name() + "\0" + s.size() + "\0" + s.modified()).getBytes(StandardCharsets.UTF_8));
        try (InputStream in = s.open()) {
            byte[] b = new byte[65536];
            int got = 0, n;
            while (got < b.length && (n = in.read(b, got, b.length - got)) > 0) got += n;
            md.update(b, 0, got);
        }
        return md.digest();
    }
}
