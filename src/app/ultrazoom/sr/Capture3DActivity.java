package app.ultrazoom.sr;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ImageFormat;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Size;
import android.util.SizeF;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

import app.ultrazoom.sr.core.Pano;

/**
 * Guided shooting for the 3D scan. The pictures are taken automatically while the user moves: every time the view has changed enough
 * (rotation sensor and comparison with the last picture) and the phone is still. A diagram shows which directions are already covered.
 * The pictures stay inside the app (one folder per session) together with the orientation of the phone for each of them.
 * This screen has its own small camera code and does not touch the main camera of the app.
 */
public class Capture3DActivity extends Activity implements TextureView.SurfaceTextureListener, SensorEventListener {
    static final int FREE = 0, ORBIT = 1, SPIRAL = 2, ARC = 3, FACADE = 4, ROOM = 5, TURNHAND = 6, TURNTABLE = 7, MANUAL = 8;
    static final String[] KEY = {"FREE", "ORBIT360", "SPIRAL720", "ARC180", "FACADE", "ROOM", "TURNHAND", "TURNTABLE", "MANUAL"};
    private static final int[] INTERVALS = {0, 1000, 2000, 3000, 5000};

    static String name(int s) {
        switch (s) { case ORBIT: return Ui.s("TURN 360°", "GIRO 360°"); case SPIRAL: return Ui.s("SPIRAL 720°", "SPIRALE 720°"); case ARC: return Ui.s("ARC 180° (face)", "ARCO 180° (volto)");
            case FACADE: return Ui.s("FACADE / BUILDING", "FACCIATA / EDIFICIO"); case ROOM: return Ui.s("ROOM (interior)", "STANZA (interno)"); case TURNHAND: return Ui.s("PHONE STILL - TURN BY HAND", "TELEFONO FERMO - RUOTI A MANO"); case TURNTABLE: return Ui.s("PHONE STILL - TURNTABLE", "TELEFONO FERMO - PIATTAFORMA"); case MANUAL: return Ui.s("MANUAL - you shoot", "MANUALE - scatti tu"); default: return Ui.s("FREE", "LIBERA"); }
    }

