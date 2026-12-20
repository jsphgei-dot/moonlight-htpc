package com.limelight.htpc;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import com.limelight.LimeLog;
import com.limelight.R;
import com.limelight.computers.ComputerManagerService;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.NvHTTP;
import com.limelight.utils.NetHelper;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.Set;

// The PC's own WiFi network. During a game HTPC Suite can run a hotspot just for the phone, which avoids the lag spikes a
// busy home router adds. The pairing QR code hands over its name, passphrase and the PC's address on it, and a paired PC
// tells them in its server info; when the PC is tapped, the app asks Android to join that network for this app only and
// streams over it. When the hotspot isn't up, the request times out and everything carries on over the home network as
// before.
//
// Joining is per app: the process is bound to the hotspot, so while it is joined the PC's home addresses can't be
// reached from the app, and other apps keep using the phone's normal connection. Releasing lets the phone go back to
// its home WiFi.
public class HotspotLink {
    public interface Callback {
        // address is the PC's address on its hotspot, or null when it couldn't be joined
        void onResult(ComputerDetails.AddressTuple address);
    }

    private static final String PREFS = "htpc_hotspot";
    private static final String APPROVED = "approved_ssids";

    // Android asks the user to approve the network the first time, so give them time to answer then. After that it
    // joins by itself and a hotspot that isn't up should not hold the tap up for long.
    private static final int TIMEOUT_MS = 8000;
    private static final int FIRST_TIME_TIMEOUT_MS = 30000;

    private static final Object lock = new Object();
    private static ConnectivityManager connectivity;
    // The request in flight or joined, null when none
    private static ConnectivityManager.NetworkCallback request;
    private static String requestSsid;
    // Set once joined and bound
    private static Network network;
    private static ComputerDetails.AddressTuple address;
    // The PC the hotspot belongs to; null while a first pairing is still finding out which PC it is
    private static String owner;

    // Leaving or closing the app leaves the hotspot at once, game still running on the PC or not. Otherwise Android
    // holds the phone on it until the app's process ends, which can be long after it was swiped away.
    // Moving between the app's own screens starts the next one before the last one stops, so the app is hidden when
    // the screen that started last stops. Only once joined, so Android's approval screen can't cancel its own request.
    private static final Application.ActivityLifecycleCallbacks leaveWhenHidden = new Application.ActivityLifecycleCallbacks() {
        private Activity lastStarted;

        @Override
        public void onActivityStarted(Activity activity) {
            lastStarted = activity;
            hidden = false;
        }

        @Override
        public void onActivityStopped(Activity activity) {
            if ((lastStarted != null && lastStarted != activity) || activity.isChangingConfigurations()) {
                return;
            }
            lastStarted = null;
            hidden = true;
            boolean joined;
            synchronized (lock) {
                joined = network != null;
            }
            if (joined) {
                release();
            }
        }

        @Override
        public void onActivityCreated(Activity activity, Bundle state) {}

        @Override
        public void onActivityResumed(Activity activity) {}

        @Override
        public void onActivityPaused(Activity activity) {}

        @Override
        public void onActivitySaveInstanceState(Activity activity, Bundle state) {}

        @Override
        public void onActivityDestroyed(Activity activity) {}
    };
    private static boolean watching;
    private static boolean hidden;

    private HotspotLink() {}

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // Remember a PC's hotspot from its pairing link. Kept in this app's private preferences, which backups leave out.
    public static void store(Context context, String uuid, String ssid, String passphrase, String host) {
        prefs(context).edit()
                .putString(uuid + ".ssid", ssid)
                .putString(uuid + ".pass", passphrase)
                .putString(uuid + ".host", host)
                .apply();
    }

    // Remember the hotspot a paired PC told in its server info. Polls repeat every few seconds, so only changes are saved
    public static void learn(Context context, ComputerDetails details) {
        if (details.hotspotSsid == null || details.hotspotPassphrase == null || parseAddress(details.hotspotAddress) == null) {
            return;
        }
        SharedPreferences p = prefs(context);
        if (details.hotspotSsid.equals(p.getString(details.uuid + ".ssid", null)) &&
                details.hotspotPassphrase.equals(p.getString(details.uuid + ".pass", null)) &&
                details.hotspotAddress.equals(p.getString(details.uuid + ".host", null))) {
            return;
        }
        store(context, details.uuid, details.hotspotSsid, details.hotspotPassphrase, details.hotspotAddress);
        LimeLog.info("htpc: the PC told its hotspot " + details.hotspotSsid);
    }

    public static void forget(Context context, String uuid) {
        prefs(context).edit()
                .remove(uuid + ".ssid")
                .remove(uuid + ".pass")
                .remove(uuid + ".host")
                .apply();
    }

    // Whether this PC has a hotspot this phone can join; joining by name needs Android 10
    public static boolean has(Context context, String uuid) {
        return uuid != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                prefs(context).getString(uuid + ".ssid", null) != null;
    }

