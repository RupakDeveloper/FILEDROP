package com.filedrop.app;

import android.app.Activity;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;

/** Adsterra Smartlink. Opened in the user's browser, and only when they tap the Sponsored card. */
final class Ads {
    private Ads() {}

    // Change your Smartlink here.
    static final String SMARTLINK = "https://asiafilm.org/4/1e059c8a911c8784fcc0de02c5b10529";

    private static long lastOpen;

    static void open(Activity a, Engine engine) {
        long now = System.currentTimeMillis();
        if (now - lastOpen < 2000) return; // a double tap must not count as two clicks
        ConnectivityManager cm = (ConnectivityManager) a.getSystemService(Activity.CONNECTIVITY_SERVICE);
        Network n = cm == null ? null : cm.getActiveNetwork();
        NetworkCapabilities c = n == null ? null : cm.getNetworkCapabilities(n);
        if (c == null || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
            engine.say("Connect to the internet to open this link");
            return;
        }
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(SMARTLINK))
                    .addCategory(Intent.CATEGORY_BROWSABLE));
            lastOpen = now;
        } catch (RuntimeException e) {
            engine.say("No browser is available");
        }
    }
}