    static String describe(int s) {
        switch (s) {
            case ORBIT: return Ui.s("Walk once around the subject, always looking at it.", "Un giro attorno al soggetto, guardandolo sempre.");
            case SPIRAL: return Ui.s("Two or three turns at different heights: level, from above, from high above.", "Due o tre giri ad altezze diverse: ad altezza del soggetto, dall'alto, molto dall'alto.");
            case ARC: return Ui.s("Half a turn (or less) in front of the subject: faces, reliefs, anything seen from the front.", "Mezzo giro (o meno) davanti al soggetto: volti, bassorilievi, tutto ciò che si vede di fronte.");
            case FACADE: return Ui.s("Walk sideways along the building; then again with the phone tilted higher, in overlapping rows.", "Cammina di lato lungo l'edificio; poi di nuovo col telefono più inclinato verso l'alto, a file sovrapposte.");
            case ROOM: return Ui.s("Walk along the walls looking at the opposite side. Do not turn on the spot: take a step between pictures.", "Cammina lungo le pareti guardando il lato opposto. Non ruotare sul posto: fai un passo tra una foto e l'altra.");
            case TURNHAND: return Ui.s("Phone on a stand. Turn the object a little, take your hand away: the picture is taken when everything is still. Also upside down for the underside.", "Telefono su un supporto. Ruota un poco l'oggetto, togli la mano: la foto parte quando tutto è fermo. Anche capovolto, per la parte sotto.");
            case TURNTABLE: return Ui.s("Phone on a stand, object on a turning platform: one picture every few seconds.", "Telefono su un supporto, oggetto su una piattaforma che gira: una foto ogni pochi secondi.");
            case MANUAL: return Ui.s("No automatic shots and no scheme: you move the phone or turn the object as you like and press SHOOT whenever you want.", "Nessuno scatto automatico e nessuno schema: muovi il telefono o ruoti l'oggetto come vuoi e premi SCATTA quando vuoi tu.");
            default: return Ui.s("Move as you like: a picture is taken whenever the view has changed enough.", "Muoviti come vuoi: viene scattata una foto ogni volta che l'inquadratura è cambiata abbastanza.");
        }
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private HandlerThread camT; private Handler camH;
    private TextureView tv; private Over ov; private Ui.LedButton autoBtn, shotBtn, doneBtn, recBtn;
    private android.media.MediaRecorder rec; private Surface recSurface; private volatile boolean recording; private boolean recBusy; private long recStartNs; private Size vid;
    private final ArrayList<long[]> logT = new ArrayList<long[]>(); private final ArrayList<float[]> logR = new ArrayList<float[]>();
    private CameraDevice dev; private CameraCaptureSession sess; private ImageReader reader; private Surface pvSurface;
    private String camId; private Size pv, jpg; private int sensorOri = 90; private double focalRel; private boolean opening, awbLock;
    private int scheme; private File dir; private boolean auto = true;
    private final ArrayList<String> files = new ArrayList<String>(); private final ArrayList<float[]> rots = new ArrayList<float[]>();
    private volatile boolean pending; private float[] pendingR; private long lastShot, steadySince, lastThumb;
    private float[] curR, prevR, lastDir; private long prevT; private float speed = 99, az0 = Float.NaN, az, el, turned, shift = -1;
    private int[] refThumb, curThumb; private static final int TW = 36, TH = 48;
    private int[] prevThumb; private boolean movedSince; private long stillSince; private int ivl = 2; private float change, motion;
    private boolean[][] cover = new boolean[3][36]; private final int[] rowCount = new int[3]; private long flashUntil; private String warn = "";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        getWindow().setStatusBarColor(0xFF000000); getWindow().setNavigationBarColor(0xFF000000); getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        scheme = Math.max(0, Math.min(8, getIntent().getIntExtra("scheme", FREE))); if (scheme == MANUAL) auto = false;
        dir = new File(sessionsDir(this), new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + "_" + KEY[scheme]);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(0xFF000000);
        FrameLayout box = new FrameLayout(this);
        tv = new TextureView(this); tv.setSurfaceTextureListener(this); ov = new Over();
        int w = getResources().getDisplayMetrics().widthPixels; chooseCamera(); int h = pv == null ? w * 4 / 3 : Math.round(w * (float) pv.getWidth() / pv.getHeight());
        box.addView(tv, new FrameLayout.LayoutParams(w, h, Gravity.CENTER)); box.addView(ov, new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
        root.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout row = new LinearLayout(this);
        autoBtn = btn("AUTO", "", new Runnable() { public void run() { if (scheme == TURNTABLE) { ivl = (ivl + 1) % INTERVALS.length; auto = ivl != 0; } else auto = !auto; refresh(); } });
        shotBtn = btn(Ui.s("SHOOT", "SCATTA"), "◉", new Runnable() { public void run() { shoot(); } });
        doneBtn = btn(Ui.s("DONE", "FINE"), "", new Runnable() { public void run() { finishOk(true); } });
        row.addView(btn("◄", Ui.s("EXIT", "ESCI"), new Runnable() { public void run() { onBackPressed(); } }), new LinearLayout.LayoutParams(0, Ui.dp(56), 0.8f));
        recBtn = btn("VIDEO", "●", new Runnable() { public void run() { toggleRec(); } });
        row.addView(autoBtn, new LinearLayout.LayoutParams(0, Ui.dp(56), 0.9f)); row.addView(shotBtn, new LinearLayout.LayoutParams(0, Ui.dp(56), 1.2f)); row.addView(recBtn, new LinearLayout.LayoutParams(0, Ui.dp(56), 1f)); row.addView(doneBtn, new LinearLayout.LayoutParams(0, Ui.dp(56), 1.2f));
        root.addView(row, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root); refresh();
    }

    static File sessionsDir(Context c) { File base = c.getExternalFilesDir(null); if (base == null) base = c.getFilesDir(); File d = new File(base, "scan3d"); d.mkdirs(); return d; }

    private Ui.LedButton btn(String cap, String val, final Runnable a) {
        Ui.LedButton b = new Ui.LedButton(this, cap, val); b.showLed = false;
        b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { a.run(); } });
        return b;
    }

    private void refresh() {
        recBtn.set(recording ? "STOP " + (System.currentTimeMillis() - lastShot) / 1000 + " s" : "●", recording);
        autoBtn.set(scheme == TURNTABLE ? (ivl == 0 ? "OFF" : INTERVALS[ivl] / 1000 + " s") : auto ? "ON" : "OFF", auto); doneBtn.set(files.size() >= 3 ? "► 3D  (" + files.size() + ")" : files.size() + "/3", files.size() >= 3); ov.invalidate();
    }

    // ------------------------------------------------------------------ camera (independent from the main camera of the app)
    private void chooseCamera() {
        try {
            CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
            for (String id : cm.getCameraIdList()) { Integer f = cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING); if (f != null && f == CameraCharacteristics.LENS_FACING_BACK) { camId = id; break; } }
            if (camId == null) return;
            CameraCharacteristics ch = cm.getCameraCharacteristics(camId); StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP); if (map == null) { camId = null; return; }
            Integer so = ch.get(CameraCharacteristics.SENSOR_ORIENTATION); if (so != null) sensorOri = so;
            // picture size: 4:3, longer side between 2400 and 4200 (the reconstruction reads at most 2000), the smallest of those
            Size best = null, any = null;
            for (Size z : map.getOutputSizes(ImageFormat.JPEG)) {
                if (any == null || (long) z.getWidth() * z.getHeight() > (long) any.getWidth() * any.getHeight()) any = z;
                if (Math.abs(z.getWidth() / (double) z.getHeight() - 4.0 / 3) > 0.02 || z.getWidth() < 2400 || z.getWidth() > 4200) continue;
                if (best == null || z.getWidth() < best.getWidth()) best = z;
            }
            if (best == null) for (Size z : map.getOutputSizes(ImageFormat.JPEG)) { if (z.getWidth() > 4200 || z.getWidth() < 1200) continue; if (best == null || z.getWidth() > best.getWidth()) best = z; }
            jpg = best != null ? best : any; if (jpg == null) { camId = null; return; }
            double asp = jpg.getWidth() / (double) jpg.getHeight(); Size p = null;
            for (Size z : map.getOutputSizes(SurfaceTexture.class)) { if (Math.abs(z.getWidth() / (double) z.getHeight() - asp) > 0.02 || z.getWidth() > 1600) continue; if (p == null || z.getWidth() > p.getWidth()) p = z; }
            if (p == null) for (Size z : map.getOutputSizes(SurfaceTexture.class)) { if (z.getWidth() > 1600) continue; if (p == null || z.getWidth() > p.getWidth()) p = z; }
            pv = p;
            Size vb = null; for (Size z : map.getOutputSizes(android.media.MediaRecorder.class)) { if (z.getWidth() == 1920 && z.getHeight() == 1080) { vb = z; break; } if (z.getWidth() <= 1920 && z.getHeight() <= 1440 && (vb == null || (long) z.getWidth() * z.getHeight() > (long) vb.getWidth() * vb.getHeight())) vb = z; }
            vid = vb;
            // focal length as a fraction of the longer side of the picture, from the lens and sensor data
            float[] fl = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS); SizeF ps = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
            Size pa = ch.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE); android.graphics.Rect aa = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            if (fl != null && fl.length > 0 && ps != null && ps.getWidth() > 0 && pa != null && aa != null && aa.width() > 0 && aa.height() > 0) {
                double fpx = fl[0] * pa.getWidth() / ps.getWidth(), actAsp = aa.width() / (double) aa.height(), longPx = asp >= actAsp - 0.01 ? aa.width() : aa.height() * asp;
                double fr = fpx / longPx; if (fr > 0.3 && fr < 3) focalRel = fr;
            }
        } catch (Throwable t) { camId = null; }
    }

    private void openCam() {
        if (dev != null || opening || camId == null || pv == null || !tv.isAvailable() || camH == null) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { warn = Ui.s("Camera permission missing", "Manca il permesso per la fotocamera"); ov.invalidate(); return; }
        opening = true;
        try {
            reader = ImageReader.newInstance(jpg.getWidth(), jpg.getHeight(), ImageFormat.JPEG, 3);
            reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() { public void onImageAvailable(ImageReader r) { saveImage(r); } }, camH);
            ((CameraManager) getSystemService(CAMERA_SERVICE)).openCamera(camId, new CameraDevice.StateCallback() {
                public void onOpened(CameraDevice d) { dev = d; opening = false; startSession(); }
                public void onDisconnected(CameraDevice d) { opening = false; d.close(); dev = null; }
                public void onError(CameraDevice d, int e) { opening = false; d.close(); dev = null; fail(Ui.s("Camera error ", "Errore fotocamera ") + e); }
            }, camH);
        } catch (Throwable t) { opening = false; fail(String.valueOf(t.getMessage())); }
    }

    private void fixBuffer() { SurfaceTexture st = tv.getSurfaceTexture(); if (st != null && pv != null) try { st.setDefaultBufferSize(pv.getWidth(), pv.getHeight()); } catch (Throwable t) { /* surface gone */ } }

    private void startSession() {
        try {
            SurfaceTexture st = tv.getSurfaceTexture(); if (st == null || dev == null) return;
            st.setDefaultBufferSize(pv.getWidth(), pv.getHeight()); pvSurface = new Surface(st);
            dev.createCaptureSession(Arrays.asList(pvSurface, reader.getSurface()), new CameraCaptureSession.StateCallback() {
                public void onConfigured(CameraCaptureSession s) { sess = s; repeat(); }
                public void onConfigureFailed(CameraCaptureSession s) { fail(Ui.s("Camera not available", "Fotocamera non disponibile")); }
            }, camH);
        } catch (Throwable t) { fail(String.valueOf(t.getMessage())); }
    }

    private void common(CaptureRequest.Builder b) {
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO); b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON); b.set(CaptureRequest.CONTROL_AWB_LOCK, awbLock); if (fixed()) b.set(CaptureRequest.CONTROL_AE_LOCK, awbLock);   // phone still: same exposure too, so that the background really stays identical   // same white balance for the whole set once the first picture is taken
    }

    private void repeat() {
        try { if (sess == null || dev == null) return; CaptureRequest.Builder b = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW); b.addTarget(pvSurface); common(b); sess.setRepeatingRequest(b.build(), null, camH); }
        catch (Throwable t) { fail(String.valueOf(t.getMessage())); }
    }

    private void closeCam() {
        if (rec != null) { recording = false; try { rec.stop(); } catch (Throwable t) { /* too short */ } try { rec.release(); } catch (Throwable t) { /* released */ } rec = null; recSurface = null; recBusy = false; }
        try { if (sess != null) sess.close(); } catch (Throwable t) { /* closing */ } sess = null;
        try { if (dev != null) dev.close(); } catch (Throwable t) { /* closing */ } dev = null;
        try { if (reader != null) reader.close(); } catch (Throwable t) { /* closing */ } reader = null; opening = false; pending = false;
    }

    private void fail(final String m) { ui.post(new Runnable() { public void run() { warn = m; pending = false; ov.invalidate(); } }); }

    /** Take one picture now (called by the user or by the automatic trigger). */
    private void shoot() {
        if (pending || sess == null || dev == null || recording || recBusy) return;
        pending = true; pendingR = curR == null ? null : curR.clone();
        lastShot = System.currentTimeMillis(); lastDir = pendingR == null ? null : new float[]{-pendingR[2], -pendingR[5], -pendingR[8]};
        if (Float.isNaN(az0) && pendingR != null) az0 = az;
        mark(); refThumb = thumb(); shift = 0; movedSince = false; change = 0; flashUntil = lastShot + 90; ov.invalidate();
        camH.post(new Runnable() { public void run() {
            try {
                CaptureRequest.Builder b = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE); b.addTarget(reader.getSurface()); common(b);
                b.set(CaptureRequest.JPEG_ORIENTATION, 0); b.set(CaptureRequest.JPEG_QUALITY, (byte) 92);   // stored as the sensor sees it: all pictures alike
                sess.capture(b.build(), new CameraCaptureSession.CaptureCallback() {
                    @Override public void onCaptureFailed(CameraCaptureSession s, CaptureRequest r, CaptureFailure f) { pending = false; }
                }, camH);
                if (!awbLock) { awbLock = true; repeat(); }
            } catch (Throwable t) { pending = false; fail(String.valueOf(t.getMessage())); }
        } });
    }

    // ------------------------------------------------------------------ video with the rotation-sensor log
    /** Start or stop a video of the subject. The phone orientation is logged 50 times a second against the time of the video. */
    private void toggleRec() {
        if (recBusy || dev == null || sess == null || camH == null) return;
        if (!recording) {
            if (!files.isEmpty()) { warn = Ui.s("This session already has pictures: start a new one for a video", "Questa ripresa ha già delle foto: iniziane una nuova per il video"); ov.invalidate(); return; }
            if (vid == null) { warn = Ui.s("Video not available on this camera", "Video non disponibile su questa fotocamera"); ov.invalidate(); return; }
            recBusy = true; warn = "";
            camH.post(new Runnable() { public void run() {
                try {
                    dir.mkdirs(); rec = new android.media.MediaRecorder(); rec.setVideoSource(android.media.MediaRecorder.VideoSource.SURFACE); rec.setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4);
                    rec.setOutputFile(new File(dir, "video.mp4").getPath()); rec.setVideoEncodingBitRate(24000000); rec.setVideoFrameRate(30); rec.setVideoSize(vid.getWidth(), vid.getHeight()); rec.setVideoEncoder(android.media.MediaRecorder.VideoEncoder.H264);
                    rec.setOrientationHint(0); rec.prepare(); recSurface = rec.getSurface();   // frames stored as the sensor sees them, like the pictures
                    try { sess.close(); } catch (Throwable t) { /* replaced below */ } sess = null;
                    dev.createCaptureSession(Arrays.asList(pvSurface, recSurface), new CameraCaptureSession.StateCallback() {
                        public void onConfigured(CameraCaptureSession s) {
                            try {
                                sess = s; CaptureRequest.Builder b = dev.createCaptureRequest(CameraDevice.TEMPLATE_RECORD); b.addTarget(pvSurface); b.addTarget(recSurface);
                                b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO); b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO); b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
                                b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF);   // stabilisation bends the frames: bad for measuring
                                s.setRepeatingRequest(b.build(), null, camH); rec.start(); recStartNs = android.os.SystemClock.elapsedRealtimeNanos();
                                synchronized (logT) { logT.clear(); logR.clear(); } recording = true;
                                ui.post(new Runnable() { public void run() { recBusy = false; lastShot = System.currentTimeMillis(); refresh(); } });
                            } catch (Throwable t) { recFail(t); }
                        }
                        public void onConfigureFailed(CameraCaptureSession s) { recFail(new RuntimeException("session")); }
                    }, camH);
                } catch (Throwable t) { recFail(t); }
            } });
        } else {
            if (System.currentTimeMillis() - lastShot < 3000) { warn = Ui.s("Record at least 3 seconds", "Registra almeno 3 secondi"); ov.invalidate(); return; }
            recBusy = true; recording = false;
            camH.post(new Runnable() { public void run() {
                boolean ok = true;
                try { if (sess != null) sess.stopRepeating(); } catch (Throwable t) { /* stopping */ }
                try { rec.stop(); } catch (Throwable t) { ok = false; }
                try { rec.release(); } catch (Throwable t) { /* released */ } rec = null; recSurface = null;
                if (ok) try {   // the sensor log, in milliseconds from the start of the video
                    PrintWriter w = new PrintWriter(new File(dir, "video.gyro"), "UTF-8");
                    synchronized (logT) { for (int i = 0; i < logT.size(); i++) { StringBuilder s = new StringBuilder().append(logT.get(i)[0]); float[] R = logR.get(i); for (int k = 0; k < 9; k++) s.append(' ').append(String.format(Locale.US, "%.6f", R[k])); w.println(s); } }
                    w.close();
                } catch (Throwable t) { /* the video alone is still usable */ }
                final boolean fok = ok;
                ui.post(new Runnable() { public void run() {
                    recBusy = false;
                    if (!fok) { new File(dir, "video.mp4").delete(); warn = Ui.s("Video not saved", "Video non salvato"); startSession(); refresh(); return; }
                    writeMeta(); Intent i = new Intent(); i.putExtra("dir", dir.getPath()); i.putExtra("build", true); setResult(RESULT_OK, i); finish();
                } });
            } });
        }
    }

    private void recFail(final Throwable t) {
        try { if (rec != null) rec.release(); } catch (Throwable e) { /* released */ } rec = null; recSurface = null; recording = false;
        ui.post(new Runnable() { public void run() { recBusy = false; warn = Ui.s("Video not started: ", "Video non avviato: ") + t.getMessage(); refresh(); if (camH != null) camH.post(new Runnable() { public void run() { startSession(); } }); } });
    }

    private void saveImage(ImageReader r) {
        Image im = null;
        try {
            im = r.acquireNextImage(); if (im == null) return;
            ByteBuffer bb = im.getPlanes()[0].getBuffer(); byte[] data = new byte[bb.remaining()]; bb.get(data);
            dir.mkdirs(); final String fn = String.format(Locale.US, "img_%03d.jpg", files.size()); FileOutputStream os = new FileOutputStream(new File(dir, fn)); os.write(data); os.close();
            final float[] R = pendingR;
            ui.post(new Runnable() { public void run() { files.add(fn); rots.add(R); pending = false; writeMeta(); refresh(); } });
        } catch (Throwable t) { pending = false; fail(Ui.s("Picture not saved: ", "Foto non salvata: ") + t.getMessage()); }
        finally { if (im != null) im.close(); }
    }

    /** The session file: scheme, focal length, sensor orientation, and the orientation of the phone for every picture. Rewritten after each picture. */
    private void writeMeta() {
        try {
            PrintWriter w = new PrintWriter(new File(dir, "meta.txt"), "UTF-8");
            w.println("scheme=" + KEY[scheme]); w.println(String.format(Locale.US, "focal=%.5f", focalRel)); w.println("sensor=" + sensorOri);
            for (int i = 0; i < files.size(); i++) { StringBuilder s = new StringBuilder(files.get(i)); float[] R = rots.get(i); if (R != null) for (int k = 0; k < 9; k++) s.append(' ').append(String.format(Locale.US, "%.6f", R[k])); w.println(s); }
            w.close();
        } catch (Throwable t) { /* the pictures are still there; only the sensor data would be missing */ }
    }

    // ------------------------------------------------------------------ guidance
    private int ring() {
        float d = (float) Math.toDegrees(el);
        if (scheme == SPIRAL) return d > -15 ? 0 : d > -40 ? 1 : 2;
        if (scheme == FACADE) return d < 12 ? 0 : d < 32 ? 1 : 2;
        return 0;
    }

    private int sector() { if (Float.isNaN(az0)) return 0; double d = Math.toDegrees(az - az0); d = ((d % 360) + 360) % 360; return Math.min(35, (int) (d / 10)); }

    private void mark() { int r = ring(); rowCount[r]++; if (curR != null) cover[r][sector()] = true; }

    private int covered(int r) { int n = 0; for (boolean c : cover[r]) if (c) n++; return n; }

    /** Small grey copy of what the preview shows now. */
    private int[] thumb() {
        try { Bitmap b = tv.getBitmap(TW, TH); if (b == null) return null; int[] px = new int[TW * TH]; b.getPixels(px, 0, TW, 0, 0, TW, TH); b.recycle();
            for (int i = 0; i < px.length; i++) px[i] = (((px[i] >> 16) & 255) * 3 + ((px[i] >> 8) & 255) * 6 + (px[i] & 255)) / 10; return px; }
        catch (Throwable t) { return null; }
    }

    private boolean fixed() { return scheme == TURNHAND || scheme == TURNTABLE; }

    /** Phone still, subject turning: the pictures are compared with each other, five times a second. */
    private final Runnable ticker = new Runnable() { public void run() {
        if (camH == null) return; long now = System.currentTimeMillis();
        if (fixed() && !files.isEmpty() && !pending && sess != null) {
            int[] cur = thumb(); motion = app.ultrazoom.sr.d3.Guide.meanDiff(cur, prevThumb); change = app.ultrazoom.sr.d3.Guide.meanDiff(cur, refThumb); prevThumb = cur;
            if (scheme == TURNHAND) {
                if (motion > 3f) { movedSince = true; stillSince = now; } else if (motion > 1.6f || motion < 0) stillSince = now;
                if (auto && movedSince && change > 4f && now - stillSince >= 1200 && now - lastShot > 1500) shoot();
            } else if (auto && ivl > 0 && now - lastShot >= INTERVALS[ivl]) shoot();
            ov.invalidate();
        }
        ui.postDelayed(this, 200);
    } };

    private float stepDeg() { return scheme == ARC ? 8 : scheme == FREE || scheme == FACADE || scheme == ROOM ? 12 : 10; }

    private float shiftThr() { return scheme == ORBIT || scheme == SPIRAL || scheme == ARC ? 0.32f : 0.24f; }

    /** 0..1+: how close the next picture is. */
    private float progress() {
        if (scheme == TURNTABLE) return ivl == 0 || files.isEmpty() ? 0 : Math.min(1.2f, (System.currentTimeMillis() - lastShot) / (float) INTERVALS[ivl]);
        if (scheme == TURNHAND) return !movedSince || change <= 4f ? 0 : Math.min(1.2f, (System.currentTimeMillis() - stillSince) / 1200f);
        float a = files.isEmpty() ? 0 : turned / stepDeg(), s = shift < 0 ? 0 : shift / shiftThr(); return Math.max(a, s); }

    @Override public void onSensorChanged(SensorEvent e) {
        float[] r = new float[9]; SensorManager.getRotationMatrixFromVector(r, e.values); long now = System.currentTimeMillis();
        if (prevR != null && now - prevT >= 60) {
            double tr = 0; for (int i = 0; i < 9; i++) tr += r[i] * prevR[i]; float d = (float) Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, (tr - 1) / 2))));
            speed = 0.6f * speed + 0.4f * d * 1000f / (now - prevT); prevR = r; prevT = now;
            if (speed > 7) steadySince = now;
        } else if (prevR == null) { prevR = r; prevT = now; steadySince = now; }
        curR = r; float[] lk = Pano.look(r); az = lk[0]; el = lk[1];
        if (recording) { synchronized (logT) { logT.add(new long[]{(android.os.SystemClock.elapsedRealtimeNanos() - recStartNs) / 1000000L}); logR.add(r); } if (now - lastThumb > 500) { lastThumb = now; refresh(); } return; }
        if (lastDir != null) turned = (float) Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, -r[2] * lastDir[0] - r[5] * lastDir[1] - r[8] * lastDir[2]))));
        if (!fixed() && now - lastThumb > 280 && !files.isEmpty() && !pending) { lastThumb = now; curThumb = thumb(); shift = app.ultrazoom.sr.d3.Guide.shiftOf(refThumb, curThumb, TW, TH); }
        if (!fixed() && auto && !files.isEmpty() && !pending && sess != null && now - lastShot > 650 && now - steadySince > 220 && progress() >= 1) shoot();
        ov.invalidate();
    }

    @Override public void onAccuracyChanged(Sensor s, int a) { }

    // ------------------------------------------------------------------ lifecycle
    @Override protected void onResume() {
        super.onResume();
        camT = new HandlerThread("scan3d-cam"); camT.start(); camH = new Handler(camT.getLooper());
        SensorManager sm = (SensorManager) getSystemService(SENSOR_SERVICE);
        if (sm != null) { Sensor rs = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR); if (rs == null) rs = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR); if (rs != null) sm.registerListener(this, rs, SensorManager.SENSOR_DELAY_GAME); else warn = Ui.s("No rotation sensor: use the button", "Nessun sensore di rotazione: usa il pulsante"); }
        if (camId == null) warn = Ui.s("No camera available", "Nessuna fotocamera disponibile");
        openCam();
        ui.postDelayed(new Runnable() { public void run() { openCam(); } }, 400);
        ui.removeCallbacks(ticker); ui.postDelayed(ticker, 500);   // in case the previous closing was still running
    }

    @Override protected void onPause() {
        super.onPause();
        SensorManager sm = (SensorManager) getSystemService(SENSOR_SERVICE); if (sm != null) sm.unregisterListener(this);
        final HandlerThread t = camT; if (camH != null) camH.post(new Runnable() { public void run() { closeCam(); t.quitSafely(); } }); camH = null; camT = null;
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { openCam(); }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) { fixBuffer(); }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { final Handler h = camH; if (h != null) h.post(new Runnable() { public void run() { closeCam(); } }); return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture s) { }

    private void finishOk(boolean build) {
        if (files.size() < 3) { warn = Ui.s("At least 3 pictures are needed", "Servono almeno 3 foto"); ov.invalidate(); return; }
        writeMeta(); Intent i = new Intent(); i.putExtra("dir", dir.getPath()); i.putExtra("build", build); setResult(RESULT_OK, i); finish();
    }

    @Override public void onBackPressed() {
        if (recording || recBusy) { warn = Ui.s("Press STOP to end the video first", "Premi prima STOP per chiudere il video"); ov.invalidate(); return; }
        if (files.isEmpty()) { Store.deleteDir(dir); super.onBackPressed(); return; }
        new Ui.Dlg(this).setTitle(files.size() + Ui.s(" pictures taken", " foto scattate"))
                .setItems(new String[]{Ui.s("Keep them and go back (3D later)", "Tienile ed esci (3D più tardi)"), Ui.s("Delete them and go back", "Eliminale ed esci"), Ui.s("Continue shooting", "Continua a scattare")}, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { if (w == 0) { if (files.size() >= 3) finishOk(false); else { writeMeta(); finish(); } } else if (w == 1) { Store.deleteDir(dir); finish(); } }
                }).show();
    }

    private String hint() {
        int n = files.size();
        if (recording) return speed > 25 ? Ui.s("VIDEO: too fast, move slowly", "VIDEO: troppo veloce, muoviti piano") : Ui.s("VIDEO: move slowly around the subject, then STOP", "VIDEO: muoviti lentamente attorno al soggetto, poi STOP");
        if (n == 0) return Ui.s("Frame the subject and press SHOOT to start", "Inquadra il soggetto e premi SCATTA per iniziare");
        if (scheme == MANUAL && !auto) return Ui.s("Press SHOOT when you want. Change the view a little each time (about 10 degrees)", "Premi SCATTA quando vuoi. Cambia di poco la vista ogni volta (circa 10 gradi)");
        if (fixed() && speed > 4 && speed < 90) return Ui.s("The phone is moving: it must stand still", "Il telefono si muove: deve restare fermo");
        if (scheme == TURNTABLE) return ivl == 0 ? Ui.s("AUTO is off: press AUTO to choose the interval, or SHOOT", "AUTO spento: premi AUTO per scegliere l'intervallo, oppure SCATTA") : Ui.s("One picture every ", "Una foto ogni ") + INTERVALS[ivl] / 1000 + Ui.s(" s. Aim at 30-40 per turn, then DONE", " s. Punta a 30-40 per giro, poi FINE");
        if (scheme == TURNHAND) return !movedSince || change <= 4f ? Ui.s("Turn the object a little (about 10 degrees)", "Ruota un poco l'oggetto (circa 10 gradi)") : System.currentTimeMillis() - stillSince < 1200 ? Ui.s("Hand away, keep still…", "Via la mano, fermo…") : Ui.s("Picture taken", "Foto scattata");
        if (speed > 30) return Ui.s("Too fast: move slowly", "Troppo veloce: muoviti piano");
        if (scheme == ORBIT) return covered(0) >= 34 ? Ui.s("Turn complete ✓  press DONE", "Giro completo ✓  premi FINE") : Ui.s("Walk around the subject, keep it in the centre", "Gira attorno al soggetto, tienilo al centro");
        if (scheme == SPIRAL) { int r = ring(); if (covered(r) >= 34) return r == 0 ? Ui.s("Turn 1 complete ✓  now raise the phone and look down at the subject", "Giro 1 completo ✓  ora alza il telefono e inquadra dall'alto") : r == 1 ? Ui.s("Turn 2 complete ✓  DONE, or one more from higher up", "Giro 2 completo ✓  FINE, oppure un altro giro da più in alto") : Ui.s("Turn 3 complete ✓  press DONE", "Giro 3 completo ✓  premi FINE");
            return Ui.s("Turn ", "Giro ") + (r + 1) + Ui.s(": walk around the subject at this height", ": gira attorno al soggetto a questa altezza"); }
        if (scheme == ARC) return Ui.s("Move in an arc from one side to the other, slowly", "Spostati ad arco da un lato all'altro, lentamente");
        if (scheme == FACADE) return Ui.s("Row ", "Fila ") + (ring() + 1) + Ui.s(": walk sideways along the building, phone at this tilt", ": cammina di lato lungo l'edificio con questa inclinazione");
        if (scheme == ROOM) return Ui.s("Walk along the walls, one step per picture; do not turn on the spot", "Cammina lungo le pareti, un passo per foto; non ruotare sul posto");
        return Ui.s("Move around the subject; overlap is checked for you", "Muoviti attorno al soggetto; la sovrapposizione è controllata per te");
    }

    private final class Over extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); private final RectF rc = new RectF();
        Over() { super(Capture3DActivity.this); }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight(); long now = System.currentTimeMillis();
            if (now < flashUntil) { c.drawColor(0x90FFFFFF); postInvalidateDelayed(100); }
            p.setTypeface(Ui.MONO); p.setStyle(Paint.Style.FILL);
            if (recording && vid != null && pv != null) { float keep = (pv.getWidth() * (float) vid.getHeight()) / (pv.getHeight() * (float) vid.getWidth()), band = w * Math.max(0, 1 - keep) / 2; p.setColor(0x90000000); c.drawRect(0, 0, band, h, p); c.drawRect(w - band, 0, w, h, p); p.setColor(0xFFFF3020); c.drawCircle(w - Ui.dp(18), Ui.dp(66), Ui.dp(7), p); }   // what the video does not record, and the red dot
            // centre mark
            p.setColor(0xB0FFFFFF); p.setStrokeWidth(Ui.dp(1)); c.drawLine(w / 2f - Ui.dp(14), h / 2f, w / 2f + Ui.dp(14), h / 2f, p); c.drawLine(w / 2f, h / 2f - Ui.dp(14), w / 2f, h / 2f + Ui.dp(14), p);
            // title and hint
            p.setColor(0xA0000000); c.drawRect(0, 0, w, Ui.dp(50), p);
            p.setColor(0xFFFFFFFF); p.setTextAlign(Paint.Align.LEFT); p.setTextSize(Ui.dp(12)); c.drawText(name(scheme) + "   " + files.size() + Ui.s(" pictures", " foto"), Ui.dp(8), Ui.dp(16), p);
            p.setTextSize(Ui.dp(12)); String hn = warn.length() > 0 ? warn : hint(); p.setColor(warn.length() > 0 ? 0xFFFF8060 : Ui.led);
            if (p.measureText(hn) > w - Ui.dp(16)) { int cut = hn.lastIndexOf(' ', Math.max(1, (int) (hn.length() * (w - Ui.dp(16)) / p.measureText(hn)))); if (cut < 1) cut = hn.length() / 2; c.drawText(hn.substring(0, cut), Ui.dp(8), Ui.dp(31), p); c.drawText(hn.substring(cut + 1), Ui.dp(8), Ui.dp(45), p); }
            else c.drawText(hn, Ui.dp(8), Ui.dp(33), p);
            // bar: how close the next picture is; green zone = it will be taken as soon as the phone is still
            float pr = Math.min(1.2f, progress()), bw = w * 0.56f, x0 = (w - bw) / 2, y0 = h - Ui.dp(30);
            p.setColor(0xA0000000); c.drawRect(x0 - Ui.dp(6), y0 - Ui.dp(20), x0 + bw + Ui.dp(6), y0 + Ui.dp(16), p);
            p.setColor(0xFF505050); c.drawRect(x0, y0, x0 + bw, y0 + Ui.dp(8), p); p.setColor(pr >= 1 ? 0xFF40D060 : Ui.led); c.drawRect(x0, y0, x0 + bw * Math.min(1, pr), y0 + Ui.dp(8), p);
            p.setColor(0xFFFFFFFF); p.setTextSize(Ui.dp(11)); p.setTextAlign(Paint.Align.CENTER);
            String st = files.isEmpty() ? "" : pending ? Ui.s("saving…", "salvo…") : scheme == MANUAL && !auto ? Ui.s("manual", "manuale") : fixed() ? (scheme == TURNHAND ? (pr <= 0 ? "" : Ui.s("still…", "fermo…")) : Ui.s("next picture", "prossima foto")) : pr >= 1 ? (speed > 7 ? Ui.s("hold still…", "fermo un attimo…") : auto ? Ui.s("now", "ora") : Ui.s("press SHOOT", "premi SCATTA")) : Ui.s("next picture", "prossima foto") + " " + (int) (100 * Math.min(1, pr)) + " %";
            c.drawText(st, w / 2f, y0 - Ui.dp(6), p);
            // coverage diagram, bottom left
            float R = Ui.dp(40), cx = Ui.dp(12) + R, cy = h - Ui.dp(64) - R; p.setColor(0xA0000000); c.drawCircle(cx, cy, R + Ui.dp(8), p);
            if (fixed()) { p.setColor(0xFFFFFFFF); p.setTextAlign(Paint.Align.CENTER); p.setTextSize(Ui.dp(22)); c.drawText(String.valueOf(files.size()), cx, cy + Ui.dp(8), p); p.setTextSize(Ui.dp(10)); c.drawText(Ui.s("30-40 / turn", "30-40 / giro"), cx, cy + Ui.dp(24), p); }
            else if (scheme == FACADE) {
                int cur = ring(); p.setTextAlign(Paint.Align.CENTER); p.setTextSize(Ui.dp(11));
                for (int r = 0; r < 3; r++) { float yy = cy + (1 - r) * Ui.dp(22); p.setColor(r == cur ? Ui.led : rowCount[r] > 0 ? 0xFF40D060 : 0xFF707070); c.drawRect(cx - R * 0.8f, yy - Ui.dp(8), cx + R * 0.8f, yy + Ui.dp(8), p); p.setColor(0xFF000000); c.drawText(Ui.s("row ", "fila ") + (r + 1) + ": " + rowCount[r], cx, yy + Ui.dp(4), p); }
            } else {
                int rings = scheme == SPIRAL ? 3 : 1, cur = ring(); p.setStyle(Paint.Style.STROKE);
                for (int r = 0; r < rings; r++) { float rr = R - r * Ui.dp(11); rc.set(cx - rr, cy - rr, cx + rr, cy + rr); p.setStrokeWidth(Ui.dp(r == cur ? 8 : 5));
                    for (int s = 0; s < 36; s++) { if (scheme == ARC && s >= 9 && s < 27) continue; p.setColor(cover[r][s] ? 0xFF40D060 : 0xFF707070); c.drawArc(rc, -90 + s * 10 + 1, 8, false, p); } }
                p.setStyle(Paint.Style.FILL);
                if (!Float.isNaN(az0) && curR != null) { double a = az - az0; float rr = R - cur * Ui.dp(11); p.setColor(0xFFFFFFFF); c.drawCircle(cx + (float) (rr * Math.sin(a)), cy - (float) (rr * Math.cos(a)), Ui.dp(4), p); }
                p.setColor(0xFFFFFFFF); p.setTextAlign(Paint.Align.CENTER); p.setTextSize(Ui.dp(13)); c.drawText(String.valueOf(files.size()), cx, cy + Ui.dp(5), p);
            }
        }
    }
}
