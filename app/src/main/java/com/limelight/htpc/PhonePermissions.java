package com.limelight.htpc;

import android.Manifest;
import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.preference.PreferenceManager;

import com.limelight.preferences.PreferenceConfiguration;

import java.util.ArrayList;
import java.util.List;

// Asks once for the microphone and cameras when the app first opens, and turns on sending for each one allowed
public class PhonePermissions {
    public static final int REQUEST = 0x4850;
    private static final String ANSWERED = "htpc_phone_permissions_answered";

    public static void askOnce(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
                PreferenceManager.getDefaultSharedPreferences(activity).getBoolean(ANSWERED, false)) {
            return;
        }
        List<String> missing = new ArrayList<>();
        for (String permission : new String[] { Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA }) {
            if (activity.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                missing.add(permission);
            }
        }
        if (!missing.isEmpty()) {
            activity.requestPermissions(missing.toArray(new String[0]), REQUEST);
        }
    }

    // Both lists are empty when Android's dialog was interrupted, so the next start asks again
    public static void answered(Activity activity, String[] permissions, int[] results) {
        if (permissions.length == 0) {
            return;
        }
        SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(activity).edit();
        for (int index = 0; index < permissions.length; index++) {
            if (results[index] == PackageManager.PERMISSION_GRANTED) {
                editor.putBoolean(PreferenceConfiguration.phoneSettingFor(permissions[index]), true);
            }
        }
        editor.putBoolean(ANSWERED, true).apply();
    }
}
