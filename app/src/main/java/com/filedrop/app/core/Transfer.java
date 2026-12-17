package com.filedrop.app.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Thread-safe, observable state of one send or receive operation. */
public final class Transfer {
    public enum State { CONNECTING, WAITING, RUNNING, PAUSED, COMPLETED, FAILED, CANCELLED, REJECTED }

    static final byte OFFER = 1, ACCEPT = 2, REJECT = 3, DATA = 4, FILE_END = 5,
            FILE_OK = 6, CANCEL = 7, PING = 8, ERROR = 9;
    static final int CHUNK = 256 * 1024;

    public final boolean sending;
    public volatile State state = State.CONNECTING;
    public volatile String peer = "", code = "", error = "", currentFile = "";
    public volatile long total, done;
    public volatile int fileCount, filesDone;
    public final List<String> names = Collections.synchronizedList(new ArrayList<String>());
    public final List<String> savedPaths = Collections.synchronizedList(new ArrayList<String>());

    private long markTime, markBytes;
    private double speed;
    volatile boolean cancelRequested;
    volatile boolean paused;
    volatile SecureChannel channel;

    public Transfer(boolean sending) { this.sending = sending; }

    public boolean finished() {
        State s = state;
        return s == State.COMPLETED || s == State.FAILED || s == State.CANCELLED || s == State.REJECTED;
    }

    public void pause() { if (sending) paused = true; }
    public void resume() { paused = false; }

    public void cancel() {
        cancelRequested = true;
        final SecureChannel c = channel;
        if (c == null) return;
        // Off the caller's thread: Android forbids network I/O on the UI thread.
        Thread t = new Thread(() -> {
            Thread guard = new Thread(() -> {
                try { Thread.sleep(1500); } catch (InterruptedException ignored) {}
                c.close();
            });
            guard.start();
            try { c.send(CANCEL); Thread.sleep(250); } catch (Exception ignored) {}
            c.close();
        });
        t.start();
    }

    /** Bytes per second, smoothed. */
    public synchronized double speed() {
        long now = System.nanoTime(), d = done;
        if (state != State.RUNNING) { markTime = 0; speed = 0; return 0; }
        if (markTime == 0) { markTime = now; markBytes = d; return speed; }
        double dt = (now - markTime) / 1e9;
        if (dt >= 0.5) {
            double inst = (d - markBytes) / dt;
            speed = speed == 0 ? inst : speed * 0.6 + inst * 0.4;
            markTime = now; markBytes = d;
        }
        return speed;
    }
}
