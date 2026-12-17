package com.filedrop.app.core;

import static com.filedrop.app.core.Transfer.*;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.util.concurrent.Semaphore;

/** Listens for incoming offers. Nothing is written until the listener approves. */
public final class Receiver implements Closeable {
    public interface Listener {
        /** Blocks until the user decides. Must return false on timeout. */
        boolean approve(Transfer t, boolean viaQr);
        void finished(Transfer t);
    }

    private final KeyPair keys = Crypto.newKeyPair();
    public final String fingerprint = Crypto.hex(Crypto.sha256(keys.getPublic().getEncoded()));
    public final String token = Crypto.hex(Crypto.random(16));
    private final ServerSocket server;
    private final File dir;
    private final Listener listener;
    private final Semaphore busy = new Semaphore(1);
    private final Semaphore handshakes = new Semaphore(6);
    private volatile Transfer active;

    public Receiver(File dir, int preferredPort, Listener l) throws IOException {
        this.dir = dir;
        this.listener = l;
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        try { s.bind(new InetSocketAddress(preferredPort)); }
        catch (IOException e) { s.close(); s = new ServerSocket(0); }
        server = s;
        Thread t = new Thread(this::loop, "filedrop-accept");
        t.setDaemon(true);
        t.start();
    }

    public int port() { return server.getLocalPort(); }
    public Transfer active() { return active; }

    private void loop() {
        while (!server.isClosed()) {
            try {
                final Socket s = server.accept();
                if (!handshakes.tryAcquire()) { s.close(); continue; }
                new Thread(() -> {
                    try { handle(s); } finally { handshakes.release(); }
                }, "filedrop-recv").start();
            } catch (IOException e) {
                if (server.isClosed()) return;
            }
        }
    }