    // Join the stored hotspot of a PC
    public static void connect(Context context, String uuid, Callback callback) {
        SharedPreferences p = prefs(context);
        connect(context, uuid, p.getString(uuid + ".ssid", null), p.getString(uuid + ".pass", null),
                p.getString(uuid + ".host", null), callback);
    }

    // Join a hotspot by its details; uuid may be null while pairing with a PC the app doesn't know yet.
    // The callback runs on the main thread, once, unless release() is called first.
    public static void connect(Context context, final String uuid, final String ssid, String passphrase, String host,
                               final Callback callback) {
        final ComputerDetails.AddressTuple target = parseAddress(host);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || ssid == null || passphrase == null || target == null) {
            callback.onResult(null);
            return;
        }

        final Handler main = new Handler(Looper.getMainLooper());
        synchronized (lock) {
            // Already joined, as when a stream starts right after pairing over it
            if (network != null && ssid.equals(requestSsid) && target.equals(address)) {
                if (uuid != null) {
                    owner = uuid;
                }
                main.post(() -> callback.onResult(target));
                return;
            }
        }

        // Only one hotspot at a time
        release();
        if (vpnBlocks(context)) {
            LimeLog.info("htpc: a VPN keeps the app off the PC's hotspot");
            Toast.makeText(context, R.string.htpc_hotspot_vpn, Toast.LENGTH_LONG).show();
            main.post(() -> callback.onResult(null));
            return;
        }
        requestNetwork(context, uuid, ssid, passphrase, target, main, callback);
    }

    // Whether a VPN that apps can't bypass, such as Tailscale, is on: no socket can use the network underneath it
    private static boolean vpnBlocks(Context context) {
        if (!NetHelper.isActiveNetworkVpn(context)) {
            return false;
        }
        ConnectivityManager cm = (ConnectivityManager) context.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        boolean blocked = false;
        for (Network candidate : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(candidate);
            if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
                    !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                    !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)) {
                continue;
            }
            try (DatagramSocket socket = new DatagramSocket()) {
                candidate.bindSocket(socket);
                return false;
            } catch (IOException e) {
                blocked = true;
            }
        }
        return blocked;
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private static void requestNetwork(Context context, final String uuid, final String ssid, String passphrase,
                                       final ComputerDetails.AddressTuple target, Handler main, final Callback callback) {
        final Context app = context.getApplicationContext();
        final ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        final boolean approvedBefore = prefs(app).getStringSet(APPROVED, new HashSet<>()).contains(ssid);

        ConnectivityManager.NetworkCallback networkCallback = new ConnectivityManager.NetworkCallback() {
            private boolean answered;

            private boolean current() {
                synchronized (lock) {
                    return request == this;
                }
            }

            private void answer(ComputerDetails.AddressTuple result) {
                if (!answered) {
                    answered = true;
                    callback.onResult(result);
                }
            }

            @Override
            public void onAvailable(Network joined) {
                if (!current() || answered) {
                    return;
                }
                // Send this app's connections over the hotspot, including the stream's own sockets
                if (!cm.bindProcessToNetwork(joined)) {
                    LimeLog.warning("htpc: couldn't use the hotspot network");
                    release();
                    answer(null);
                    return;
                }
                synchronized (lock) {
                    network = joined;
                    address = target;
                    owner = uuid;
                }
                rememberApproved(app, ssid);
                LimeLog.info("htpc: joined the PC's hotspot " + ssid);
                answer(target);
                // Left the app while joining. Android's approval screen also hides the app, so give it time to come back
                main.postDelayed(() -> {
                    if (hidden && current()) {
                        release();
                    }
                }, 3000);
            }

            @Override
            public void onUnavailable() {
                // Not found in time, or the user said no
                if (!current()) {
                    return;
                }
                synchronized (lock) {
                    request = null;
                    requestSsid = null;
                }
                LimeLog.info("htpc: the PC's hotspot " + ssid + " isn't available");
                answer(null);
            }

            @Override
            public void onLost(Network lost) {
                boolean ours;
                synchronized (lock) {
                    ours = request == this && lost.equals(network);
                }
                if (ours) {
                    // The hotspot went away, mid stream or not; let the phone go back to its home WiFi
                    LimeLog.warning("htpc: lost the PC's hotspot");
                    release();
                }
            }
        };

        NetworkRequest networkRequest = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                // The hotspot is only a link to the PC, so don't ask for internet through it
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(new WifiNetworkSpecifier.Builder()
                        .setSsid(ssid)
                        .setWpa2Passphrase(passphrase)
                        .build())
                .build();

        synchronized (lock) {
            connectivity = cm;
            request = networkCallback;
            requestSsid = ssid;
            if (!watching) {
                watching = true;
                ((Application) app).registerActivityLifecycleCallbacks(leaveWhenHidden);
            }
        }
        try {
            cm.requestNetwork(networkRequest, networkCallback, main, approvedBefore ? TIMEOUT_MS : FIRST_TIME_TIMEOUT_MS);
        } catch (RuntimeException e) {
            LimeLog.warning("htpc: hotspot request failed: " + e);
            release();
            main.post(() -> callback.onResult(null));
        }
    }

    private static void rememberApproved(Context app, String ssid) {
        Set<String> approved = new HashSet<>(prefs(app).getStringSet(APPROVED, new HashSet<>()));
        if (approved.add(ssid)) {
            prefs(app).edit().putStringSet(APPROVED, approved).apply();
        }
    }

    // Once the PC answers over the hotspot, so its uuid is known
    public static void setOwner(String uuid) {
        synchronized (lock) {
            if (network != null) {
                owner = uuid;
            }
        }
    }

    public static boolean isActiveFor(String uuid) {
        synchronized (lock) {
            return network != null && uuid != null && uuid.equals(owner);
        }
    }

    // The address polling should try first for a PC: its hotspot address while joined to its hotspot. A PC still
    // unknown (uuid null) only gets it while a first pairing over the hotspot hasn't learned its uuid yet.
    public static ComputerDetails.AddressTuple pollAddressFor(String uuid) {
        synchronized (lock) {
            if (network == null || address == null) {
                return null;
            }
            if (uuid == null ? owner == null : uuid.equals(owner)) {
                return new ComputerDetails.AddressTuple(address.address, address.port);
            }
            return null;
        }
    }

    // Leave the hotspot so the phone goes back to its home WiFi. Safe to call any number of times.
    public static void release() {
        ConnectivityManager cm;
        ConnectivityManager.NetworkCallback callback;
        boolean wasBound;
        synchronized (lock) {
            cm = connectivity;
            callback = request;
            wasBound = network != null;
            request = null;
            requestSsid = null;
            network = null;
            address = null;
            owner = null;
        }
        if (cm == null) {
            return;
        }
        if (wasBound && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            cm.bindProcessToNetwork(null);
        }
        if (callback != null) {
            try {
                cm.unregisterNetworkCallback(callback);
            } catch (IllegalArgumentException ignored) {
                // Android already dropped it, as after a timeout
            }
            LimeLog.info("htpc: left the PC's hotspot");
        }
    }

    // Before opening a PC or starting a stream: join its hotspot when it has one, ask the PC there so the app uses the
    // hotspot address for it, then run onReady on the main thread. When the hotspot can't be joined or the PC doesn't
    // answer on it, onReady runs anyway and things go over the home network as before.
    public static void prepare(final Activity activity, final ComputerManagerService.ComputerManagerBinder binder,
                               final ComputerDetails computer, final Runnable onReady) {
        final String uuid = computer.uuid;
        if (binder == null || !has(activity, uuid) || isActiveFor(uuid)) {
            onReady.run();
            return;
        }

        if (!vpnBlocks(activity)) {
            Toast.makeText(activity, activity.getResources().getString(R.string.htpc_hotspot_connecting, computer.name),
                    Toast.LENGTH_SHORT).show();
        }
        connect(activity, uuid, result -> {
            if (result == null) {
                if (!activity.isFinishing()) {
                    onReady.run();
                }
                return;
            }
            new Thread(() -> {
                // Right after joining, a reply can get lost until the request times out, so the PC is asked twice
                if (!pollThroughHotspot(binder, uuid) && !pollThroughHotspot(binder, uuid)) {
                    LimeLog.warning("htpc: the PC didn't answer on its hotspot");
                    release();
                }
                activity.runOnUiThread(() -> {
                    if (!activity.isFinishing()) {
                        onReady.run();
                    }
                    else {
                        // Backed out while joining, so nothing else would leave the hotspot
                        release();
                    }
                });
            }).start();
        });
    }

    // Poll the PC right away so its state and active address come from the hotspot before the app list or the stream
    // reads them. With only the uuid set, the hotspot address is the one place the poll looks.
    public static boolean pollThroughHotspot(ComputerManagerService.ComputerManagerBinder binder, String uuid) {
        ComputerDetails probe = new ComputerDetails();
        probe.uuid = uuid;
        try {
            return binder.addComputerBlocking(probe);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    // The PC's address on the hotspot, with Sunshine's usual port unless the link names one
    public static ComputerDetails.AddressTuple parseAddress(String host) {
        if (host == null) {
            return null;
        }
        try {
            URI uri = new URI("moonlight://" + host);
            if (uri.getHost() == null) {
                return null;
            }
            return new ComputerDetails.AddressTuple(uri.getHost(), uri.getPort() == -1 ? NvHTTP.DEFAULT_HTTP_PORT : uri.getPort());
        } catch (URISyntaxException e) {
            return null;
        }
    }
}
