package app.ultrazoom.sr;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.ColorSpaceTransform;
import android.hardware.camera2.params.RggbChannelVector;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Size;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Locale;

/**
 * One measurement picture for the spectroscopy section: frame the sample inside the square and press MEASURE.
 * FIXED SETTINGS keeps exposure time, sensitivity and white balance identical from one measurement to the next (also on other days):
 * that is what makes colour measurements comparable. The values are stored the moment FIXED is switched on.
 * Own small camera code; the main camera of the app is not involved.
 */
public class SnapActivity extends Activity implements TextureView.SurfaceTextureListener {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private HandlerThread camT; private Handler camH;
    private TextureView tv; private Over ov; private Ui.LedButton fixBtn, torchBtn, goBtn;
    private CameraDevice dev; private CameraCaptureSession sess; private ImageReader reader; private Surface pvSurface;
    private String camId; private Size pv, jpg; private int sensorOri = 90; private boolean opening, manualOk, flashOk, torch, fixed, pending;
    private long fxExp; private int fxIso; private float[] fxGain; private int[] fxMat;   // the stored settings
    private volatile long curExp; private volatile int curIso; private volatile TotalCaptureResult last;
    private float area = 0.1f; private String warn = "";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        getWindow().setStatusBarColor(0xFF000000); getWindow().setNavigationBarColor(0xFF000000); getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        area = getIntent().getFloatExtra("area", 0.1f); loadFixed(); torch = Ui.prefs(this).getBoolean("snapTorch", false);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(0xFF000000);
        FrameLayout box = new FrameLayout(this); tv = new TextureView(this); tv.setSurfaceTextureListener(this); ov = new Over();
        int w = getResources().getDisplayMetrics().widthPixels; chooseCamera(); int h = pv == null ? w * 4 / 3 : Math.round(w * (float) pv.getWidth() / pv.getHeight());
        box.addView(tv, new FrameLayout.LayoutParams(w, h, Gravity.CENTER)); box.addView(ov, new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
        root.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout row = new LinearLayout(this);
        torchBtn = btn(Ui.s("LIGHT", "LUCE"), "", new Runnable() { public void run() { if (!flashOk) { warn = Ui.s("This camera has no light", "Questa fotocamera non ha la luce"); ov.invalidate(); return; } torch = !torch; Ui.prefs(SnapActivity.this).edit().putBoolean("snapTorch", torch).apply(); repeat(); refresh(); } });
        fixBtn = btn(Ui.s("SETTINGS", "SETTAGGI"), "", new Runnable() { public void run() { toggleFixed(); } });
        goBtn = btn(Ui.s("MEASURE", "MISURA"), "\u25C9", new Runnable() { public void run() { shoot(); } });
        row.addView(btn("\u25C4", Ui.s("BACK", "INDIETRO"), new Runnable() { public void run() { finish(); } }), new LinearLayout.LayoutParams(0, Ui.dp(58), 0.8f));
        row.addView(torchBtn, new LinearLayout.LayoutParams(0, Ui.dp(58), 0.9f)); row.addView(fixBtn, new LinearLayout.LayoutParams(0, Ui.dp(58), 1.2f)); row.addView(goBtn, new LinearLayout.LayoutParams(0, Ui.dp(58), 1.4f));
        root.addView(row, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root); refresh();
    }

