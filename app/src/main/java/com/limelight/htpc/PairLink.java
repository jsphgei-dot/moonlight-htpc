package com.limelight.htpc;

import android.content.Intent;
import android.net.Uri;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

// A pairing link from the QR code HTPC Suite shows:
// moonlight-htpc://pair?a=ADDRESS[,ADDRESS...]&p=PIN&f=CERT_SHA256&n=NAME
// The PC picked the PIN and enters it in Sunshine itself, so pairing needs no typing. The certificate's SHA-256
// makes sure the PC that answers is the one that showed the code.
public class PairLink {
    public static final String SCHEME = "moonlight-htpc";

    private static final Pattern PIN = Pattern.compile("\\d{4}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");
    private static final Pattern ADDRESS = Pattern.compile("[0-9A-Za-z.:\\[\\]-]{1,100}");

    public final List<String> addresses;
    public final String pin;
    public final String certSha256;
    public final String name;

    private PairLink(List<String> addresses, String pin, String certSha256, String name) {
        this.addresses = addresses;
        this.pin = pin;
        this.certSha256 = certSha256;
        this.name = name;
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
        return new PairLink(addresses, p, f.toLowerCase(), n == null ? "" : n);
    }
}
