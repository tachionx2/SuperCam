package app.ultrazoom.sr;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.Arrays;
import java.util.Locale;
import java.util.Properties;

import app.ultrazoom.sr.core.Mesh;
import app.ultrazoom.sr.core.Render3D;

/** MACRO 3D viewer: focal planes with a vertical slider, all-in-focus image, rotatable 3D relief with adjustable vertical scale. */
public class StackActivity extends Activity {
    private static final float[] ZF = {0.1f, 0.15f, 0.2f, 0.3f, 0.5f, 0.7f, 1f, 1.5f, 2f, 3f, 5f, 7f, 10f, 15f, 20f, 30f, 50f};
    private static final int[] WIDTHS = {0, 5, 10, 20, 50, 100, 200, 500};
    private final Handler ui = new Handler(Looper.getMainLooper());
    private File dir; private String name = "stack";
    private int n, gw, gh, mode = 0, planeIdx, zIdx = 6, wIdx = 0, tab = 0;
    private float[] focus = {}, z; private int[] col; private boolean metric, shade = true, working;
    private float pitch = 0.1f, zBase = 1f, zRange = 1f;
    private Bitmap aif, plane, r3d; private int planeLoaded = -1;
    private float yaw = 0.55f, tilt = -0.95f, zoom3 = 1f, imgScale = 1f, imgX, imgY;
    private V view; private Ui.Dial dial; private Ui.LedButton bPlanes, bAif, b3d, tZ, tW, tShade; private LinearLayout bottom;
    private volatile int gen;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Ui.bg); getWindow().setNavigationBarColor(Ui.bg);
        if (!Ui.dark) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(Ui.bg); root.setFitsSystemWindows(true);
        LinearLayout top = new LinearLayout(this);
        top.addView(btn("\u25C4 CAM", new Runnable() { public void run() { finish(); } }), lp(0, 40, 1));
        bPlanes = btn(Ui.s("PLANES", "PIANI"), new Runnable() { public void run() { setMode(0); } });
        bAif = btn(Ui.s("ALL SHARP", "A FUOCO"), new Runnable() { public void run() { setMode(1); } });
        b3d = btn("3D", new Runnable() { public void run() { setMode(2); } });
        top.addView(bPlanes, lp(0, 40, 1)); top.addView(bAif, lp(0, 40, 1.1f)); top.addView(b3d, lp(0, 40, 0.8f));
        top.addView(btn(Ui.s("EXPORT 3D", "ESPORTA 3D"), new Runnable() { public void run() { export(); } }), lp(0, 40, 1.3f));
        root.addView(top, new LinearLayout.LayoutParams(-1, -2));
        view = new V(this);
        root.addView(view, new LinearLayout.LayoutParams(-1, 0, 1));
        bottom = new LinearLayout(this); bottom.setOrientation(LinearLayout.VERTICAL);
        LinearLayout tr = new LinearLayout(this);
        tZ = new Ui.LedButton(this, Ui.s("Z SCALE", "SCALA Z"), ""); tW = new Ui.LedButton(this, Ui.s("EXPORT WIDTH", "LARGH. EXPORT"), ""); tShade = new Ui.LedButton(this, Ui.s("SHADING", "OMBRE"), "");
        tZ.showLed = tW.showLed = tShade.showLed = false;
        tZ.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (tab == 0) { zIdx = 6; } tab = 0; bind(); refresh(); render(1); } });
        tW.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { tab = 1; bind(); refresh(); } });
        tShade.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { shade = !shade; refresh(); render(1); } });
        tr.addView(tZ, lp(0, 46, 1)); tr.addView(tW, lp(0, 46, 1)); tr.addView(tShade, lp(0, 46, 1));
        dial = new Ui.Dial(this);
        dial.listener = new Ui.Dial.Listener() { public void onPick(int i, boolean user) { if (!user) return; if (tab == 0) { zIdx = i; render(2); ui.removeCallbacks(fine); ui.postDelayed(fine, 250); } else wIdx = i; refresh(); } };
        bottom.addView(tr, new LinearLayout.LayoutParams(-1, -2)); bottom.addView(dial, new LinearLayout.LayoutParams(-1, Ui.dp(50)));
        root.addView(bottom, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);
        String d = getIntent().getStringExtra("dir");
        if (d != null) load(new File(d));
        bind(); setMode(0);
    }

    private final Runnable fine = new Runnable() { public void run() { render(1); } };

    private Ui.LedButton btn(String cap, final Runnable a) {
        Ui.LedButton b = new Ui.LedButton(this, cap, ""); b.showLed = false;
        b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { a.run(); } });
        return b;
    }

    private static LinearLayout.LayoutParams lp(int w, int hdp, float wt) { return new LinearLayout.LayoutParams(w, Ui.dp(hdp), wt); }

    private void load(File d) {
        dir = d; name = d.getName();
        try {
            Properties p = new Properties(); FileInputStream is = new FileInputStream(new File(d, "meta.properties")); try { p.load(is); } finally { is.close(); }
            n = Integer.parseInt(p.getProperty("n", "0")); gw = Integer.parseInt(p.getProperty("gw", "0")); gh = Integer.parseInt(p.getProperty("gh", "0"));
            pitch = Float.parseFloat(p.getProperty("pitch", "0.1")); metric = "true".equals(p.getProperty("metric"));
            String[] fs = p.getProperty("focus", "").split(","); if (fs.length > 1) { focus = new float[fs.length]; for (int i = 0; i < fs.length; i++) focus[i] = Float.parseFloat(fs[i]); }
            z = new float[gw * gh];
            DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(new File(d, "depth.bin"))));
            try { for (int i = 0; i < z.length; i++) z[i] = in.readFloat(); } finally { in.close(); }
            float[] srt = z.clone(); Arrays.sort(srt);
            float lo = srt[(int) (srt.length * 0.005f)], hi = srt[Math.min(srt.length - 1, (int) (srt.length * 0.995f))];
            for (int i = 0; i < z.length; i++) z[i] = Math.max(lo, Math.min(hi, z[i])) - lo;
            zRange = Math.max(1e-6f, hi - lo);
            zBase = metric ? 1f : 0.25f * (gw * pitch) / zRange;       // unknown focus calibration: start with a relief of 25% of the width
            aif = BitmapFactory.decodeFile(new File(d, "aif.jpg").getAbsolutePath());
            if (aif != null) { Bitmap s = Bitmap.createScaledBitmap(aif, gw, gh, true); col = new int[gw * gh]; s.getPixels(col, 0, gw, 0, 0, gw, gh); if (s != aif) s.recycle(); }
            planeIdx = n / 2; loadPlane();
        } catch (Throwable t) { view.msg = Ui.s("Cannot open the stack: ", "Impossibile aprire lo stack: ") + t.getMessage(); z = null; }
    }

    private void loadPlane() {
        final int want = planeIdx, g = ++gen;
        new Thread(new Runnable() { public void run() {
            final Bitmap b = BitmapFactory.decodeFile(new File(dir, String.format(Locale.US, "p%03d.jpg", want)).getAbsolutePath());
            ui.post(new Runnable() { public void run() { if (g == gen && b != null) { plane = b; planeLoaded = want; view.invalidate(); } } });
        } }).start();
    }

    private String dist(int i) {
        if (focus.length <= i || i < 0) return "";
        float d = focus[i]; if (d < 0.02f) return "\u221E";
        float m = 1f / d; String s = m >= 1 ? String.format(Locale.US, "%.2f m", m) : String.format(Locale.US, "%.1f cm", m * 100);
        return s + String.format(Locale.US, "  (%.2f D)", d);
    }

    private void setMode(int m) { mode = m; bottom.setVisibility(m == 2 ? View.VISIBLE : View.GONE); refresh(); if (m == 2) render(1); view.invalidate(); }

    private void bind() {
        String[] l;
        if (tab == 0) { l = new String[ZF.length]; for (int i = 0; i < l.length; i++) l[i] = "\u00D7" + (ZF[i] == Math.rint(ZF[i]) ? String.valueOf((int) ZF[i]) : String.valueOf(ZF[i])); dial.setItems(l, zIdx); }
        else { l = new String[WIDTHS.length]; for (int i = 0; i < l.length; i++) l[i] = WIDTHS[i] == 0 ? "AUTO" : WIDTHS[i] + "mm"; dial.setItems(l, wIdx); }
    }

    private void refresh() {
        bPlanes.on = mode == 0; bAif.on = mode == 1; b3d.on = mode == 2; bPlanes.invalidate(); bAif.invalidate(); b3d.invalidate();
        tZ.set(zIdx == 6 ? "AUTO \u00D71" : "\u00D7" + ZF[zIdx], zIdx != 6); tW.set(WIDTHS[wIdx] == 0 ? "AUTO" : WIDTHS[wIdx] + " mm", wIdx != 0); tShade.set(shade ? "ON" : "OFF", shade);
        tZ.valueSize = tab == 0 ? 14 : 12; tW.valueSize = tab == 1 ? 14 : 12;
        if (z != null) {
            float w = (gw - 1) * pitch, k = WIDTHS[wIdx] > 0 ? WIDTHS[wIdx] / w : 1f;
            if (mode == 2) view.msg = String.format(Locale.US, "%s %.1f mm \u00B7 %s %.2f mm%s", Ui.s("width", "larghezza"), w * k, Ui.s("relief", "rilievo"), zRange * zBase * ZF[zIdx] * k,
                    metric ? "" : Ui.s(" \u00B7 Z not calibrated", " \u00B7 Z non calibrata"));
            else if (mode == 0) view.msg = String.format(Locale.US, "%s %d/%d  %s", Ui.s("plane", "piano"), planeIdx + 1, n, dist(planeIdx));
            else view.msg = Ui.s("all planes merged", "tutti i piani fusi");
        }
        view.invalidate();
    }

    private void render(final int step) {
        if (z == null || col == null || view.getWidth() == 0) return;
        final int g = ++gen, S = Math.min(760, Math.min(view.getWidth(), view.getHeight())) / (step > 1 ? 2 : 1);
        final float ya = yaw, ti = tilt, zo = zoom3, zs = zBase * ZF[zIdx]; final boolean sh = shade;
        new Thread(new Runnable() { public void run() {
            try {
                int[] out = new int[S * S]; float[] zb = new float[S * S];
                Render3D.render(z, col, gw, gh, pitch, zs, ya, ti, zo, sh ? 0.75f : 0f, step > 1 ? 2 : 1, out, zb, S, S, 0xFF000000);
                if (g != gen) return;
                final Bitmap b = Bitmap.createBitmap(out, S, S, Bitmap.Config.ARGB_8888);
                ui.post(new Runnable() { public void run() { if (g == gen || step > 1) { r3d = b; view.invalidate(); } } });
            } catch (Throwable t) { /* superseded */ }
        } }).start();
    }

    private void export() {
        if (z == null || working) return;
        working = true; view.msg = Ui.s("Exporting…", "Esportazione…"); view.invalidate();
        final float zs = zBase * ZF[zIdx]; final int wi = wIdx;
        new Thread(new Runnable() { public void run() {
            String m;
            try {
                float w = (gw - 1) * pitch, k = WIDTHS[wi] > 0 ? WIDTHS[wi] / w : 1f, pt = pitch * k;
                float[] zz = new float[z.length]; for (int i = 0; i < zz.length; i++) zz[i] = z[i] * zs * k;
                File d = new File(getCacheDir(), "mesh"); Store.deleteDir(d); d.mkdirs();
                String nm = name + "_" + Store.stamp("3D").substring(12);
                File stl = new File(d, nm + ".stl"), obj = new File(d, nm + ".obj"), mtl = new File(d, nm + ".mtl"), tex = new File(dir, "aif.jpg");
                Mesh.writeStl(stl, zz, gw, gh, pt, Math.max(0.3f, w * k * 0.03f));
                Mesh.writeObj(obj, mtl, nm + "_tex.jpg", zz, gw, gh, pt);
                Uri dl = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                Store.saveFile(StackActivity.this, stl, stl.getName(), "model/stl", dl, "Download/UltraZoom"); Store.saveFile(StackActivity.this, obj, obj.getName(), "model/obj", dl, "Download/UltraZoom");
                Store.saveFile(StackActivity.this, mtl, mtl.getName(), "text/plain", dl, "Download/UltraZoom"); Store.saveFile(StackActivity.this, tex, nm + "_tex.jpg", "image/jpeg", dl, "Download/UltraZoom");
                Store.deleteDir(d);
                m = "Download/UltraZoom/" + nm + ".stl + .obj";
            } catch (Throwable t) { m = Ui.s("Export failed: ", "Esportazione fallita: ") + t; }
            final String fm = m;
            ui.post(new Runnable() { public void run() { working = false; view.msg = fm; view.invalidate(); } });
        } }).start();
    }

    final class V extends View {
        String msg = "";
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG); private final RectF dst = new RectF();
        private final ScaleGestureDetector sg; private float lx, ly; private boolean slider, multi;

        V(Context c) {
            super(c);
            sg = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(ScaleGestureDetector d) {
                    if (mode == 2) { zoom3 = Math.max(0.4f, Math.min(8f, zoom3 * d.getScaleFactor())); render(2); ui.removeCallbacks(fine); ui.postDelayed(fine, 250); }
                    else { imgScale = Math.max(1f, Math.min(12f, imgScale * d.getScaleFactor())); invalidate(); }
                    return true;
                }
            });
        }

        private float stripW() { return Ui.dp(46); }

        private void pickPlane(float y) {
            float t = (y - Ui.dp(24)) / Math.max(1f, getHeight() - Ui.dp(48));
            int i = Math.max(0, Math.min(n - 1, Math.round((1f - t) * (n - 1))));
            if (i != planeIdx) { planeIdx = i; loadPlane(); refresh(); }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            sg.onTouchEvent(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: lx = e.getX(); ly = e.getY(); multi = false; slider = mode == 0 && n > 1 && e.getX() > getWidth() - stripW() * 1.4f; if (slider) pickPlane(e.getY()); break;
                case MotionEvent.ACTION_POINTER_DOWN: multi = true; break;
                case MotionEvent.ACTION_MOVE:
                    if (slider) { pickPlane(e.getY()); break; }
                    if (multi || e.getPointerCount() > 1) break;
                    float dx = e.getX() - lx, dy = e.getY() - ly; lx = e.getX(); ly = e.getY();
                    if (mode == 2) { yaw += dx * 0.008f; tilt = Math.max(-1.55f, Math.min(0f, tilt - dy * 0.006f)); render(2); ui.removeCallbacks(fine); ui.postDelayed(fine, 250); }
                    else { imgX += dx; imgY += dy; invalidate(); }
                    break;
                case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL: slider = false; break;
            }
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            c.drawColor(0xFF000000);
            float w = getWidth(), h = getHeight();
            Bitmap b = mode == 0 ? (plane != null ? plane : aif) : mode == 1 ? aif : r3d;
            if (b != null) {
                float aw = mode == 0 ? w - stripW() : w, s = Math.min(aw / b.getWidth(), h / b.getHeight()) * (mode == 2 ? 1f : imgScale), bw = b.getWidth() * s, bh = b.getHeight() * s;
                float mx = Math.max(0, (bw - aw) / 2), my = Math.max(0, (bh - h) / 2);
                if (mode != 2) { imgX = Math.max(-mx, Math.min(mx, imgX)); imgY = Math.max(-my, Math.min(my, imgY)); }
                float cx = aw / 2 + (mode == 2 ? 0 : imgX), cy = h / 2 + (mode == 2 ? 0 : imgY);
                dst.set(cx - bw / 2, cy - bh / 2, cx + bw / 2, cy + bh / 2);
                c.save(); c.clipRect(0, 0, aw, h); p.setFilterBitmap(true); c.drawBitmap(b, null, dst, p); c.restore();
            }
            p.setTypeface(Ui.MONO);
            if (mode == 0 && n > 1) { // vertical focal-plane slider: top = nearest plane
                float x0 = w - stripW(), top = Ui.dp(24), bot = h - Ui.dp(24), xc = x0 + stripW() / 2;
                p.setStyle(Paint.Style.FILL); p.setColor(Ui.panel); c.drawRect(x0, 0, w, h, p);
                p.setColor(Ui.line); p.setStrokeWidth(Ui.dp(2)); c.drawLine(xc, top, xc, bot, p);
                p.setStrokeWidth(Ui.dp(1)); p.setColor(Ui.textDim);
                for (int i = 0; i < n; i++) { float y = bot - (bot - top) * i / (float) (n - 1); if (n <= 40 || i % 5 == 0) c.drawLine(xc - Ui.dp(6), y, xc + Ui.dp(6), y, p); }
                float ky = bot - (bot - top) * planeIdx / (float) (n - 1);
                p.setColor(Ui.led); if (Ui.dark) p.setShadowLayer(Ui.dp(6), 0, 0, Ui.led); c.drawRoundRect(new RectF(x0 + Ui.dp(6), ky - Ui.dp(7), w - Ui.dp(6), ky + Ui.dp(7)), Ui.dp(4), Ui.dp(4), p); p.clearShadowLayer();
                p.setTextAlign(Paint.Align.CENTER); p.setTextSize(Ui.dp(9)); p.setColor(Ui.textDim);
                c.drawText(Ui.s("FAR", "LONT."), xc, Ui.dp(14), p); c.drawText(Ui.s("NEAR", "VICINO"), xc, h - Ui.dp(6), p);
            }
            if (msg.length() > 0) {
                p.setTextAlign(Paint.Align.CENTER); p.setTextSize(Ui.dp(12)); float aw = mode == 0 ? w - stripW() : w, tw = p.measureText(msg);
                if (tw > aw - Ui.dp(12)) { p.setTextSize(Ui.dp(12) * (aw - Ui.dp(12)) / tw); tw = aw - Ui.dp(12); }
                p.setColor(0xAA000000); c.drawRect(aw / 2 - tw / 2 - Ui.dp(6), h - Ui.dp(34), aw / 2 + tw / 2 + Ui.dp(6), h - Ui.dp(14), p);
                p.setColor(0xFFFFFFFF); c.drawText(msg, aw / 2, h - Ui.dp(20), p);
            }
        }
    }
}
