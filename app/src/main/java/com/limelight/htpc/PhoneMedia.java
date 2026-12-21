package com.limelight.htpc;

import android.Manifest;
import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaRecorder;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Size;

import com.limelight.LimeLog;
import com.limelight.nvstream.jni.MoonBridge;

import java.io.ByteArrayOutputStream;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;

// The phone's microphone and cameras, for DS and 3DS games on the PC. The phone tells the PC which ones its settings
// allow, and records only what the PC then asks for. The PC asks with the message that turns on a controller's motion
// sensor, with a controller number no gamepad has and sensor numbers of our own.
public class PhoneMedia {
    public static final short CONTROLLER = (short) 0xFFFF;

    // sunshine-htpc's phone_media.h has the same numbers. Each source's bit in the announcement is 1 << (sensor - 0x10)
    private static final byte MICROPHONE = 0x10;
    private static final byte CAMERA_FRONT = 0x11;
    private static final byte CAMERA_BACK = 0x12;

    private static final int SAMPLE_RATE = 48000;
    private static final int FRAME_SAMPLES = 960;

    private final Activity activity;
    private final boolean microphoneAllowed;
    private final boolean cameraAllowed;

    // Never ended, so a camera that finishes opening after the stream ended still gets closed
    private static Handler cameraHandler;

    private MicrophoneThread microphone;
    private PhoneCamera camera;
    private boolean stopped;

    public PhoneMedia(Activity activity, boolean microphone, boolean camera) {
        this.activity = activity;
        this.microphoneAllowed = microphone && granted(Manifest.permission.RECORD_AUDIO);
        this.cameraAllowed = camera && granted(Manifest.permission.CAMERA);
    }

    private boolean granted(String permission) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
                activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    public void announce() {
        int sources = 0;
        if (microphoneAllowed) {
            sources |= 1 << (MICROPHONE - MICROPHONE);
        }
        if (cameraAllowed) {
            sources |= 1 << (CAMERA_FRONT - MICROPHONE);
            sources |= 1 << (CAMERA_BACK - MICROPHONE);
        }
        if (sources != 0) {
            MoonBridge.sendPhoneSources((byte) sources);
        }
    }

    // The PC started or stopped using a source
    public synchronized void request(byte sensor, boolean on) {
        LimeLog.info("The PC turned phone source " + sensor + (on ? " on" : " off"));
        if (stopped) {
            return;
        }
        if (sensor == MICROPHONE && microphoneAllowed) {
            stopMicrophone();
            if (on) {
                microphone = new MicrophoneThread(backMicrophone());
                microphone.start();
            }
        }
        else if ((sensor == CAMERA_FRONT || sensor == CAMERA_BACK) && cameraAllowed) {
            // Many phones can't run both cameras at once, so the last one asked for wins
            if (on) {
                stopCamera();
                if (cameraHandler == null) {
                    HandlerThread cameraThread = new HandlerThread("PhoneCamera");
                    cameraThread.start();
                    cameraHandler = new Handler(cameraThread.getLooper());
                }
                camera = new PhoneCamera(sensor);
                cameraHandler.post(camera);
            }
            else if (camera != null && camera.sensor == sensor) {
                stopCamera();
            }
        }
    }