    private void handle(Socket sock) {
        SecureChannel ch = null;
        Transfer t = null;
        boolean owns = false;
        try {
            ch = SecureChannel.server(sock, keys);
            byte[] f = ch.receive();
            if (f[0] != OFFER) return;
            if (!busy.tryAcquire()) {
                ch.send(REJECT, "The receiver is busy with another transfer".getBytes(StandardCharsets.UTF_8));
                return;
            }
            owns = true;
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(SecureChannel.payload(f)));
            t = new Transfer(false);
            t.channel = ch;
            t.code = ch.code();
            String peer = in.readUTF();
            t.peer = peer.length() > 60 ? peer.substring(0, 60) : peer;
            boolean viaQr = MessageDigest.isEqual(in.readUTF().getBytes(StandardCharsets.UTF_8),
                    token.getBytes(StandardCharsets.UTF_8));
            int n = in.readInt();
            if (n < 1 || n > 10000) throw new IOException("Invalid file count");
            String[] ids = new String[n], names = new String[n];
            long[] sizes = new long[n], offsets = new long[n];
            for (int i = 0; i < n; i++) {
                byte[] id = new byte[32];
                in.readFully(id);
                ids[i] = Crypto.hex(id);
                names[i] = SafeName.clean(in.readUTF());
                sizes[i] = in.readLong();
                if (sizes[i] < 0 || sizes[i] > (1L << 50)) throw new IOException("Invalid file size");
                t.total += sizes[i];
                t.names.add(names[i]);
            }
            t.fileCount = n;
            t.state = Transfer.State.WAITING;
            active = t;

            if (!listener.approve(t, viaQr) || t.cancelRequested) {
                t.state = Transfer.State.REJECTED;
                t.error = "Declined";
                ch.send(REJECT, "The receiver declined the transfer".getBytes(StandardCharsets.UTF_8));
                return;
            }

            File partDir = new File(dir, ".filedrop-partial");
            if (!partDir.isDirectory() && !partDir.mkdirs()) fail(ch, "Receiver cannot write to its storage");
            File[] parts = new File[n];
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            DataOutputStream o = new DataOutputStream(buf);
            long need = 0;
            for (int i = 0; i < n; i++) {
                parts[i] = new File(partDir, ids[i] + ".part");
                offsets[i] = parts[i].length() <= sizes[i] ? parts[i].length() : 0;
                need += sizes[i] - offsets[i];
                o.writeLong(offsets[i]);
            }
            if (dir.getUsableSpace() < need + (16L << 20)) fail(ch, "Not enough free space on the receiving device");
            ch.send(ACCEPT, buf.toByteArray());
            ch.timeout(30000);
            t.state = Transfer.State.RUNNING;

            for (int i = 0; i < n; i++) {
                t.currentFile = names[i];
                MessageDigest md = Crypto.sha();
                // Re-read the length: two identical files in one batch share a partial path.
                if (parts[i].length() != offsets[i] && offsets[i] != 0) fail(ch, "Partial file changed, please retry");
                if (offsets[i] > 0) {
                    try (InputStream p = new FileInputStream(parts[i])) {
                        byte[] b = new byte[CHUNK];
                        int r;
                        while ((r = p.read(b)) > 0) {
                            if (t.cancelRequested) throw new Sender.Cancelled();
                            md.update(b, 0, r);
                        }
                    }
                    t.done += offsets[i];
                }
                long pos = offsets[i];
                try (OutputStream out = new FileOutputStream(parts[i], offsets[i] > 0)) {
                    while (true) {
                        byte[] frame = ch.receive();
                        if (t.cancelRequested) throw new Sender.Cancelled();
                        byte type = frame[0];
                        if (type == PING) continue;
                        if (type == CANCEL) throw new Sender.Cancelled();
                        if (type == DATA) {
                            int len = frame.length - 1;
                            if (pos + len > sizes[i]) fail(ch, "Sender sent more data than announced");
                            try { out.write(frame, 1, len); }
                            catch (IOException e) { fail(ch, "Receiver could not save the file (storage full?)"); }
                            md.update(frame, 1, len);
                            pos += len;
                            t.done += len;
                        } else if (type == FILE_END) {
                            out.close();
                            if (pos != sizes[i] || !MessageDigest.isEqual(md.digest(), SecureChannel.payload(frame))) {
                                parts[i].delete();
                                fail(ch, "Integrity check failed for " + names[i] + ". Please send it again.");
                            }
                            break;
                        } else throw new IOException("Unexpected message");
                    }
                }
                File dest = SafeName.unique(dir, names[i]);
                if (!parts[i].renameTo(dest)) fail(ch, "Receiver could not save " + names[i]);
                t.savedPaths.add(dest.getAbsolutePath());
                t.filesDone++;
                ch.send(FILE_OK);
            }
            t.state = Transfer.State.COMPLETED;
        } catch (Sender.Cancelled e) {
            if (t != null) t.state = Transfer.State.CANCELLED;
        } catch (Exception e) {
            if (t != null && t.state != Transfer.State.REJECTED) {
                if (t.cancelRequested) t.state = Transfer.State.CANCELLED;
                else {
                    t.error = e instanceof SocketTimeoutException || e instanceof EOFException
                            || e.getMessage() == null ? "Connection lost" : e.getMessage();
                    t.state = Transfer.State.FAILED;
                }
            }
        } finally {
            if (ch != null && (t == null || !t.cancelRequested)) ch.close();
            if (ch == null) try { sock.close(); } catch (IOException ignored) {}
            if (owns) {
                if (t != null && t.finished()) listener.finished(t);
                busy.release();
            }
        }
    }

    private static void fail(SecureChannel ch, String msg) throws IOException {
        try { ch.send(ERROR, msg.getBytes(StandardCharsets.UTF_8)); Thread.sleep(200); }
        catch (Exception ignored) {}
        throw new IOException(msg);
    }

    @Override public void close() {
        try { server.close(); } catch (IOException ignored) {}
        Transfer t = active;
        if (t != null && !t.finished()) t.cancel();
    }
}
