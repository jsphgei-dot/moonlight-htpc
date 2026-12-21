package com.limelight.htpc;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;

import com.limelight.binding.input.touch.TouchContext;
import com.limelight.nvstream.NvConnection;
import com.limelight.nvstream.input.MouseButtonPacket;

// The first finger as a stylus: the left button is down exactly while it touches, where it touches.
// AbsoluteTouchContext waits 100 ms to press, right clicks on a hold, and lets go of a drag that follows a quick tap
public class StylusTouchContext implements TouchContext {
    // Games read the touchscreen once per frame, so a shorter tap could fall between two reads
    private static final int SHORTEST_PRESS_MS = 50;

    private final NvConnection conn;
    private final int actionIndex;
    private final View view;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable releaseRunnable = this::release;
    private boolean pressed;
    private boolean touching;
    private boolean cancelled;
    private long pressedAt;

    public StylusTouchContext(NvConnection conn, int actionIndex, View view) {
        this.conn = conn;
        this.actionIndex = actionIndex;
        this.view = view;
    }

    private void release() {
        handler.removeCallbacks(releaseRunnable);
        if (pressed) {
            pressed = false;
            conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_LEFT);
        }
    }

    private void moveTo(int x, int y) {
        int width = view.getWidth(), height = view.getHeight();
        conn.sendMousePosition((short) Math.min(Math.max(x, 0), width), (short) Math.min(Math.max(y, 0), height),
                (short) width, (short) height);
    }

    @Override
    public int getActionIndex() {
        return actionIndex;
    }

    @Override
    public void setPointerCount(int pointerCount) {
    }

    @Override
    public boolean touchDownEvent(int eventX, int eventY, long eventTime, boolean isNewFinger) {
        if (actionIndex != 0 || !isNewFinger) {
            return true;
        }
        release();
        cancelled = false;
        touching = pressed = true;
        pressedAt = SystemClock.uptimeMillis();
        moveTo(eventX, eventY);
        conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_LEFT);
        return true;
    }

    @Override
    public boolean touchMoveEvent(int eventX, int eventY, long eventTime) {
        if (touching) {
            moveTo(eventX, eventY);
        }
        return true;
    }

    @Override
    public void touchUpEvent(int eventX, int eventY, long eventTime) {
        if (!touching) {
            return;
        }
        touching = false;
        long left = pressedAt + SHORTEST_PRESS_MS - SystemClock.uptimeMillis();
        if (left > 0) {
            handler.postDelayed(releaseRunnable, left);
        }
        else {
            release();
        }
    }

    @Override
    public void cancelTouch() {
        cancelled = true;
        touching = false;
        release();
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }
}