    // Returns once nothing more is sent. Nothing starts again after it
    public synchronized void stop() {
        stopped = true;
        stopMicrophone();
        if (camera != null) {
            stopCamera();
            final CountDownLatch closed = new CountDownLatch(1);
            cameraHandler.post(new Runnable() {
                @Override
                public void run() {
                    closed.countDown();
                }
            });
            try {
                closed.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void stopMicrophone() {
        if (microphone != null) {
            microphone.running = false;
            join(microphone);
            microphone = null;
        }
    }

    private void stopCamera() {
        if (camera != null) {
            final PhoneCamera ended = camera;
            camera = null;
            ended.running = false;
            cameraHandler.post(new Runnable() {
                @Override
                public void run() {
                    ended.close();
                }
            });
        }
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // The back microphone is made for sound from across a room, while the bottom one expects a mouth right at it
    private AudioDeviceInfo backMicrophone() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return null;
        }
        AudioManager audio = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (device.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC && "back".equals(device.getAddress())) {
                return device;
            }
        }
        return null;
    }

    private static class MicrophoneThread extends Thread {
        volatile boolean running = true;
        private final AudioDeviceInfo device;

        MicrophoneThread(AudioDeviceInfo device) {
            super("PhoneMicrophone");
            this.device = device;
        }

        @SuppressLint("MissingPermission")
        @Override
        public void run() {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
            int bufferSize = Math.max(FRAME_SAMPLES * 4, AudioRecord.getMinBufferSize(SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT));
            AudioRecord recorder;
            try {
                // The plain microphone source has the phone's automatic gain, and noise suppression is turned off
                // below since it filters out blowing on the microphone, which DS games listen for
                recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize);
            } catch (IllegalArgumentException e) {
                LimeLog.warning("The microphone can't record at 48 kHz: " + e);
                return;
            }
            AutomaticGainControl gain = null;
            NoiseSuppressor noise = null;
            try {
                if (device != null) {
                    LimeLog.info("Microphone: " + (recorder.setPreferredDevice(device) ? "the back one" : "the back one was refused"));
                }
                int session = recorder.getAudioSessionId();
                if (AutomaticGainControl.isAvailable()) {
                    gain = AutomaticGainControl.create(session);
                    LimeLog.info("Microphone gain: " + (gain != null && gain.setEnabled(true) == AutomaticGainControl.SUCCESS));
                }
                if (NoiseSuppressor.isAvailable()) {
                    noise = NoiseSuppressor.create(session);
                    LimeLog.info("Microphone noise suppression off: " + (noise != null && noise.setEnabled(false) == NoiseSuppressor.SUCCESS));
                }
                if (recorder.getState() != AudioRecord.STATE_INITIALIZED || !MoonBridge.startMicrophoneEncoder()) {
                    LimeLog.warning("The microphone didn't start");
                    return;
                }
                recorder.startRecording();
                short[] pcm = new short[FRAME_SAMPLES];
                while (running) {
                    int read = recorder.read(pcm, 0, pcm.length);
                    if (read < 0) {
                        LimeLog.warning("The microphone stopped: " + read);
                        return;
                    }
                    if (read == pcm.length) {
                        MoonBridge.sendMicrophoneFrame(pcm);
                    }
                }
            } catch (IllegalStateException e) {
                LimeLog.warning("The microphone is in use: " + e);
            } finally {
                MoonBridge.stopMicrophoneEncoder();
                if (gain != null) {
                    gain.release();
                }
                if (noise != null) {
                    noise.release();
                }
                recorder.release();
            }
        }
    }

    // Sends one camera as upright 640x480 JPEG pictures, the size of the 3DS's own cameras. Everything but the
    // constructor runs on the camera thread
    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    private class PhoneCamera implements Runnable, ImageReader.OnImageAvailableListener {
        private static final int WIDTH = 640;
        private static final int HEIGHT = 480;
        private static final int FRAME_MS = 50;

        final byte sensor;
        volatile boolean running = true;

        private CameraDevice device;
        private ImageReader reader;
        private int sensorOrientation;
        private long lastFrameMs;
        private final byte[] nv21 = new byte[WIDTH * HEIGHT * 3 / 2];
        private final ByteArrayOutputStream jpeg = new ByteArrayOutputStream(64 * 1024);

        PhoneCamera(byte sensor) {
            this.sensor = sensor;
        }

        @SuppressLint("MissingPermission")
        @Override
        public void run() {
            if (!running) {
                return;
            }
            CameraManager manager = (CameraManager) activity.getSystemService(Context.CAMERA_SERVICE);
            try {
                String id = findCamera(manager, sensor == CAMERA_FRONT ? CameraCharacteristics.LENS_FACING_FRONT :
                        CameraCharacteristics.LENS_FACING_BACK);
                if (id == null) {
                    LimeLog.warning("The phone has no camera for source " + sensor);
                    return;
                }
                CameraCharacteristics details = manager.getCameraCharacteristics(id);
                sensorOrientation = details.get(CameraCharacteristics.SENSOR_ORIENTATION);
                Size size = chooseSize(details.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                        .getOutputSizes(ImageFormat.YUV_420_888));
                reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 2);
                reader.setOnImageAvailableListener(this, cameraHandler);
                manager.openCamera(id, new CameraDevice.StateCallback() {
                    @Override
                    public void onOpened(CameraDevice opened) {
                        device = opened;
                        if (running) {
                            startPreview();
                        }
                        else {
                            close();
                        }
                    }

                    @Override
                    public void onDisconnected(CameraDevice lost) {
                        device = lost;
                        close();
                    }

                    @Override
                    public void onError(CameraDevice failed, int error) {
                        LimeLog.warning("The phone's camera failed: " + error);
                        device = failed;
                        close();
                    }
                }, cameraHandler);
            } catch (CameraAccessException | SecurityException | IllegalArgumentException e) {
                LimeLog.warning("The phone's camera didn't open: " + e);
            }
        }

