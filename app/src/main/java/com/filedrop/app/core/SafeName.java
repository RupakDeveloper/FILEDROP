package com.filedrop.app.core;

import java.io.File;
import java.nio.charset.StandardCharsets;

public final class SafeName {
    private SafeName() {}

    /** Reduces an untrusted name to a single harmless path component. */
    public static String clean(String raw) {
        String s = raw == null ? "" : raw.replace('\\', '/');
        s = s.substring(s.lastIndexOf('/') + 1);
        s = s.replaceAll("[\\p{Cntrl}:*?\"<>|\\u202A-\\u202E\\u2066-\\u2069]", "_").trim();
        while (s.startsWith(".")) s = s.substring(1);
        if (s.isEmpty()) s = "file";
        String ext = "";
        int dot = s.lastIndexOf('.');
        if (dot > 0 && s.length() - dot <= 16) { ext = s.substring(dot); s = s.substring(0, dot); }
        while ((s + ext).getBytes(StandardCharsets.UTF_8).length > 200 && s.length() > 1)
            s = s.substring(0, s.offsetByCodePoints(s.length(), -1));
        return s + ext;
    }

    public static File unique(File dir, String name) {
        File f = new File(dir, name);
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; f.exists(); i++) f = new File(dir, base + " (" + i + ")" + ext);
        return f;
    }
}
