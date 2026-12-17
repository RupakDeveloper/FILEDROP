package com.filedrop.app.core;

import java.io.*;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Commit-then-reveal ECDH handshake with a 6-digit comparison code,
 * followed by length-prefixed AES-256-GCM frames (separate key and counter per direction).
 */
public final class SecureChannel implements Closeable {
    static final int MAGIC = 0x46445031; // "FDP1"
    static final int MAX_FRAME = 4 * 1024 * 1024;

    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;
    private SecretKeySpec sendKey, recvKey;
    private long sendCtr, recvCtr;
    private String code;
    private final Object writeLock = new Object();

    private SecureChannel(Socket s) throws IOException {
        socket = s;
        s.setTcpNoDelay(true);
        in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 1 << 16));
        out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 1 << 16));
    }

    public String code() { return code; }
    public void timeout(int ms) throws IOException { socket.setSoTimeout(ms); }

    /** @param expectedFingerprint hex SHA-256 of receiver's key from the QR code, or null */
    public static SecureChannel client(Socket s, String expectedFingerprint) throws IOException {
        SecureChannel c = new SecureChannel(s);
        s.setSoTimeout(15000);
        try {
            KeyPair kp = Crypto.newKeyPair();
            byte[] pub = kp.getPublic().getEncoded(), nonce = Crypto.random(32);
            c.out.writeInt(MAGIC);
            c.out.write(Crypto.sha256(pub, nonce));
            c.out.flush();
            if (c.in.readInt() != MAGIC) throw new IOException("Not a FILEDROP device");
            byte[] peerPub = readBlob(c.in), peerNonce = new byte[32];
            c.in.readFully(peerNonce);
            if (expectedFingerprint != null
                    && !Crypto.hex(Crypto.sha256(peerPub)).equalsIgnoreCase(expectedFingerprint))
                throw new SecurityException("Device identity does not match the QR code");
            writeBlob(c.out, pub);
            c.out.write(nonce);
            c.out.flush();
            c.derive(Crypto.agree(kp, peerPub), Crypto.sha256(pub, nonce, peerPub, peerNonce), true);
            return c;
        } catch (GeneralSecurityException e) { throw new IOException("Handshake failed", e); }
    }

    public static SecureChannel server(Socket s, KeyPair kp) throws IOException {
        SecureChannel c = new SecureChannel(s);
        s.setSoTimeout(15000);
        try {
            if (c.in.readInt() != MAGIC) throw new IOException("Not a FILEDROP client");
            byte[] commit = new byte[32];
            c.in.readFully(commit);
            byte[] pub = kp.getPublic().getEncoded(), nonce = Crypto.random(32);
            c.out.writeInt(MAGIC);
            writeBlob(c.out, pub);
            c.out.write(nonce);
            c.out.flush();
            byte[] peerPub = readBlob(c.in), peerNonce = new byte[32];
            c.in.readFully(peerNonce);
            if (!MessageDigest.isEqual(commit, Crypto.sha256(peerPub, peerNonce)))
                throw new SecurityException("Handshake commitment mismatch");
            c.derive(Crypto.agree(kp, peerPub), Crypto.sha256(peerPub, peerNonce, pub, nonce), false);
            return c;
        } catch (GeneralSecurityException e) { throw new IOException("Handshake failed", e); }
    }

    private void derive(byte[] secret, byte[] transcript, boolean client) throws GeneralSecurityException {
        SecretKeySpec c2s = new SecretKeySpec(Crypto.hkdf(secret, transcript, "c2s"), "AES");
        SecretKeySpec s2c = new SecretKeySpec(Crypto.hkdf(secret, transcript, "s2c"), "AES");
        sendKey = client ? c2s : s2c;
        recvKey = client ? s2c : c2s;
        long v = ByteBuffer.wrap(Crypto.hkdf(secret, transcript, "sas")).getLong();
        code = String.format(java.util.Locale.ROOT, "%06d", Long.remainderUnsigned(v, 1000000L));
    }

    private static byte[] readBlob(DataInputStream in) throws IOException {
        int n = in.readUnsignedShort();
        if (n == 0 || n > 512) throw new IOException("Invalid key length");
        byte[] b = new byte[n];
        in.readFully(b);
        return b;
    }

    private static void writeBlob(DataOutputStream out, byte[] b) throws IOException {
        out.writeShort(b.length);
        out.write(b);
    }

    private static byte[] iv(long ctr) {
        return ByteBuffer.allocate(12).putInt(0).putLong(ctr).array();
    }

    public void send(byte type, byte[] data, int len) throws IOException {
        synchronized (writeLock) {
            try {
                Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
                ci.init(Cipher.ENCRYPT_MODE, sendKey, new GCMParameterSpec(128, iv(sendCtr++)));
                byte[] plain = new byte[len + 1];
                plain[0] = type;
                System.arraycopy(data, 0, plain, 1, len);
                byte[] ct = ci.doFinal(plain);
                out.writeInt(ct.length);
                out.write(ct);
                out.flush();
            } catch (GeneralSecurityException e) { throw new IOException(e); }
        }
    }

    public void send(byte type, byte[] data) throws IOException { send(type, data, data.length); }
    public void send(byte type) throws IOException { send(type, new byte[0], 0); }

    /** Returns [type, payload...]. Only one thread may read. */
    public byte[] receive() throws IOException {
        int n = in.readInt();
        if (n < 17 || n > MAX_FRAME) throw new IOException("Invalid frame size");
        byte[] ct = new byte[n];
        in.readFully(ct);
        try {
            Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
            ci.init(Cipher.DECRYPT_MODE, recvKey, new GCMParameterSpec(128, iv(recvCtr++)));
            return ci.doFinal(ct);
        } catch (GeneralSecurityException e) { throw new IOException("Data failed authentication", e); }
    }

    static byte[] payload(byte[] frame) { return Arrays.copyOfRange(frame, 1, frame.length); }
    static String text(byte[] frame) { return new String(frame, 1, frame.length - 1, StandardCharsets.UTF_8); }

    @Override public void close() {
        try { socket.close(); } catch (IOException ignored) {}
    }
}