        private String findCamera(CameraManager manager, int facing) throws CameraAccessException {
            for (String id : manager.getCameraIdList()) {
                Integer found = manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
                if (found != null && found == facing) {
                    return id;
                }
            }
            return null;
        }

        // The smallest 4:3 size that still fills 640x480 after a turn and crop, else the largest there is
        private Size chooseSize(Size[] sizes) {
            Size best = null;
            Size largest = sizes[0];
            for (Size size : sizes) {
                long area = (long) size.getWidth() * size.getHeight();
                if (area > (long) largest.getWidth() * largest.getHeight()) {
                    largest = size;
                }
                boolean fits = size.getWidth() * 3 == size.getHeight() * 4 && size.getHeight() >= WIDTH;
                if (fits && (best == null || size.getWidth() < best.getWidth())) {
                    best = size;
                }
            }
            return best != null ? best : largest;
        }

        private void startPreview() {
            try {
                final CaptureRequest.Builder builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                builder.addTarget(reader.getSurface());
                device.createCaptureSession(Collections.singletonList(reader.getSurface()),
                        new CameraCaptureSession.StateCallback() {
                            @Override
                            public void onConfigured(CameraCaptureSession session) {
                                try {
                                    if (running) {
                                        session.setRepeatingRequest(builder.build(), null, cameraHandler);
                                    }
                                } catch (CameraAccessException | IllegalStateException e) {
                                    LimeLog.warning("The phone's camera didn't start: " + e);
                                }
                            }

                            @Override
                            public void onConfigureFailed(CameraCaptureSession session) {
                                LimeLog.warning("The phone's camera refused the picture size");
                            }
                        }, cameraHandler);
            } catch (CameraAccessException | IllegalStateException e) {
                LimeLog.warning("The phone's camera didn't start: " + e);
            }
        }

        @Override
        public void onImageAvailable(ImageReader source) {
            if (!running) {
                return;
            }
            Image image = source.acquireLatestImage();
            if (image == null) {
                return;
            }
            try {
                long now = SystemClock.uptimeMillis();
                if (now - lastFrameMs < FRAME_MS) {
                    return;
                }
                lastFrameMs = now;
                UprightPicture.fill(image, turn(), nv21, WIDTH, HEIGHT);
            } finally {
                image.close();
            }
            jpeg.reset();
            new YuvImage(nv21, ImageFormat.NV21, WIDTH, HEIGHT, null)
                    .compressToJpeg(new Rect(0, 0, WIDTH, HEIGHT), 75, jpeg);
            MoonBridge.sendCameraFrame(sensor, jpeg.toByteArray(), jpeg.size());
        }

        // Clockwise degrees that make the sensor's picture upright for how the screen is turned now
        private int turn() {
            // Surface.ROTATION_0 to ROTATION_270 are 0 to 3
            int display = activity.getWindowManager().getDefaultDisplay().getRotation() * 90;
            return sensor == CAMERA_FRONT ? (sensorOrientation + display) % 360 :
                    (sensorOrientation - display + 360) % 360;
        }

        void close() {
            if (device != null) {
                device.close();
                device = null;
            }
            if (reader != null) {
                reader.close();
                reader = null;
            }
        }
    }
}
