package app.ultrazoom.sr;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Locale;

/**
 * Finds out, by trying, whether this phone gives a third-party app real exposures longer than it declares.
 * A reference picture at the longest declared time, then a 2 s exposure asked for in seven different ways; for each one the
 * test measures what actually happened: how long the shot took, what time the camera reports, and how bright the picture is.
 * A way counts as working only if the shot really lasted about 2 s AND the picture is clearly brighter than the reference.
 * The first working way is stored (pref "lxVariant") and used by the main camera for the shutter times marked with *.
 */
public class LongExpTestActivity extends Activity implements TextureView.SurfaceTextureListener {
    private static final long T = 2000000000L;
    private static final String[] NAME = {"reference, longest declared time", "STILL request, YUV picture", "STILL request, JPEG picture", "MANUAL request, YUV picture", "MANUAL request, JPEG picture", "STILL request, YUV, all automatic control off", "preview stream itself at 2 s", "STILL request, YUV, preview left running", "STILL request, YUV, frame duration left to the camera"};
    /** Order of the tests: the one that crashed the camera on a Galaxy A33 (MANUAL + JPEG) goes last, so that it cannot stop the others. */
    private static final int[] ORDER = {0, 1, 2, 3, 5, 6, 7, 8, 4};
    private int reopens, active = -1; private boolean headerDone;   // active: position of the test in flight, -1 between tests
    private final Handler ui = new Handler(Looper.getMainLooper());
    private HandlerThread camT; private Handler camH;
    private TextureView tv; private TextView log; private Ui.LedButton go;
    private CameraDevice dev; private CameraCaptureSession sess; private ImageReader yuv, jpg; private Surface pvSurface;
    private String camId; private Size pv, ys, js; private Range<Long> exp; private Range<Integer> iso; private boolean running;
    private int step; private long t0, elapsed; private volatile long resExp, resDur; private volatile double bright; private volatile int frames; private double refBright; private int winner;
    private final StringBuilder rep = new StringBuilder();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        getWindow().setStatusBarColor(Ui.bg); getWindow().setNavigationBarColor(Ui.bg); getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        camId = getIntent().getStringExtra("id");
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(Ui.bg);
        tv = new TextureView(this); tv.setSurfaceTextureListener(this); root.addView(tv, new LinearLayout.LayoutParams(Ui.dp(120), Ui.dp(160)));
        log = new TextView(this); log.setTextColor(Ui.text); log.setTextSize(13); log.setPadding(Ui.dp(12), Ui.dp(8), Ui.dp(12), Ui.dp(8)); log.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(this); sv.addView(log); root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout row = new LinearLayout(this);
        go = mk(Ui.s("START THE TEST", "AVVIA LA PROVA"), new Runnable() { public void run() { start(); } }); go.on = true;
        row.addView(mk(Ui.s("CLOSE", "CHIUDI"), new Runnable() { public void run() { finish(); } }), new LinearLayout.LayoutParams(0, Ui.dp(54), 1)); row.addView(go, new LinearLayout.LayoutParams(0, Ui.dp(54), 2));
        root.addView(row, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);
        String old = Ui.prefs(this).getString("lxReport", "");
        log.setText(Ui.s("LONG EXPOSURE TEST\n\nPut the phone down, pointing at something evenly lit and not too bright (a wall indoors), and press START. It takes about half a minute; do not move the phone.\n\n", "PROVA POSE LUNGHE\n\nAppoggia il telefono, puntato su qualcosa illuminato in modo uniforme e non troppo forte (una parete in casa), e premi AVVIA. Dura circa mezzo minuto; non muovere il telefono.\n\n") + (old.length() > 0 ? Ui.s("LAST RESULT\n", "ULTIMO RISULTATO\n") + old : ""));
    }

    private Ui.LedButton mk(String cap, final Runnable a) { Ui.LedButton b = new Ui.LedButton(this, cap, ""); b.showLed = false; b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { a.run(); } }); return b; }

    private void say(final String s) { rep.append(s).append('\n'); ui.post(new Runnable() { public void run() { log.setText(rep.toString()); } }); }

    private static String ex(long ns) { if (ns <= 0) return "?"; double s = ns / 1e9; return s >= 0.4 ? String.format(Locale.US, "%.2f s", s) : "1/" + Math.round(1 / s) + " s"; }

    private void start() {
        if (running || camH == null) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { log.setText(Ui.s("Camera permission missing", "Manca il permesso per la fotocamera")); return; }
        running = true; rep.setLength(0); winner = 0; step = 0; reopens = 0; headerDone = false;
        camH.post(new Runnable() { public void run() { open(); } });
    }

    private void open() {
        try {
            CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
            if (camId == null) for (String id : cm.getCameraIdList()) { Integer f = cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING); if (f != null && f == CameraCharacteristics.LENS_FACING_BACK) { camId = id; break; } }
            CameraCharacteristics ch = cm.getCameraCharacteristics(camId); StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            exp = ch.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE); iso = ch.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
            if (!headerDone) say(android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL + ", Android " + android.os.Build.VERSION.RELEASE + ", camera id " + camId);
            if (exp == null || iso == null || map == null) { fin(Ui.s("This camera gives no manual control at all.", "Questa fotocamera non d\u00E0 alcun controllo manuale.")); return; }
            if (!headerDone) say(Ui.s("declared: ", "dichiarato: ") + ex(exp.getLower()) + " - " + ex(exp.getUpper()) + ", ISO " + iso.getLower() + " - " + iso.getUpper());
            // other camera ids the system answers for, besides the listed ones (some phones keep fuller cameras there)
            StringBuilder hid = new StringBuilder(); java.util.List<String> listed = Arrays.asList(cm.getCameraIdList());
            for (int k = 0; k <= 130; k++) { String id = String.valueOf(k); if (listed.contains(id)) continue; try { CameraCharacteristics c2 = cm.getCameraCharacteristics(id); Range<Long> e2 = c2.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE); Integer f2 = c2.get(CameraCharacteristics.LENS_FACING); hid.append(" id ").append(id).append(f2 != null && f2 == CameraCharacteristics.LENS_FACING_FRONT ? " front" : " back").append(" max ").append(e2 == null ? "?" : ex(e2.getUpper())).append(';'); } catch (Throwable t) { /* no such camera */ } }
            if (!headerDone) say(Ui.s("unlisted cameras:", "fotocamere non elencate:") + (hid.length() == 0 ? Ui.s(" none", " nessuna") : hid.toString()));
            headerDone = true;
            ys = pick(map.getOutputSizes(ImageFormat.YUV_420_888)); js = pick(map.getOutputSizes(ImageFormat.JPEG)); pv = pick(map.getOutputSizes(SurfaceTexture.class));
            yuv = ImageReader.newInstance(ys.getWidth(), ys.getHeight(), ImageFormat.YUV_420_888, 3); jpg = ImageReader.newInstance(js.getWidth(), js.getHeight(), ImageFormat.JPEG, 2);
            ImageReader.OnImageAvailableListener l = new ImageReader.OnImageAvailableListener() { public void onImageAvailable(ImageReader r) { image(r); } };
            yuv.setOnImageAvailableListener(l, camH); jpg.setOnImageAvailableListener(l, camH);
            cm.openCamera(camId, new CameraDevice.StateCallback() {
                public void onOpened(CameraDevice d) { dev = d; session(); }
                public void onDisconnected(CameraDevice d) { d.close(); dev = null; }
                public void onError(CameraDevice d, int e) {
                    // a way of asking that the camera cannot take: note it, restart the camera and go on with the next one
                    try { d.close(); } catch (Throwable t) { /* closing */ } dev = null; sess = null;
                    if (!running) return;
                    if (active >= 0) { int k = ORDER[active]; say(k + ". " + NAME[k] + ": " + Ui.s("the camera stopped with error ", "la fotocamera si \u00E8 fermata con errore ") + e + "  ->  no"); step = active + 1; active = -1; }
                    else say(Ui.s("(camera restarted after error ", "(fotocamera riavviata dopo l'errore ") + e + ")");
                    if (++reopens > 4) { verdict(); return; }
                    close(); camH.postDelayed(new Runnable() { public void run() { if (running) open(); } }, 1500);
                }
            }, camH);
        } catch (Throwable t) { fin("open: " + t); }
    }

    /** A small 4:3 size (about 1280 wide): the test only needs brightness. */
    private static Size pick(Size[] all) { Size best = null; for (Size z : all) { if (Math.abs(z.getWidth() / (double) z.getHeight() - 4.0 / 3) > 0.02) continue; if (best == null || Math.abs(z.getWidth() - 1280) < Math.abs(best.getWidth() - 1280)) best = z; } return best != null ? best : all[0]; }

    private void session() {
        try {
            SurfaceTexture st = tv.getSurfaceTexture(); st.setDefaultBufferSize(pv.getWidth(), pv.getHeight()); pvSurface = new Surface(st);
            dev.createCaptureSession(Arrays.asList(pvSurface, yuv.getSurface(), jpg.getSurface()), new CameraCaptureSession.StateCallback() {
                public void onConfigured(CameraCaptureSession s) { sess = s; preview(); camH.postDelayed(new Runnable() { public void run() { next(); } }, 1500); }
                public void onConfigureFailed(CameraCaptureSession s) { fin("session not configured"); }
            }, camH);
        } catch (Throwable t) { fin("session: " + t); }
    }

    private void preview() { try { CaptureRequest.Builder b = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW); b.addTarget(pvSurface); sess.setRepeatingRequest(b.build(), null, camH); } catch (Throwable t) { /* the test goes on */ } }

    private void manual(CaptureRequest.Builder b, long t) {
        b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF); b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, t); b.set(CaptureRequest.SENSOR_SENSITIVITY, iso.getLower()); b.set(CaptureRequest.SENSOR_FRAME_DURATION, Math.max(t, 33333333L));
        b.set(CaptureRequest.CONTROL_AWB_LOCK, true);
    }

    private final CameraCaptureSession.CaptureCallback cb = new CameraCaptureSession.CaptureCallback() {
        @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest rq, TotalCaptureResult r) { Long e = r.get(CaptureResult.SENSOR_EXPOSURE_TIME), d = r.get(CaptureResult.SENSOR_FRAME_DURATION); resExp = e == null ? 0 : e; resDur = d == null ? 0 : d; }
        @Override public void onCaptureFailed(CameraCaptureSession s, CaptureRequest rq, CaptureFailure f) { resExp = -1; }
    };

    /** Run test number `step` (0 = reference). */
    private void next() {
        if (!running || dev == null || sess == null) return;
        if (step >= ORDER.length) { verdict(); return; }
        final int pos = step, k = ORDER[pos]; active = pos; resExp = 0; resDur = 0; bright = -1; frames = 0; elapsed = 0;
        try {
            long t = k == 0 ? exp.getUpper() : T; boolean jpeg = k == 2 || k == 4; int tpl = k == 3 || k == 4 ? CameraDevice.TEMPLATE_MANUAL : k == 6 ? CameraDevice.TEMPLATE_PREVIEW : CameraDevice.TEMPLATE_STILL_CAPTURE;
            CaptureRequest.Builder b = dev.createCaptureRequest(tpl); b.addTarget(jpeg ? jpg.getSurface() : yuv.getSurface()); manual(b, t);
            if (k == 8) b.set(CaptureRequest.SENSOR_FRAME_DURATION, 33333333L);
            if (k == 5) b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_OFF);
            if (k == 6) { b.addTarget(pvSurface); t0 = SystemClock.elapsedRealtime(); sess.setRepeatingRequest(b.build(), cb, camH); }
            else { if (k != 7) try { sess.stopRepeating(); } catch (Throwable e) { /* go on */ } if (k != 7) Thread.sleep(250); t0 = SystemClock.elapsedRealtime(); sess.capture(b.build(), cb, camH); }
        } catch (Throwable t) { say(k + ". " + NAME[k] + ": " + Ui.s("not allowed (", "non ammesso (") + t.getClass().getSimpleName() + ")"); step++; active = -1; preview(); camH.postDelayed(new Runnable() { public void run() { next(); } }, 600); return; }
        camH.postDelayed(new Runnable() { public void run() { if (running && step == pos) done(pos, true); } }, k == 6 ? 14000 : 9000);   // no picture in time
    }

    private void image(ImageReader r) {
        Image im = null;
        try {
            im = r.acquireLatestImage(); if (im == null) return; double m;
            if (im.getFormat() == ImageFormat.JPEG) { ByteBuffer bb = im.getPlanes()[0].getBuffer(); byte[] d = new byte[bb.remaining()]; bb.get(d); BitmapFactory.Options o = new BitmapFactory.Options(); o.inSampleSize = 8; Bitmap bm = BitmapFactory.decodeByteArray(d, 0, d.length, o); long s = 0; int n = 0; for (int y = 0; y < bm.getHeight(); y += 2) for (int x = 0; x < bm.getWidth(); x += 2) { s += (bm.getPixel(x, y) >> 8) & 255; n++; } bm.recycle(); m = s / (double) Math.max(1, n); }
            else { Image.Plane p = im.getPlanes()[0]; ByteBuffer bb = p.getBuffer(); int rs = p.getRowStride(), w = im.getWidth(), h = im.getHeight(); long s = 0; int n = 0; for (int y = 0; y < h; y += 8) for (int x = 0; x < w; x += 8) { s += bb.get(y * rs + x) & 255; n++; } m = s / (double) Math.max(1, n); }
            final int pos = step; if (pos >= ORDER.length) return; final int k = ORDER[pos]; frames++;
            if (k == 6) { if (frames < 3) { if (frames == 2) t0 = SystemClock.elapsedRealtime(); return; } }   // stream: time between the 2nd and the 3rd frame
            bright = m; elapsed = SystemClock.elapsedRealtime() - t0;
            camH.postDelayed(new Runnable() { public void run() { if (running && step == pos) done(pos, false); } }, 300);   // let the metadata arrive
        } catch (Throwable t) { /* next frame */ } finally { if (im != null) im.close(); }
    }

    private void done(int pos, boolean timeout) {
        if (step != pos || dev == null) return; final int k = ORDER[pos]; step++; active = -1;
        if (k == 0) { refBright = bright; say("0. " + NAME[0] + " (" + ex(exp.getUpper()) + ", ISO " + iso.getLower() + "): " + (timeout ? Ui.s("no picture", "nessuna immagine") : Ui.s("brightness ", "luminosit\u00E0 ") + String.format(Locale.US, "%.0f / 255", bright)));
            if (timeout || refBright < 0) { fin(Ui.s("The reference shot failed: the test cannot go on.", "Lo scatto di riferimento non \u00E8 riuscito: la prova non pu\u00F2 continuare.")); return; }
            if (refBright > 150) say(Ui.s("   (scene too bright for a sure answer: better repeat it on a darker subject)", "   (scena troppo luminosa per una risposta sicura: meglio ripetere su un soggetto pi\u00F9 scuro)")); }
        else {
            boolean longEnough = elapsed >= 1500, brighter = bright > Math.max(refBright * 1.6, refBright + 12) || (bright > 235 && refBright < 200), ok = !timeout && longEnough && brighter;
            say(k + ". " + NAME[k] + ": " + (timeout ? Ui.s("no picture", "nessuna immagine") : Ui.s("camera says ", "la fotocamera dice ") + (resExp < 0 ? Ui.s("failed", "fallito") : ex(resExp)) + Ui.s(", took ", ", durata ") + String.format(Locale.US, "%.2f s", elapsed / 1000.0) + Ui.s(", brightness ", ", luminosit\u00E0 ") + String.format(Locale.US, "%.0f", bright)) + "  ->  " + (ok ? Ui.s("REAL LONG EXPOSURE", "POSA LUNGA VERA") : Ui.s("no", "no")));
            if (ok && winner == 0) winner = k;
        }
        preview(); camH.postDelayed(new Runnable() { public void run() { next(); } }, 900);
    }

    private void verdict() {
        if (!running) return;
        say("");
        if (winner == 0) say(Ui.s("RESULT: this phone does not give apps exposures longer than it declares, in none of the ways tried. Long exposures stay composite (several frames added up).", "RISULTATO: questo telefono non concede alle app pose pi\u00F9 lunghe di quelle dichiarate, in nessuno dei modi provati. Le pose lunghe restano composte (pi\u00F9 scatti sommati)."));
        else if (winner == 1 || winner == 3 || winner == 5 || winner == 7 || winner == 8) say(Ui.s("RESULT: way " + winner + " gives real long exposures. From now on the shutter times marked * are real single exposures (reopen the camera).", "RISULTATO: il modo " + winner + " d\u00E0 pose lunghe vere. Da ora i tempi segnati con * sono vere pose singole (riapri la fotocamera)."));
        else say(Ui.s("RESULT: way " + winner + " gives real long exposures, but the main camera cannot use that way yet: send this screen to the developer.", "RISULTATO: il modo " + winner + " d\u00E0 pose lunghe vere, ma la fotocamera principale non sa ancora usarlo: manda questa schermata allo sviluppatore."));
        Ui.prefs(this).edit().putInt("lxVariant", winner).putString("lxReport", rep.toString()).apply();
        fin(null);
    }

    private void fin(String msg) { if (msg != null) say(msg); running = false; close(); }

    private void close() {
        try { if (sess != null) sess.close(); } catch (Throwable t) { /* closing */ } sess = null;
        try { if (dev != null) dev.close(); } catch (Throwable t) { /* closing */ } dev = null;
        try { if (yuv != null) yuv.close(); } catch (Throwable t) { /* closing */ } yuv = null;
        try { if (jpg != null) jpg.close(); } catch (Throwable t) { /* closing */ } jpg = null;
    }

    @Override protected void onResume() { super.onResume(); camT = new HandlerThread("lx-test"); camT.start(); camH = new Handler(camT.getLooper()); }
    @Override protected void onPause() { super.onPause(); running = false; final HandlerThread t = camT; if (camH != null) camH.post(new Runnable() { public void run() { close(); t.quitSafely(); } }); camH = null; camT = null; }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) { }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture s) { }
}
