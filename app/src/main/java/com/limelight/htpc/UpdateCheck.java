package com.limelight.htpc;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;

import com.limelight.BuildConfig;
import com.limelight.LimeLog;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

// htpc: looks for a newer moonlight-htpc release on GitHub once per start and offers its APK. Android installs the
// download only over an app signed with the same key, so a download from anywhere else can't replace this one
public class UpdateCheck {
    private static final String LATEST = "https://api.github.com/repos/jsphgei-dot/moonlight-htpc/releases/latest";
    private static final String APK = "moonlight-htpc.apk";
    private static boolean checked;

    public static void start(final Activity activity) {
        // Builds without a release tag (debug and local builds) have nothing to compare
        if (checked || BuildConfig.HTPC_TAG.isEmpty()) {
            return;
        }
        checked = true;

        new Thread(() -> {
            try {
                JSONObject release = new JSONObject(get(LATEST));
                final String tag = release.getString("tag_name");
                if (compare(tag, BuildConfig.HTPC_TAG) <= 0) {
                    return;
                }
                String url = null;
                JSONArray assets = release.getJSONArray("assets");
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.getJSONObject(i);
                    if (APK.equals(asset.getString("name"))) {
                        url = asset.getString("browser_download_url");
                    }
                }
                if (url == null) {
                    return;
                }
                final String download = url;
                activity.runOnUiThread(() -> offer(activity, tag, download));
            } catch (Exception e) {
                // Offline or GitHub didn't answer. The next start tries again
                LimeLog.info("htpc update check: " + e);
            }
        }).start();
    }

    private static void offer(final Activity activity, String tag, final String download) {
        if (activity.isFinishing()) {
            return;
        }
        new AlertDialog.Builder(activity)
                .setTitle("Update available")
                .setMessage("Moonlight HTPC " + tag + " is available. You have " + BuildConfig.HTPC_TAG
                        + ". Download it, then open the download to install it.")
                .setPositiveButton("Download", (dialog, which) ->
                        activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(download))))
                .setNegativeButton("Not now", null)
                .show();
    }

    private static String get(String address) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        try (InputStream in = conn.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toString("UTF-8");
        } finally {
            conn.disconnect();
        }
    }

    // Tags look like 12.2-htpc3: the upstream Moonlight version, then our build number for it
    static int compare(String a, String b) {
        long[] x = parse(a), y = parse(b);
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = i < x.length ? x[i] : 0, q = i < y.length ? y[i] : 0;
            if (p != q) {
                return p < q ? -1 : 1;
            }
        }
        return 0;
    }

    private static long[] parse(String tag) {
        String[] halves = tag.replaceFirst("^v", "").split("-htpc", 2);
        String[] parts = halves[0].split("\\.");
        long[] out = new long[4];
        for (int i = 0; i < 3 && i < parts.length; i++) {
            out[i] = Long.parseLong(parts[i].replaceAll("\\D", "0"));
        }
        out[3] = halves.length > 1 ? Long.parseLong(halves[1].replaceAll("\\D", "0")) : 0;
        return out;
    }
}
