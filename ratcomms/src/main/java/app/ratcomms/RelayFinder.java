package app.ratcomms;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.HandlerThread;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Relay finder: switch each free pin on for a moment and listen for the click (microphone) or
 * watch for the relay's LED (camera). Shows which pin drives which relay, and whether the relay
 * board switches on HIGH or LOW, then offers them to setup.
 */
class RelayFinder extends LivePage {
    private static final int PULSE_MS = 350;

    private final List<String> found = new ArrayList<>();
    // what the sensors saw: time-stamped levels, newest last
    private final ArrayList<long[]> samples = new ArrayList<>();   // {timeMs, level}
    private AudioRecord mic;
    private CameraDevice cam;
    private HandlerThread camThread;
    private ImageReader reader;
    private int method;   // 0 mic, 1 camera

    RelayFinder(MainActivity a) { super(a); }

    @Override void build() {
        a.title("Relay finder");
        a.text(a.page, "Plug the relay board's input pins into the board (and its power), but leave the relay "
                + "contacts disconnected from anything that could move or start. The app switches each free pin on "
                + "briefly and listens for a click, or watches for a relay LED.", 14, false);
        LinearLayout c = a.card();
        a.text(c, "How to spot a relay", 13, true);
        final Spinner how = a.spinner(c, Arrays.asList("Listen for the click (microphone)", "Watch the relay LEDs (camera; aim it at the LEDs)"), 0);
        final TextView st = a.text(a.page, "", 14, true);
        LinearLayout out = a.card();
        final TextView view = a.text(out, "", 15, false);
        a.button(a.page, "Start", v -> {
            method = how.getSelectedItemPosition();
            String perm = method == 0 ? Manifest.permission.RECORD_AUDIO : Manifest.permission.CAMERA;
            a.withPerms(new String[]{perm}, () -> a.confirm("Start clicking pins?",
                    "Each free pin is switched on for a third of a second, one at a time. Make sure nothing dangerous is wired to the relays.",
                    this::run));
        });
        a.button(a.page, "Use these as outputs in setup", v -> {
            if (a.foundRelays.isEmpty()) { a.toastPage("Nothing found yet."); return; }
            stop();
            a.askLive(() -> new SetupWizard(a).start());
        }).setAlpha(0.85f);
        a.button(a.page, "Back", v -> a.boardPage()).setAlpha(0.7f);
        every(300, () -> {
            st.setText(status);
            synchronized (lock) { view.setText(found.isEmpty() ? "No relays found yet." : String.join("\n", found)); }
        });
    }

    private void run() {
        Boards.Board bd = Boards.byId(a.info.optString("board"));
        final Boards.Board b = bd != null ? bd : Boards.ALL[0];
        synchronized (lock) { found.clear(); }
        a.foundRelays.clear();
        work(() -> {
            try {
                if (method == 0) startMic(); else startCamera();
                sleep(800);   // let the sensor settle (camera exposure especially)
                JSONObject cfg = a.info.optJSONObject("config");
                List<Integer> inputs = new ArrayList<>();
                if (cfg != null && cfg.optJSONArray("inputs") != null)
                    for (int i = 0; i < cfg.optJSONArray("inputs").length(); i++) inputs.add(cfg.optJSONArray("inputs").optJSONObject(i).optInt("pin"));
                int n = 0;
                for (int pin : b.pins) {
                    if (!running) break;
                    n++;
                    if (inputs.contains(pin)) continue;
                    status = "Trying " + b.label(pin) + " (" + n + " of " + b.pins.length + ")…";
                    // Expander pins only pull low; direct pins try HIGH then LOW.
                    int[] levels = pin >= 100 ? new int[]{0} : new int[]{1, 0};
                    for (int level : levels) {
                        if (!running) break;
                        double base = level(System.currentTimeMillis() - 300, System.currentTimeMillis());
                        long t0 = System.currentTimeMillis();
                        JSONObject r = a.node.send(new JSONObject().put("cmd", "pulse").put("pin", pin).put("level", level).put("ms", PULSE_MS),
                                a.viaBle() ? 5000 : 2000);
                        if (r == null || !r.optBoolean("ok")) break;   // reserved or in use: skip it
                        sleep(150);
                        double hit = level(t0, System.currentTimeMillis());
                        if (isHit(base, hit)) {
                            String line = b.label(pin) + " → relay, switches on " + (level == 1 ? "HIGH" : "LOW");
                            synchronized (lock) { found.add(line); }
                            a.foundRelays.put(pin, level == 1 ? 1 : 2);
                            break;
                        }
                        sleep(250);   // let the release click die away
                    }
                }
                status = running ? "Done. Found " + found.size() + (found.isEmpty() ? ". Is the relay board powered?" : ".") : "Stopped.";
            } catch (Exception e) {
                status = "Stopped: " + e.getMessage();
            } finally {
                stopSensors();
            }
        });
    }

    private boolean isHit(double base, double hit) {
        if (method == 0) return hit > Math.max(1200, base * 4);   // a click is a sharp spike over the room's noise
        return hit > base + 6;                                    // camera: average brightness up by a few levels
    }

