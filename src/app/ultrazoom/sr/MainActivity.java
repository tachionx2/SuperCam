package app.ultrazoom.sr;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.OrientationEventListener;
import android.view.ScaleGestureDetector;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Locale;

import app.ultrazoom.sr.core.Session;
import app.ultrazoom.sr.core.Stacker;

public class MainActivity extends Activity implements Cam.Cb, TextureView.SurfaceTextureListener {
    static final String VERSION = "1.19.0";
    private static final int T_SHUTTER = 0, T_ISO = 1, T_EV = 2, T_WB = 3, T_FOCUS = 4, T_FRAMES = 5, T_INTERVAL = 6, T_SCALE = 7, T_KEEP = 8, T_TIMER = 9, T_BRACKET = 10, T_DEPTH = 11, T_SIZE = 12, T_AUDIO = 13, T_NEAR = 14, T_FAR = 15, T_MBAND = 16, T_MALPHA = 17, T_MTYPE = 18, T_PTYPE = 19, T_BASE = 20, T_CHAN = 21;
    private static final int MOTION = 10;
    static final float[] M_LOW = {0.15f, 0.8f, 2f, 0.05f, 5f}, M_HIGH = {0.6f, 2.5f, 7f, 0.3f, 12f};
    static final int[] M_ALPHA = {5, 10, 20, 30, 50, 75, 100, 150, 200};
    private static final float[] BASES = {2, 4, 6.5f, 10, 20, 50, 100};
    private static final String[] MODES = {"PHOTO", "SR", "ASTRO", "LUCKY", "VIDEO", "HDR", "STACK", "AUDIO", "PANO", "STEREO", "MOTION"};
    private static final int[] ORDER = {Cam.PHOTO, Cam.SR, Cam.HDR, Cam.ASTRO, Cam.LUCKY, Cam.STACK, Cam.PANO, Cam.STEREO, MOTION, Cam.VIDEO, Cam.AUDIO};
    private static final String[] BRACKETS = {"3\u00D7 \u00B11EV", "3\u00D7 \u00B12EV", "5\u00D7 \u00B11EV", "5\u00D7 \u00B12EV"};
    private static final int[] FR_STACK = {6, 8, 10, 15, 20, 30, 45, 60, 80, 100}, DEPTHS = {5, 10, 20, 40, 70, 100}, SIZES = {0, 10, 20, 50, 100, 200};
    // 1/32000 s ... 60 s; includes the times that sit on whole pulses of lamp light (1/100, 1/50, 1/25, 1/10 for 50 Hz; 1/120, 1/60, 1/30, 1/15 for 60 Hz)
    private static final long[] SHUTTERS = {31250L, 62500L, 125000L, 250000L, 500000L, 1000000L, 2000000L, 4000000L, 8000000L, 8333333L, 10000000L, 16666667L, 20000000L, 33333333L, 40000000L, 66666667L, 100000000L,
            125000000L, 200000000L, 250000000L, 500000000L, 1000000000L, 2000000000L, 3000000000L, 4000000000L, 5000000000L, 6000000000L, 8000000000L, 10000000000L, 13000000000L, 15000000000L, 20000000000L, 25000000000L, 30000000000L, 60000000000L};
    private static final int[] ISOS = {25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800, 16000, 20000, 25600, 32000, 40000, 51200, 64000, 80000, 102400};
    private static final int[] FR_SR = {4, 6, 8, 10, 15, 20, 30}, FR_ASTRO = {1, 3, 5, 10, 15, 20, 30, 50, 100, 0}, FR_LUCKY = {30, 60, 100, 150, 200, 300, 500};
    private static final int[] INTERVALS = {0, 1, 2, 5, 10, 20, 30, 60}, KEEPS = {5, 10, 20, 30, 50, 75, 100}, TIMERS = {0, 2, 5, 10};
    private static final float[] SCALES = {0, 1, 1.5f, 2, 3, 4};
    private static final String[] WB_NAMES = {"AUTO", "SUN", "CLOUD", "SHADE", "TUNG", "FLUO"};
    private static final int FOCUS_STEPS = 60;

    private Cam cam; private SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextureView tv; private Ui.Overlay ov; private FrameLayout box; private android.widget.ImageView frz;
    private Ui.Shutter shutter; private Ui.Dial dial; private Ui.LedButton autoBtn, lensBtn, rawBtn, gridBtn, peakBtn, histBtn;
    private ImageView thumb; private LinearLayout tabRow, zoomRow, modeRow;
    private final Ui.LedButton[] tabs = new Ui.LedButton[22];
    private int mode = Cam.SR, camIndex = 0, tab = T_SHUTTER, deviceDeg = 0;
    private int frSr = 3, frAstro = 3, frLucky = 2, intervalIdx = 0, scaleIdx = 0, keepIdx = 3, timerIdx = 0, focusIdx = 0;
    private boolean peaking, ready, processing, hasPerm, counting, videoAudio = true;
    private int bracketIdx = 1, depthIdx = 2, sizeIdx = 0, frStack = 2, nearIdx = FOCUS_STEPS, farIdx = FOCUS_STEPS / 2;
    private boolean rangeAuto = true;
    private int mBand = 1, mAlpha = 3, mType = 0, pType = 0, baseIdx = 2;
    private int chanIdx;   // colour channel / channel difference shown live and applied to the saved picture (0 = normal colour; not remembered between launches)
    private Bitmap cGrab, cOut; private int[] cPx; private boolean cOn;
    private static final int CH_SPECTRO = app.ultrazoom.sr.core.Channels.NAMES.length;   // extra entry of the CHANNEL dial: live false-colour map of the spectroscopy index
    private app.ultrazoom.sr.core.Spectro.Fn spExpr; private app.ultrazoom.sr.core.Chemo.Model spModel; private app.ultrazoom.sr.core.Spectro.Cal spCal; private String spName = ""; private boolean spEm, spFix; private float spLo, spHi, spA = Float.NaN, spB = Float.NaN;
    private long spHold, spNext; private float[] spVal; private final double[] spV = new double[app.ultrazoom.sr.core.Spectro.NV], spSt = new double[64]; private long spSaid;
    // orientation sensor + guided capture (panorama / stereo)
    private android.hardware.SensorManager sm; private float[] curR; private long lastGuide;
    private float[][] targets; private int tIdx, stereoStage; private boolean panoOn, snapPending;
    private final ArrayList<float[]> poses = new ArrayList<float[]>();
    private app.ultrazoom.sr.core.Evm evm; private Bitmap mGrab, mOut; private int[] mPx; private long mLast, mInfo;
    private final android.hardware.SensorEventListener sensorL = new android.hardware.SensorEventListener() {
        public void onSensorChanged(android.hardware.SensorEvent e) { float[] r = new float[9]; android.hardware.SensorManager.getRotationMatrixFromVector(r, e.values); curR = r; guide(); }
        public void onAccuracyChanged(android.hardware.Sensor s, int a) { }
    };
    private android.media.MediaRecorder arec; private File afile; private long astart;
    private long metaExp; private int metaIso; private float metaFocus = -1;
    private long[] shutterVals = SHUTTERS; private int[] isoVals = ISOS;
    private Bitmap grab, peakBmp; private int[] gpx, ppx; private final int[] histo = new int[32];
    private OrientationEventListener orient; private ScaleGestureDetector pinch;
    private float downX, downY; private boolean moved; private long focusBoxUntil;
    private float[] zoomChips = {1};
    private Dialog settingsDialog;
    private long msgHold;   // keep result / error messages on screen instead of replacing them with the zoom read-out