    private Ui.LedButton btn(String cap, String val, final Runnable a) {
        Ui.LedButton b = new Ui.LedButton(this, cap, val); b.showLed = false;
        b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { a.run(); } });
        return b;
    }

    private void refresh() { torchBtn.set(torch ? "ON" : "OFF", torch); fixBtn.set(fixed ? Ui.s("FIXED", "FISSI") : "AUTO", fixed); ov.invalidate(); }

    // ------------------------------------------------------------------ stored settings
    private void loadFixed() {
        fixed = false; String s = Ui.prefs(this).getString("snapFix", "");
        try { String[] p = s.split(";"); if (p.length < 24) return; fxExp = Long.parseLong(p[0]); fxIso = Integer.parseInt(p[1]); fxGain = new float[4]; for (int k = 0; k < 4; k++) fxGain[k] = Float.parseFloat(p[2 + k]); fxMat = new int[18]; for (int k = 0; k < 18; k++) fxMat[k] = Integer.parseInt(p[6 + k]); fixed = fxExp > 0 && fxIso > 0; }
        catch (Throwable t) { fixed = false; }
    }

    /** AUTO -> FIXED: keep what the camera is using right now, from now on and in the next sessions. FIXED -> AUTO: forget it. */
    private void toggleFixed() {
        if (fixed) { fixed = false; Ui.prefs(this).edit().remove("snapFix").apply(); warn = Ui.s("Automatic exposure and white balance", "Esposizione e bianco automatici"); repeat(); refresh(); return; }
        if (!manualOk) { warn = Ui.s("This camera does not allow fixed settings", "Questa fotocamera non permette settaggi fissi"); ov.invalidate(); return; }
        TotalCaptureResult r = last; if (r == null) return;
        try {
            Long e = r.get(CaptureResult.SENSOR_EXPOSURE_TIME); Integer i = r.get(CaptureResult.SENSOR_SENSITIVITY); RggbChannelVector g = r.get(CaptureResult.COLOR_CORRECTION_GAINS); ColorSpaceTransform m = r.get(CaptureResult.COLOR_CORRECTION_TRANSFORM);
            if (e == null || i == null || g == null || m == null) { warn = Ui.s("The camera does not report its settings", "La fotocamera non comunica i suoi settaggi"); ov.invalidate(); return; }
            fxExp = e; fxIso = i; fxGain = new float[]{g.getRed(), g.getGreenEven(), g.getGreenOdd(), g.getBlue()}; fxMat = new int[18]; m.copyElements(fxMat, 0);
            StringBuilder s = new StringBuilder().append(fxExp).append(';').append(fxIso); for (float v : fxGain) s.append(';').append(v); for (int v : fxMat) s.append(';').append(v);
            Ui.prefs(this).edit().putString("snapFix", s.toString()).apply(); fixed = true; warn = Ui.s("Settings fixed: every measurement from now on uses them", "Settaggi fissati: da ora ogni misura usa questi"); repeat(); refresh();
        } catch (Throwable t) { warn = String.valueOf(t.getMessage()); ov.invalidate(); }
    }

    // ------------------------------------------------------------------ camera
    private void chooseCamera() {
        try {
            CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
            for (String id : cm.getCameraIdList()) { Integer f = cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING); if (f != null && f == CameraCharacteristics.LENS_FACING_BACK) { camId = id; break; } }
            if (camId == null) return;
            CameraCharacteristics ch = cm.getCameraCharacteristics(camId); StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP); if (map == null) { camId = null; return; }
            Integer so = ch.get(CameraCharacteristics.SENSOR_ORIENTATION); if (so != null) sensorOri = so; Boolean fl = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE); flashOk = fl != null && fl;
            int[] caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES); boolean ms = false, mp = false; if (caps != null) for (int c : caps) { if (c == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) ms = true; if (c == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING) mp = true; } manualOk = ms && mp;
            Size best = null, any = null;   // 4:3, longer side 1600..2800: plenty for a colour measurement, quick to handle
            for (Size z : map.getOutputSizes(ImageFormat.JPEG)) { if (any == null || (long) z.getWidth() * z.getHeight() > (long) any.getWidth() * any.getHeight()) any = z; if (Math.abs(z.getWidth() / (double) z.getHeight() - 4.0 / 3) > 0.02 || z.getWidth() < 1600 || z.getWidth() > 2800) continue; if (best == null || z.getWidth() > best.getWidth()) best = z; }
            if (best == null) for (Size z : map.getOutputSizes(ImageFormat.JPEG)) { if (z.getWidth() > 4200 || z.getWidth() < 1000) continue; if (best == null || z.getWidth() < best.getWidth()) best = z; }
            jpg = best != null ? best : any; if (jpg == null) { camId = null; return; }
            double asp = jpg.getWidth() / (double) jpg.getHeight(); Size p = null;
            for (Size z : map.getOutputSizes(SurfaceTexture.class)) { if (Math.abs(z.getWidth() / (double) z.getHeight() - asp) > 0.02 || z.getWidth() > 1600) continue; if (p == null || z.getWidth() > p.getWidth()) p = z; }
            if (p == null) for (Size z : map.getOutputSizes(SurfaceTexture.class)) { if (z.getWidth() > 1600) continue; if (p == null || z.getWidth() > p.getWidth()) p = z; }
            pv = p;
        } catch (Throwable t) { camId = null; }
    }

    private void openCam() {
        if (dev != null || opening || camId == null || pv == null || !tv.isAvailable() || camH == null) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { warn = Ui.s("Camera permission missing", "Manca il permesso per la fotocamera"); ov.invalidate(); return; }
        opening = true;
        try {
            reader = ImageReader.newInstance(jpg.getWidth(), jpg.getHeight(), ImageFormat.JPEG, 2);
            reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() { public void onImageAvailable(ImageReader r) { saveImage(r); } }, camH);
            ((CameraManager) getSystemService(CAMERA_SERVICE)).openCamera(camId, new CameraDevice.StateCallback() {
                public void onOpened(CameraDevice d) { dev = d; opening = false; startSession(); }
                public void onDisconnected(CameraDevice d) { opening = false; d.close(); dev = null; }
                public void onError(CameraDevice d, int e) { opening = false; d.close(); dev = null; fail(Ui.s("Camera error ", "Errore fotocamera ") + e); }
            }, camH);
        } catch (Throwable t) { opening = false; fail(String.valueOf(t.getMessage())); }
    }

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

    /** Exposure, white balance and light for preview and picture alike. */
    private void common(CaptureRequest.Builder b) {
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO); b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        if (fixed && manualOk && fxGain != null && fxMat != null) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF); b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, fxExp); b.set(CaptureRequest.SENSOR_SENSITIVITY, fxIso);
            b.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF); b.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX);
            b.set(CaptureRequest.COLOR_CORRECTION_GAINS, new RggbChannelVector(fxGain[0], fxGain[1], fxGain[2], fxGain[3])); b.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, new ColorSpaceTransform(fxMat));
        } else { b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON); b.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO); }
        b.set(CaptureRequest.FLASH_MODE, torch && flashOk ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
    }

    private void repeat() {
        final Handler h = camH; if (h == null) return;
        h.post(new Runnable() { public void run() {
            try {
                if (sess == null || dev == null) return; CaptureRequest.Builder b = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW); b.addTarget(pvSurface); common(b);
                sess.setRepeatingRequest(b.build(), new CameraCaptureSession.CaptureCallback() {
                    @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest rq, TotalCaptureResult r) {
                        last = r; Long e = r.get(CaptureResult.SENSOR_EXPOSURE_TIME); Integer i = r.get(CaptureResult.SENSOR_SENSITIVITY);
                        if (e != null && i != null && (e != curExp || i != curIso)) { curExp = e; curIso = i; ov.postInvalidate(); }
                    }
                }, h);
            } catch (Throwable t) { fail(String.valueOf(t.getMessage())); }
        } });
    }

    private void closeCam() {
        try { if (sess != null) sess.close(); } catch (Throwable t) { /* closing */ } sess = null;
        try { if (dev != null) dev.close(); } catch (Throwable t) { /* closing */ } dev = null;
        try { if (reader != null) reader.close(); } catch (Throwable t) { /* closing */ } reader = null; opening = false; pending = false;
    }

    private void fail(final String m) { ui.post(new Runnable() { public void run() { warn = m; pending = false; ov.invalidate(); } }); }

    private void shoot() {
        if (pending || sess == null || dev == null || camH == null) return; pending = true; ov.invalidate();
        camH.post(new Runnable() { public void run() {
            try {
                CaptureRequest.Builder b = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE); b.addTarget(reader.getSurface()); common(b);
                b.set(CaptureRequest.JPEG_ORIENTATION, 0); b.set(CaptureRequest.JPEG_QUALITY, (byte) 97);
                sess.capture(b.build(), new CameraCaptureSession.CaptureCallback() { @Override public void onCaptureFailed(CameraCaptureSession s, CaptureRequest r, CaptureFailure f) { fail(Ui.s("Picture not taken", "Foto non riuscita")); } }, camH);
            } catch (Throwable t) { fail(String.valueOf(t.getMessage())); }
        } });
    }

    /** Store the picture upright (as seen on the screen) and hand it back to the spectroscopy screen. */
    private void saveImage(ImageReader r) {
        Image im = null;
        try {
            im = r.acquireNextImage(); if (im == null) return;
            ByteBuffer bb = im.getPlanes()[0].getBuffer(); byte[] data = new byte[bb.remaining()]; bb.get(data);
            Bitmap bm = BitmapFactory.decodeByteArray(data, 0, data.length); if (bm == null) throw new Exception("decode");
            if (sensorOri % 360 != 0) { Matrix m = new Matrix(); m.postRotate(sensorOri); Bitmap rot = Bitmap.createBitmap(bm, 0, 0, bm.getWidth(), bm.getHeight(), m, false); if (rot != bm) bm.recycle(); bm = rot; }
            File dir = new File(getFilesDir(), "spsnaps"); dir.mkdirs(); File[] old = dir.listFiles(); if (old != null && old.length > 12) { Arrays.sort(old); for (int k = 0; k < old.length - 12; k++) old[k].delete(); }
            final File f = new File(dir, "m_" + System.currentTimeMillis() + ".jpg"); FileOutputStream os = new FileOutputStream(f); bm.compress(Bitmap.CompressFormat.JPEG, 97, os); os.close(); bm.recycle();
            final String note = (fixed ? Ui.s("fixed ", "fissi ") : "auto ") + expText(fixed ? fxExp : curExp) + " ISO " + (fixed ? fxIso : curIso) + (torch ? Ui.s(" light", " luce") : "");
            ui.post(new Runnable() { public void run() { Intent i = new Intent(); i.putExtra("file", f.getPath()); i.putExtra("note", note); i.putExtra("fixed", fixed); setResult(RESULT_OK, i); finish(); } });
        } catch (Throwable t) { fail(Ui.s("Picture not saved: ", "Foto non salvata: ") + t.getMessage()); }
        finally { if (im != null) im.close(); }
    }

    private static String expText(long ns) { if (ns <= 0) return "-"; double s = ns / 1e9; return s >= 0.4 ? String.format(Locale.US, "%.1f s", s) : "1/" + Math.round(1 / s) + " s"; }

    @Override protected void onResume() {
        super.onResume(); camT = new HandlerThread("snap-cam"); camT.start(); camH = new Handler(camT.getLooper());
        if (camId == null) warn = Ui.s("No camera available", "Nessuna fotocamera disponibile");
        openCam(); ui.postDelayed(new Runnable() { public void run() { openCam(); } }, 400);
    }

    @Override protected void onPause() { super.onPause(); final HandlerThread t = camT; if (camH != null) camH.post(new Runnable() { public void run() { closeCam(); t.quitSafely(); } }); camH = null; camT = null; }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { openCam(); }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) { if (pv != null) try { s.setDefaultBufferSize(pv.getWidth(), pv.getHeight()); } catch (Throwable t) { /* surface gone */ } }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { final Handler h = camH; if (h != null) h.post(new Runnable() { public void run() { closeCam(); } }); return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture s) { }

    private final class Over extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Over() { super(SnapActivity.this); }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight(); p.setTypeface(Ui.MONO);
            if (area < 1f) {   // the square that will be measured
                float side = Math.min(w, h) * area, x0 = (w - side) / 2, y0 = (h - side) / 2;
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Ui.dp(3)); p.setColor(0xFF000000); c.drawRect(x0, y0, x0 + side, y0 + side, p); p.setStrokeWidth(Ui.dp(1.5f)); p.setColor(Ui.led); c.drawRect(x0, y0, x0 + side, y0 + side, p); p.setStyle(Paint.Style.FILL);
            }
            p.setColor(0xB0000000); c.drawRect(0, 0, w, Ui.dp(52), p);
            p.setColor(0xFFFFFFFF); p.setTextAlign(Paint.Align.LEFT); p.setTextSize(Ui.dp(13));
            c.drawText((fixed ? Ui.s("FIXED  ", "FISSI  ") : "AUTO  ") + expText(fixed ? fxExp : curExp) + "   ISO " + (fixed ? fxIso : curIso), Ui.dp(10), Ui.dp(20), p);
            p.setTextSize(Ui.dp(12)); p.setColor(warn.length() > 0 ? 0xFFFFB060 : Ui.led);
            c.drawText(warn.length() > 0 ? warn : pending ? Ui.s("Measuring\u2026", "Misura in corso\u2026") : Ui.s("Sample inside the square, then MEASURE", "Campione dentro il riquadro, poi MISURA"), Ui.dp(10), Ui.dp(40), p);
        }
    }
}