    /** Microphone: loudest sample in the window. Camera: brightest frame in the window. */
    private double level(long from, long to) {
        double best = 0;
        synchronized (samples) {
            List<Double> vals = new ArrayList<>();
            for (long[] s : samples) if (s[0] >= from && s[0] <= to) vals.add((double) s[1]);
            if (vals.isEmpty()) return 0;
            if (method == 1 && to - from <= 300) {   // camera baseline: median, not peak
                Collections.sort(vals);
                return vals.get(vals.size() / 2);
            }
            for (double v : vals) best = Math.max(best, v);
        }
        return best;
    }

    private void add(long t, long v) {
        synchronized (samples) {
            samples.add(new long[]{t, v});
            if (samples.size() > 4000) samples.subList(0, 2000).clear();
        }
    }

    @SuppressLint("MissingPermission")
    private void startMic() throws Exception {
        int rate = 16000;
        int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        mic = new AudioRecord(MediaRecorder.AudioSource.UNPROCESSED, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 4096));
        if (mic.getState() != AudioRecord.STATE_INITIALIZED) {
            mic.release();
            mic = new AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 4096));
        }
        mic.startRecording();
        new Thread(() -> {
            short[] buf = new short[160];   // 10 ms chunks
            AudioRecord m = mic;
            while (running && m != null && m.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                int n = m.read(buf, 0, buf.length);
                int peak = 0;
                for (int i = 0; i < n; i++) peak = Math.max(peak, Math.abs(buf[i]));
                add(System.currentTimeMillis(), peak);
            }
        }).start();
    }

    @SuppressLint("MissingPermission")
    private void startCamera() throws Exception {
        CameraManager cm = (CameraManager) a.getSystemService(Context.CAMERA_SERVICE);
        String id = null;
        for (String c : cm.getCameraIdList()) {
            Integer f = cm.getCameraCharacteristics(c).get(CameraCharacteristics.LENS_FACING);
            if (f != null && f == CameraCharacteristics.LENS_FACING_BACK) { id = c; break; }
        }
        if (id == null) throw new Exception("no back camera");
        camThread = new HandlerThread("finder-cam");
        camThread.start();
        Handler h = new Handler(camThread.getLooper());
        reader = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 3);
        reader.setOnImageAvailableListener(r -> {
            Image img = r.acquireLatestImage();
            if (img == null) return;
            ByteBuffer y = img.getPlanes()[0].getBuffer();
            int stride = img.getPlanes()[0].getRowStride(), w = img.getWidth(), hh = img.getHeight();
            long sum = 0, cnt = 0;
            for (int row = hh / 4; row < hh * 3 / 4; row += 2)
                for (int col = w / 4; col < w * 3 / 4; col += 2) { sum += y.get(row * stride + col) & 0xFF; cnt++; }
            img.close();
            add(System.currentTimeMillis(), cnt == 0 ? 0 : sum / cnt);
        }, h);
        final Object done = new Object();
        final boolean[] ok = {false};
        cm.openCamera(id, new CameraDevice.StateCallback() {
            @Override public void onOpened(CameraDevice d) {
                cam = d;
                try {
                    d.createCaptureSession(Collections.singletonList(reader.getSurface()), new CameraCaptureSession.StateCallback() {
                        @Override public void onConfigured(CameraCaptureSession s) {
                            try {
                                CaptureRequest.Builder b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                                b.addTarget(reader.getSurface());
                                s.setRepeatingRequest(b.build(), null, h);
                                // lock exposure after it settles, so an LED lighting up isn't "corrected" away
                                h.postDelayed(() -> {
                                    try { b.set(CaptureRequest.CONTROL_AE_LOCK, true); s.setRepeatingRequest(b.build(), null, h); } catch (Exception ignored) {}
                                }, 600);
                                ok[0] = true;
                            } catch (Exception ignored) {}
                            synchronized (done) { done.notifyAll(); }
                        }
                        @Override public void onConfigureFailed(CameraCaptureSession s) { synchronized (done) { done.notifyAll(); } }
                    }, h);
                } catch (Exception e) { synchronized (done) { done.notifyAll(); } }
            }
            @Override public void onDisconnected(CameraDevice d) { d.close(); }
            @Override public void onError(CameraDevice d, int e) { d.close(); synchronized (done) { done.notifyAll(); } }
        }, h);
        synchronized (done) { done.wait(5000); }
        if (!ok[0]) throw new Exception("couldn't start the camera");
        sleep(800);
    }

    private void stopSensors() {
        try { if (mic != null) { mic.stop(); mic.release(); } } catch (Exception ignored) {}
        mic = null;
        try { if (cam != null) cam.close(); } catch (Exception ignored) {}
        cam = null;
        try { if (reader != null) reader.close(); } catch (Exception ignored) {}
        reader = null;
        if (camThread != null) camThread.quitSafely();
        camThread = null;
    }

    @Override void onStop() { stopSensors(); }
}
