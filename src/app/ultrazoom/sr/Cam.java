package app.ultrazoom.sr;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.*;
import android.hardware.camera2.params.*;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodec;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Range;
import android.util.Size;
import android.util.SizeF;
import android.view.Surface;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

import app.ultrazoom.sr.core.Session;

/** Camera2 controller: manual controls, burst / long-exposure / stream capture to session files, video. */
final class Cam {
    static final int PHOTO = 0, SR = 1, ASTRO = 2, LUCKY = 3, VIDEO = 4, HDR = 5, STACK = 6, AUDIO = 7, PANO = 8, STEREO = 9;

    interface Cb {
        void onReady();
        void onError(String msg);
        void onMeta(long expNs, int iso, float focusDiopt, int afState);
        void onProgress(int done, int total);
        void onCaptured(File sessionDir, String err);
        void onNote(String msg);
        void onVideo(boolean recording, Uri saved);
    }

    static final class Info {
        String id, label, why = ""; boolean manualDeclared; long expHi; /* expHi: longest shutter time offered (declared, or extended) */ boolean front, manual, raw, manualWb, zoomApi, hasOis, hasNrOff, hasNrMin, hasEdgeOff, hasLsm;
        CameraCharacteristics ch;
        Range<Long> exp; Range<Integer> iso; Range<Integer> aeComp;
        float minFocus, equiv, zoomMin = 1, zoomMax = 1, aeStep = 0.33f;
        Size yuv, rawSize, preview, video, videoPreview;
        int sensorOrient = 90; Rect active;
        float[] natives = {1f};
        int[] awbModes = {};
        float fn;   // focal length / sensor long side
    }

    final List<Info> infos = new ArrayList<Info>();
    Info info;
    // ---- user settings
    volatile boolean expAuto = true, isoAuto = true, rawWanted;
    volatile long expNs = 10000000L; volatile int iso = 100, ev = 0;
    volatile int wbMode = 0, kelvin = 5500;          // 0 auto, 1..5 presets, 6 kelvin
    volatile int afMode = 0; volatile float focusDiopt = 0; // 0 AF-C, 1 AF-S (tap), 2 manual
    volatile float zoom = 1f;
    volatile long softExp = 10000000L; volatile int softIso = 200;
    volatile long lastExp = 10000000L; volatile int lastIso = 100;
    int mode = PHOTO;
    boolean useRaw, recording, audio;

    private final Context ctx; private final CameraManager mgr; private final Cb cb;
    private HandlerThread camT, ioT; private Handler camH, ioH;
    private CameraDevice dev; private CameraCaptureSession sess;
    private Surface previewSurface, persist; private ImageReader reader; private MediaRecorder rec;
    private MeteringRectangle[] afRegion;
    private ColorSpaceTransform lastTransform;
    private long lastMetaMs;
    // ---- capture state
    private volatile boolean busy, stream;
    private volatile int total; private int saved, submitted, inFlight, failed, rot; private volatile int written; private long intervalMs;
    private Session ses; private int roiX, roiY; private float capZoom = 1; private byte[] fbuf, tmp;
    private volatile TotalCaptureResult firstResult, lastResult;
    private final HashMap<Long, TotalCaptureResult> results = new HashMap<Long, TotalCaptureResult>();
    private boolean dng; private Uri videoUri; private ParcelFileDescriptor videoFd;
    // burst preparation / per-frame overrides
    private volatile boolean locks; private volatile long ovExp; private volatile int ovIso; private volatile float ovFocus = -1;
    private float[] hdrEv, sweep; private long baseExp; private int baseIso; private volatile int lastAf; volatile float lastFocus = -1;
    float focalMm, sensorWmm;
    volatile boolean rawFrames;
    volatile boolean manualNext; private boolean manual;   // frames taken one by one on snap()

    Cam(Context c, Cb cb) {
        ctx = c.getApplicationContext(); this.cb = cb;
        mgr = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
        camT = new HandlerThread("uz-cam"); camT.start(); camH = new Handler(camT.getLooper());
        ioT = new HandlerThread("uz-io"); ioT.start(); ioH = new Handler(ioT.getLooper());
    }

    private static boolean has(int[] a, int v) { if (a != null) for (int x : a) if (x == v) return true; return false; }

    private static float equiv(float[] fl, SizeF ss) {
        if (fl == null || fl.length == 0 || ss == null) return 0;
        return (float) (fl[0] * 43.27 / Math.sqrt(ss.getWidth() * ss.getWidth() + ss.getHeight() * ss.getHeight()));
    }

    private static Size pick(Size[] sizes, double aspect, long maxArea, int maxW, int maxH) {
        Size best = null, any = null;
        if (sizes == null) return null;
        for (Size s : sizes) {
            long a = (long) s.getWidth() * s.getHeight();
            if (a > maxArea || s.getWidth() > maxW || s.getHeight() > maxH) continue;
            if (any == null || a > (long) any.getWidth() * any.getHeight()) any = s;
            if (Math.abs(s.getWidth() / (double) s.getHeight() - aspect) > 0.02) continue;
            if (best == null || a > (long) best.getWidth() * best.getHeight()) best = s;
        }
        return best != null ? best : any;
    }

    /** Settings switch: try manual time and ISO also on cameras that do not offer them. */
    static boolean forceManual;
    /** Mains frequency of the lamps (50 Hz: the light pulses 100 times a second) and whether automatically chosen shutter times are kept on whole pulses. */
    static int mainsHz = 50; static boolean antiFlicker = true;
    /** Offer shutter times longer than the camera declares (many phones accept them all the same); what the camera really did is checked after the shot. */
    static boolean extendLong = true;
    /** Result of the long-exposure test (LongExpTestActivity): 0 = the phone refuses real long exposures (they are made composite); 1, 3, 5, 7 = the way of asking that really works. */
    static int lxVariant;
    static boolean lxReal() { return lxVariant == 1 || lxVariant == 3 || lxVariant == 5 || lxVariant == 7 || lxVariant == 8; }
    /** Way 8 of the test: the frame duration is left to the camera instead of being set to the exposure time. */
    static boolean lxShortFrame() { return lxVariant == 8; }
    /** Exposure time of the last frame actually captured (0 = unknown). */
    volatile long capExp;
    /** Composite long exposure of the running capture: the time asked for (0 = none), the ISO it was asked with and the ISO really requested per frame. */
    volatile long compT; volatile int compIso0, compIso;

