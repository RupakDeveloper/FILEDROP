package com.filedrop.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Environment;
import android.util.Base64;
import android.webkit.MimeTypeMap;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Locale;

/** File manager operations, confined to shared storage. */
final class FileOps {
    private FileOps() {}

    private static File safe(String path) throws IOException {
        File root = Environment.getExternalStorageDirectory().getCanonicalFile();
        File f = new File(path).getCanonicalFile();
        if (!f.equals(root) && !f.getPath().startsWith(root.getPath() + File.separator))
            throw new IOException("That location is outside shared storage");
        return f;
    }

    static String list(String path) {
        try {
            File dir = safe(path);
            File[] files = dir.listFiles();
            if (files == null) return new JSONObject().put("error", "This folder cannot be read").toString();
            JSONArray a = new JSONArray();
            for (File f : files) {
                if (f.getName().equals(".filedrop-partial")) continue;
                a.put(new JSONObject().put("name", f.getName()).put("path", f.getPath())
                        .put("dir", f.isDirectory()).put("size", f.isDirectory() ? 0 : f.length())
                        .put("time", f.lastModified()));
            }
            return new JSONObject().put("path", dir.getPath()).put("items", a).toString();
        } catch (Exception e) {
            return "{\"error\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}";
        }
    }

    /** Returns an empty string on success, otherwise a message for the user. */
    static String rename(String path, String newName) {
        try {
            File f = safe(path);
            String n = newName.trim();
            if (n.isEmpty() || n.equals(".") || n.equals("..") || n.contains("/") || n.contains("\\") || n.indexOf('\0') >= 0)
                return "That name is not valid";
            File dest = new File(f.getParentFile(), n);
            if (dest.exists()) return "A file with that name already exists";
            return f.renameTo(dest) ? "" : "Could not rename the file";
        } catch (IOException e) { return String.valueOf(e.getMessage()); }
    }

    static String delete(String path) {
        try {
            File f = safe(path);
            if (f.equals(Environment.getExternalStorageDirectory().getCanonicalFile())) return "This folder cannot be deleted";
            return remove(f) ? "" : "Could not delete everything";
        } catch (IOException e) { return String.valueOf(e.getMessage()); }
    }

    private static boolean remove(File f) {
        if (f.isDirectory() && !Files.isSymbolicLink(f.toPath())) {
            File[] kids = f.listFiles();
            if (kids == null) return false;
            for (File k : kids) if (!remove(k)) return false;
        }
        return f.delete();
    }

    static String open(Context c, String path) {
        try {
            File f = safe(path);
            String n = f.getName();
            int dot = n.lastIndexOf('.');
            String ext = dot < 0 ? "" : n.substring(dot + 1).toLowerCase(Locale.ROOT);
            String mime = ext.equals("apk") ? "application/vnd.android.package-archive"
                    : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            Uri u = FileProvider.getUriForFile(c, c.getPackageName() + ".files", f);
            c.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(u, mime == null ? "*/*" : mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK));
            return "";
        } catch (android.content.ActivityNotFoundException e) {
            return "No installed app can open this file";
        } catch (Exception e) { return "Could not open the file"; }
    }

    static String thumbnail(Context c, Uri uri) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (InputStream in = c.getContentResolver().openInputStream(uri)) { BitmapFactory.decodeStream(in, null, o); }
            if (o.outWidth <= 0) return "";
            o.inSampleSize = Math.max(1, Math.min(o.outWidth, o.outHeight) / 120);
            o.inJustDecodeBounds = false;
            Bitmap b;
            try (InputStream in = c.getContentResolver().openInputStream(uri)) { b = BitmapFactory.decodeStream(in, null, o); }
            if (b == null) return "";
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.JPEG, 75, out);
            b.recycle();
            return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } catch (Exception | OutOfMemoryError e) { return ""; }
    }
}
