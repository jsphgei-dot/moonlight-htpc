package com.limelight.htpc;

import android.content.Intent;
import android.net.Uri;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

// A pairing link from the QR code HTPC Suite shows:
// moonlight-htpc://pair?a=ADDRESS[,ADDRESS...]&p=PIN&f=CERT_SHA256&n=NAME[&w=SSID&k=PASSPHRASE&h=ADDRESS]
// The PC picked the PIN and enters it in Sunshine itself, so pairing needs no typing. The certificate's SHA-256
// makes sure the PC that answers is the one that showed the code.
// w, k and h are the PC's own WiFi network, when it runs one for streaming: its name, its WPA2 passphrase and the PC's
// address on it. They are optional, and a link whose network details don't look right still pairs, just without them.
public class PairLink {
    public static final String SCHEME = "moonlight-htpc";

    private static final Pattern PIN = Pattern.compile("\\d{4}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");
    private static final Pattern ADDRESS = Pattern.compile("[0-9A-Za-z.:\\[\\]-]{1,100}");
    private static final Pattern PASSPHRASE = Pattern.compile("[\\x20-\\x7e]{8,63}");

    public final List<String> addresses;
    public final String pin;
    public final String certSha256;
    public final String name;
    // The PC's own WiFi network, all three null when the link has none
    public final String hotspotSsid;
    public final String hotspotPassphrase;
    public final String hotspotAddress;

    private PairLink(List<String> addresses, String pin, String certSha256, String name,
                     String hotspotSsid, String hotspotPassphrase, String hotspotAddress) {
        this.addresses = addresses;
        this.pin = pin;
        this.certSha256 = certSha256;
        this.name = name;
        this.hotspotSsid = hotspotSsid;
        this.hotspotPassphrase = hotspotPassphrase;
        this.hotspotAddress = hotspotAddress;
    }

    public boolean hasHotspot() {
        return hotspotSsid != null;
    }

    // The link an intent carries, or null when it carries none or one that isn't valid
    public static PairLink from(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) {
            return null;
        }
        return parse(intent.getData());
    }

    public static PairLink parse(Uri uri) {
        if (uri == null || !SCHEME.equals(uri.getScheme()) || !"pair".equals(uri.getHost())) {
            return null;
        }
        String a = uri.getQueryParameter("a");
        String p = uri.getQueryParameter("p");
        String f = uri.getQueryParameter("f");
        if (a == null || p == null || f == null || !PIN.matcher(p).matches() || !SHA256.matcher(f).matches()) {
            return null;
        }
        List<String> addresses = new ArrayList<>();
        for (String address : a.split(",")) {
            if (ADDRESS.matcher(address).matches()) {
                addresses.add(address);
            }
        }
        if (addresses.isEmpty()) {
            return null;
        }
        String n = uri.getQueryParameter("n");
        String w = uri.getQueryParameter("w");
        String k = uri.getQueryParameter("k");
        String h = uri.getQueryParameter("h");
        if (!isSsid(w) || k == null || !PASSPHRASE.matcher(k).matches() || h == null || !ADDRESS.matcher(h).matches()) {
            w = null;
            k = null;
            h = null;
        }
        return new PairLink(addresses, p, f.toLowerCase(), n == null ? "" : n, w, k, h);
    }

    // WiFi names are 1 to 32 bytes
    private static boolean isSsid(String ssid) {
        if (ssid == null || ssid.isEmpty()) {
            return false;
        }
        return ssid.getBytes(StandardCharsets.UTF_8).length <= 32;
    }
}