    /** A shutter time on a whole number of light pulses (no bands, no flicker under lamps); times shorter than one pulse cannot be helped and are left alone. */
    long flickerSafe(long t) { if (!antiFlicker || mainsHz <= 0) return t; long p = 1000000000L / (2L * mainsHz); if (t < p) return t; return Math.max(p, Math.round(t / (double) p) * p); }

    void scan() {
        infos.clear();
        try {
            for (String id : mgr.getCameraIdList()) {
                try {
                    CameraCharacteristics ch = mgr.getCameraCharacteristics(id);
                    StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                    if (map == null) continue;
                    Info i = new Info(); i.id = id; i.ch = ch;
                    Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
                    i.front = facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT;
                    int[] caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
                    i.exp = ch.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
                    i.iso = ch.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
                    // Manual shutter time and ISO: declared by the phone (MANUAL_SENSOR), or at least "automatic exposure off" is offered together with the
                    // two ranges; many phones allow it without declaring the full capability. forceManual (settings) tries it in any case.
                    i.manualDeclared = has(caps, CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR);
                    boolean aeOff = has(ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES), CameraMetadata.CONTROL_AE_MODE_OFF);
                    Integer lvl = ch.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL);
                    i.why = "level " + (lvl == null ? "?" : lvl == 0 ? "LIMITED" : lvl == 1 ? "FULL" : lvl == 2 ? "LEGACY" : lvl == 3 ? "3" : lvl == 4 ? "EXTERNAL" : String.valueOf(lvl)) + (i.manualDeclared ? ", manual declared" : ", manual NOT declared") + (aeOff ? ", AE-off yes" : ", AE-off no") + (i.exp == null ? ", no time range" : "") + (i.iso == null ? ", no ISO range" : "");
                    if (forceManual && i.exp == null) i.exp = new Range<Long>(100000L, 30000000000L);
                    if (forceManual && i.iso == null) i.iso = new Range<Integer>(50, 6400);
                    i.manual = (i.manualDeclared || aeOff || forceManual) && i.exp != null && i.iso != null;
                    if (i.exp != null) { Long mfd = ch.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION); i.expHi = i.exp.getUpper(); if (mfd != null && mfd > i.expHi) i.expHi = Math.min(mfd, 60000000000L);
                        if (extendLong && i.expHi < 60000000000L) i.expHi = 60000000000L; i.why += ", max frame " + (mfd == null ? "?" : String.format(java.util.Locale.US, "%.2fs", mfd / 1e9)); }
                    i.manualWb = has(caps, CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING);
                    Size[] raws = map.getOutputSizes(ImageFormat.RAW_SENSOR);
                    i.raw = has(caps, CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW) && raws != null && raws.length > 0;
                    Float mf = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE); i.minFocus = mf == null ? 0 : mf;
                    { float[] fl0 = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS); SizeF s0 = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE); if (fl0 != null && fl0.length > 0 && s0 != null) i.fn = fl0[0] / Math.max(s0.getWidth(), s0.getHeight()); }
                    i.equiv = equiv(ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS), ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE));
                    Integer so = ch.get(CameraCharacteristics.SENSOR_ORIENTATION); i.sensorOrient = so == null ? 90 : so;
                    i.active = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
                    i.aeComp = ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
                    android.util.Rational st = ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP); if (st != null) i.aeStep = st.floatValue();
                    int[] awb = ch.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES); if (awb != null) i.awbModes = awb;
                    int[] nr = ch.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES);
                    i.hasNrOff = has(nr, CameraMetadata.NOISE_REDUCTION_MODE_OFF); i.hasNrMin = has(nr, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL);
                    i.hasEdgeOff = has(ch.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES), CameraMetadata.EDGE_MODE_OFF);
                    i.hasOis = has(ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION), CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON);
                    i.hasLsm = has(ch.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES), CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON);
                    double aspect = i.active != null ? i.active.width() / (double) i.active.height() : 4.0 / 3.0;
                    i.yuv = pick(map.getOutputSizes(ImageFormat.YUV_420_888), aspect, 13600000L, 99999, 99999);
                    if (i.yuv == null) continue;
                    double ya = i.yuv.getWidth() / (double) i.yuv.getHeight();
                    i.preview = pick(map.getOutputSizes(SurfaceTexture.class), ya, 1920L * 1440L, 1920, 1440);
                    if (i.preview == null) continue;
                    if (i.raw) { Size b = raws[0]; for (Size s : raws) if ((long) s.getWidth() * s.getHeight() > (long) b.getWidth() * b.getHeight()) b = s; i.rawSize = b; }
                    i.video = pick(map.getOutputSizes(MediaRecorder.class), 16.0 / 9.0, 3840L * 2160L, 3840, 2160);
                    i.videoPreview = pick(map.getOutputSizes(SurfaceTexture.class), i.video != null ? i.video.getWidth() / (double) i.video.getHeight() : 16.0 / 9.0, 1920L * 1080L, 1920, 1080);
                    ArrayList<Float> nat = new ArrayList<Float>(); nat.add(1f);
                    if (Build.VERSION.SDK_INT >= 30) {
                        Range<Float> zr = ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
                        if (zr != null) { i.zoomApi = true; i.zoomMin = zr.getLower(); i.zoomMax = zr.getUpper(); if (i.zoomMin < 0.95f) nat.add(i.zoomMin); }
                        try {
                            for (String pid : ch.getPhysicalCameraIds()) {
                                CameraCharacteristics pc = mgr.getCameraCharacteristics(pid);
                                float pe = equiv(pc.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS), pc.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE));
                                if (pe > 0 && i.equiv > 0) { float r = pe / i.equiv; if (r > 1.25f && r <= i.zoomMax) nat.add(r); }
                            }
                        } catch (Throwable t) { /* physical ids not readable */ }
                    }
                    if (!i.zoomApi) { Float mz = ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM); i.zoomMax = mz == null ? 1 : mz; }
                    i.natives = new float[nat.size()]; for (int k = 0; k < nat.size(); k++) i.natives[k] = nat.get(k);
                    Arrays.sort(i.natives);
                    i.label = (i.front ? "F " : "") + (i.equiv > 0 ? Math.round(i.equiv) + "mm" : "CAM" + id);
                    infos.add(i);
                } catch (Throwable t) { /* skip unusable camera */ }
            }
        } catch (Throwable t) { cb.onError("camera list: " + t); }
    }

    /** Largest lens-native zoom ratio not above z (so the remaining zoom is done by cropping + super-resolution). */
    float nativeBelow(float z) {
        float r = info.natives[0];
        for (float n : info.natives) if (n <= z * 1.02f) r = n;
        return r;
    }

    /** Zoom ratio the camera is asked for while frames are being taken. */
    float captureZoom() { return useRaw ? halZoom(zoom) : (zoom < 1f ? zoom : nativeBelow(zoom)); }

    float halZoom(float z) { return Math.max(info.zoomMin, Math.min(info.zoomMax, z)); }

    long effExp() { return (expAuto && isoAuto) ? lastExp : expAuto ? softExp : expNs; }

    // ------------------------------------------------------------------ open / close
    void open(final Info i, final SurfaceTexture st, final int m) {
        info = i; mode = m;
        camH.post(new Runnable() { public void run() { openNow(i, st, m); } });
    }

    private int openGen;
    private SurfaceTexture pvTex; private Size pvSize;

    /** TextureView resets the buffer size to the view size whenever it is resized: put the camera size back (else a session created right after gets a wrong, distorted stream). */
    void fixBuffer() { SurfaceTexture t = pvTex; Size z = pvSize; if (t != null && z != null) try { t.setDefaultBufferSize(z.getWidth(), z.getHeight()); } catch (Throwable e) { /* released */ } }

    private void openNow(Info i, SurfaceTexture st, int m) {
        closeNow();
        final int g = ++openGen;
        info = i; mode = m; useRaw = rawWanted && i.raw && (m == PHOTO || m == SR || m == ASTRO);
        try {
            Size pv = m == VIDEO && i.videoPreview != null ? i.videoPreview : i.preview;
            pvTex = st; pvSize = pv;
            st.setDefaultBufferSize(pv.getWidth(), pv.getHeight());
            previewSurface = new Surface(st);
            if (m == VIDEO) {
                persist = MediaCodec.createPersistentInputSurface();
                MediaRecorder r = makeRecorder(null, 0); r.prepare(); r.release();
            } else {
                reader = useRaw ? ImageReader.newInstance(i.rawSize.getWidth(), i.rawSize.getHeight(), ImageFormat.RAW_SENSOR, 4)
                        : ImageReader.newInstance(i.yuv.getWidth(), i.yuv.getHeight(), ImageFormat.YUV_420_888, 5);
                reader.setOnImageAvailableListener(imgListener, ioH);
            }
            mgr.openCamera(i.id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) { if (g != openGen) { d.close(); return; } dev = d; createSession(); }
                @Override public void onDisconnected(CameraDevice d) { d.close(); if (dev == d) dev = null; }
                @Override public void onError(CameraDevice d, int e) { d.close(); if (dev == d) dev = null; cb.onError("camera error " + e); }
            }, camH);
        } catch (SecurityException e) { cb.onError("no camera permission"); }
        catch (Throwable t) { cb.onError("open: " + t); }
    }

    private void createSession() {
        try {
            fixBuffer();
            List<Surface> outs = new ArrayList<Surface>();
            outs.add(previewSurface);
            outs.add(mode == VIDEO ? persist : reader.getSurface());
            dev.createCaptureSession(outs, new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession s) { sess = s; applyPreview(); cb.onReady(); }
                @Override public void onConfigureFailed(CameraCaptureSession s) { cb.onError("session configuration failed"); }
            }, camH);
        } catch (Throwable t) { cb.onError("session: " + t); }
    }

    void close() { camH.post(new Runnable() { public void run() { closeNow(); } }); }

    private void closeNow() {
        busy = false; stream = false;
        if (recording) { try { rec.stop(); } catch (Throwable t) { /* ignore */ } recording = false; finishVideoFile(false); }
        try { if (sess != null) sess.close(); } catch (Throwable t) { /* ignore */ } sess = null;
        try { if (dev != null) dev.close(); } catch (Throwable t) { /* ignore */ } dev = null;
        try { if (reader != null) reader.close(); } catch (Throwable t) { /* ignore */ } reader = null;
        try { if (rec != null) rec.release(); } catch (Throwable t) { /* ignore */ } rec = null;
        try { if (persist != null) persist.release(); } catch (Throwable t) { /* ignore */ } persist = null;
        try { if (previewSurface != null) previewSurface.release(); } catch (Throwable t) { /* ignore */ } previewSurface = null;
    }

    void release() { close(); camH.post(new Runnable() { public void run() { camT.quitSafely(); ioT.quitSafely(); } }); }

    // ------------------------------------------------------------------ requests
    void update() { camH.post(new Runnable() { public void run() { applyPreview(); } }); }

    private void applyPreview() {
        if (sess == null || dev == null) return;
        try {
            CaptureRequest.Builder b = dev.createCaptureRequest(mode == VIDEO ? CameraDevice.TEMPLATE_RECORD : CameraDevice.TEMPLATE_PREVIEW);
            b.addTarget(previewSurface);
            if (recording) b.addTarget(persist);
            if (stream && reader != null) b.addTarget(reader.getSurface());
            fill(b, busy);
            sess.setRepeatingRequest(b.build(), metaCb, camH);
        } catch (Throwable t) { cb.onError("preview: " + t); }
    }

    private final CameraCaptureSession.CaptureCallback metaCb = new CameraCaptureSession.CaptureCallback() {
        @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest rq, TotalCaptureResult r) {
            lastResult = r;
            Integer afs = r.get(CaptureResult.CONTROL_AF_STATE); lastAf = afs == null ? 0 : afs;
            Long e = r.get(CaptureResult.SENSOR_EXPOSURE_TIME); Integer i = r.get(CaptureResult.SENSOR_SENSITIVITY);
            Integer ae = r.get(CaptureResult.CONTROL_AE_MODE);
            if (e != null && i != null && ae != null && ae != CameraMetadata.CONTROL_AE_MODE_OFF) { lastExp = e; lastIso = i; }
            ColorSpaceTransform t = r.get(CaptureResult.COLOR_CORRECTION_TRANSFORM);
            Integer awb = r.get(CaptureResult.CONTROL_AWB_MODE);
            if (t != null && awb != null && awb == CameraMetadata.CONTROL_AWB_MODE_AUTO) lastTransform = t;
            long now = System.currentTimeMillis();
            if (now - lastMetaMs > 160) {
                lastMetaMs = now;
                Float fd = r.get(CaptureResult.LENS_FOCUS_DISTANCE); Integer af = r.get(CaptureResult.CONTROL_AF_STATE);
                if (fd != null) lastFocus = fd;
                cb.onMeta(e == null ? 0 : e, i == null ? 0 : i, fd == null ? -1 : fd, af == null ? 0 : af);
            }
        }
    };

    private void fill(CaptureRequest.Builder b, boolean capture) {
        Info i = info;
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
        boolean stack = mode == SR || mode == ASTRO || mode == LUCKY;      // frames merged by us: no ISP smoothing wanted
        boolean lock = capture && locks && mode != PHOTO;               // keep exposure / white balance constant across the sequence
        // exposure
        if (capture && ovExp > 0 && i.manual) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF);
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, ovExp); b.set(CaptureRequest.SENSOR_SENSITIVITY, ovIso);
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, Math.max(ovExp, 33333333L));
        } else if ((expAuto && isoAuto) || !i.manual) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON);
            if (i.aeComp != null) b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, Math.max(i.aeComp.getLower(), Math.min(i.aeComp.getUpper(), ev)));
            if (lock) b.set(CaptureRequest.CONTROL_AE_LOCK, true);
        } else {
            long t = expAuto ? flickerSafe(softExp) : expNs; int s = isoAuto ? softIso : iso;
            long pvMax = Math.min(100000000L, i.exp.getUpper());   // the preview never goes beyond 1/10 s, nor beyond what the camera declares
            if (!capture && t > pvMax) { // preview simulation of long exposures
                double k = t / (double) pvMax; t = pvMax; s = (int) Math.min(i.iso.getUpper(), Math.round(s * k));
            }
            if (capture) {
                // Longer than this camera gives to apps: every frame is taken at the longest time it gives, with the ISO raised as far as it goes;
                // the frames are then added up (see MainActivity.process) so that the picture gathers light for the whole time asked for.
                if (t > i.exp.getUpper() && lxReal()) { compT = 0; if (lxVariant == 5) b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_OFF); }   // the test proved that this phone takes the long time as asked
                else if (t > i.exp.getUpper()) { double k = t / (double) i.exp.getUpper(); compT = t; compIso0 = s; t = i.exp.getUpper(); s = (int) Math.min(i.iso.getUpper(), Math.round(s * k)); compIso = s; }
                else compT = 0;
            }
            t = Math.max(i.exp.getLower(), Math.min(capture && lxReal() ? Math.max(i.exp.getUpper(), i.expHi) : i.exp.getUpper(), t)); s = Math.max(i.iso.getLower(), Math.min(i.iso.getUpper(), s));
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF);
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, t);
            b.set(CaptureRequest.SENSOR_SENSITIVITY, s);
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, capture && lxShortFrame() && t > i.exp.getUpper() ? 33333333L : Math.max(t, 33333333L));
        }
        // white balance
        int[] presets = {CameraMetadata.CONTROL_AWB_MODE_AUTO, CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT, CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,
                CameraMetadata.CONTROL_AWB_MODE_SHADE, CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT, CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT};
        if (wbMode == 6 && i.manualWb && lastTransform != null) {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF);
            b.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX);
            b.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, lastTransform);
            b.set(CaptureRequest.COLOR_CORRECTION_GAINS, kelvinGains(kelvin));
        } else {
            int m = wbMode >= 1 && wbMode <= 5 && has(i.awbModes, presets[wbMode]) ? presets[wbMode] : CameraMetadata.CONTROL_AWB_MODE_AUTO;
            b.set(CaptureRequest.CONTROL_AWB_MODE, m);
            if (lock && m == CameraMetadata.CONTROL_AWB_MODE_AUTO) b.set(CaptureRequest.CONTROL_AWB_LOCK, true);
        }
        // focus
        if (i.minFocus <= 0) { /* fixed focus */ }
        else if (capture && ovFocus >= 0 && i.manual) { // focus sweep
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF);
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, Math.max(0f, Math.min(i.minFocus, ovFocus)));
        } else if (afMode == 2) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF);
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, Math.max(0f, Math.min(i.minFocus, focusDiopt)));
        } else if (afMode == 1) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO); // lens holds position until triggered
            if (afRegion != null && afMode == 1) { b.set(CaptureRequest.CONTROL_AF_REGIONS, afRegion); b.set(CaptureRequest.CONTROL_AE_REGIONS, afRegion); }
        } else {
            b.set(CaptureRequest.CONTROL_AF_MODE, mode == VIDEO ? CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO : CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        }
        // zoom
        float z = capture ? capZoom : halZoom(zoom);
        if (Build.VERSION.SDK_INT >= 30 && i.zoomApi) b.set(CaptureRequest.CONTROL_ZOOM_RATIO, Math.max(i.zoomMin, Math.min(i.zoomMax, z)));
        else if (i.active != null && z > 1.001f) {
            int cw = Math.round(i.active.width() / z), chh = Math.round(i.active.height() / z);
            int x = (i.active.width() - cw) / 2, y = (i.active.height() - chh) / 2;
            b.set(CaptureRequest.SCALER_CROP_REGION, new Rect(x, y, x + cw, y + chh));
        }
        if (capture && stack && rawFrames) {   // optional: frames without ISP noise reduction / sharpening (softer preview while shooting)
            if (i.hasNrOff) b.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_OFF);
            else if (i.hasNrMin) b.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL);
            if (i.hasEdgeOff) b.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF);
        }
        if (capture && mode == ASTRO && i.hasOis) b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF);
        if (capture && useRaw && i.hasLsm) b.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON);
    }

    /** Approximate RGB gains neutralising a black-body illuminant of the given colour temperature. */
    static RggbChannelVector kelvinGains(int k) {
        double t = k / 100.0, r, g, bl;
        if (t <= 66) { r = 255; g = 99.4708025861 * Math.log(t) - 161.1195681661; bl = t <= 19 ? 0 : 138.5177312231 * Math.log(t - 10) - 305.0447927307; }
        else { r = 329.698727446 * Math.pow(t - 60, -0.1332047592); g = 288.1221695283 * Math.pow(t - 60, -0.0755148492); bl = 255; }
        r = Math.max(1, Math.min(255, r)); g = Math.max(1, Math.min(255, g)); bl = Math.max(1, Math.min(255, bl));
        float gr = (float) (g / r), gb = (float) (g / bl); float mn = Math.min(1f, Math.min(gr, gb));
        return new RggbChannelVector(gr / mn, 1f / mn, 1f / mn, gb / mn);
    }

    /** Tap-to-focus at normalised sensor coordinates (0..1 of the zoomed field of view). */
    void focusAt(final float xs, final float ys) {
        camH.post(new Runnable() { public void run() {
            if (sess == null || info.active == null || info.minFocus <= 0) return;
            try {
                Rect a = info.active; int w = a.width(), h = a.height();
                float fx = xs, fy = ys;
                if (!(Build.VERSION.SDK_INT >= 30 && info.zoomApi)) { float z = halZoom(zoom); fx = 0.5f + (xs - 0.5f) / z; fy = 0.5f + (ys - 0.5f) / z; }
                int rw = w / 10, rh = h / 10;
                int x = Math.max(0, Math.min(w - rw, Math.round(fx * w) - rw / 2)), y = Math.max(0, Math.min(h - rh, Math.round(fy * h) - rh / 2));
                afRegion = new MeteringRectangle[]{new MeteringRectangle(x, y, rw, rh, MeteringRectangle.METERING_WEIGHT_MAX)};
                afMode = 1;
                applyPreview();
                CaptureRequest.Builder b = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                b.addTarget(previewSurface); fill(b, false);
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START);
                sess.capture(b.build(), null, camH);
            } catch (Throwable t) { cb.onNote("AF: " + t.getMessage()); }
        } });
    }

    // ------------------------------------------------------------------ still / burst capture
    private static int even(float v) { return Math.max(2, ((int) v) & ~1); }

    /** Fraction of the preview field of view that will actually be captured/processed (centered). */
    float roiFraction() {
        if (info == null || mode != LUCKY) return 1f;
        Size s = info.yuv; float c = Math.max(1f, zoom / (zoom < 1 ? zoom : nativeBelow(zoom)));
        double px = (s.getWidth() / c) * (double) (s.getHeight() / c);
        return px > 2200000.0 ? (float) Math.sqrt(2200000.0 / px) : 1f;
    }

    /**
     * Capture a sequence into a session folder.
     * ev: per-frame exposure offsets in EV (HDR bracketing) or null. focusSweep: per-frame focus in diopters or null.
     */
    void startCapture(final int frames, final long interval, final File dir, final int rotation, final String modeName, final float[] ev, final float[] focusSweep) {
        camH.post(new Runnable() { public void run() {
            if (busy || sess == null || reader == null) return;
            try {
                int W = reader.getWidth(), H = reader.getHeight();
                // Frames are taken at the lens' own (native) magnification and cropped: the camera's digital zoom would hand us
                // frames it has already enlarged, smoothed and re-sharpened ("oil painting" look), useless for super-resolution.
                // The preview briefly leaves its zoom meanwhile; the UI covers that with a frozen frame (see captureZoom()).
                float z = zoom, R = (z < 1f && !useRaw) ? z : nativeBelow(z);
                capZoom = captureZoom();
                float c = Math.max(1f, z / R);
                int cw = even(W / c), chh = even(H / c);
                if (mode == LUCKY && (long) cw * chh > 2200000L) { float f = (float) Math.sqrt(2200000.0 / ((double) cw * chh)); cw = even(cw * f); chh = even(chh * f); }
                float mf = c > 1.001f || mode == LUCKY ? 1.4f : 1f;
                int rw = even(Math.min(W, Math.max(cw * mf, Math.min(W, 640)))), rh = even(Math.min(H, Math.max(chh * mf, Math.min(H, 480))));
                roiX = ((W - rw) / 2) & ~1; roiY = ((H - rh) / 2) & ~1;
                Session s = new Session();
                s.dir = dir; dir.mkdirs();
                s.type = useRaw ? Session.BAYER : Session.YUV; s.w = rw; s.h = rh; s.rot = rotation; s.mode = modeName; s.zoom = z; s.up = 1f;
                s.cropX = ((rw - cw) / 2) & ~1; s.cropY = ((rh - chh) / 2) & ~1; s.cropW = cw; s.cropH = chh;
                s.fullW = W; s.fullH = H; s.roiX = roiX; s.roiY = roiY;
                if (focusSweep != null) s.focus = focusSweep;
                float[] fl = info.ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS); SizeF ss = info.ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
                if (fl != null && fl.length > 0 && ss != null) { s.focalMm = fl[0]; s.sensorWmm = Math.max(ss.getWidth(), ss.getHeight()) * rw / (float) W / Math.max(1f, capZoom); }
                long need = s.frameBytes() * Math.min(frames, 400) + (64L << 20);
                if (dir.getUsableSpace() < need) { cb.onCaptured(null, Ui.s("Not enough free storage", "Spazio libero insufficiente")); return; }
                ses = s; rot = rotation; total = frames; saved = 0; written = 0; submitted = 0; inFlight = 0; failed = 0; intervalMs = interval;
                firstResult = null; results.clear(); dng = useRaw && mode == PHOTO;
                manual = manualNext; manualNext = false;
                hdrEv = ev; sweep = focusSweep; ovExp = 0; compT = 0; capExp = 0; ovFocus = -1; locks = false; stream = false;
                busy = true;
                // 1) switch the repeating request to the capture configuration (same lens / zoom as the frames to come)
                boolean lensChange = Math.abs(capZoom - halZoom(zoom)) > 0.01f;
                applyPreview();
                camH.postDelayed(new Runnable() { public void run() { lockFocusThenGo(); } }, lensChange ? 550 : 90);
            } catch (Throwable t) { busy = false; cb.onCaptured(null, "capture: " + t); }
        } });
    }

    /** 2) freeze the focus where it is (AF trigger in continuous mode = focus lock), then 3) lock AE/AWB and shoot. */
    private void lockFocusThenGo() {
        if (!busy || sess == null) return;
        try {
            if (afMode == 0 && info.minFocus > 0 && sweep == null) {
                CaptureRequest.Builder b = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                b.addTarget(previewSurface); fill(b, true);
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START);
                lastAf = 0;
                sess.capture(b.build(), metaCb, camH);
                final long end = System.currentTimeMillis() + 1800;
                camH.postDelayed(new Runnable() { public void run() {
                    if (!busy) return;
                    if (lastAf == CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED || lastAf == CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED || System.currentTimeMillis() > end) go();
                    else camH.postDelayed(this, 60);
                } }, 150);
            } else go();
        } catch (Throwable t) { finish("focus lock: " + t); }
    }

    private void go() {
        if (!busy || sess == null) return;
        try {
            baseExp = effExp(); baseIso = (expAuto && isoAuto) ? lastIso : isoAuto ? softIso : iso;
            locks = true;
            if (manual) { applyPreview(); cb.onProgress(0, total); return; }
            boolean fast = effExp() <= 150000000L && !useRaw && hdrEv == null && sweep == null;
            if (fast && (mode == SR || mode == LUCKY)) {     // continuous stream: identical settings for every frame
                stream = true; applyPreview();
                camH.postDelayed(new Runnable() { public void run() { // watchdog: no frame delivered -> fall back to single captures
                    if (busy && stream && written == 0) { stream = false; applyPreview(); try { sess.stopRepeating(); } catch (Throwable t) { /* ignore */ } pump(); }
                } }, 3500);
            }
            else if (sweep != null) { applyPreview(); stepSweep(); }
            else { applyPreview(); camH.postDelayed(new Runnable() { public void run() { if (!busy) return; try { sess.stopRepeating(); } catch (Throwable t) { /* ignore */ } pump(); } }, 120); }
        } catch (Throwable t) { finish("capture: " + t); }
    }

    /** Stop an open-ended (bulb) sequence after the frames already requested. */
    /** Manual sequence: take one frame now. */
    void snap() { camH.post(new Runnable() { public void run() { if (busy && manual && locks && inFlight == 0 && sess != null) try { shoot(true); } catch (Throwable t) { finish("capture: " + t); } } }); }

    void stopCapture() { camH.post(new Runnable() { public void run() { if (busy && manual && submitted == 0) { finish(Ui.s("Cancelled", "Annullato")); return; } if (busy) { total = Math.max(1, stream ? Math.max(1, written) : Math.max(1, submitted)); if (saved >= total) finish(null); } } }); }

    boolean isBusy() { return busy; }

    /** Zoom ratio the HAL is actually asked for (preview, or the capture in progress). */
    float shownZoom() {
        if (info == null) return 1f;
        if (busy) return capZoom;
        return halZoom(zoom);
    }

    private final Runnable pumpR = new Runnable() { public void run() { pump(); } };

    private void setBracket(int index) {
        if (hdrEv == null || !info.manual || index >= hdrEv.length) { ovExp = 0; return; }
        double f = Math.pow(2, hdrEv[index]);
        double t = baseExp * f, sI = baseIso;
        double limit = Math.max(baseExp, 66000000.0);           // do not lengthen beyond what can be hand-held: use ISO instead
        if (t > limit) { sI = baseIso * t / limit; t = limit; }
        if (sI > info.iso.getUpper()) { t = t * sI / info.iso.getUpper(); sI = info.iso.getUpper(); }
        if (t < info.exp.getLower()) { sI = sI * t / info.exp.getLower(); t = info.exp.getLower(); }
        ovExp = Math.max(info.exp.getLower(), Math.min(info.exp.getUpper(), (long) t));
        ovIso = (int) Math.max(info.iso.getLower(), Math.min(info.iso.getUpper(), Math.round(sI)));
    }

    private void shoot(boolean withPreview) throws Exception {
        CaptureRequest.Builder b; boolean longReal = lxVariant == 3 && info != null && info.exp != null && !expAuto && expNs > info.exp.getUpper();
        try { b = dev.createCaptureRequest(longReal ? CameraDevice.TEMPLATE_MANUAL : CameraDevice.TEMPLATE_STILL_CAPTURE); } catch (Throwable t) { b = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE); }
        b.addTarget(reader.getSurface());
        if (withPreview) b.addTarget(previewSurface);
        fill(b, true);
        sess.capture(b.build(), burstCb, camH);
        submitted++; inFlight++;
    }

    private void pump() {
        if (!busy || stream || manual || sess == null) return;
        try {
            boolean slow = effExp() > 200000000L || useRaw || hdrEv != null;
            while (submitted < total && inFlight < (slow ? 1 : 2)) {
                setBracket(submitted);
                shoot(false);
                if (intervalMs > 0) break;
            }
        } catch (Throwable t) { finish("capture: " + t); }
    }

    /** Focus stacking: move the lens, let it settle on the preview stream, then take the frame. */
    private void stepSweep() {
        if (!busy || sess == null || sweep == null || submitted >= total) return;
        try {
            ovFocus = sweep[Math.min(sweep.length - 1, submitted)];
            applyPreview();
            camH.postDelayed(new Runnable() { public void run() { if (!busy) return; try { shoot(true); } catch (Throwable t) { finish("capture: " + t); } } }, submitted == 0 ? 600 : 280);
        } catch (Throwable t) { finish("capture: " + t); }
    }

    private final CameraCaptureSession.CaptureCallback burstCb = new CameraCaptureSession.CaptureCallback() {
        @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest rq, TotalCaptureResult r) {
            if (firstResult == null) firstResult = r;
            Long ce = r.get(CaptureResult.SENSOR_EXPOSURE_TIME); if (ce != null) capExp = ce;
            Long ts = r.get(CaptureResult.SENSOR_TIMESTAMP);
            if (dng && ts != null) synchronized (results) { results.put(ts, r); results.notifyAll(); }
        }
        @Override public void onCaptureFailed(CameraCaptureSession s, CaptureRequest rq, CaptureFailure f) {
            inFlight = Math.max(0, inFlight - 1); submitted = Math.max(0, submitted - 1);
            if (++failed > 6) finish(Ui.s("Capture failed", "Scatto non riuscito")); else if (sweep != null) stepSweep(); else pump();
        }
    };

    private final ImageReader.OnImageAvailableListener imgListener = new ImageReader.OnImageAvailableListener() {
        @Override public void onImageAvailable(ImageReader r) {
            Image img = null; String err = null; boolean wrote = false;
            try {
                img = r.acquireNextImage();
                if (img == null) return;
                if (!busy || written >= total) return;
                if (dng) writeDng(img);
                writeFrame(img, written);
                written++;
                wrote = true;
            } catch (Throwable t) { err = "save: " + t; }
            finally { if (img != null) img.close(); }
            if (!wrote && err == null) return;
            final String e = err; final int wn = written;
            camH.post(new Runnable() { public void run() {
                if (!busy) return;
                if (e != null) { finish(e); return; }
                saved = Math.max(saved, wn); if (!stream) inFlight = Math.max(0, inFlight - 1);
                cb.onProgress(saved, total);
                if (saved >= total) finish(null);
                else if (!stream) { if (sweep != null) stepSweep(); else if (intervalMs > 0) camH.postDelayed(pumpR, intervalMs); else pump(); }
            } });
        }
    };

    private void writeFrame(Image img, int index) throws Exception {
        Session s = ses; int w = s.w, h = s.h;
        int need = (int) s.frameBytes();
        if (fbuf == null || fbuf.length < need) fbuf = new byte[need];
        Image.Plane[] pl = img.getPlanes();
        if (s.type == Session.BAYER) {
            ByteBuffer b = pl[0].getBuffer(); int rs = pl[0].getRowStride();
            for (int y = 0; y < h; y++) { b.position((roiY + y) * rs + roiX * 2); b.get(fbuf, y * w * 2, w * 2); }
        } else {
            ByteBuffer b = pl[0].getBuffer(); int rs = pl[0].getRowStride();
            for (int y = 0; y < h; y++) { b.position((roiY + y) * rs + roiX); b.get(fbuf, y * w, w); }
            int cw = w / 2, chh = h / 2, off = w * h;
            for (int c = 1; c <= 2; c++) {
                ByteBuffer cb2 = pl[c].getBuffer(); int crs = pl[c].getRowStride(), ps = pl[c].getPixelStride();
                if (ps == 1) { for (int y = 0; y < chh; y++) { cb2.position((roiY / 2 + y) * crs + roiX / 2); cb2.get(fbuf, off + y * cw, cw); } }
                else {
                    int len = (cw - 1) * ps + 1;
                    if (tmp == null || tmp.length < len) tmp = new byte[len];
                    for (int y = 0; y < chh; y++) {
                        cb2.position((roiY / 2 + y) * crs + (roiX / 2) * ps);
                        cb2.get(tmp, 0, Math.min(len, cb2.remaining()));
                        int o = off + y * cw;
                        for (int x = 0; x < cw; x++) fbuf[o + x] = tmp[x * ps];
                    }
                }
                off += cw * chh;
            }
        }
        FileOutputStream o = new FileOutputStream(s.frame(index));
        try { o.write(fbuf, 0, need); } finally { o.close(); }
    }

    private void writeDng(Image img) {
        try {
            TotalCaptureResult r = null; long end = System.currentTimeMillis() + 3000;
            synchronized (results) {
                while ((r = results.get(img.getTimestamp())) == null && System.currentTimeMillis() < end) results.wait(100);
            }
            if (r == null) r = firstResult;
            if (r == null) return;
            String name = "UZ_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".dng";
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name); v.put(MediaStore.MediaColumns.MIME_TYPE, "image/x-adobe-dng");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/UltraZoom");
            Uri u = ctx.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            OutputStream os = ctx.getContentResolver().openOutputStream(u);
            DngCreator d = new DngCreator(info.ch, r);
            try {
                d.setOrientation(rot == 90 ? 6 : rot == 180 ? 3 : rot == 270 ? 8 : 1);
                d.writeImage(os, img);
            } finally { d.close(); os.close(); }
            cb.onNote("DNG " + name);
        } catch (Throwable t) { cb.onNote("DNG: " + t.getMessage()); }
    }

    private void finish(String err) {
        if (!busy) return;
        busy = false; stream = false; locks = false; ovExp = 0; ovFocus = -1; manual = false;
        boolean unlock = afMode == 0 && info.minFocus > 0 && sweep == null;
        hdrEv = null; sweep = null;
        File dir = ses.dir;
        try {
            Session s = ses; s.n = Math.max(saved, written); saved = s.n;
            TotalCaptureResult r = firstResult != null ? firstResult : lastResult;
            if (r != null) {
                Long e = r.get(CaptureResult.SENSOR_EXPOSURE_TIME); Integer i = r.get(CaptureResult.SENSOR_SENSITIVITY);
                s.expNs = e == null ? 0 : e; s.iso = i == null ? 0 : i;
                if (s.type == Session.BAYER) rawMeta(s, r);
            }
            s.info = info.label; s.focalMm = s.focalMm; 
            if (saved > 0) s.save();
        } catch (Throwable t) { if (err == null) err = "meta: " + t; }
        try {
            if (unlock && sess != null) { // release the focus lock
                CaptureRequest.Builder b = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                b.addTarget(previewSurface); fill(b, false);
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL);
                sess.capture(b.build(), null, camH);
            }
        } catch (Throwable t) { /* ignore */ }
        applyPreview();
        cb.onCaptured(saved > 0 && err == null ? dir : null, saved > 0 ? err : (err == null ? "no frames" : err));
    }

    private void rawMeta(Session s, TotalCaptureResult r) {
        CameraCharacteristics ch = info.ch;
        Integer cfa = ch.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT);
        s.cfa = cfa == null || cfa > 3 ? 0 : cfa;
        BlackLevelPattern blp = ch.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN);
        if (blp != null) for (int y = 0; y < 2; y++) for (int x = 0; x < 2; x++) s.black[y * 2 + x] = blp.getOffsetForIndex(x, y);
        float[] dyn = r.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL);
        if (dyn != null && dyn.length == 4) System.arraycopy(dyn, 0, s.black, 0, 4);
        Integer wl = r.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL);
        if (wl == null) wl = ch.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL);
        s.white = wl == null ? 1023 : wl;
        RggbChannelVector g = r.get(CaptureResult.COLOR_CORRECTION_GAINS);
        if (g != null) s.wb = new float[]{g.getRed(), 0.5f * (g.getGreenEven() + g.getGreenOdd()), g.getBlue()};
        ColorSpaceTransform t = r.get(CaptureResult.COLOR_CORRECTION_TRANSFORM);
        if (t != null) {
            float[] m = new float[9]; boolean ok = true;
            for (int row = 0; row < 3; row++) {
                float sum = 0;
                for (int col = 0; col < 3; col++) { m[row * 3 + col] = t.getElement(col, row).floatValue(); sum += m[row * 3 + col]; }
                if (sum < 0.5f || sum > 2f) ok = false;
            }
            if (ok) s.ccm = m;
        }
        Boolean applied = ch.get(CameraCharacteristics.SENSOR_INFO_LENS_SHADING_APPLIED);
        LensShadingMap lm = r.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP);
        if (lm != null && (applied == null || !applied)) {
            s.lsmW = lm.getColumnCount(); s.lsmH = lm.getRowCount();
            s.lsm = new float[s.lsmW * s.lsmH * 4];
            for (int y = 0; y < s.lsmH; y++) for (int x = 0; x < s.lsmW; x++) for (int c = 0; c < 4; c++) s.lsm[(y * s.lsmW + x) * 4 + c] = lm.getGainFactor(c, x, y);
        }
    }

    // ------------------------------------------------------------------ video
    private MediaRecorder makeRecorder(java.io.FileDescriptor fd, int rotation) throws Exception {
        MediaRecorder r = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(ctx) : new MediaRecorder();
        Size v = info.video != null ? info.video : new Size(1920, 1080);
        if (audio) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER);
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE);
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
        if (fd != null) r.setOutputFile(fd); else r.setOutputFile(new File(ctx.getCacheDir(), "dummy.mp4").getAbsolutePath());
        r.setVideoEncodingBitRate((long) v.getWidth() * v.getHeight() >= 3840L * 2160L ? 72000000 : 36000000);
        r.setVideoFrameRate(30);
        r.setVideoSize(v.getWidth(), v.getHeight());
        r.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
        if (audio) { r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC); r.setAudioEncodingBitRate(128000); r.setAudioSamplingRate(48000); }
        r.setOrientationHint(rotation);
        r.setInputSurface(persist);
        return r;
    }

    void toggleVideo(final int rotation) {
        camH.post(new Runnable() { public void run() {
            if (sess == null || persist == null) return;
            if (!recording) {
                try {
                    String name = "UZ_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".mp4";
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, name); v.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/UltraZoom"); v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                    videoUri = ctx.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
                    videoFd = ctx.getContentResolver().openFileDescriptor(videoUri, "rw");
                    rec = makeRecorder(videoFd.getFileDescriptor(), rotation);
                    rec.prepare();
                    recording = true; applyPreview(); rec.start();
                    cb.onVideo(true, null);
                } catch (Throwable t) { recording = false; finishVideoFile(false); applyPreview(); cb.onError("video: " + t.getMessage()); }
            } else {
                boolean ok = true;
                try { sess.stopRepeating(); } catch (Throwable t) { /* ignore */ }
                try { rec.stop(); } catch (Throwable t) { ok = false; }
                try { rec.release(); } catch (Throwable t) { /* ignore */ } rec = null;
                recording = false;
                Uri u = videoUri; finishVideoFile(ok);
                applyPreview();
                cb.onVideo(false, ok ? u : null);
            }
        } });
    }

    private void finishVideoFile(boolean ok) {
        try { if (videoFd != null) videoFd.close(); } catch (Throwable t) { /* ignore */ } videoFd = null;
        if (videoUri != null) {
            try {
                if (ok) { ContentValues v = new ContentValues(); v.put(MediaStore.MediaColumns.IS_PENDING, 0); ctx.getContentResolver().update(videoUri, v, null, null); }
                else ctx.getContentResolver().delete(videoUri, null, null);
            } catch (Throwable t) { /* ignore */ }
        }
        videoUri = null;
    }
}
