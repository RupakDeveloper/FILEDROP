package com.filedrop.app;

import android.util.AtomicFile;

import com.filedrop.app.core.Transfer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Persistent transfer history, newest first, written atomically. */
final class History {
    private final AtomicFile file;
    History(File f) { file = new AtomicFile(f); }

    synchronized String json() {
        try { return new String(file.readFully(), StandardCharsets.UTF_8); }
        catch (IOException e) { return "[]"; }
    }

    synchronized void add(Transfer t) {
        try {
            JSONArray old = new JSONArray(json()), out = new JSONArray();
            out.put(new JSONObject().put("time", System.currentTimeMillis()).put("sending", t.sending)
                    .put("state", t.state.name()).put("peer", t.peer).put("error", t.error)
                    .put("total", t.total).put("count", t.fileCount).put("names", Engine.names(t, 20)));
            for (int i = 0; i < old.length() && i < 499; i++) out.put(old.get(i));
            write(out.toString());
        } catch (Exception ignored) {}
    }

    synchronized void clear() { write("[]"); }

    private void write(String s) {
        FileOutputStream o = null;
        try {
            o = file.startWrite();
            o.write(s.getBytes(StandardCharsets.UTF_8));
            file.finishWrite(o);
        } catch (IOException e) { if (o != null) file.failWrite(o); }
    }
}
