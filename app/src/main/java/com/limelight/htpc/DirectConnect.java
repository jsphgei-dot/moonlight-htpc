package com.limelight.htpc;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;

import com.limelight.LimeLog;
import com.limelight.R;
import com.limelight.computers.ComputerManagerService;
import com.limelight.nvstream.http.ComputerDetails;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

// Connects to a PC over its own WiFi network after one tap. A window names the step it is on, and the app stays on that
// network and keeps trying until the PC answers or the user cancels. It never moves to the home network by itself.
public class DirectConnect implements Runnable {
    private static final int RETRY_MS = 1000;

    // PCs the user chose to reach over the home network, until they choose the direct way again or close the app
    private static final Set<String> overLan = new HashSet<>();
    private static DirectConnect current;

    private final Activity activity;
    private final ComputerManagerService.ComputerManagerBinder binder;
    private final String uuid, name;
    private final Runnable onReady;
    private volatile boolean cancelled;
    // This attempt is the one that joined the network
    private volatile boolean joinedHere;
    private ProgressDialog progress;
    private volatile int shown;

    private DirectConnect(Activity activity, ComputerManagerService.ComputerManagerBinder binder, ComputerDetails computer,
                          Runnable onReady) {
        this.activity = activity;
        this.binder = binder;
        this.uuid = computer.uuid;
        this.name = computer.name;
        this.onReady = onReady;
    }

    public static void useLan(String uuid, boolean lan) {
        synchronized (overLan) {
            if (lan) {
                overLan.add(uuid);
            }
            else {
                overLan.remove(uuid);
            }
        }
        if (lan) {
            HotspotLink.release();
        }
    }

    private static boolean usesLan(String uuid) {
        synchronized (overLan) {
            return overLan.contains(uuid);
        }
    }

    // Runs onReady on the main thread once the PC answers on its own network, or right away when it has none, is
    // already connected or the user chose the home network. Call it on the main thread.
    public static void start(Activity activity, ComputerManagerService.ComputerManagerBinder binder,
                             ComputerDetails computer, Runnable onReady) {
        if (binder == null || !HotspotLink.has(activity, computer.uuid) || usesLan(computer.uuid) ||
                HotspotLink.isActiveFor(computer.uuid)) {
            onReady.run();
            return;
        }
        // Another tap while connecting changes nothing
        if (current != null && current.activity == activity && !current.cancelled) {
            return;
        }
        if (current != null) {
            current.cancelled = true;
        }
        current = new DirectConnect(activity, binder, computer, onReady);
        current.show(R.string.htpc_direct_joining);
        new Thread(current, "htpc-direct").start();
    }

    // The window is up from the first tap to the end, and only its text changes
    private void show(int message) {
        if (shown == message || cancelled || activity.isFinishing()) {
            return;
        }
        shown = message;
        String text = activity.getString(message, name);
        if (progress == null) {
            progress = new ProgressDialog(activity);
            progress.setTitle(activity.getString(R.string.htpc_direct_title, name));
            progress.setCancelable(true);
            progress.setCanceledOnTouchOutside(false);
            progress.setButton(DialogInterface.BUTTON_NEGATIVE, activity.getString(android.R.string.cancel),
                    (dialog, which) -> dialog.cancel());
            progress.setOnCancelListener(dialog -> {
                LimeLog.info("htpc: connecting to the PC's network was cancelled");
                cancelled = true;
                HotspotLink.release();
            });
            progress.setMessage(text);
            progress.show();
        }
        else {
            progress.setMessage(text);
        }
    }

    private void step(int message) {
        activity.runOnUiThread(() -> show(message));
    }

    private boolean stopped() {
        return cancelled || activity.isFinishing() || activity.isDestroyed();
    }

    // Asks Android to join the network and waits for its answer
    private boolean join() throws InterruptedException {
        CountDownLatch answered = new CountDownLatch(1);
        AtomicBoolean joined = new AtomicBoolean();
        activity.runOnUiThread(() -> {
            if (stopped()) {
                answered.countDown();
                return;
            }
            HotspotLink.connect(activity, uuid, address -> {
                joined.set(address != null);
                answered.countDown();
            });
        });
        // Leaving the network while it is being joined drops the answer, so the wait has an end of its own
        answered.await(HotspotLink.LONGEST_JOIN_MS, TimeUnit.MILLISECONDS);
        return joined.get();
    }

    @Override
    public void run() {
        boolean ready = false, refused = false;
        try {
            while (!stopped()) {
                if (HotspotLink.isActiveFor(uuid)) {
                    if (HotspotLink.pollThroughHotspot(binder, uuid)) {
                        ready = true;
                        break;
                    }
                    if (shown != R.string.htpc_direct_waiting) {
                        LimeLog.warning("htpc: joined the PC's hotspot, waiting for the PC to answer");
                    }
                    step(R.string.htpc_direct_waiting);
                }
                else if (HotspotLink.isHidden()) {
                    // The network is left while the app is hidden, and joined again when it is back
                }
                else if (HotspotLink.vpnBlocks(activity)) {
                    step(R.string.htpc_direct_vpn);
                }
                else {
                    step(R.string.htpc_direct_joining);
                    boolean approved = HotspotLink.isApproved(activity, uuid);
                    if (join()) {
                        joinedHere = true;
                        step(R.string.htpc_direct_connecting);
                        continue;
                    }
                    // Before the first approval this is the user saying no, and asking again would nag
                    if (!approved && !stopped()) {
                        refused = true;
                        break;
                    }
                }
                Thread.sleep(RETRY_MS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        final boolean opened = ready, declined = refused;
        activity.runOnUiThread(() -> finish(opened, declined));
    }

    private void finish(boolean opened, boolean declined) {
        boolean gone = stopped();
        if (current == this) {
            current = null;
        }
        if (progress != null && progress.isShowing() && !activity.isDestroyed()) {
            progress.dismiss();
        }
        if (gone) {
            // Nobody is left to use the network this joined. A cancelled attempt left it already, and by the time its wait
            // ends a later attempt may be streaming over it
            if (joinedHere && !cancelled && HotspotLink.isActiveFor(uuid) && current == null) {
                HotspotLink.release();
            }
        }
        else if (opened) {
            onReady.run();
        }
        else if (declined) {
            new AlertDialog.Builder(activity)
                    .setTitle(activity.getString(R.string.htpc_direct_title, name))
                    .setMessage(activity.getString(R.string.htpc_direct_declined, name))
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
        }
    }
}