    // ------------------------------------------------------------------ lifecycle
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        prefs = Ui.prefs(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Ui.bg); getWindow().setNavigationBarColor(Ui.bg);
        if (!Ui.dark) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        mode = prefs.getInt("mode", Cam.SR); peaking = prefs.getBoolean("peak", false);
        frSr = prefs.getInt("frSr", 3); frAstro = prefs.getInt("frAstro", 3); frLucky = prefs.getInt("frLucky", 2);
        intervalIdx = prefs.getInt("interval", 0); scaleIdx = prefs.getInt("scale", 0); keepIdx = prefs.getInt("keep", 3); timerIdx = prefs.getInt("timer", 0);
        bracketIdx = prefs.getInt("bracket", 1); depthIdx = prefs.getInt("depth", 2); sizeIdx = prefs.getInt("size3d", 0); frStack = prefs.getInt("frStack", 2); videoAudio = prefs.getBoolean("videoAudio", true);
        if (mode < 0 || mode >= MODES.length) mode = Cam.SR;
        mBand = prefs.getInt("mBand", 1); mAlpha = prefs.getInt("mAlpha", 3); mType = prefs.getInt("mType", 0); pType = prefs.getInt("pType", 0); baseIdx = prefs.getInt("baseIdx", 2);
        sm = (android.hardware.SensorManager) getSystemService(SENSOR_SERVICE);
        cam = new Cam(this, this);
        cam.rawWanted = prefs.getBoolean("raw", false);
        buildUi();
        orient = new OrientationEventListener(this) {
            @Override public void onOrientationChanged(int o) { if (o != ORIENTATION_UNKNOWN) deviceDeg = ((o + 45) / 90 * 90) % 360; }
        };
        hasPerm = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        if (!hasPerm) requestPermissions(new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO}, 1);
    }

    @Override public void onRequestPermissionsResult(int rc, String[] p, int[] r) {
        hasPerm = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        if (rc == 2) return;
        if (hasPerm) openCamera(); else ov.msg = Ui.s("Camera permission is required", "Serve il permesso fotocamera");
        ov.invalidate();
    }

    @Override protected void onResume() {
        super.onResume();
        orient.enable(); loadSpectro();
        if (sm != null) { android.hardware.Sensor rs = sm.getDefaultSensor(android.hardware.Sensor.TYPE_GAME_ROTATION_VECTOR); if (rs == null) rs = sm.getDefaultSensor(android.hardware.Sensor.TYPE_ROTATION_VECTOR); if (rs != null) sm.registerListener(sensorL, rs, android.hardware.SensorManager.SENSOR_DELAY_GAME); }
        ui.postDelayed(motionLoop, 400); ui.postDelayed(chanLoop, 500);
        if (hasPerm && tv.isAvailable()) openCamera();
        ui.postDelayed(analysis, 300);
        File t = new File(getCacheDir(), "last.tif");
        if (thumb.getDrawable() == null && t.exists()) loadThumb(t);
    }

    @Override protected void onPause() {
        super.onPause();
        orient.disable(); ui.removeCallbacks(analysis); ui.removeCallbacks(motionLoop); ui.removeCallbacks(chanLoop);
        if (sm != null) sm.unregisterListener(sensorL);
        if (arec != null) stopAudio(false);
        ready = false; cam.close();
        save();
    }

    @Override protected void onDestroy() { super.onDestroy(); cam.release(); }

    private void save() {
        prefs.edit().putInt("mode", mode).putBoolean("peak", peaking).putBoolean("raw", cam.rawWanted).putInt("frSr", frSr).putInt("frAstro", frAstro)
                .putInt("frLucky", frLucky).putInt("interval", intervalIdx).putInt("scale", scaleIdx).putInt("keep", keepIdx).putInt("timer", timerIdx)
                .putInt("bracket", bracketIdx).putInt("depth", depthIdx).putInt("size3d", sizeIdx).putInt("frStack", frStack).putBoolean("videoAudio", videoAudio)
                .putInt("mBand", mBand).putInt("mAlpha", mAlpha).putInt("mType", mType).putInt("pType", pType).putInt("baseIdx", baseIdx).apply();
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { if (hasPerm) openCamera(); }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) { cam.fixBuffer(); }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { ready = false; cam.close(); return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture s) { }

    private void openCamera() {
        { boolean fm = prefs.getBoolean("forceManual", false), xl = prefs.getBoolean("extendLong", true); if (fm != Cam.forceManual || xl != Cam.extendLong) { Cam.forceManual = fm; Cam.extendLong = xl; cam.infos.clear(); }
            Cam.lxVariant = prefs.getInt("lxVariant", 0);
            Cam.mainsHz = prefs.getBoolean("mains60", false) ? 60 : 50; Cam.antiFlicker = prefs.getBoolean("antiFlicker", true); }
        if (cam.infos.isEmpty()) cam.scan();
        if (cam.infos.isEmpty()) { ov.msg = Ui.s("No usable camera found", "Nessuna fotocamera utilizzabile"); ov.invalidate(); return; }
        if (!tv.isAvailable()) return;
        camIndex = Math.max(0, Math.min(cam.infos.size() - 1, camIndex));
        Cam.Info i = cam.infos.get(camIndex);
        ready = false;
        cam.audio = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        cam.rawFrames = prefs.getBoolean("rawFrames", false);
        // device-specific value lists
        ArrayList<Long> sv = new ArrayList<Long>();
        if (i.manual) { long hi = Math.max(i.exp.getUpper(), i.expHi); for (long v : SHUTTERS) if (v >= i.exp.getLower() && v <= hi) sv.add(v); if (sv.isEmpty() || sv.get(sv.size() - 1) < hi * 0.8) sv.add(hi);
            if (sv.get(0) > i.exp.getLower() * 1.3) sv.add(0, i.exp.getLower()); }   // always down to the fastest time this camera allows
        shutterVals = new long[sv.size()]; for (int k = 0; k < sv.size(); k++) shutterVals[k] = sv.get(k);
        ArrayList<Integer> iv = new ArrayList<Integer>();
        if (i.manual) { for (int v : ISOS) if (v >= i.iso.getLower() && v <= i.iso.getUpper()) iv.add(v); if (iv.isEmpty()) iv.add(i.iso.getLower()); if (iv.get(iv.size() - 1) < i.iso.getUpper() * 0.9) iv.add(i.iso.getUpper()); }   // always up to the highest sensitivity this camera allows
        isoVals = new int[iv.size()]; for (int k = 0; k < iv.size(); k++) isoVals[k] = iv.get(k);
        cam.zoom = Math.max(i.zoomMin, cam.zoom);
        if (i.minFocus <= 0 || !i.manual) { if (cam.afMode == 2) cam.afMode = 0; }
        if (!i.manual) { cam.expAuto = true; cam.isoAuto = true; }
        layoutPreview(i);
        buildZoomRow(i);
        ov.live = null; ov.marks = null; if (evm != null) evm.reset();
        cam.open(i, tv.getSurfaceTexture(), mode == MOTION ? Cam.VIDEO : mode);
        lensBtn.set(i.label, false);
        rawBtn.enabledLook = i.raw; rawBtn.set("RAW", cam.rawWanted && i.raw);
        refresh();
    }

    // ------------------------------------------------------------------ UI
    private interface Act { void run(); }

    private Ui.LedButton btn(String cap, String val, final Act a) {
        Ui.LedButton b = new Ui.LedButton(this, cap, val);
        b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { a.run(); } });
        return b;
    }

    private static LinearLayout.LayoutParams lp(int w, int h, float wt) { return new LinearLayout.LayoutParams(w, h, wt); }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(Ui.bg); root.setFitsSystemWindows(true);
        // top toggles
        LinearLayout top = new LinearLayout(this);
        rawBtn = btn("RAW", "", new Act() { public void run() {
            if (busy()) return;
            String why = null;
            if (cam.info != null && !cam.info.raw) why = Ui.s("RAW is not offered by this phone for this camera (try another lens with the LENS button)", "RAW non disponibile: il telefono non lo offre per questa fotocamera (prova un'altra ottica col pulsante OTTICA)");
            else if (mode != Cam.PHOTO && mode != Cam.SR && mode != Cam.ASTRO) why = Ui.s("RAW is used only in PHOTO, SR and ASTRO", "Il RAW si usa solo nei modi FOTO, SR e ASTRO");
            if (why != null) { ov.msg = why; msgHold = System.currentTimeMillis() + 6000; ov.invalidate(); return; }
            cam.rawWanted = !cam.rawWanted; openCamera();
            ov.msg = cam.rawWanted ? Ui.s("RAW on: frames taken from the raw sensor data", "RAW attivo: scatti presi dai dati grezzi del sensore") : Ui.s("RAW off", "RAW spento"); msgHold = System.currentTimeMillis() + 4000; ov.invalidate();
        } });
        gridBtn = btn("GRID", "", new Act() { public void run() { ov.grid = !ov.grid; prefs.edit().putBoolean("grid", ov.grid).apply(); refresh(); } });
        peakBtn = btn("PEAK", "", new Act() { public void run() { peaking = !peaking; if (!peaking) { ov.peak = null; ov.invalidate(); } refresh(); } });
        histBtn = btn("HIST", "", new Act() { public void run() { ov.hist = !ov.hist; prefs.edit().putBoolean("hist", ov.hist).apply(); refresh(); } });
        Ui.LedButton lab = btn("LAB", "", new Act() { public void run() { openLab(); } });
        Ui.LedButton spec = btn("SPEC", "", new Act() { public void run() { openSpectro(); } }); spec.showLed = false;
        Ui.LedButton set = btn("SET", "", new Act() { public void run() { settings(); } });
        Ui.LedButton d3 = btn("3D", "", new Act() { public void run() { if (busy()) return; startActivity(new Intent(MainActivity.this, Scan3DActivity.class)); } }); d3.showLed = false;
        lab.showLed = false; set.showLed = false;
        for (View v : new View[]{rawBtn, gridBtn, peakBtn, histBtn, spec, d3, lab, set}) top.addView(v, lp(0, Ui.dp(38), 1));
        root.addView(top, lp(-1, -2, 0));
        // preview
        box = new FrameLayout(this); box.setBackgroundColor(0xFF000000);
        tv = new TextureView(this); tv.setSurfaceTextureListener(this);
        ov = new Ui.Overlay(this); ov.grid = prefs.getBoolean("grid", true); ov.hist = prefs.getBoolean("hist", false);
        box.addView(tv, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        frz = new android.widget.ImageView(this); frz.setScaleType(android.widget.ImageView.ScaleType.FIT_XY); frz.setVisibility(View.GONE);
        box.addView(frz, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        box.addView(ov, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        root.addView(box, lp(-1, 0, 1));
        pinch = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) { setZoom(cam.zoom * d.getScaleFactor()); moved = true; return true; }
        });
        box.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent e) {
                pinch.onTouchEvent(e);
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { downX = e.getX(); downY = e.getY(); moved = false; }
                else if (e.getPointerCount() > 1) moved = true;
                else if (e.getActionMasked() == MotionEvent.ACTION_UP && !moved && Math.hypot(e.getX() - downX, e.getY() - downY) < Ui.dp(12)) tapFocus(e.getX(), e.getY());
                return true;
            }
        });
        // zoom chips
        zoomRow = new LinearLayout(this);
        root.addView(zoomRow, lp(-1, Ui.dp(32), 0));
        // parameter tabs
        tabRow = new LinearLayout(this);
        String[] caps = {Ui.s("SHUTTER", "TEMPO"), "ISO", "EV", "WB", Ui.s("FOCUS", "FUOCO"), Ui.s("FRAMES", "SCATTI"), Ui.s("INTERVAL", "PAUSA"), Ui.s("SUPER RES.", "SUPER RIS."), Ui.s("KEEP", "MIGLIORI"), "TIMER", "BRACKET", Ui.s("DEPTH", "PROFONDIT\u00C0"), Ui.s("3D WIDTH", "LARGH. 3D"), "AUDIO", Ui.s("NEAR LIMIT", "LIMITE VICINO"), Ui.s("FAR LIMIT", "LIMITE LONT."),
                Ui.s("FREQ. BAND", "BANDA FREQ."), Ui.s("GAIN \u03B1", "GUADAGNO \u03B1"), Ui.s("AMPLIFY", "AMPLIFICA"), "PANORAMA", Ui.s("EYE DISTANCE", "DIST. OCCHI"), Ui.s("CHANNEL", "CANALE")};
        for (int k = 0; k < tabs.length; k++) {
            final int id = k;
            tabs[k] = btn(caps[k], "-", new Act() { public void run() { tab = id; bindDial(); refresh(); if ((id == T_SHUTTER || id == T_ISO) && cam.info != null && !cam.info.manual) noManual(); } });
            tabRow.addView(tabs[k], lp(Ui.dp(88), Ui.dp(48), 0));
        }
        HorizontalScrollView hs = new HorizontalScrollView(this); hs.setHorizontalScrollBarEnabled(false); hs.addView(tabRow);
        root.addView(hs, lp(-1, -2, 0));
        // dial
        LinearLayout dr = new LinearLayout(this);
        autoBtn = btn("AUTO", "", new Act() { public void run() { toggleAuto(); } });
        dial = new Ui.Dial(this);
        dial.listener = new Ui.Dial.Listener() { public void onPick(int idx, boolean user) { if (user) pick(idx); } };
        dr.addView(autoBtn, lp(Ui.dp(62), Ui.dp(50), 0)); dr.addView(dial, lp(0, Ui.dp(50), 1));
        root.addView(dr, lp(-1, -2, 0));
        // modes
        modeRow = new LinearLayout(this);
        for (int k = 0; k < ORDER.length; k++) {
            final int id = ORDER[k];
            String name = id == Cam.PHOTO ? Ui.s("PHOTO", "FOTO") : id == Cam.STACK ? "MACRO 3D" : id == Cam.STEREO ? "STEREO 3D" : id == MOTION ? Ui.s("MOTION+", "MOTO+") : MODES[id];
            modeRow.addView(btn(name, "", new Act() { public void run() { if (busy()) return; mode = id; openCamera(); } }), lp(Ui.dp(id == Cam.STACK || id == Cam.STEREO ? 84 : 64), Ui.dp(36), 0));
        }
        HorizontalScrollView ms = new HorizontalScrollView(this); ms.setHorizontalScrollBarEnabled(false); ms.addView(modeRow);
        root.addView(ms, lp(-1, -2, 0));
        // bottom
        LinearLayout bot = new LinearLayout(this); bot.setGravity(Gravity.CENTER_VERTICAL);
        thumb = new ImageView(this); thumb.setScaleType(ImageView.ScaleType.CENTER_CROP); thumb.setBackgroundColor(Ui.panel);
        thumb.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { openLab(); } });
        FrameLayout tl = new FrameLayout(this); tl.addView(thumb, new FrameLayout.LayoutParams(Ui.dp(54), Ui.dp(54), Gravity.CENTER));
        shutter = new Ui.Shutter(this);
        shutter.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { onShutter(); } });
        lensBtn = btn(Ui.s("LENS", "OTTICA"), "-", new Act() { public void run() { if (busy() || cam.infos.size() < 2) return; camIndex = (camIndex + 1) % cam.infos.size(); cam.zoom = 1; cam.afMode = cam.afMode == 2 ? 0 : cam.afMode; openCamera(); } });
        FrameLayout ll = new FrameLayout(this); ll.addView(lensBtn, new FrameLayout.LayoutParams(Ui.dp(78), Ui.dp(48), Gravity.CENTER));
        bot.addView(tl, lp(0, Ui.dp(84), 1)); bot.addView(shutter, lp(Ui.dp(84), Ui.dp(84), 0)); bot.addView(ll, lp(0, Ui.dp(84), 1));
        root.addView(bot, lp(-1, -2, 0));
        setContentView(root);
        box.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if ((r - l != or - ol || b - t != ob - ot) && cam.info != null) ui.post(new Runnable() { public void run() { layoutPreview(cam.info); } });
            }
        });
    }

    private void layoutPreview(Cam.Info i) {
        Size pv = (mode == Cam.VIDEO || mode == MOTION) && i.videoPreview != null ? i.videoPreview : i.preview;
        int bw = box.getWidth(), bh = box.getHeight();
        if (bw == 0 || bh == 0) return;
        float a = Math.min(pv.getWidth(), pv.getHeight()) / (float) Math.max(pv.getWidth(), pv.getHeight()); // portrait w/h
        int w = Math.min(bw, Math.round(bh * a)), h = Math.round(w / a);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h, Gravity.CENTER);
        tv.setLayoutParams(p); frz.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.CENTER)); ov.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
    }

    private void buildZoomRow(Cam.Info i) {
        zoomRow.removeAllViews();
        ArrayList<Float> z = new ArrayList<Float>();
        if (i.zoomMin < 0.95f) z.add(i.zoomMin);
        for (float v : new float[]{1, 2, 5, 10, 20, 50, 100}) z.add(v);
        zoomChips = new float[z.size()];
        for (int k = 0; k < z.size(); k++) {
            final float v = z.get(k); zoomChips[k] = v;
            String s = v < 1 ? String.format(Locale.US, ".%d", Math.round(v * 10)) : String.valueOf(Math.round(v));
            Ui.LedButton b = btn(s + "x", "", new Act() { public void run() { setZoom(v); } });
            b.showLed = false;
            zoomRow.addView(b, lp(0, -1, 1));
        }
    }

    /** While frames are taken the camera leaves the preview zoom for the lens' native one: hold the last preview picture on screen meanwhile. */
    private void freeze() {
        try {
            if (cam.info == null || Math.abs(cam.captureZoom() - cam.halZoom(cam.zoom)) < 0.01f || tv.getWidth() < 4) return;
            Bitmap b = tv.getBitmap(Math.max(2, tv.getWidth() / 2), Math.max(2, tv.getHeight() / 2));
            if (b == null) return;
            frz.setImageBitmap(b); frz.setScaleX(tv.getScaleX()); frz.setScaleY(tv.getScaleY()); frz.setVisibility(View.VISIBLE);
            ui.removeCallbacks(unfrz);
        } catch (Throwable t) { frz.setVisibility(View.GONE); }
    }

    private final Runnable unfrz = new Runnable() { public void run() { frz.setVisibility(View.GONE); frz.setImageDrawable(null); } };

    private void unfreeze(int delayMs) { ui.removeCallbacks(unfrz); if (frz.getVisibility() == View.VISIBLE) ui.postDelayed(unfrz, delayMs); }

    private boolean busy() { return processing || cam.isBusy() || cam.recording || counting || arec != null; }

    private void setZoom(float z) {
        if (cam.info == null) return;
        z = Math.max(cam.info.zoomMin, Math.min(100f, z));
        cam.zoom = z;
        ui.removeCallbacks(zoomApply); ui.postDelayed(zoomApply, 30);
        applyViewZoom(); refresh();
    }

    private final Runnable zoomApply = new Runnable() { public void run() { cam.update(); ui.postDelayed(new Runnable() { public void run() { applyViewZoom(); } }, 120); } };

    private long frameStart;
    private final Runnable ticker = new Runnable() { public void run() {
        if (!cam.isBusy() || mode != Cam.ASTRO) return;
        long ex = cam.effExp();
        if (ex >= 1000000000L) {
            String m = ov.msg; int cut = m.indexOf("  \u23F1"); if (cut >= 0) m = m.substring(0, cut);
            ov.msg = m + String.format(Locale.US, "  \u23F1 %ds", (System.currentTimeMillis() - frameStart) / 1000); ov.invalidate();
        }
        ui.postDelayed(this, 500);
    } };

    private void applyViewZoom() {
        if (cam.info == null) return;
        float s = Math.max(1f, cam.zoom / cam.shownZoom());
        tv.setScaleX(s); tv.setScaleY(s); ov.extraZoom = s;
        float f = cam.roiFraction();
        ov.roi = mode == Cam.LUCKY && f < 0.99f ? new RectF(0.5f - f / 2, 0.5f - f / 2, 0.5f + f / 2, 0.5f + f / 2) : null;
        ov.invalidate();
    }

    private void tapFocus(float x, float y) {
        if (!ready || cam.info == null || cam.info.minFocus <= 0 || mode == Cam.VIDEO && cam.recording) return;
        float s = tv.getScaleX(), tw = tv.getWidth(), th = tv.getHeight();
        float u = ((x - box.getWidth() / 2f) / s + tw / 2f) / tw, v = ((y - box.getHeight() / 2f) / s + th / 2f) / th;
        if (u < 0 || u > 1 || v < 0 || v > 1) return;
        float bu = ((x - box.getWidth() / 2f) + tw / 2f) / tw, bv = ((y - box.getHeight() / 2f) + th / 2f) / th;
        ov.focusBox = new RectF(bu - 0.07f, bv - 0.07f * tw / th, bu + 0.07f, bv + 0.07f * tw / th); ov.focusOk = false;
        focusBoxUntil = System.currentTimeMillis() + 4000;
        if (cam.info.front) u = 1 - u;
        float xs, ys;
        switch (cam.info.sensorOrient) {
            case 270: xs = 1 - v; ys = u; break;
            case 0: xs = u; ys = v; break;
            case 180: xs = 1 - u; ys = 1 - v; break;
            default: xs = v; ys = 1 - u;
        }
        cam.focusAt(xs, ys);
        refresh();
    }

    // ------------------------------------------------------------------ parameters
    static String fmtExp(long ns) {
        if (ns <= 0) return "-";
        double s = ns / 1e9;
        if (s >= 0.4) return (s >= 10 ? String.valueOf(Math.round(s)) : String.format(Locale.US, s == Math.rint(s) ? "%.0f" : "%.1f", s)) + "s";
        return "1/" + Math.round(1.0 / s);
    }

    private float focusDioptAt(int idx) { float t = idx / (float) FOCUS_STEPS; return cam.info.minFocus * t * t; }

    private static String fmtFocus(float d) {
        if (d < 0) return "-";
        if (d < 0.02f) return "\u221E";
        float m = 1f / d;
        return m >= 1 ? String.format(Locale.US, m >= 10 ? "%.0fm" : "%.1fm", m) : Math.round(m * 100) + "cm";
    }

    private int[] framesList() { return mode == Cam.ASTRO ? FR_ASTRO : mode == Cam.LUCKY ? FR_LUCKY : mode == Cam.STACK ? FR_STACK : FR_SR; }
    private int framesIdx() { return mode == Cam.ASTRO ? frAstro : mode == Cam.LUCKY ? frLucky : mode == Cam.STACK ? frStack : frSr; }
    private static int nearest(long[] a, long v) { int b = 0; for (int i = 1; i < a.length; i++) if (Math.abs(Math.log((double) a[i] / v)) < Math.abs(Math.log((double) a[b] / v))) b = i; return b; }
    private static int nearest(int[] a, int v) { int b = 0; for (int i = 1; i < a.length; i++) if (Math.abs(a[i] - v) < Math.abs(a[b] - v)) b = i; return b; }

    private boolean tabVisible(int t) {
        Cam.Info i = cam.info;
        if (i == null) return t <= T_FOCUS;
        switch (t) {
            case T_SHUTTER: case T_ISO: return true;   // always shown: if this lens has no manual control, tapping them says so and what to do
            case T_EV: return i.aeComp != null && i.aeComp.getUpper() > i.aeComp.getLower();
            case T_FOCUS: return i.minFocus > 0;
            case T_FRAMES: return mode == Cam.SR || mode == Cam.ASTRO || mode == Cam.LUCKY || mode == Cam.STACK;
            case T_BRACKET: return mode == Cam.HDR;
            case T_DEPTH: case T_SIZE: case T_NEAR: case T_FAR: return mode == Cam.STACK;
            case T_AUDIO: return mode == Cam.VIDEO || mode == MOTION;
            case T_MBAND: case T_MALPHA: case T_MTYPE: return mode == MOTION;
            case T_PTYPE: return mode == Cam.PANO;
            case T_BASE: return mode == Cam.STEREO;
            case T_CHAN: return chanMode();
            case T_INTERVAL: return mode == Cam.ASTRO;
            case T_SCALE: return mode == Cam.SR || mode == Cam.ASTRO || mode == Cam.LUCKY;
            case T_KEEP: return mode == Cam.LUCKY;
            case T_TIMER: return mode != Cam.VIDEO && mode != Cam.AUDIO && mode != MOTION && mode != Cam.PANO && mode != Cam.STEREO;
            default: return true;
        }
    }

    private void bindDial() {
        Cam.Info i = cam.info;
        if (i == null) return;
        if (!tabVisible(tab)) tab = T_WB;
        String[] l; int idx = 0;
        switch (tab) {
            case T_SHUTTER: if (shutterVals.length == 0) { l = new String[]{"AUTO"}; break; } l = new String[shutterVals.length]; for (int k = 0; k < l.length; k++) l[k] = fmtExp(shutterVals[k]) + (!Cam.lxReal() && cam.info != null && cam.info.exp != null && shutterVals[k] > cam.info.exp.getUpper() * 1.05 ? "*" : "");   // * = composite: several frames added up
                idx = nearest(shutterVals, cam.expAuto ? Math.max(1, metaExp) : cam.expNs); break;
            case T_ISO: if (isoVals.length == 0) { l = new String[]{"AUTO"}; break; } l = new String[isoVals.length]; for (int k = 0; k < l.length; k++) l[k] = String.valueOf(isoVals[k]);
                idx = nearest(isoVals, cam.isoAuto ? metaIso : cam.iso); break;
            case T_EV: { int lo = i.aeComp.getLower(), hi = i.aeComp.getUpper(); l = new String[hi - lo + 1];
                for (int k = 0; k < l.length; k++) l[k] = String.format(Locale.US, "%+.1f", (lo + k) * i.aeStep); idx = cam.ev - lo; break; }
            case T_WB: { l = new String[6 + 33]; System.arraycopy(WB_NAMES, 0, l, 0, 6); for (int k = 0; k < 33; k++) l[6 + k] = (2000 + 250 * k) + "K";
                idx = cam.wbMode < 6 ? cam.wbMode : 6 + (cam.kelvin - 2000) / 250; break; }
            case T_FOCUS: l = new String[FOCUS_STEPS + 1]; for (int k = 0; k <= FOCUS_STEPS; k++) l[k] = fmtFocus(focusDioptAt(k)); idx = focusIdx; break;
            case T_FRAMES: { int[] f = framesList(); l = new String[f.length]; for (int k = 0; k < l.length; k++) l[k] = f[k] == 0 ? "BULB" : String.valueOf(f[k]); idx = Math.min(l.length - 1, framesIdx()); break; }
            case T_INTERVAL: l = new String[INTERVALS.length]; for (int k = 0; k < l.length; k++) l[k] = INTERVALS[k] + "s"; idx = intervalIdx; break;
            case T_SCALE: l = new String[SCALES.length]; for (int k = 0; k < l.length; k++) l[k] = SCALES[k] == 0 ? "AUTO" : SCALES[k] == 1 ? "OFF" : (SCALES[k] == Math.rint(SCALES[k]) ? String.valueOf((int) SCALES[k]) : String.valueOf(SCALES[k])) + "x"; idx = scaleIdx; break;
            case T_KEEP: l = new String[KEEPS.length]; for (int k = 0; k < l.length; k++) l[k] = KEEPS[k] + "%"; idx = keepIdx; break;
            case T_BRACKET: l = BRACKETS; idx = bracketIdx; break;
            case T_DEPTH: l = new String[DEPTHS.length]; for (int k = 0; k < l.length; k++) l[k] = DEPTHS[k] + "%"; idx = depthIdx; break;
            case T_SIZE: l = new String[SIZES.length]; for (int k = 0; k < l.length; k++) l[k] = SIZES[k] == 0 ? "AUTO" : SIZES[k] + "mm"; idx = sizeIdx; break;
            case T_AUDIO: l = new String[]{"OFF", "ON"}; idx = videoAudio ? 1 : 0; break;
            case T_MBAND: l = new String[]{Ui.s("BREATH", "RESPIRO"), Ui.s("PULSE", "BATTITO"), Ui.s("VIBRATION", "VIBRAZ."), Ui.s("SLOW", "LENTO"), Ui.s("FAST", "RAPIDO")}; idx = mBand; break;
            case T_MALPHA: l = new String[M_ALPHA.length]; for (int k = 0; k < l.length; k++) l[k] = "\u00D7" + M_ALPHA[k]; idx = mAlpha; break;
            case T_MTYPE: l = new String[]{Ui.s("MOTION", "MOTO"), Ui.s("COLOUR", "COLORE")}; idx = mType; break;
            case T_PTYPE: l = new String[]{Ui.s("HORIZ.", "ORIZZ."), Ui.s("VERTICAL", "VERTICALE"), "360\u00B0"}; idx = pType; break;
            case T_CHAN: { String[] nm = app.ultrazoom.sr.core.Channels.NAMES; l = new String[nm.length + 1]; System.arraycopy(nm, 0, l, 0, nm.length); l[nm.length] = Ui.s("SPECTRO", "SPETTRO"); idx = chanIdx; break; }
            case T_BASE: l = new String[BASES.length]; for (int k = 0; k < l.length; k++) l[k] = (BASES[k] == Math.rint(BASES[k]) ? String.valueOf((int) BASES[k]) : String.valueOf(BASES[k])) + "cm"; idx = baseIdx; break;
            case T_NEAR: case T_FAR: l = new String[FOCUS_STEPS + 1]; for (int k = 0; k <= FOCUS_STEPS; k++) l[k] = fmtFocus(focusDioptAt(k)); idx = tab == T_NEAR ? nearIdx : farIdx; break;
            default: l = new String[TIMERS.length]; for (int k = 0; k < l.length; k++) l[k] = TIMERS[k] == 0 ? "OFF" : TIMERS[k] + "s"; idx = timerIdx;
        }
        dial.setItems(l, idx);
    }

    /** The shutter time chosen by hand is longer than this camera gives to apps: it is made of several frames added up. */
    private boolean composite() { return !Cam.lxReal() && cam.info != null && cam.info.manual && cam.info.exp != null && !cam.expAuto && cam.expNs > cam.info.exp.getUpper() * 1.05; }

    /** Frames for a composite long exposure in PHOTO: as many as fill the time, at most 32 (memory and waiting time). */
    private int compositeFrames() { return (int) Math.max(2, Math.min(32, Math.ceil(cam.expNs / (double) cam.info.exp.getUpper()))); }

    private void enterSemiAuto() { // keep the metered exposure when one of shutter / ISO goes manual
        long e = Math.max(1, cam.lastExp); int s = Math.max(1, cam.lastIso);
        if (cam.expAuto && !cam.isoAuto) cam.softExp = Math.max(1000L, (long) (e * (double) s / Math.max(1, cam.iso)));
        if (cam.isoAuto && !cam.expAuto) cam.softIso = (int) Math.max(25, Math.min(12800, s * (double) e / Math.max(1, cam.expNs)));
    }

    private void pick(int idx) {
        Cam.Info i = cam.info;
        if (i == null) return;
        switch (tab) {
            case T_SHUTTER: if (shutterVals.length == 0) return; if (cam.expAuto && cam.isoAuto) { cam.iso = metaIso > 0 ? isoVals[nearest(isoVals, metaIso)] : cam.iso; }
                cam.expNs = shutterVals[idx]; cam.expAuto = false; enterSemiAuto();
                if (composite()) { ov.msg = Ui.s("* Composite long exposure: this phone gives apps at most ", "* Posa lunga composta: questo telefono concede alle app al massimo ") + fmtExp(cam.info.exp.getUpper()) + Ui.s(" per frame. PHOTO adds up ", " per scatto. FOTO somma ") + compositeFrames() + Ui.s(" frames (tripod!). ASTRO adds up as many as you set in SHOTS.", " scatti (treppiede!). ASTRO ne somma quanti ne imposti in SCATTI."); msgHold = System.currentTimeMillis() + 10000; }
                else if (cam.flickerSafe(cam.expNs) != cam.expNs || cam.expNs < 1000000000L / (2L * Cam.mainsHz)) { ov.msg = Ui.s("Under lamps this time gives bands or flicker: the light pulses " + 2 * Cam.mainsHz + " times a second. Free of it: ", "Con luce artificiale questo tempo d\u00E0 bande o sfarfallio: la luce pulsa " + 2 * Cam.mainsHz + " volte al secondo. Ne sono esenti: ") + (Cam.mainsHz == 50 ? "1/100, 1/50, 1/25, 1/10" : "1/120, 1/60, 1/30, 1/15") + Ui.s(" and longer. In daylight every time is fine.", " e pi\u00F9 lunghi. Alla luce del sole ogni tempo va bene."); msgHold = System.currentTimeMillis() + 9000; }
                break;
            case T_ISO: if (isoVals.length == 0) return; cam.iso = isoVals[idx]; cam.isoAuto = false; enterSemiAuto(); break;
            case T_EV: cam.ev = i.aeComp.getLower() + idx; break;
            case T_WB: if (idx < 6) cam.wbMode = idx; else { cam.wbMode = 6; cam.kelvin = 2000 + 250 * (idx - 6); } break;
            case T_FOCUS: focusIdx = idx; cam.focusDiopt = focusDioptAt(idx); cam.afMode = 2; ov.focusBox = null; break;
            case T_FRAMES: if (mode == Cam.ASTRO) frAstro = idx; else if (mode == Cam.LUCKY) frLucky = idx; else if (mode == Cam.STACK) frStack = idx; else frSr = idx; break;
            case T_BRACKET: bracketIdx = idx; break;
            case T_DEPTH: depthIdx = idx; break;
            case T_SIZE: sizeIdx = idx; break;
            case T_AUDIO: videoAudio = idx == 1; break;
            case T_MBAND: mBand = idx; if (evm != null) evm.reset(); break;
            case T_MALPHA: mAlpha = idx; break;
            case T_MTYPE: mType = idx; if (evm != null) evm.reset(); break;
            case T_PTYPE: pType = idx; break;
            case T_BASE: baseIdx = idx; break;
            case T_CHAN: chanIdx = idx; if (idx == CH_SPECTRO) { loadSpectro(); spA = spB = Float.NaN; } break;
            case T_NEAR: case T_FAR: // the lens follows the dial, so the limit can be judged on the live image (use PEAK)
                if (tab == T_NEAR) nearIdx = idx; else farIdx = idx;
                rangeAuto = false; focusIdx = idx; cam.focusDiopt = focusDioptAt(idx); cam.afMode = 2; cam.update(); break;
            case T_INTERVAL: intervalIdx = idx; break;
            case T_SCALE: scaleIdx = idx; break;
            case T_KEEP: keepIdx = idx; break;
            default: timerIdx = idx;
        }
        if (tab <= T_FOCUS) cam.update();
        refresh();
    }

    private void toggleAuto() {
        switch (tab) {
            case T_SHUTTER: cam.expAuto = !cam.expAuto; if (!cam.expAuto) cam.expNs = shutterVals.length > 0 ? shutterVals[nearest(shutterVals, Math.max(1, metaExp))] : cam.expNs; enterSemiAuto(); break;
            case T_ISO: cam.isoAuto = !cam.isoAuto; if (!cam.isoAuto) cam.iso = isoVals.length > 0 ? isoVals[nearest(isoVals, metaIso)] : cam.iso; enterSemiAuto(); break;
            case T_WB: cam.wbMode = 0; break;
            case T_FOCUS: cam.afMode = 0; ov.focusBox = null; break;
            case T_EV: cam.ev = 0; break;
            case T_NEAR: case T_FAR: rangeAuto = !rangeAuto; break;
            default: return;
        }
        cam.update(); bindDial(); refresh();
    }

    private void refresh() {
        Cam.Info i = cam.info;
        boolean m = i != null && i.manual;
        tabs[T_SHUTTER].set(fmtExp(cam.expAuto || !m ? metaExp : cam.expNs), m && !cam.expAuto);
        tabs[T_ISO].set(String.valueOf(cam.isoAuto || !m ? metaIso : cam.iso), m && !cam.isoAuto);
        tabs[T_EV].set(i == null ? "0" : String.format(Locale.US, "%+.1f", cam.ev * i.aeStep), cam.ev != 0);
        tabs[T_WB].set(cam.wbMode < 6 ? WB_NAMES[cam.wbMode] : cam.kelvin + "K", cam.wbMode != 0);
        tabs[T_FOCUS].set(cam.afMode == 0 ? "AF-C" : cam.afMode == 1 ? "AF-S" : "MF " + fmtFocus(cam.focusDiopt), cam.afMode == 2);
        int[] f = framesList(); int fi = Math.min(f.length - 1, framesIdx());
        tabs[T_FRAMES].set(f[fi] == 0 ? "BULB" : String.valueOf(f[fi]), false);
        tabs[T_INTERVAL].set(INTERVALS[intervalIdx] + "s", intervalIdx > 0);
        tabs[T_SCALE].set(SCALES[scaleIdx] == 0 ? "AUTO" : SCALES[scaleIdx] == 1 ? "OFF" : (SCALES[scaleIdx] == Math.rint(SCALES[scaleIdx]) ? String.valueOf((int) SCALES[scaleIdx]) : String.valueOf(SCALES[scaleIdx])) + "x", scaleIdx > 0);
        tabs[T_KEEP].set(KEEPS[keepIdx] + "%", false);
        tabs[T_TIMER].set(TIMERS[timerIdx] == 0 ? "OFF" : TIMERS[timerIdx] + "s", timerIdx > 0);
        tabs[T_BRACKET].set(BRACKETS[bracketIdx], false); tabs[T_DEPTH].set(DEPTHS[depthIdx] + "%", false);
        if (cam.info != null && cam.info.minFocus > 0) { tabs[T_NEAR].set(rangeAuto ? "AUTO" : fmtFocus(focusDioptAt(nearIdx)), !rangeAuto); tabs[T_FAR].set(rangeAuto ? "AUTO" : fmtFocus(focusDioptAt(farIdx)), !rangeAuto); }
        tabs[T_DEPTH].setAlpha(rangeAuto ? 1f : 0.4f);
        tabs[T_MBAND].set(String.format(Locale.US, "%.2g-%.2gHz", M_LOW[mBand], M_HIGH[mBand]), false); tabs[T_MALPHA].set("\u00D7" + M_ALPHA[mAlpha], false); tabs[T_MTYPE].set(mType == 0 ? Ui.s("MOTION", "MOTO") : Ui.s("COLOUR", "COLORE"), false);
        tabs[T_CHAN].set(chanIdx == CH_SPECTRO ? Ui.s("SPECTRO", "SPETTRO") : app.ultrazoom.sr.core.Channels.NAMES[chanIdx], chanIdx > 0);
        tabs[T_PTYPE].set(pType == 0 ? Ui.s("HORIZ.", "ORIZZ.") : pType == 1 ? Ui.s("VERTICAL", "VERT.") : "360\u00B0", false); tabs[T_BASE].set(BASES[baseIdx] + "cm", false);
        tabs[T_SIZE].set(SIZES[sizeIdx] == 0 ? "AUTO" : SIZES[sizeIdx] + "mm", sizeIdx > 0); tabs[T_AUDIO].set(videoAudio ? "ON" : "OFF", videoAudio);
        for (int k = 0; k < tabs.length; k++) {
            tabs[k].setVisibility(tabVisible(k) ? View.VISIBLE : View.GONE);
            tabs[k].valueSize = k == tab ? 14 : 12; tabs[k].setAlpha(k == tab ? 1f : 0.75f);
        }
        boolean au = tab == T_SHUTTER ? cam.expAuto : tab == T_ISO ? cam.isoAuto : tab == T_WB ? cam.wbMode == 0 : tab == T_FOCUS ? cam.afMode == 0 : tab == T_NEAR || tab == T_FAR ? rangeAuto : tab == T_EV && cam.ev == 0;
        autoBtn.caption = tab == T_EV ? "0" : "AUTO"; autoBtn.set("", au);
        autoBtn.setAlpha(tab <= T_FOCUS || tab == T_NEAR || tab == T_FAR ? 1f : 0.25f);
        gridBtn.set("", ov.grid); peakBtn.set("", peaking); histBtn.set("", ov.hist);
        if (i != null) rawBtn.set("", cam.rawWanted && i.raw && (mode == Cam.PHOTO || mode == Cam.SR || mode == Cam.ASTRO));
        for (int k = 0; k < modeRow.getChildCount(); k++) ((Ui.LedButton) modeRow.getChildAt(k)).set("", ORDER[k] == mode);
        for (int k = 0; k < zoomRow.getChildCount() && k < zoomChips.length; k++) {
            Ui.LedButton b = (Ui.LedButton) zoomRow.getChildAt(k);
            boolean on = Math.abs(cam.zoom / zoomChips[k] - 1f) < 0.03f;
            b.on = on; b.invalidate();
        }
        if (!busy() && System.currentTimeMillis() > msgHold) {
            String zs = cam.zoom >= 10 ? String.valueOf(Math.round(cam.zoom)) : String.format(Locale.US, "%.1f", cam.zoom);
            String hint = "";
            if (i != null && cam.zoom > 1.01f) { float nat = cam.nativeBelow(cam.zoom); if (cam.zoom / nat > 1.05f) hint = String.format(Locale.US, "  (%s %.1fx + crop %.1fx)", Ui.s("lens", "ottica"), nat, cam.zoom / nat); }
            ov.msg = zs + "x" + hint;
            ov.invalidate();
        }
    }

    // ------------------------------------------------------------------ preview analysis: peaking, histogram, soft AE
    private final Runnable analysis = new Runnable() {
        public void run() {
            ui.postDelayed(this, 160);
            if (!ready || !tv.isAvailable()) return;
            if (ov.focusBox != null && System.currentTimeMillis() > focusBoxUntil) { ov.focusBox = null; ov.invalidate(); }
            boolean semi = cam.expAuto != cam.isoAuto;
            if (!(peaking || ov.hist || semi) || cam.isBusy()) return;
            int gw = 180, gh = Math.max(2, Math.round(gw * tv.getHeight() / (float) Math.max(1, tv.getWidth())));
            if (grab == null || grab.getHeight() != gh) { grab = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888); gpx = new int[gw * gh]; ppx = new int[gw * gh]; peakBmp = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888); }
            try { tv.getBitmap(grab); } catch (Throwable t) { return; }
            grab.getPixels(gpx, 0, gw, 0, 0, gw, gh);
            java.util.Arrays.fill(histo, 0);
            long sum = 0;
            for (int k = 0; k < gpx.length; k++) {
                int c = gpx[k], y = (((c >> 16) & 255) * 77 + ((c >> 8) & 255) * 150 + (c & 255) * 29) >> 8;
                gpx[k] = y; sum += y; histo[y >> 3]++;
            }
            float mean = sum / (float) gpx.length;
            if (ov.hist) ov.histo = histo;
            if (peaking) {
                long gs = 0;
                for (int y = 1; y < gh - 1; y++) for (int x = 1; x < gw - 1; x++) { int q = y * gw + x; int g = Math.abs(gpx[q + 1] - gpx[q - 1]) + Math.abs(gpx[q + gw] - gpx[q - gw]); ppx[q] = g; gs += g; }
                float thr = Math.max(28f, 3.2f * gs / (float) (gw * gh));
                for (int q = 0; q < ppx.length; q++) ppx[q] = ppx[q] > thr ? 0xE0FF2010 : 0;
                peakBmp.setPixels(ppx, 0, gw, 0, 0, gw, gh); ov.peak = peakBmp;
            }
            if (semi && cam.info != null && cam.info.manual) {
                float ratio = 112f / Math.max(4f, mean);
                if (Math.abs(Math.log(ratio)) > 0.12) {
                    float fct = (float) Math.max(0.6, Math.min(1.7, Math.pow(ratio, 1.2)));
                    if (cam.isoAuto) cam.softIso = Math.max(cam.info.iso.getLower(), Math.min(cam.info.iso.getUpper(), Math.round(cam.softIso * fct)));
                    else cam.softExp = Math.max(cam.info.exp.getLower(), Math.min(Math.min(cam.info.exp.getUpper(), 500000000L), (long) (cam.flickerSafe(cam.softExp) * fct)));   // from the time really in use (whole light pulses): no drifting, no hunting
                    cam.update();
                }
            }
            ov.invalidate();
        }
    };

    // ------------------------------------------------------------------ capture
    private int rotation() {
        Cam.Info i = cam.info; int d = i.front ? -deviceDeg : deviceDeg;
        return ((i.sensorOrient + d) % 360 + 360) % 360;
    }

    private void onShutter() {
        if (!ready || processing) return;
        if (mode == Cam.AUDIO) { toggleAudio(); return; }
        if (mode == Cam.STEREO && cam.isBusy() && stereoStage == 1) { stereoStage = 2; cam.snap(); return; }
        if (mode == Cam.VIDEO || mode == MOTION) { cam.audio = videoAudio && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED; cam.toggleVideo(rotation()); return; }
        if (counting) { counting = false; ov.big = ""; ov.invalidate(); shutter.set(0, 0); return; }
        if (cam.isBusy()) { cam.stopCapture(); return; }
        final int t = TIMERS[timerIdx];
        if (t == 0) { startCapture(); return; }
        counting = true; shutter.set(1, 0);
        final int[] left = {t};
        ui.post(new Runnable() { public void run() {
            if (!counting) return;
            if (left[0] <= 0) { counting = false; ov.big = ""; startCapture(); return; }
            ov.big = String.valueOf(left[0]--); ov.invalidate(); ui.postDelayed(this, 1000);
        } });
    }

    private void startCapture() {
        int[] f = framesList(); int n = mode == Cam.PHOTO ? 1 : f[Math.min(f.length - 1, framesIdx())];
        if (n == 0) n = 400;
        if (mode == Cam.PHOTO && composite()) n = compositeFrames();   // long exposure made of many frames added up
        float[] ev = null, sweep = null; Cam.Info ci = cam.info;
        if ((mode == Cam.HDR || mode == Cam.STACK) && (ci == null || !ci.manual || (mode == Cam.STACK && ci.minFocus <= 0))) {
            ov.msg = Ui.s("This lens has no manual control: mode not available", "Questa ottica non ha i comandi manuali: modo non disponibile"); ov.invalidate(); shutter.set(0, 0); return;
        }
        if (mode == Cam.HDR) {
            n = bracketIdx < 2 ? 3 : 5; float e = bracketIdx % 2 == 0 ? 1f : 2f; ev = new float[n];
            for (int k = 0; k < n; k++) ev[k] = (k - n / 2) * e;
        } else if (mode == Cam.STACK) {
            float mf = ci.minFocus, c = cam.afMode == 2 ? cam.focusDiopt : cam.lastFocus >= 0 ? cam.lastFocus : mf * 0.5f, half = DEPTHS[depthIdx] / 100f * mf * 0.5f;
            float near = Math.min(mf, c + half), far = near - 2 * half; if (far < 0) { far = 0; near = Math.min(mf, 2 * half); }
            if (!rangeAuto) { near = focusDioptAt(Math.max(nearIdx, farIdx)); far = focusDioptAt(Math.min(nearIdx, farIdx)); if (near - far < 1e-3f) near = Math.min(mf, far + 0.02f * mf); }
            sweep = new float[n]; for (int k = 0; k < n; k++) sweep[k] = near + (far - near) * k / (float) (n - 1);
        }
        File base = getExternalFilesDir(null); if (base == null) base = getFilesDir();
        File dir = new File(new File(base, "sessions"), Store.stamp(MODES[mode]));
        if (mode == Cam.PANO || mode == Cam.STEREO) {
            if (mode == Cam.PANO && (curR == null || ci == null || ci.fn <= 0 || ci.front || ci.sensorOrient != 90)) { ov.msg = Ui.s("Panorama needs the rear camera and the motion sensor", "Il panorama richiede la fotocamera posteriore e il sensore di movimento"); ov.invalidate(); shutter.set(0, 0); return; }
            poses.clear(); tIdx = 0; panoOn = false; snapPending = false; stereoStage = 0; targets = null;
            cam.manualNext = true;
            cam.startCapture(999, 0, dir, rotation(), MODES[mode], null, null);
            shutter.set(1, 0); ov.msg = Ui.s("Locking focus and exposure…", "Blocco fuoco ed esposizione…"); ov.progress = -1; ov.invalidate();
            return;
        }
        ov.focusBox = null; ov.peak = null;
        if (mode != Cam.ASTRO) freeze();
        cam.startCapture(n, mode == Cam.ASTRO ? INTERVALS[intervalIdx] * 1000L : 0, dir, rotation(), MODES[mode], ev, sweep);
        shutter.set(1, 0);
        ov.msg = mode == Cam.ASTRO || mode == Cam.STACK ? Ui.s("Do not touch the phone…", "Non toccare il telefono…") : Ui.s("Locking focus – hold steady…", "Blocco il fuoco – tieni fermo…"); ov.progress = 0; ov.invalidate();
        frameStart = System.currentTimeMillis(); ui.removeCallbacks(ticker); ui.postDelayed(ticker, 500);
        ui.postDelayed(new Runnable() { public void run() { applyViewZoom(); } }, 60);
    }

    @Override public void onReady() { ui.post(new Runnable() { public void run() { ready = true; if (!cam.isBusy()) unfreeze(0); applyViewZoom(); bindDial(); refresh(); } }); }

    @Override public void onError(final String msg) { ui.post(new Runnable() { public void run() { ov.msg = msg; ov.progress = -1; shutter.set(0, 0); ov.invalidate(); unfreeze(0); } }); }

    @Override public void onNote(final String msg) { ui.post(new Runnable() { public void run() { ov.msg = msg; ov.invalidate(); } }); }

    @Override public void onMeta(final long e, final int iso, final float fd, final int af) {
        ui.post(new Runnable() { public void run() {
            boolean ch = Math.abs(e - metaExp) > metaExp / 20 || iso != metaIso;
            metaExp = e; metaIso = iso; metaFocus = fd;
            boolean ok = af == 4 || af == 2;
            if (ov.focusBox != null && ok != ov.focusOk) { ov.focusOk = ok; ov.invalidate(); }
            if (ch && !busy()) refresh();
        } });
    }

    @Override public void onProgress(final int done, final int total) {
        ui.post(new Runnable() { public void run() {
            if (mode == Cam.PANO || mode == Cam.STEREO) { manualStep(done); return; }
            boolean bulb = total >= 400 && mode == Cam.ASTRO; frameStart = System.currentTimeMillis() + (mode == Cam.ASTRO ? INTERVALS[intervalIdx] * 1000L : 0);
            shutter.set(1, bulb ? 0.5f : done / (float) total);
            ov.progress = bulb ? 0 : done / (float) total;
            String ex = mode == Cam.ASTRO ? "  " + fmtExp(cam.effExp()) : "";
            ov.msg = (bulb ? done + " (BULB – " + Ui.s("tap to stop", "tocca per fermare") + ")" : done + "/" + total) + ex; ov.invalidate();
        } });
    }

    @Override public void onVideo(final boolean rec, final Uri saved) {
        ui.post(new Runnable() { public void run() {
            shutter.set(rec ? 3 : 0, 0);
            ov.msg = rec ? "\u25CF REC" : saved != null ? Ui.s("Video saved in Movies/UltraZoom", "Video salvato in Movies/UltraZoom") : ""; ov.invalidate();
            if (saved != null) prefs.edit().putString("lastVideo", saved.toString()).apply();
        } });
    }

    @Override public void onCaptured(final File dir, final String err) {
        ui.post(new Runnable() { public void run() {
            applyViewZoom(); ov.marks = null; panoOn = false; unfreeze(450);
            if (dir == null) { shutter.set(0, 0); ov.progress = -1; ov.msg = err == null ? "" : err; msgHold = System.currentTimeMillis() + 10000; ov.invalidate(); return; }
            process(dir);
        } });
    }

    private Stacker.Params paramsFor(int m) {
        Stacker.Params p = new Stacker.Params();
        float[] sh = {0f, 0.4f, 0.7f, 1.0f};
        float sharp = sh[prefs.getInt("sharp", 2)] * (prefs.getBoolean("rawFrames", false) ? 1f : 0.6f);   // ISP-sharpened frames need less deconvolution
        p.robust = prefs.getBoolean("robust", true);
        p.preSharpened = !prefs.getBoolean("rawFrames", false);
        if (m == Cam.PHOTO) { p.mode = Stacker.SR; p.scale = 1; p.sharpen = 0; p.robust = false; }
        else if (m == Cam.ASTRO) { p.mode = Stacker.ASTRO; p.scale = SCALES[scaleIdx]; p.sharpen = 0; p.sigmaClip = prefs.getBoolean("sigma", true); }
        else if (m == Cam.LUCKY) { p.mode = Stacker.LUCKY; p.scale = SCALES[scaleIdx]; p.keepPct = KEEPS[keepIdx]; p.sharpen = sharp; }
        else { p.mode = Stacker.SR; p.scale = SCALES[scaleIdx]; p.sharpen = sharp; }
        return p;
    }

    private void process(final File dir) {
        processing = true; shutter.set(2, 0);
        final int m = mode; final Stacker.Params p = paramsFor(m);
        // composite long exposure: brighten the merged frames to the light of the whole time asked for (what the raised ISO could not give)
        if (cam.compT > 0 && (m == Cam.PHOTO || m == Cam.SR || m == Cam.ASTRO || m == Cam.LUCKY)) { long te = cam.capExp > 0 ? cam.capExp : cam.info != null && cam.info.exp != null ? cam.info.exp.getUpper() : 0; if (te > 0) p.expGain = (float) Math.max(1.0, Math.min(4096.0, (cam.compT * (double) Math.max(1, cam.compIso0)) / (te * (double) Math.max(1, cam.compIso)))); } final int ch = chanMode() && chanIdx < CH_SPECTRO ? chanIdx : 0;
        final boolean tiffToo = prefs.getBoolean("tiff", false) || (m == Cam.ASTRO && prefs.getBoolean("tiffAstro", true));
        final boolean keep = prefs.getBoolean("keepSessions", false);
        final int q = new int[]{90, 95, 98}[prefs.getInt("jpegq", 1)];
        new Thread(new Runnable() { public void run() {
            String msg; File tif = new File(getCacheDir(), "last.tif");
            try {
                Session s = Session.load(dir);
                final long t0 = System.currentTimeMillis();
                if (m == Cam.PANO || m == Cam.STEREO) {
                    final Bitmap[] th = new Bitmap[1]; String sm2;
                    try { sm2 = m == Cam.PANO ? makePano(s, th) : makeStereo(s, th); } catch (OutOfMemoryError e) { sm2 = Ui.s("Out of memory", "Memoria insufficiente"); } catch (Throwable e) { sm2 = Ui.s("Processing failed: ", "Elaborazione fallita: ") + e.getMessage(); }
                    Store.deleteDir(dir);
                    final String fm2 = sm2;
                    ui.post(new Runnable() { public void run() { processing = false; shutter.set(0, 0); ov.progress = -1; ov.msg = fm2; msgHold = System.currentTimeMillis() + 20000; ov.invalidate(); if (th[0] != null) thumb.setImageBitmap(th[0]); } });
                    return;
                }
                final String name = Store.stamp("UZ_" + MODES[m]) + (ch > 0 && m != Cam.STACK ? "_" + app.ultrazoom.sr.core.Channels.TAGS[ch] : ""); String extra = "";
                Stacker.Progress prog = new Stacker.Progress() {
                    long last;
                    public void on(final String stage, final float f) {
                        long now = System.currentTimeMillis(); if (now - last < 120 && f < 1f) return; last = now;
                        ui.post(new Runnable() { public void run() {
                            float base = stage.equals("analyze") ? 0 : stage.equals("align") ? 0.1f : stage.equals("merge") ? 0.35f : 0.85f;
                            float span = stage.equals("analyze") ? 0.1f : stage.equals("align") ? 0.25f : stage.equals("merge") ? 0.5f : 0.15f;
                            shutter.set(2, base + span * f); ov.progress = base + span * f;
                            String st = stage.equals("analyze") ? Ui.s("Analysing frames", "Analisi fotogrammi") : stage.equals("align") ? Ui.s("Sub-pixel alignment", "Allineamento sub-pixel")
                                    : stage.equals("merge") ? (m == Cam.PHOTO ? Ui.s("Saving", "Salvataggio") : Ui.s("Merging", "Fusione")) : Ui.s("Deconvolution", "Deconvoluzione");
                            ov.msg = st + " " + Math.round(f * 100) + "%"; ov.invalidate();
                        } });
                    }
                    public boolean cancelled() { return false; }
                };
                Stacker.Result r;
                if (m == Cam.HDR) r = app.ultrazoom.sr.core.Hdr.run(s, tif, 1f, prog);
                else if (m == Cam.STACK) { app.ultrazoom.sr.core.FocusStack.Out o = app.ultrazoom.sr.core.FocusStack.run(s, tif, prog); r = o.res; if (r != null) extra = bundle(o, s, tif, name) + export3d(o, s, tif, name); }
                else {
                    r = Stacker.run(s, p, tif, prog);
                    if (m != Cam.PHOTO) extra = "\n" + String.format(Locale.US, Ui.s("%d of %d frames used, %.1f per pixel on average", "%d scatti su %d usati, in media %.1f per pixel"), r.used, r.total, r.support);
                }
                if (r == null) throw new java.io.IOException("cancelled");
                if (ch > 0 && m != Cam.STACK) { app.ultrazoom.sr.core.Channels.applyTiff(tif, ch); extra += "\n" + Ui.s("Channel: ", "Canale: ") + app.ultrazoom.sr.core.Channels.NAMES[ch]; }
                Store.saveJpeg(MainActivity.this, tif, name, q);
                if (tiffToo) Store.saveTiff(MainActivity.this, tif, name);
                msg = String.format(Locale.US, "%s  %dx%d  (%.1fx, %d %s, %.1fs)", Ui.s("Saved", "Salvata"), r.w, r.h, r.scale, r.used, Ui.s("frames", "scatti"), (System.currentTimeMillis() - t0) / 1000f)
                        + "\nPictures/UltraZoom/" + name + ".jpg" + extra;
                String diag = String.format(Locale.US, "%s: %s %dx%d \u00B7 %s %dx%d \u00B7 zoom %.1fx \u00B7 %s %dx%d \u00B7 %d/%d", MODES[m], Ui.s("sensor frame", "fotogramma sensore"), s.fullW, s.fullH,
                        Ui.s("area used", "area usata"), s.cropW, s.cropH, s.zoom, Ui.s("output", "uscita"), r.w, r.h, r.used, r.total)
                        + String.format(Locale.US, " \u00B7 %s %.1fx", Ui.s("camera enlargement", "ingrandimento fotocamera"), s.up);
                prefs.edit().putString("lastDiag", diag).apply(); msg += "\n" + diag;
                prefs.edit().putBoolean("lastWasStack", m == Cam.STACK).putBoolean("lastWas360", false).apply();
                try { Bitmap fb = Store.thumb(tif, 2400); if (fb != null) { saveView(fb, m == Cam.STACK ? "stack" : "tif"); fb.recycle(); } else prefs.edit().putString("lastKind", m == Cam.STACK ? "stack" : "tif").apply(); } catch (Throwable ignore) { /* viewer falls back to the TIFF */ }
                if (!keep) Store.deleteDir(dir);
            } catch (OutOfMemoryError e) { msg = Ui.s("Out of memory – try a lower SR scale", "Memoria insufficiente – riduci la scala SR"); }
            catch (Throwable e) { msg = Ui.s("Processing failed: ", "Elaborazione fallita: ") + e; }
            final String fm = msg; final File ft = tif;
            ui.post(new Runnable() { public void run() {
                processing = false; shutter.set(0, 0); ov.progress = -1; ov.msg = fm; msgHold = System.currentTimeMillis() + 20000; ov.invalidate();
                if (ft.exists()) loadThumb(ft);
            } });
        } }, "uz-process").start();
    }

    private void loadThumb(final File tif) {
        new Thread(new Runnable() { public void run() {
            final Bitmap b = Store.thumb(tif, 200);
            ui.post(new Runnable() { public void run() { if (b != null) thumb.setImageBitmap(b); } });
        } }).start();
    }

    /** Upright JPEG copy of the last result: what the thumbnail opens (directly, or as a fallback). */
    private void saveView(Bitmap b, String kind) {
        try {
            File f = new File(getFilesDir(), "lastView.jpg"); java.io.FileOutputStream os = new java.io.FileOutputStream(f);
            try { b.compress(Bitmap.CompressFormat.JPEG, 92, os); } finally { os.close(); }
            prefs.edit().putString("lastKind", kind).putString("lastImg", f.getAbsolutePath()).apply();
        } catch (Throwable t) { prefs.edit().putString("lastKind", kind).apply(); }
    }

    /** Spectroscopy screen on the last result (or empty, to open any picture or video there). */
    private void openSpectro() {
        if (busy()) return;
        Intent i = new Intent(this, SpectroActivity.class);
        File t = new File(getCacheDir(), "last.tif"); String kind = prefs.getString("lastKind", null), img = prefs.getString("lastImg", null);
        if (t.exists() && (kind == null || kind.equals("tif"))) i.putExtra("tif", t.getAbsolutePath());
        if (img != null && new File(img).exists()) i.putExtra("img", img);
        startActivity(i);
    }

    /** Quantity chosen on the spectroscopy screen, with its references: used by the live SPECTRO view. */
    private void loadSpectro() {
        try {
            spExpr = app.ultrazoom.sr.core.Spectro.compile(prefs.getString("spLiveFormula", "(G-R)/(G+R)")); spName = prefs.getString("spLiveName", "NGRDI"); spEm = prefs.getBoolean("spLiveEmission", false);
            spFix = prefs.getBoolean("spFixed", false); spLo = prefs.getFloat("spLiveLo", Float.NaN); spHi = prefs.getFloat("spLiveHi", Float.NaN);
            app.ultrazoom.sr.core.Spectro.Cal c = new app.ultrazoom.sr.core.Spectro.Cal(); c.norm = prefs.getBoolean("spNorm", false); c.white = three(prefs.getString("spWhite", "")); c.dark = three(prefs.getString("spDark", "")); spCal = c;
            spModel = null; String mf = prefs.getString("spLiveModel", "");
            if (mf.length() > 0 && new File(mf).exists()) { app.ultrazoom.sr.core.Chemo.Model m = app.ultrazoom.sr.core.Chemo.fromJson(SpectroActivity.readFile(new File(mf))); if (m.ready()) { spModel = m; spExpr = m; spEm = m.emission; c.norm = m.norm; spName = m.name; } }
        } catch (Throwable t) { spExpr = null; }
    }

    private static float[] three(String s) { try { String[] p = s.split(","); return p.length == 3 ? new float[]{Float.parseFloat(p[0]), Float.parseFloat(p[1]), Float.parseFloat(p[2])} : null; } catch (Throwable t) { return null; } }

    private void openLab() {
        if (busy()) return;
        String kind = prefs.getString("lastKind", null), img = prefs.getString("lastImg", null);
        if (kind != null) { // open the viewer that matches the LAST result, whatever mode is selected now
            String p360 = prefs.getString("last360", null), st = prefs.getString("lastStack", null);
            if (kind.equals("360") && p360 != null && new File(p360).exists()) { startActivity(new Intent(this, PanoActivity.class).putExtra("path", p360)); return; }
            if (kind.equals("stack") && st != null && new File(st, "meta.properties").exists()) { startActivity(new Intent(this, StackActivity.class).putExtra("dir", st)); return; }
            Intent li = new Intent(this, LabActivity.class);
            File lt = new File(getCacheDir(), "last.tif");
            if (kind.equals("tif") && lt.exists()) li.putExtra("tif", lt.getAbsolutePath());
            if (img != null && new File(img).exists()) li.putExtra("img", img);
            startActivity(li); return;
        }
        String l360 = prefs.getString("last360", null);
        if (l360 != null && new File(l360).exists() && (mode == Cam.PANO || prefs.getBoolean("lastWas360", false))) { startActivity(new Intent(this, PanoActivity.class).putExtra("path", l360)); return; }
        String ls = prefs.getString("lastStack", null);
        if (ls != null && new File(ls, "meta.properties").exists() && (mode == Cam.STACK || prefs.getBoolean("lastWasStack", false))) {
            startActivity(new Intent(this, StackActivity.class).putExtra("dir", ls)); return;
        }
        Intent i = new Intent(this, LabActivity.class);
        File t = new File(getCacheDir(), "last.tif");
        if (t.exists()) i.putExtra("tif", t.getAbsolutePath());
        startActivity(i);
    }

    /** Viewer data of a focus stack: registered focal planes, all-in-focus image, upright height map. */
    private String bundle(app.ultrazoom.sr.core.FocusStack.Out o, Session s, File tif, String name) {
        try {
            File base = getExternalFilesDir(null); if (base == null) base = getFilesDir();
            File root = new File(base, "stacks"), d = new File(root, name); d.mkdirs();
            float k = Math.min(1f, 1400f / Math.max(s.cropW, s.cropH)); int ow = Math.max(2, Math.round(s.cropW * k)), oh = Math.max(2, Math.round(s.cropH * k));
            for (int j = 0; j < s.n; j++) {
                int[] px = app.ultrazoom.sr.core.FocusStack.plane(s, j, o.flows != null ? o.flows[j] : null, ow, oh);
                Bitmap b = Store.rotate(Bitmap.createBitmap(px, ow, oh, Bitmap.Config.ARGB_8888), s.rot);
                java.io.FileOutputStream os = new java.io.FileOutputStream(new File(d, String.format(Locale.US, "p%03d.jpg", j)));
                try { b.compress(Bitmap.CompressFormat.JPEG, 88, os); } finally { os.close(); b.recycle(); }
                final int jj = j, nn = s.n;
                ui.post(new Runnable() { public void run() { ov.msg = Ui.s("Focal planes ", "Piani focali ") + (jj + 1) + "/" + nn; ov.invalidate(); } });
            }
            Bitmap a = Store.tiffBitmap(tif, true);
            if (Math.max(a.getWidth(), a.getHeight()) > 1800) { float f = 1800f / Math.max(a.getWidth(), a.getHeight()); Bitmap sc = Bitmap.createScaledBitmap(a, Math.round(a.getWidth() * f), Math.round(a.getHeight() * f), true); a.recycle(); a = sc; }
            java.io.FileOutputStream os = new java.io.FileOutputStream(new File(d, "aif.jpg"));
            try { a.compress(Bitmap.CompressFormat.JPEG, 92, os); } finally { os.close(); a.recycle(); }
            int[] dim = new int[2]; float[] px = new float[1];
            float[] z = app.ultrazoom.sr.core.FocusStack.rotate(app.ultrazoom.sr.core.FocusStack.heights(o, s, 360, dim, px), dim, s.rot);
            java.io.DataOutputStream out = new java.io.DataOutputStream(new java.io.BufferedOutputStream(new java.io.FileOutputStream(new File(d, "depth.bin"))));
            try { for (float v : z) out.writeFloat(v); } finally { out.close(); }
            java.util.Properties p = new java.util.Properties();
            p.setProperty("n", "" + s.n); p.setProperty("gw", "" + dim[0]); p.setProperty("gh", "" + dim[1]); p.setProperty("pitch", "" + (px[0] > 0 ? px[0] : 0.1f)); p.setProperty("metric", "" + (px[0] > 0));
            StringBuilder fb = new StringBuilder(); for (int i = 0; i < s.focus.length; i++) { if (i > 0) fb.append(','); fb.append(s.focus[i]); } p.setProperty("focus", fb.toString());
            java.io.FileOutputStream ms = new java.io.FileOutputStream(new File(d, "meta.properties")); try { p.store(ms, "UltraZoom SR focus stack"); } finally { ms.close(); }
            prefs.edit().putString("lastStack", d.getAbsolutePath()).apply();
            File[] all = root.listFiles(); if (all != null && all.length > 4) { java.util.Arrays.sort(all); for (int i = 0; i < all.length - 4; i++) Store.deleteDir(all[i]); }
            String rng = s.focus.length >= 2 ? String.format(Locale.US, Ui.s("\n%d focal planes from %s to %s", "\n%d piani focali da %s a %s"), s.n, fmtFocus(s.focus[0]), fmtFocus(s.focus[s.focus.length - 1])) : "";
            return rng + Ui.s("  \u2192 tap the thumbnail for planes / 3D view", "  \u2192 tocca la miniatura per piani / vista 3D");
        } catch (Throwable t) { return "\n" + Ui.s("viewer data: ", "dati visualizzatore: ") + t; }
    }

    /** Height-field mesh of the focus stack: STL (printable solid) + textured OBJ in Download/UltraZoom. */
    private String export3d(app.ultrazoom.sr.core.FocusStack.Out o, Session s, File tif, String name) {
        try {
            int[] dim = new int[2]; float[] px = new float[1];
            float[] z = app.ultrazoom.sr.core.FocusStack.heights(o, s, 320, dim, px);
            boolean metric = px[0] > 0; float pitch = metric ? px[0] : 0.1f;
            if (SIZES[sizeIdx] > 0) { float k = SIZES[sizeIdx] / ((dim[0] - 1) * pitch); pitch *= k; for (int i = 0; i < z.length; i++) z[i] *= k; }
            float zmax = 0; for (float v : z) zmax = Math.max(zmax, v);
            float width = (dim[0] - 1) * pitch;
            File d = new File(getCacheDir(), "mesh"); Store.deleteDir(d); d.mkdirs();
            File stl = new File(d, name + ".stl"), obj = new File(d, name + ".obj"), mtl = new File(d, name + ".mtl"), tex = new File(d, name + "_tex.jpg");
            app.ultrazoom.sr.core.Mesh.writeStl(stl, z, dim[0], dim[1], pitch, Math.max(0.3f, width * 0.03f));
            app.ultrazoom.sr.core.Mesh.writeObj(obj, mtl, tex.getName(), z, dim[0], dim[1], pitch);
            Store.jpegFile(tif, tex, 92);
            Uri dl = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            Store.saveFile(this, stl, stl.getName(), "model/stl", dl, "Download/UltraZoom"); Store.saveFile(this, obj, obj.getName(), "model/obj", dl, "Download/UltraZoom");
            Store.saveFile(this, mtl, mtl.getName(), "text/plain", dl, "Download/UltraZoom"); Store.saveFile(this, tex, tex.getName(), "image/jpeg", dl, "Download/UltraZoom");
            Store.deleteDir(d);
            return "\n" + String.format(Locale.US, "3D: Download/UltraZoom/%s.stl + .obj  (%.1f mm %s, %s %.1f mm)", name, width, Ui.s("wide", "larghezza"), Ui.s("relief", "rilievo"), zmax)
                    + (metric || SIZES[sizeIdx] > 0 ? "" : Ui.s("  scale not calibrated", "  scala non calibrata"));
        } catch (Throwable t) { return "\n3D: " + t; }
    }

    // ------------------------------------------------------------------ guided capture: panorama, photosphere, stereo
    private void manualStep(int done) {
        Cam.Info ci = cam.info;
        if (mode == Cam.STEREO) {
            if (done == 0) { cam.snap(); ov.msg = Ui.s("LEFT eye…", "Occhio SINISTRO…"); }
            else if (done == 1) { stereoStage = 1; shutter.set(0, 0);
                ov.msg = String.format(Locale.US, Ui.s("Slide the phone %s cm to the RIGHT without rotating it,\nthen press the shutter", "Sposta il telefono di %s cm verso DESTRA senza ruotarlo,\npoi premi lo scatto"), BASES[baseIdx] == Math.rint(BASES[baseIdx]) ? String.valueOf((int) BASES[baseIdx]) : String.valueOf(BASES[baseIdx])); }
            else cam.stopCapture();
            ov.invalidate(); return;
        }
        if (done == 0) { // ready: lay out the targets starting from where the camera looks now
            if (curR == null || ci == null) { cam.stopCapture(); return; }
            float[] l0 = app.ultrazoom.sr.core.Pano.look(curR);
            float asp = ci.yuv.getHeight() / (float) ci.yuv.getWidth();
            float hf = 2f * (float) Math.atan(0.5f * asp / ci.fn), vf = 2f * (float) Math.atan(0.5f / ci.fn), sh = 0.5f * hf, sv = 0.5f * vf;
            ArrayList<float[]> t = new ArrayList<float[]>();
            if (pType == 0) { int n = (int) Math.ceil(2 * Math.PI / sh); for (int k = 0; k <= n; k++) t.add(new float[]{l0[0] + k * sh, l0[1]}); }
            else if (pType == 1) { for (float p = l0[1]; p < 1.45f; p += sv) t.add(new float[]{l0[0], p}); }
            else {
                float[] rings = {0f, 0.62f, -0.62f, 1.2f, -1.2f};
                for (float rp : rings) { int n = Math.max(3, (int) Math.ceil(2 * Math.PI * Math.cos(rp) / (0.6f * hf))); for (int k = 0; k < n; k++) t.add(new float[]{l0[0] + (float) (2 * Math.PI * k / n), rp}); }
                t.add(new float[]{l0[0], 1.5f}); t.add(new float[]{l0[0], -1.5f});
            }
            targets = t.toArray(new float[0][]); tIdx = 0; snapPending = false; panoOn = true;
        } else { snapPending = false; tIdx = done; if (targets == null || tIdx >= targets.length) { cam.stopCapture(); return; } }
        ov.msg = String.format(Locale.US, Ui.s("%d taken \u2013 aim the ring at the red dot (shutter = finish)", "%d scatti \u2013 porta il cerchio sul punto rosso (scatto = fine)"), done) + (targets != null && pType == 2 ? " / " + targets.length : "");
        ov.invalidate();
    }

    /** Called on every orientation sample: draws the targets and fires the camera when the aim is right. */
    private void guide() {
        if (mode != Cam.PANO || !panoOn || targets == null || curR == null || cam.info == null) return;
        long now = System.currentTimeMillis(); if (now - lastGuide < 30) return; lastGuide = now;
        Cam.Info ci = cam.info; float[] R = curR; float asp = ci.yuv.getWidth() / (float) ci.yuv.getHeight();
        int nShow = Math.min(3, targets.length - tIdx); if (nShow <= 0) { ov.marks = null; return; }
        float[] mk = new float[nShow * 2]; float ang0 = 9f;
        for (int k = 0; k < nShow; k++) {
            float[] t = targets[tIdx + k]; double cp = Math.cos(t[1]), dx = cp * Math.sin(t[0]), dy = cp * Math.cos(t[0]), dz = Math.sin(t[1]);
            double a = R[0] * dx + R[3] * dy + R[6] * dz, b = R[1] * dx + R[4] * dy + R[7] * dz, c = R[2] * dx + R[5] * dy + R[8] * dz;
            if (k == 0) ang0 = (float) Math.acos(Math.max(-1, Math.min(1, -c)));
            if (c > -0.05) { double nrm = Math.max(1e-6, Math.hypot(a, b)); mk[2 * k] = (float) (0.5 + 2 * a / nrm); mk[2 * k + 1] = (float) (0.5 - 2 * b / nrm); }
            else { mk[2 * k] = (float) (0.5 + (a / -c) * ci.fn * asp); mk[2 * k + 1] = (float) (0.5 - (b / -c) * ci.fn); }
        }
        ov.marks = mk; ov.invalidate();
        if (!snapPending && cam.isBusy() && ang0 < 0.035f) { snapPending = true; poses.add(R.clone()); cam.snap(); }
    }

    private String makePano(Session s, final Bitmap[] th) throws Exception {
        float[][] P = poses.toArray(new float[0][]);
        boolean sphere = pType == 2;
        app.ultrazoom.sr.core.Pano.Out o = app.ultrazoom.sr.core.Pano.stitch(s, P, sphere, sphere ? 4096 : 9000, new app.ultrazoom.sr.core.Pano.Progress() {
            public void on(final float f) { ui.post(new Runnable() { public void run() { shutter.set(2, f); ov.progress = f; ov.msg = Ui.s("Stitching ", "Cucitura ") + Math.round(f * 100) + "%"; ov.invalidate(); } }); } });
        Bitmap b = Bitmap.createBitmap(o.argb, o.w, o.h, Bitmap.Config.ARGB_8888);
        String name = Store.stamp(sphere ? "UZ_360" : "UZ_PANO");
        if (sphere) {
            Store.savePhotosphere(this, b, name, 93);
            File f = new File(getFilesDir(), "last360.jpg"); java.io.FileOutputStream os = new java.io.FileOutputStream(f);
            try { b.compress(Bitmap.CompressFormat.JPEG, 92, os); } finally { os.close(); }
            prefs.edit().putString("last360", f.getAbsolutePath()).putBoolean("lastWas360", true).putBoolean("lastWasStack", false).apply();
        } else { Store.saveBitmap(this, b, name, 95); prefs.edit().putBoolean("lastWas360", false).putBoolean("lastWasStack", false).apply(); }
        saveView(b, sphere ? "360" : "img");
        th[0] = Bitmap.createScaledBitmap(b, 200, Math.max(1, 200 * o.h / o.w), true); b.recycle();
        return String.format(Locale.US, "%s %dx%d  (%d %s, %.0f\u00B0)\nPictures/UltraZoom/%s.jpg%s", Ui.s("Saved", "Salvato"), o.w, o.h, Math.min(s.n, P.length), Ui.s("frames", "scatti"), Math.toDegrees(o.lonSpan), name,
                sphere ? Ui.s("\ntap the thumbnail to look around", "\ntocca la miniatura per guardarti intorno") : "");
    }

    private String makeStereo(Session s, Bitmap[] th) throws Exception {
        app.ultrazoom.sr.core.Stereo.Out o = app.ultrazoom.sr.core.Stereo.make(s, 2400, s.rot);
        String name = Store.stamp("UZ_3D");
        Bitmap a = Bitmap.createBitmap(o.ana, o.w, o.h, Bitmap.Config.ARGB_8888); Store.saveBitmap(this, a, name + "_ANAGLYPH", 95);
        saveView(a, "img");
        th[0] = Bitmap.createScaledBitmap(a, 200, Math.max(1, 200 * o.h / o.w), true); a.recycle();
        Bitmap sb = Bitmap.createBitmap(o.sbs, 2 * o.w, o.h, Bitmap.Config.ARGB_8888); Store.saveBitmap(this, sb, name + "_SBS", 95); sb.recycle();
        prefs.edit().putBoolean("lastWas360", false).putBoolean("lastWasStack", false).apply();
        return String.format(Locale.US, Ui.s("3D photo saved: anaglyph (red/cyan) + side-by-side\nPictures/UltraZoom/%s_ANAGLYPH.jpg / _SBS.jpg", "Foto 3D salvata: anaglifo (rosso/ciano) + affiancata\nPictures/UltraZoom/%s_ANAGLYPH.jpg / _SBS.jpg"), name);
    }

    // ------------------------------------------------------------------ live colour channel view
    private boolean chanMode() { return mode == Cam.PHOTO || mode == Cam.SR || mode == Cam.HDR || mode == Cam.ASTRO || mode == Cam.LUCKY || mode == Cam.VIDEO; }

    private final Runnable chanLoop = new Runnable() { public void run() {
        ui.postDelayed(this, 60);
        if (chanIdx == 0 || !chanMode() || !ready || !tv.isAvailable() || tv.getWidth() == 0) {
            if (cOn) { cOn = false; ov.live = null; ov.liveZoom = 1; ov.invalidate(); }
            return;
        }
        if (cam.isBusy() || processing) return;   // frames are being taken: keep the last picture
        final boolean sp = chanIdx == CH_SPECTRO;
        if (sp && spExpr == null) return;
        long spCost = sp && spModel != null ? spModel.cost() : 0;
        if (sp && System.currentTimeMillis() < spNext) return;   // heavy model: leave the screen time to breathe
        int w = !sp ? 480 : spCost > 1500 ? 96 : spCost > 400 ? 160 : 240, h = Math.max(2, Math.round(w * tv.getHeight() / (float) tv.getWidth())) & ~1;
        if (cGrab == null || cGrab.getHeight() != h || cGrab.getWidth() != w) { cGrab = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); cOut = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); cPx = new int[w * h]; }
        try { tv.getBitmap(cGrab); } catch (Throwable t) { return; }
        cGrab.getPixels(cPx, 0, w, 0, 0, w, h);
        if (sp) {
            int n = w * h; if (spVal == null || spVal.length != n) spVal = new float[n];
            long t0 = System.currentTimeMillis();
            app.ultrazoom.sr.core.Spectro.valuesArgb(cPx, n, spCal, spEm, spExpr, spVal, spV, spSt);
            long dt = System.currentTimeMillis() - t0; spNext = dt > 30 ? System.currentTimeMillis() + 2 * dt : 0;
            float lo, hi;
            if (spModel != null && spModel.classify) { lo = 0; hi = Math.max(1, spModel.classes.length - 1); }
            else if (spModel == null && spFix && !Float.isNaN(spLo) && !Float.isNaN(spHi)) { lo = spLo; hi = spHi; }
            else { float[] r = app.ultrazoom.sr.core.Spectro.range(spVal, n); if (Float.isNaN(spA)) { spA = r[0]; spB = r[1]; } else { spA += 0.15f * (r[0] - spA); spB += 0.15f * (r[1] - spB); } lo = spA; hi = spB > spA ? spB : spA + 1e-6f; }
            app.ultrazoom.sr.core.Spectro.colorize(spVal, n, lo, hi, cPx);
            long now = System.currentTimeMillis();
            if (now - spSaid > 350 && (now > msgHold || msgHold == spHold)) {
                spSaid = now; msgHold = spHold = now + 900; double acc = 0; int cnt = 0;
                for (int y = h * 9 / 20; y < h * 11 / 20; y++) for (int x = w * 9 / 20; x < w * 11 / 20; x++) { float q = spVal[y * w + x]; if (!Float.isNaN(q) && !Float.isInfinite(q)) { acc += q; cnt++; } }
                if (spModel != null && spModel.classify) {   // most frequent class in the central area
                    int[] hist = new int[spModel.classes.length]; int tot = 0, best = 0;
                    for (int y = h * 9 / 20; y < h * 11 / 20; y++) for (int x = w * 9 / 20; x < w * 11 / 20; x++) { int k = Math.round(spVal[y * w + x]); if (k >= 0 && k < hist.length) { hist[k]++; tot++; } }
                    for (int k = 1; k < hist.length; k++) if (hist[k] > hist[best]) best = k;
                    ov.msg = spName + ": " + (tot == 0 ? "\u2013" : spModel.classes[best] + String.format(Locale.US, "  %d%%", 100 * hist[best] / tot));
                } else ov.msg = spName + " = " + (cnt == 0 ? "\u2013" : SpectroActivity.num(acc / cnt)) + (spModel != null && spModel.unit.length() > 0 ? " " + spModel.unit : "") + "   [" + SpectroActivity.num(lo) + " \u2026 " + SpectroActivity.num(hi) + "]";
            }
        } else app.ultrazoom.sr.core.Channels.apply(cPx, w * h, chanIdx);
        cOut.setPixels(cPx, 0, w, 0, 0, w, h);
        ov.live = cOut; ov.liveZoom = Math.max(1f, tv.getScaleX()); cOn = true; ov.invalidate();
    } };

    // ------------------------------------------------------------------ live motion magnification
    private final Runnable motionLoop = new Runnable() { public void run() {
        ui.postDelayed(this, 45);
        if (mode != MOTION || !ready || !tv.isAvailable() || tv.getWidth() == 0) { if (ov.live != null && mode != MOTION && !cOn) { ov.live = null; ov.invalidate(); } return; }
        int w = 240, h = Math.max(2, Math.round(w * tv.getHeight() / (float) tv.getWidth())) & ~1;
        if (mGrab == null || mGrab.getHeight() != h) { mGrab = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); mOut = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); mPx = new int[w * h]; evm = new app.ultrazoom.sr.core.Evm(w, h); mLast = 0; }
        try { tv.getBitmap(mGrab); } catch (Throwable t) { return; }
        long now = System.nanoTime(); float dt = mLast == 0 ? 0.045f : (now - mLast) / 1e9f; mLast = now;
        mGrab.getPixels(mPx, 0, w, 0, 0, w, h);
        evm.lowHz = M_LOW[mBand]; evm.highHz = M_HIGH[mBand]; evm.alpha = M_ALPHA[mAlpha]; evm.color = mType == 1;
        evm.process(mPx, dt);
        mOut.setPixels(mPx, 0, w, 0, 0, w, h); ov.live = mOut;
        if (now - mInfo > 1000000000L && !cam.recording) { mInfo = now; float f = evm.dominantHz();
            ov.msg = f > 0 ? String.format(Locale.US, "\u2248 %.2f Hz  \u00B7  %.0f/min", f, f * 60) : Ui.s("Keep the phone still (tripod) \u2013 measuring…", "Tieni fermo il telefono (treppiede) \u2013 misuro…"); }
        ov.invalidate();
    } };

    // ------------------------------------------------------------------ audio recorder
    private void toggleAudio() {
        if (arec != null) { stopAudio(true); return; }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 2); return; }
        try {
            afile = new File(getCacheDir(), "rec.m4a");
            android.media.MediaRecorder r = android.os.Build.VERSION.SDK_INT >= 31 ? new android.media.MediaRecorder(this) : new android.media.MediaRecorder();
            r.setAudioSource(android.media.MediaRecorder.AudioSource.MIC);
            r.setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4);
            r.setAudioEncoder(android.media.MediaRecorder.AudioEncoder.AAC);
            r.setAudioChannels(2); r.setAudioSamplingRate(48000); r.setAudioEncodingBitRate(256000);
            r.setOutputFile(afile.getAbsolutePath());
            r.prepare(); r.start();
            arec = r; astart = System.currentTimeMillis(); shutter.set(3, 0);
            ui.post(audioTick);
        } catch (Throwable t) { arec = null; ov.msg = Ui.s("Audio recording failed: ", "Registrazione audio fallita: ") + t.getMessage(); ov.invalidate(); }
    }

    private final Runnable audioTick = new Runnable() { public void run() {
        if (arec == null) return;
        int amp = 0; try { amp = arec.getMaxAmplitude(); } catch (Throwable t) { /* ignore */ }
        long sec = (System.currentTimeMillis() - astart) / 1000;
        ov.msg = String.format(Locale.US, "\u25CF REC AUDIO  %02d:%02d", sec / 60, sec % 60); ov.progress = (float) Math.min(1.0, Math.sqrt(amp / 32767.0)); ov.invalidate();
        ui.postDelayed(this, 100);
    } };

    private void stopAudio(boolean ask) {
        android.media.MediaRecorder r = arec; arec = null;
        boolean ok = true;
        try { r.stop(); } catch (Throwable t) { ok = false; }
        try { r.release(); } catch (Throwable t) { /* ignore */ }
        shutter.set(0, 0); ov.progress = -1;
        final String def = Store.stamp("REC");
        if (!ok) { ov.msg = Ui.s("Recording too short", "Registrazione troppo breve"); ov.invalidate(); return; }
        if (!ask) { saveAudio(def); return; }
        final android.widget.EditText e = new android.widget.EditText(this); e.setText(def); e.setSingleLine(true); e.selectAll();
        new android.app.AlertDialog.Builder(this).setTitle(Ui.s("Recording name", "Nome della registrazione")).setView(e).setCancelable(false)
                .setPositiveButton(Ui.s("SAVE", "SALVA"), new android.content.DialogInterface.OnClickListener() { public void onClick(android.content.DialogInterface d, int w) {
                    String n = e.getText().toString().trim().replaceAll("[\\\\/:*?\"<>|]", "_"); saveAudio(n.length() == 0 ? def : n); } })
                .setNegativeButton(Ui.s("DISCARD", "ELIMINA"), new android.content.DialogInterface.OnClickListener() { public void onClick(android.content.DialogInterface d, int w) { afile.delete(); ov.msg = ""; ov.invalidate(); } })
                .show();
    }

    private void saveAudio(String name) {
        try {
            Store.saveFile(this, afile, name + ".m4a", "audio/mp4", android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "Music/UltraZoom");
            afile.delete(); ov.msg = Ui.s("Audio saved: ", "Audio salvato: ") + "Music/UltraZoom/" + name + ".m4a";
        } catch (Throwable t) { ov.msg = Ui.s("Cannot save audio: ", "Impossibile salvare l'audio: ") + t.getMessage(); }
        ov.invalidate();
    }

    // ------------------------------------------------------------------ settings
    /** Tapped TIME or ISO on a lens without manual control: say it plainly, and what can be done. */
    private void noManual() {
        StringBuilder ok = new StringBuilder(); for (Cam.Info q : cam.infos) if (q.manual && !q.front) ok.append(ok.length() > 0 ? ", " : "").append(q.label);
        ov.msg = Ui.s("This lens does not let apps set shutter time and ISO (", "Questa ottica non lascia impostare tempo e ISO alle app (") + cam.info.why + "). "
                + (ok.length() > 0 ? Ui.s("Lenses with manual control: ", "Ottiche con controllo manuale: ") + ok + Ui.s(" (LENS button). ", " (pulsante OTTICA). ") : "")
                + Ui.s("Or try SET > Force manual time and ISO.", "Oppure prova SET > Forza tempo e ISO manuali.");
        msgHold = System.currentTimeMillis() + 15000; ov.invalidate();
    }

    private void settings() {
        final Dialog d = new Dialog(this, android.R.style.Theme_Material_NoActionBar);
        settingsDialog = d;
        ScrollView sv = new ScrollView(this); sv.setBackgroundColor(Ui.bg); sv.setFitsSystemWindows(true);
        final LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setPadding(Ui.dp(10), Ui.dp(10), Ui.dp(10), Ui.dp(10));
        sv.addView(l);
        final Runnable[] rebuild = new Runnable[1];
        rebuild[0] = new Runnable() { public void run() {
            l.removeAllViews();
            TextView h = new TextView(MainActivity.this); h.setText("UltraZoom SR  v" + VERSION); h.setTextColor(Ui.led); h.setTypeface(Ui.MONO); h.setTextSize(18); h.setPadding(Ui.dp(4), Ui.dp(6), 0, Ui.dp(10));
            l.addView(h);
            cyc(l, Ui.s("Language", "Lingua"), "lang", new String[]{"AUTO", "ITALIANO", "ENGLISH"}, 0, rebuild[0], true);
            cyc(l, Ui.s("Theme", "Tema"), "theme", new String[]{Ui.s("DARK", "SCURO"), Ui.s("LIGHT", "CHIARO")}, 0, rebuild[0], true);
            cyc(l, Ui.s("Detail recovery (deconvolution)", "Recupero dettaglio (deconvoluzione)"), "sharp", new String[]{"OFF", Ui.s("LOW", "BASSO"), Ui.s("MEDIUM", "MEDIO"), Ui.s("HIGH", "ALTO")}, 2, rebuild[0], false);
            tog(l, Ui.s("Robust merge (rejects moving objects)", "Fusione robusta (scarta oggetti in movimento)"), "robust", true, rebuild[0]);
            tog(l, Ui.s("Unprocessed frames for stacking (no ISP sharpening; softer preview while shooting)", "Scatti non elaborati per lo stacking (senza nitidezza ISP; anteprima pi\u00F9 morbida durante la raffica)"), "rawFrames", false, rebuild[0]);
            tog(l, Ui.s("Force manual time and ISO on lenses that do not offer them (applies when the app is reopened; switch off if the picture goes wrong)", "Forza tempo e ISO manuali sulle ottiche che non li offrono (vale alla riapertura dell'app; spegni se l'immagine va male)"), "forceManual", false, rebuild[0]);
            tog(l, Ui.s("Anti-flicker: automatic shutter times stay on whole pulses of lamp light", "Anti-sfarfallio: i tempi automatici restano su impulsi interi della luce artificiale"), "antiFlicker", true, rebuild[0]);
            tog(l, Ui.s("Mains at 60 Hz (Americas, part of Japan) instead of 50 Hz", "Rete elettrica a 60 Hz (Americhe, parte del Giappone) invece di 50 Hz"), "mains60", false, rebuild[0]);
            tog(l, Ui.s("Long exposures up to 60 s made of several frames added up, when the camera gives less (marked *; applies when the app is reopened)", "Pose lunghe fino a 60 s composte da pi\u00F9 scatti sommati, quando la fotocamera concede meno (segnate con *; vale alla riapertura dell'app)"), "extendLong", true, rebuild[0]);
            { Ui.LedButton lx = btn(Ui.s("LONG EXPOSURE TEST: does this phone give real long exposures?", "PROVA POSE LUNGHE: questo telefono concede pose lunghe vere?"), Cam.lxReal() ? Ui.s("REAL", "VERE") : prefs.getString("lxReport", "").length() > 0 ? Ui.s("COMPOSITE", "COMPOSTE") : Ui.s("RUN", "AVVIA"), new Act() { public void run() { d.dismiss(); Intent it = new Intent(MainActivity.this, LongExpTestActivity.class); if (cam.info != null) it.putExtra("id", cam.info.id); startActivity(it); } }); lx.showLed = false; lx.on = true; l.addView(lx, lp(-1, Ui.dp(56), 0)); }
            tog(l, Ui.s("Astro: sigma-clipping (satellites, hot pixels)", "Astro: sigma-clipping (satelliti, hot pixel)"), "sigma", true, rebuild[0]);
            tog(l, Ui.s("Astro: also save 16-bit TIFF", "Astro: salva anche TIFF 16 bit"), "tiffAstro", true, rebuild[0]);
            tog(l, Ui.s("Always save 16-bit TIFF (Download/UltraZoom)", "Salva sempre TIFF 16 bit (Download/UltraZoom)"), "tiff", false, rebuild[0]);
            tog(l, Ui.s("Keep raw sessions for re-processing in LAB", "Conserva le sessioni grezze per rielaborarle nel LAB"), "keepSessions", false, rebuild[0]);
            cyc(l, Ui.s("JPEG quality", "Qualità JPEG"), "jpegq", new String[]{"90", "95", "98"}, 1, rebuild[0], false);
            TextView t = new TextView(MainActivity.this); t.setTextColor(Ui.textDim); t.setTextSize(12); t.setPadding(Ui.dp(4), Ui.dp(14), Ui.dp(4), Ui.dp(14));
            StringBuilder sb = new StringBuilder(Ui.s("Last shot:\n", "Ultimo scatto:\n") + prefs.getString("lastDiag", "-") + "\n\n" + Ui.s("Cameras found:\n", "Fotocamere rilevate:\n"));
            for (Cam.Info i : cam.infos) sb.append(String.format(Locale.US, "• %s  id %s  YUV %s%s  %s  zoom %.1f–%.0fx%s\n", i.label, i.id, i.yuv, i.raw ? "  RAW " + i.rawSize : "",
                    (i.manual ? Ui.s("manual ", "manuale ") + fmtExp(i.exp.getLower()) + "–" + fmtExp(i.exp.getUpper()) + " ISO " + i.iso.getLower() + "–" + i.iso.getUpper() : Ui.s("auto only", "solo auto")) + " [" + i.why + "]", i.zoomMin, i.zoomMax,
                    i.natives.length > 1 ? "  " + java.util.Arrays.toString(i.natives) : ""));
            sb.append(Ui.s("\nThe aperture of phone lenses is fixed: exposure is controlled with shutter time and ISO. The longest shutter time is set by the phone maker; longer exposures are obtained by stacking (ASTRO mode, BULB).",
                    "\nIl diaframma degli obiettivi dei telefoni è fisso: l'esposizione si regola con tempo e ISO. Il tempo massimo è imposto dal produttore; esposizioni più lunghe si ottengono sommando scatti (modo ASTRO, BULB)."));
            t.setText(sb.toString()); l.addView(t);
            Ui.LedButton close = btn(Ui.s("CLOSE", "CHIUDI"), "", new Act() { public void run() { d.dismiss(); } }); close.showLed = false;
            l.addView(close, lp(-1, Ui.dp(46), 0));
        } };
        rebuild[0].run();
        d.setContentView(sv); d.show();
    }

    private void cyc(LinearLayout l, String cap, final String key, final String[] vals, int def, final Runnable rebuild, final boolean restart) {
        final int cur = Math.min(vals.length - 1, prefs.getInt(key, def));
        Ui.LedButton b = btn(cap, vals[cur], new Act() { public void run() {
            prefs.edit().putInt(key, (cur + 1) % vals.length).apply();
            if (restart) { if (settingsDialog != null) settingsDialog.dismiss(); Ui.init(MainActivity.this); recreate(); } else rebuild.run();
        } });
        b.showLed = false; l.addView(b, lp(-1, Ui.dp(52), 0));
    }

    private void tog(LinearLayout l, String cap, final String key, boolean def, final Runnable rebuild) {
        final boolean cur = prefs.getBoolean(key, def);
        Ui.LedButton b = btn(cap, cur ? "ON" : "OFF", new Act() { public void run() { prefs.edit().putBoolean(key, !cur).apply(); rebuild.run(); } });
        b.on = cur; b.showLed = false; l.addView(b, lp(-1, Ui.dp(52), 0));
    }
}
