package app.ultrazoom.sr;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.WindowManager;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Locale;

import app.ultrazoom.sr.core.Channels;
import app.ultrazoom.sr.core.Deconv;
import app.ultrazoom.sr.core.Enhance;
import app.ultrazoom.sr.core.Session;
import app.ultrazoom.sr.core.Stacker;
import app.ultrazoom.sr.core.Tiff;

/** Post-production lab: deconvolution with measured PSF, stretch, sharpen, and stacking of videos / saved sessions. */
public class LabActivity extends Activity {
    // ------------------------------------------------------------------ image sources
    interface Src { int w(); int h(); float[][] read(int x, int y, int w, int h, int step) throws Exception; void close(); }

    static final class TiffSrc implements Src {
        final Tiff t; final int rot;
        TiffSrc(File f) throws Exception { t = Tiff.open(f); rot = Tiff.rotFor(t.orientation); }
        public int w() { return rot == 90 || rot == 270 ? t.h : t.w; }
        public int h() { return rot == 90 || rot == 270 ? t.w : t.h; }
        public void close() { t.close(); }
        public float[][] read(int x, int y, int w, int h, int step) throws Exception {
            if (rot == 0) return t.read(x, y, w, h, step);
            int W = t.w, H = t.h, sx, sy, sw, sh;
            if (rot == 90) { sx = y; sy = H - x - w; sw = h; sh = w; } else if (rot == 180) { sx = W - x - w; sy = H - y - h; sw = w; sh = h; } else { sx = W - y - h; sy = x; sw = h; sh = w; }
            float[][] s = t.read(sx, sy, sw, sh, step);
            int ows = (sw + step - 1) / step, ohs = (sh + step - 1) / step, ow = (w + step - 1) / step, oh = (h + step - 1) / step;
            float[][] o = new float[3][ow * oh];
            for (int c = 0; c < 3; c++) for (int j = 0; j < oh; j++) for (int i = 0; i < ow; i++) {
                int q;
                if (rot == 90) q = Math.min(ohs - 1, ohs - 1 - i < 0 ? 0 : ohs - 1 - i) * ows + Math.min(ows - 1, j);
                else if (rot == 180) q = Math.max(0, ohs - 1 - j) * ows + Math.max(0, ows - 1 - i);
                else q = Math.min(ohs - 1, i) * ows + Math.max(0, ows - 1 - j);
                o[c][j * ow + i] = s[c][q];
            }
            return o;
        }
    }

    static final class DecSrc implements Src {
        final BitmapRegionDecoder d;
        DecSrc(InputStream is) throws Exception { d = BitmapRegionDecoder.newInstance(is, false); is.close(); if (d == null) throw new Exception("unsupported image"); }
        public int w() { return d.getWidth(); }
        public int h() { return d.getHeight(); }
        public void close() { d.recycle(); }
        public float[][] read(int x, int y, int w, int h, int step) {
            BitmapFactory.Options o = new BitmapFactory.Options(); o.inSampleSize = step; o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap b;
            synchronized (d) { b = d.decodeRegion(new Rect(x, y, x + w, y + h), o); }
            float[][] r = fromBitmap(b, 0, 0, b.getWidth(), b.getHeight(), 1, (w + step - 1) / step, (h + step - 1) / step);
            b.recycle();
            return r;
        }
    }

    static final class BmpSrc implements Src {
        final Bitmap b;
        BmpSrc(Bitmap b) { this.b = b; }
        public int w() { return b.getWidth(); }
        public int h() { return b.getHeight(); }
        public void close() { }
        public float[][] read(int x, int y, int w, int h, int step) { return fromBitmap(b, x, y, w, h, step, (w + step - 1) / step, (h + step - 1) / step); }
    }

    static float[][] fromBitmap(Bitmap b, int x, int y, int w, int h, int step, int ow, int oh) {
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, x, y, w, h);
        float[][] o = new float[3][ow * oh];
        for (int j = 0; j < oh; j++) for (int i = 0; i < ow; i++) {
            int c = px[Math.min(h - 1, j * step) * w + Math.min(w - 1, i * step)];
            o[0][j * ow + i] = ((c >> 16) & 255) / 255f; o[1][j * ow + i] = ((c >> 8) & 255) / 255f; o[2][j * ow + i] = (c & 255) / 255f;
        }
        return o;
    }

    // ------------------------------------------------------------------ state
    private static final float[] SIGMAS = new float[56], MIDS = {1, 1.5f, 2, 3, 4, 6, 8, 12, 16, 24, 32}, RADII = {0.5f, 0.7f, 1, 1.5f, 2, 3, 4};
    private static final int[] ITERS = {5, 10, 15, 20, 30, 40, 60, 80}, AMTS = {10, 20, 30, 40, 50, 60, 70, 80, 90, 100}, BLACKS = {0, 1, 2, 3, 4, 6, 8, 10, 13, 16, 20, 25, 30, 40},
            SHARPS = {0, 20, 40, 60, 80, 100, 130, 160, 200}, MAXF = {30, 60, 100, 150, 200, 300, 400}, KEEPS = {5, 10, 20, 30, 50, 75, 100};
    private static final float[] SCALES = {0, 1, 1.5f, 2, 3, 4};
    static { for (int i = 0; i < SIGMAS.length; i++) SIGMAS[i] = 0.5f + 0.1f * i; }
    private static final int P_DEC = 0, P_PSF = 1, P_SIGMA = 2, P_METHOD = 3, P_ITER = 4, P_AMT = 5, P_BLACK = 6, P_MID = 7, P_SHARP = 8, P_RAD = 9, P_BW = 10, P_ORIG = 11,
            P_SMODE = 12, P_SMAX = 13, P_SKEEP = 14, P_SSCALE = 15, P_RUN = 16, P_FLAT = 17, P_AUTO = 18, P_DN = 19, P_SAT = 20, P_MAG = 21,
            P_CHAN = 22, P_CA = 23, P_RX = 24, P_RY = 25, P_RR = 26, P_BX = 27, P_BY = 28, P_BR = 29, P_CHV = 30;
    private static final int[] ORDER = {P_AUTO, P_FLAT, P_DN, P_BLACK, P_MID, P_SAT, P_CHAN, P_CHV, P_CA, P_RX, P_RY, P_RR, P_BX, P_BY, P_BR, P_DEC, P_PSF, P_SIGMA, P_METHOD, P_ITER, P_AMT, P_SHARP, P_RAD, P_BW, P_ORIG, P_SMODE, P_SMAX, P_SKEEP, P_SSCALE, P_RUN, P_MAG};
    private static final int[] DNS = {0, 50, 75, 100, 130, 170, 220, 300}, SATS = {0, 50, 75, 100, 115, 130, 150, 175, 200};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Viewer view; private Ui.Dial dial; private final Ui.LedButton[] tabs = new Ui.LedButton[31];
    private Src src; private int tab = P_SIGMA;
    private boolean decOn, bw, orig, working, pickStar;
    private int psfMode, method, sigmaIdx = 7, iterIdx = 2, amtIdx = 9, blackIdx = 0, midIdx = 0, sharpIdx = 0, radIdx = 2;
    private int sMode = Stacker.LUCKY, sMaxIdx = 2, sKeepIdx = 3, sScaleIdx = 0;
    private float[] psf; private int psfSize = 25; private String psfInfo = "";
    private int chan, caMode; private final int[] caIdx = {60, 60, 60, 60, 60, 60};   // colour channel view; R/B alignment: 0 off, 1 auto, 2 manual; values in 0.1 px around index 60
    private int flat, autoMode, dnIdx, satIdx = 3; private Enhance.Bg bg; private float[] autoP; private String prepKey = "";
    private Uri video; private File sessionDir;
    private volatile int gen;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Ui.bg); getWindow().setNavigationBarColor(Ui.bg);
        if (!Ui.dark) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(Ui.bg); root.setFitsSystemWindows(true);
        LinearLayout top = new LinearLayout(this);
        top.addView(btn("\u25C4 CAM", "", new Runnable() { public void run() { finish(); } }), lp(0, Ui.dp(40), 1));
        top.addView(btn(Ui.s("IMAGE", "IMMAGINE"), "", new Runnable() { public void run() { pickDoc("image/*", 1); } }), lp(0, Ui.dp(40), 1.2f));
        top.addView(btn("VIDEO", "", new Runnable() { public void run() { pickDoc("video/*", 2); } }), lp(0, Ui.dp(40), 1));
        top.addView(btn(Ui.s("SESSIONS", "SESSIONI"), "", new Runnable() { public void run() { sessions(); } }), lp(0, Ui.dp(40), 1.2f));
        top.addView(btn(Ui.s("SAVE", "SALVA"), "", new Runnable() { public void run() { saveFull(); } }), lp(0, Ui.dp(40), 1));
        root.addView(top, lp(-1, -2, 0));
        view = new Viewer(this);
        root.addView(view, lp(-1, 0, 1));
        LinearLayout tr = new LinearLayout(this);
        String[] caps = {"DECONV", "PSF", "SIGMA", Ui.s("METHOD", "METODO"), Ui.s("ITERATIONS", "ITERAZIONI"), Ui.s("AMOUNT", "INTENSITÀ"), Ui.s("BLACK", "NERO"), "STRETCH", Ui.s("SHARPEN", "NITIDEZZA"),
                Ui.s("RADIUS", "RAGGIO"), "B/W", Ui.s("ORIGINAL", "ORIGINALE"), Ui.s("STACK MODE", "MODO STACK"), Ui.s("MAX FRAMES", "MAX FRAME"), Ui.s("KEEP BEST", "MIGLIORI"), Ui.s("SR SCALE", "SCALA SR"), "STACK",
                Ui.s("FLATTEN SKY", "FONDO CIELO"), Ui.s("AUTO LEVELS", "LIVELLI AUTO"), Ui.s("DENOISE", "RUMORE"), Ui.s("SATURATION", "SATURAZIONE"), Ui.s("MOTION+", "MOTO+"),
                Ui.s("CHANNEL", "CANALE"), Ui.s("ALIGN RGB", "ALLINEA RGB"), "R \u2194", "R \u2195", Ui.s("R RADIAL", "R RADIALE"), "B \u2194", "B \u2195", Ui.s("B RADIAL", "B RADIALE"), Ui.s("CHANNEL VIDEO", "VIDEO CANALE")};
        for (int kk = 0; kk < ORDER.length; kk++) {
            final int id = ORDER[kk], k = id;
            tabs[k] = btn(caps[k], "-", new Runnable() { public void run() { tabClick(id); } });
            tr.addView(tabs[k], lp(Ui.dp(k == P_RUN ? 84 : 80), Ui.dp(46), 0));
        }
        HorizontalScrollView hs = new HorizontalScrollView(this); hs.setHorizontalScrollBarEnabled(false); hs.addView(tr);
        root.addView(hs, lp(-1, -2, 0));
        dial = new Ui.Dial(this);
        dial.listener = new Ui.Dial.Listener() { public void onPick(int i, boolean user) { if (user) pick(i); } };
        root.addView(dial, lp(-1, Ui.dp(50), 0));
        setContentView(root);
        String tif = getIntent().getStringExtra("tif"); fallbackImg = getIntent().getStringExtra("img");
        boolean ok = false;
        if (tif != null && new File(tif).exists()) try { setSrc(new TiffSrc(new File(tif))); ok = true; } catch (Throwable t) { view.msg = String.valueOf(t.getMessage()); }
        if (!ok) ok = openFallback();
        if (!ok && view.msg.length() == 0) view.msg = Ui.s("Open an image, a video or a saved session", "Apri un'immagine, un video o una sessione salvata");
        bindDial(); refresh();
    }

    private String fallbackImg;

    /** Show the JPEG copy of the last result when the 16-bit working file is missing or unreadable. */
    private boolean openFallback() {
        String f = fallbackImg; fallbackImg = null;
        if (f == null || !new File(f).exists()) return false;
        try { setSrc(new DecSrc(new java.io.FileInputStream(f))); view.msg = ""; return true; }
        catch (Throwable t) { view.msg = Ui.s("Cannot open the last result: ", "Impossibile aprire l'ultimo risultato: ") + t.getMessage(); return false; }
    }

    @Override protected void onDestroy() { super.onDestroy(); gen++; if (src != null) src.close(); }

    private Ui.LedButton btn(String cap, String val, final Runnable a) {
        Ui.LedButton b = new Ui.LedButton(this, cap, val); b.showLed = false;
        b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { a.run(); } });
        return b;
    }

    private static LinearLayout.LayoutParams lp(int w, int h, float wt) { return new LinearLayout.LayoutParams(w, h, wt); }

    private void pickDoc(String mime, int rc) {
        if (working) return;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT); i.addCategory(Intent.CATEGORY_OPENABLE); i.setType(mime);
        try { startActivityForResult(i, rc); } catch (Throwable t) { view.msg = String.valueOf(t.getMessage()); view.invalidate(); }
    }

    @Override protected void onActivityResult(int rc, int res, Intent data) {
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri u = data.getData();
        if (rc == 1) {
            try { setSrc(new DecSrc(getContentResolver().openInputStream(u))); video = null; sessionDir = null; view.msg = ""; }
            catch (Throwable t) { view.msg = Ui.s("Cannot open image: ", "Impossibile aprire l'immagine: ") + t.getMessage(); }
            refresh(); view.invalidate();
        } else if (rc == 2) {
            work(Ui.s("Opening video…", "Apertura video…"), new Runnable() { public void run() {
                MediaMetadataRetriever m = new MediaMetadataRetriever();
                try {
                    m.setDataSource(LabActivity.this, u);
                    Bitmap f = m.getFrameAtIndex(0);
                    if (f == null) f = m.getFrameAtTime(0);
                    if (f == null) throw new Exception("no frame");
                    final Bitmap fb = f.getConfig() == Bitmap.Config.ARGB_8888 ? f : f.copy(Bitmap.Config.ARGB_8888, false);
                    ui.post(new Runnable() { public void run() {
                        setSrc(new BmpSrc(fb)); video = u; sessionDir = null; tab = P_SMODE; bindDial();
                        view.msg = Ui.s("Zoom / pan to the area to process, then press STACK", "Inquadra (zoom / sposta) l'area da elaborare, poi premi STACK"); refresh();
                    } });
                } catch (final Throwable t) { say(Ui.s("Cannot open video: ", "Impossibile aprire il video: ") + t.getMessage()); }
                finally { try { m.release(); } catch (Throwable t) { /* ignore */ } }
            } });
        }
    }

    private void setSrc(Src s) {
        gen++;
        if (src != null && src != s) src.close();
        src = s; psf = null; psfInfo = "";
        view.reset();
    }

    private void say(final String m) { ui.post(new Runnable() { public void run() { view.msg = m; view.invalidate(); } }); }

    private void work(String label, final Runnable r) {
        if (working) return;
        working = true; view.msg = label; view.progress = 0; view.invalidate();
        new Thread(new Runnable() { public void run() {
            try { r.run(); } catch (final Throwable t) { say(String.valueOf(t)); }
            ui.post(new Runnable() { public void run() { working = false; view.progress = -1; view.invalidate(); view.schedule(); } });
        } }, "uz-lab").start();
    }

    // ------------------------------------------------------------------ parameters
    private void tabClick(int id) {
        if (working) return;
        switch (id) {
            case P_FLAT: flat = (flat + 1) % 3; break;
            case P_AUTO: autoMode = (autoMode + 1) % 3; break;
            case P_DEC: decOn = !decOn; break;
            case P_PSF: psfMode = (psfMode + 1) % 3; pickStar = psfMode == 2; psf = null; psfInfo = "";
                if (psfMode == 1) autoPsf();
                if (psfMode == 2) view.msg = Ui.s("Tap a star or a distant point light", "Tocca una stella o un punto luce lontano");
                break;
            case P_METHOD: method = 1 - method; break;
            case P_BW: bw = !bw; break;
            case P_ORIG: orig = !orig; break;
            case P_SMODE: sMode = (sMode + 1) % 3; break;
            case P_RUN: runStack(); return;
            case P_MAG: magnify(); return;
            case P_CHV: channelVideo(); return;
            case P_CA: caMode = (caMode + 1) % 3; if (caMode == 1) { autoAlign(); return; } break;
            default: tab = id; bindDial();
        }
        refresh(); view.schedule();
    }

    private void bindDial() {
        String[] l; int idx;
        switch (tab) {
            case P_ITER: l = strs(ITERS, ""); idx = iterIdx; break;
            case P_AMT: l = strs(AMTS, "%"); idx = amtIdx; break;
            case P_BLACK: l = strs(BLACKS, "%"); idx = blackIdx; break;
            case P_MID: l = new String[MIDS.length]; for (int k = 0; k < l.length; k++) l[k] = MIDS[k] + "x"; idx = midIdx; break;
            case P_SHARP: l = strs(SHARPS, "%"); idx = sharpIdx; break;
            case P_RAD: l = new String[RADII.length]; for (int k = 0; k < l.length; k++) l[k] = RADII[k] + "px"; idx = radIdx; break;
            case P_SMAX: l = strs(MAXF, ""); idx = sMaxIdx; break;
            case P_SKEEP: l = strs(KEEPS, "%"); idx = sKeepIdx; break;
            case P_DN: l = strs(DNS, "%"); l[0] = "OFF"; idx = dnIdx; break;
            case P_SAT: l = strs(SATS, "%"); idx = satIdx; break;
            case P_CHAN: l = Channels.NAMES; idx = chan; break;
            case P_RX: case P_RY: case P_RR: case P_BX: case P_BY: case P_BR: l = new String[121]; for (int k = 0; k < 121; k++) l[k] = String.format(Locale.US, "%+.1fpx", (k - 60) / 10f); idx = caIdx[tab - P_RX]; break;
            case P_SSCALE: l = new String[SCALES.length]; for (int k = 0; k < l.length; k++) l[k] = SCALES[k] == 0 ? "AUTO" : SCALES[k] + "x"; idx = sScaleIdx; break;
            default: tab = P_SIGMA; l = new String[SIGMAS.length]; for (int k = 0; k < l.length; k++) l[k] = String.format(Locale.US, "%.1f", SIGMAS[k]); idx = sigmaIdx;
        }
        dial.setItems(l, idx);
    }

    private static String[] strs(int[] a, String suf) { String[] l = new String[a.length]; for (int k = 0; k < a.length; k++) l[k] = a[k] + suf; return l; }

    private void pick(int i) {
        switch (tab) {
            case P_ITER: iterIdx = i; break; case P_AMT: amtIdx = i; break; case P_BLACK: blackIdx = i; break; case P_MID: midIdx = i; break;
            case P_SHARP: sharpIdx = i; break; case P_RAD: radIdx = i; break; case P_SMAX: sMaxIdx = i; break; case P_SKEEP: sKeepIdx = i; break;
            case P_SSCALE: sScaleIdx = i; break; case P_DN: dnIdx = i; break; case P_SAT: satIdx = i; break;
            case P_CHAN: chan = i; break;
            case P_RX: case P_RY: case P_RR: case P_BX: case P_BY: case P_BR: caIdx[tab - P_RX] = i; if (caMode == 0) caMode = 2; break;
            default: sigmaIdx = i;
        }
        refresh(); view.schedule();
    }

    private void refresh() {
        tabs[P_DEC].set(decOn ? "ON" : "OFF", decOn);
        tabs[P_PSF].set(psfMode == 0 ? "GAUSS" : (psfMode == 1 ? "AUTO" : "STAR") + (psf != null ? " " + psfInfo : " ?"), psfMode != 0 && psf != null);
        tabs[P_SIGMA].set(String.format(Locale.US, "%.1fpx", SIGMAS[sigmaIdx]), false);
        tabs[P_METHOD].set(method == 0 ? "R-LUCY" : "WIENER", false);
        tabs[P_ITER].set(String.valueOf(ITERS[iterIdx]), false); tabs[P_AMT].set(AMTS[amtIdx] + "%", false);
        tabs[P_BLACK].set(BLACKS[blackIdx] + "%", blackIdx > 0); tabs[P_MID].set(MIDS[midIdx] + "x", midIdx > 0);
        tabs[P_SHARP].set(SHARPS[sharpIdx] + "%", sharpIdx > 0); tabs[P_RAD].set(RADII[radIdx] + "px", false);
        tabs[P_BW].set(bw ? "ON" : "OFF", bw); tabs[P_ORIG].set(orig ? "ON" : "OFF", orig);
        tabs[P_SMODE].set(sMode == Stacker.SR ? "SR" : sMode == Stacker.ASTRO ? "ASTRO" : "LUCKY", false);
        tabs[P_SMAX].set(String.valueOf(MAXF[sMaxIdx]), false); tabs[P_SKEEP].set(KEEPS[sKeepIdx] + "%", false);
        tabs[P_SSCALE].set(SCALES[sScaleIdx] == 0 ? "AUTO" : SCALES[sScaleIdx] + "x", false);
        tabs[P_RUN].set("\u25B6 RUN", true);
        tabs[P_FLAT].set(flat == 0 ? "OFF" : flat == 1 ? Ui.s("ORDER 2", "ORDINE 2") : Ui.s("ORDER 3", "ORDINE 3"), flat > 0);
        tabs[P_AUTO].set(autoMode == 0 ? "OFF" : autoMode == 1 ? Ui.s("PHOTO", "FOTO") : "ASTRO", autoMode > 0);
        tabs[P_DN].set(dnIdx == 0 ? "OFF" : DNS[dnIdx] + "%", dnIdx > 0); tabs[P_SAT].set(SATS[satIdx] + "%", satIdx != 3);
        tabs[P_BLACK].setAlpha(autoMode == 0 ? 1f : 0.4f); tabs[P_MID].setAlpha(autoMode == 0 ? 1f : 0.4f);
        tabs[P_CHAN].set(Channels.NAMES[chan], chan > 0);
        tabs[P_CA].set(caMode == 0 ? "OFF" : caMode == 1 ? "AUTO" : Ui.s("MANUAL", "MANUALE"), caMode > 0);
        for (int k = P_RX; k <= P_BR; k++) { tabs[k].set(String.format(Locale.US, "%+.1fpx", (caIdx[k - P_RX] - 60) / 10f), caIdx[k - P_RX] != 60); tabs[k].setVisibility(caMode > 0 ? View.VISIBLE : View.GONE); }
        tabs[P_CHV].setVisibility(video != null && chan > 0 ? View.VISIBLE : View.GONE); tabs[P_CHV].set("\u25B6 " + Ui.s("EXPORT", "ESPORTA"), true);
        boolean st = video != null || sessionDir != null;
        for (int k = P_SMODE; k <= P_RUN; k++) tabs[k].setVisibility(st ? View.VISIBLE : View.GONE);
        tabs[P_SMAX].setVisibility(video != null ? View.VISIBLE : View.GONE);
        tabs[P_MAG].setVisibility(video != null ? View.VISIBLE : View.GONE); tabs[P_MAG].set("\u25B6 " + Ui.s("AMPLIFY", "AMPLIFICA"), true);
        tabs[P_SIGMA].setAlpha(psfMode == 0 ? 1f : 0.4f);
        for (int k = 0; k < tabs.length; k++) tabs[k].valueSize = k == tab ? 14 : 12;
    }

    private boolean opsActive() { return !orig && (chan > 0 || caOn() || decOn || bw || blackIdx > 0 || midIdx > 0 || sharpIdx > 0 || flat > 0 || autoMode > 0 || dnIdx > 0 || satIdx != 3); }

    /** Whole-image statistics needed by the tile pipeline: background model and automatic stretch. */
    private synchronized void prepare(Src sr) throws Exception {
        String key = System.identityHashCode(sr) + ":" + flat + ":" + autoMode + ":" + chan;
        if (key.equals(prepKey) || (flat == 0 && autoMode == 0)) return;
        int step = 1; while ((long) (sr.w() / step) * (sr.h() / step) > 400000L) step *= 2;
        float[][] o = sr.read(0, 0, sr.w(), sr.h(), step); int ow = (sr.w() + step - 1) / step, oh = (sr.h() + step - 1) / step;
        if (chan > 0) Channels.apply(o, ow * oh, chan);
        Enhance.Bg b = flat > 0 ? Enhance.fitBackground(o, ow, oh, flat + 1) : null;
        if (b != null) Enhance.flatten(o, ow, oh, 0, 0, step, sr.w(), sr.h(), b);
        autoP = autoMode > 0 ? Enhance.autoStretch(o, ow * oh, autoMode) : null;
        bg = b; prepKey = key;
    }

    /** Apply the processing chain to gamma-encoded RGB planes sampled at 1/step. */
    private void applyOps(float[][] rgb, int w, int h, int step, int x0, int y0, Deconv.Progress pr) {
        if (orig) return;
        Enhance.Bg b = bg; float[] ap = autoP; Src sr = src;
        if (caOn() && sr != null) Channels.align(rgb, w, h, step, x0, y0, sr.w(), sr.h(), caParams());
        if (chan > 0) Channels.apply(rgb, w * h, chan);
        if (flat > 0 && b != null && sr != null) Enhance.flatten(rgb, w, h, x0, y0, step, sr.w(), sr.h(), b);
        if (autoMode > 0 && ap != null) Deconv.stretch(rgb, w * h, ap[0], ap[1], ap[2]);
        else if (blackIdx > 0 || midIdx > 0) Deconv.stretch(rgb, w * h, BLACKS[blackIdx] / 100f, 1f, MIDS[midIdx]);
        if (dnIdx > 0) Enhance.denoise(rgb, w, h, DNS[dnIdx] / 100f);
        boolean bwDone = false;
        if (decOn) {
            float[] k = null; int ks = 0;
            if (psfMode != 0 && psf != null) { int[] os = new int[1]; k = step == 1 ? psf : Deconv.scalePsf(psf, psfSize, 1f / step, os); ks = step == 1 ? psfSize : os[0]; }
            else { float s = SIGMAS[sigmaIdx] / step; if (s >= 0.3f) { ks = Math.min(41, ((int) Math.ceil(s * 6)) | 1); k = Deconv.gaussianPsf(s, ks); } }
            if (k != null) { Deconv.apply(rgb, w, h, k, ks, method, ITERS[iterIdx], 0.5f / (ITERS[iterIdx] * ITERS[iterIdx]) + 0.0005f, AMTS[amtIdx] / 100f, bw, pr); bwDone = bw; }
        }
        if (sharpIdx > 0) Deconv.unsharp(rgb, w, h, Math.max(0.4f, RADII[radIdx] / step), SHARPS[sharpIdx] / 100f);
        if (satIdx != 3 && !bw) Enhance.saturation(rgb, w * h, SATS[satIdx] / 100f);
        if (bw && !bwDone) for (int i = 0; i < w * h; i++) { float l = 0.299f * rgb[0][i] + 0.587f * rgb[1][i] + 0.114f * rgb[2][i]; rgb[0][i] = rgb[1][i] = rgb[2][i] = l; }
    }

    private boolean caOn() { if (caMode == 0) return false; for (int k = 0; k < 6; k++) if (caIdx[k] != 60) return true; return false; }

    private float[] caParams() { float[] p = new float[6]; for (int k = 0; k < 6; k++) p[k] = (caIdx[k] - 60) / 10f; return p; }

    /** Measure the shift and radial scale of R and B against G on a reduced copy of the image and load them into the six fine controls. */
    private void autoAlign() {
        final Src s = src;
        if (s == null || working) { caMode = 0; refresh(); return; }
        work(Ui.s("Measuring colour alignment…", "Misura dell'allineamento dei colori…"), new Runnable() { public void run() {
            try {
                int step = 1; while ((long) (s.w() / step) * (s.h() / step) > 1600000L) step *= 2;
                float[][] o = s.read(0, 0, s.w(), s.h(), step);
                float[] e = Channels.estimate(o, (s.w() + step - 1) / step, (s.h() + step - 1) / step);
                boolean any = false;
                for (int k = 0; k < 6; k++) { caIdx[k] = Math.max(0, Math.min(120, 60 + Math.round(e[k] * step * 10f))); any |= caIdx[k] != 60; }
                final String m = any ? String.format(Locale.US, "R %+.1f / %+.1f / %+.1f px   B %+.1f / %+.1f / %+.1f px", (caIdx[0] - 60) / 10f, (caIdx[1] - 60) / 10f, (caIdx[2] - 60) / 10f, (caIdx[3] - 60) / 10f, (caIdx[4] - 60) / 10f, (caIdx[5] - 60) / 10f)
                        : Ui.s("Colours already aligned: nothing to correct", "Colori già allineati: niente da correggere");
                ui.post(new Runnable() { public void run() { view.msg = m; refresh(); bindDial(); } });
            } catch (Throwable t) { say(String.valueOf(t)); }
        } });
    }

    private float[] linLum(float[][] rgb, int n) {
        float[] l = new float[n];
        for (int i = 0; i < n; i++) l[i] = (float) Math.pow(Math.max(0f, 0.299f * rgb[0][i] + 0.587f * rgb[1][i] + 0.114f * rgb[2][i]), 2.2);
        return l;
    }

    private void autoPsf() {
        if (src == null) return;
        final RectF v = view.visible();
        work(Ui.s("Measuring PSF from point sources…", "Misura della PSF dai punti luce…"), new Runnable() { public void run() {
            try {
                int cx = Math.round(v.centerX()), cy = Math.round(v.centerY());
                int w = Math.min(src.w(), 1600), h = Math.min(src.h(), 1600);
                int x = Math.max(0, Math.min(src.w() - w, cx - w / 2)), y = Math.max(0, Math.min(src.h() - h, cy - h / 2));
                float[][] rgb = src.read(x, y, w, h, 1);
                int[] found = new int[1];
                final float[] p = Deconv.psfAuto(linLum(rgb, w * h), w, h, psfSize, found);
                final int nf = found[0];
                ui.post(new Runnable() { public void run() {
                    if (p == null) { psf = null; psfMode = 0; view.msg = Ui.s("No isolated point source found: using Gaussian PSF", "Nessun punto luce isolato: uso PSF gaussiana"); }
                    else { psf = p; psfInfo = String.format(Locale.US, "%.1fpx", Deconv.fwhm(p, psfSize)); decOn = true; view.msg = String.format(Locale.US, Ui.s("PSF from %d sources, FWHM %s", "PSF da %d sorgenti, FWHM %s"), nf, psfInfo); view.psfThumb = psfBitmap(p); }
                    refresh();
                } });
            } catch (Throwable t) { say(String.valueOf(t)); }
        } });
    }

    private void starAt(final float ix, final float iy) {
        if (src == null) return;
        work(Ui.s("Measuring PSF…", "Misura della PSF…"), new Runnable() { public void run() {
            try {
                int w = Math.min(src.w(), 96), h = Math.min(src.h(), 96);
                int x = Math.max(0, Math.min(src.w() - w, Math.round(ix) - w / 2)), y = Math.max(0, Math.min(src.h() - h, Math.round(iy) - h / 2));
                float[][] rgb = src.read(x, y, w, h, 1);
                final float[] p = Deconv.psfFromPoint(linLum(rgb, w * h), w, h, Math.round(ix) - x, Math.round(iy) - y, psfSize, 10);
                ui.post(new Runnable() { public void run() {
                    if (p == null) view.msg = Ui.s("No clear point source there – try another one", "Nessun punto luce nitido lì – prova un altro punto");
                    else { psf = p; psfInfo = String.format(Locale.US, "%.1fpx", Deconv.fwhm(p, psfSize)); pickStar = false; decOn = true; view.msg = "PSF FWHM " + psfInfo; view.psfThumb = psfBitmap(p); }
                    refresh();
                } });
            } catch (Throwable t) { say(String.valueOf(t)); }
        } });
    }

    private Bitmap psfBitmap(float[] p) {
        float mx = 1e-9f; for (float v : p) mx = Math.max(mx, v);
        int[] px = new int[p.length];
        for (int i = 0; i < p.length; i++) { int g = (int) (255 * Math.sqrt(p[i] / mx)); px[i] = 0xFF000000 | g << 16 | g << 8 | g; }
        return Bitmap.createBitmap(px, psfSize, psfSize, Bitmap.Config.ARGB_8888);
    }

    // ------------------------------------------------------------------ save
    private void saveFull() {
        if (src == null || working) return;
        work(Ui.s("Saving…", "Salvataggio…"), new Runnable() { public void run() {
            Bitmap bm = null;
            try {
                final int W = src.w(), H = src.h(), SH = 256, M = decOn || sharpIdx > 0 || dnIdx > 0 ? 48 : caOn() ? 16 : 0;
                prepare(src);
                bm = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
                int[] px = new int[W * SH];
                for (int y0 = 0; y0 < H; y0 += SH) {
                    int ya = Math.max(0, y0 - M), yb = Math.min(H, y0 + SH + M), rows = yb - ya, n = Math.min(SH, H - y0);
                    float[][] rgb = src.read(0, ya, W, rows, 1);
                    applyOps(rgb, W, rows, 1, 0, ya, null);
                    for (int r = 0; r < n; r++) for (int x = 0; x < W; x++) {
                        int q = (r + y0 - ya) * W + x;
                        int rr = (int) (rgb[0][q] * 255f + 0.5f), gg = (int) (rgb[1][q] * 255f + 0.5f), bb = (int) (rgb[2][q] * 255f + 0.5f);
                        px[r * W + x] = 0xFF000000 | (rr < 0 ? 0 : rr > 255 ? 255 : rr) << 16 | (gg < 0 ? 0 : gg > 255 ? 255 : gg) << 8 | (bb < 0 ? 0 : bb > 255 ? 255 : bb);
                    }
                    bm.setPixels(px, 0, W, 0, y0, W, n);
                    final float f = Math.min(1f, (y0 + SH) / (float) H);
                    ui.post(new Runnable() { public void run() { view.progress = f; view.invalidate(); } });
                }
                String name = Store.stamp("UZ_LAB");
                Store.saveBitmap(LabActivity.this, bm, name, 96);
                say(Ui.s("Saved: ", "Salvata: ") + "Pictures/UltraZoom/" + name + ".jpg");
            } catch (OutOfMemoryError e) { say(Ui.s("Out of memory", "Memoria insufficiente")); }
            catch (Throwable t) { say(String.valueOf(t)); }
            finally { if (bm != null) bm.recycle(); }
        } });
    }

    // ------------------------------------------------------------------ stacking of videos / sessions
    private File sessionsRoot() { File b = getExternalFilesDir(null); if (b == null) b = getFilesDir(); return new File(b, "sessions"); }

    private void sessions() {
        if (working) return;
        File[] ds = sessionsRoot().listFiles();
        if (ds == null || ds.length == 0) { view.msg = Ui.s("No saved sessions (enable \"Keep raw sessions\" in SET)", "Nessuna sessione salvata (attiva \"Conserva le sessioni\" in SET)"); view.invalidate(); return; }
        Arrays.sort(ds);
        final File[] dirs = ds; final String[] names = new String[ds.length + 1];
        for (int i = 0; i < ds.length; i++) names[i] = ds[ds.length - 1 - i].getName();
        names[ds.length] = Ui.s("— delete all sessions —", "— elimina tutte le sessioni —");
        new AlertDialog.Builder(this).setItems(names, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            if (w == dirs.length) { for (File f : dirs) Store.deleteDir(f); sessionDir = null; view.msg = Ui.s("Sessions deleted", "Sessioni eliminate"); }
            else { sessionDir = dirs[dirs.length - 1 - w]; video = null; String n = sessionDir.getName(); sMode = n.startsWith("ASTRO") ? Stacker.ASTRO : n.startsWith("LUCKY") ? Stacker.LUCKY : Stacker.SR;
                view.msg = Ui.s("Session selected: set the options and press STACK", "Sessione selezionata: imposta le opzioni e premi STACK"); tab = P_SKEEP; bindDial(); }
            refresh(); view.invalidate();
        } }).show();
    }

    private void runStack() {
        if (working || (video == null && sessionDir == null)) return;
        final RectF vis = view.visible(); final Uri vid = video; final File sd = sessionDir;
        final Stacker.Params p = new Stacker.Params();
        p.mode = sMode; p.keepPct = KEEPS[sKeepIdx]; p.scale = SCALES[sScaleIdx]; p.sigmaClip = sMode == Stacker.ASTRO;
        p.sharpen = sMode == Stacker.ASTRO ? 0f : new float[]{0f, 0.4f, 0.7f, 1.0f}[Ui.prefs(this).getInt("sharp", 2)];
        final int maxF = MAXF[sMaxIdx];
        work(Ui.s("Stacking…", "Stacking…"), new Runnable() { public void run() {
            File tmpDir = null;
            try {
                Session s;
                if (vid != null) { tmpDir = new File(getCacheDir(), "vstack"); Store.deleteDir(tmpDir); tmpDir.mkdirs(); s = extract(vid, vis, maxF, tmpDir); }
                else s = Session.load(sd);
                final File out = new File(getCacheDir(), "lab.tif");
                if (src instanceof TiffSrc && vid == null) { /* the previous result file is replaced below */ }
                gen++;
                final Stacker.Result r = Stacker.run(s, p, out, new Stacker.Progress() {
                    public void on(String st, float f) { final float base = st.equals("analyze") ? 0.3f : st.equals("align") ? 0.4f : st.equals("merge") ? 0.6f : 0.9f, sp = st.equals("merge") ? 0.3f : 0.1f; final float v = base + sp * f;
                        ui.post(new Runnable() { public void run() { view.progress = v; view.invalidate(); } }); }
                    public boolean cancelled() { return false; }
                });
                final TiffSrc ts = new TiffSrc(out);
                ui.post(new Runnable() { public void run() {
                    setSrc(ts); video = null; sessionDir = null;
                    view.msg = String.format(Locale.US, "%dx%d  %.1fx  %d/%d  %s", r.w, r.h, r.scale, r.used, r.total, Ui.s("— tune and SAVE", "— regola e SALVA")); refresh();
                } });
            } catch (OutOfMemoryError e) { say(Ui.s("Out of memory – select a smaller area", "Memoria insufficiente – seleziona un'area più piccola")); }
            catch (Throwable t) { say(Ui.s("Stack failed: ", "Stack fallito: ") + t); }
            finally { if (tmpDir != null) Store.deleteDir(tmpDir); }
        } });
    }

    /** Motion magnification of the opened video (band / gain / type as set in the camera's MOTION+ mode) -> new MP4. */
    private void magnify() { videoFx(0); }

    /** Re-encode the open video showing only the chosen colour channel / channel difference. */
    private void channelVideo() { if (chan > 0) videoFx(chan); }

    private void videoFx(final int ch) {
        if (working || video == null) return;
        final Uri u = video; final android.content.SharedPreferences pf = Ui.prefs(this);
        work(ch > 0 ? Ui.s("Exporting channel video…", "Esportazione video del canale…") : Ui.s("Amplifying motion…", "Amplificazione del movimento…"), new Runnable() { public void run() {
            MediaMetadataRetriever m = new MediaMetadataRetriever(); VideoEnc enc = null; File out = new File(getCacheDir(), "mag.mp4");
            try {
                m.setDataSource(LabActivity.this, u);
                String fc = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT), du = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                int count = fc == null ? 0 : Integer.parseInt(fc); long dur = du == null ? 0 : Long.parseLong(du);
                if (count < 10 || dur <= 0) throw new Exception(Ui.s("cannot read the video frames", "impossibile leggere i fotogrammi"));
                float fps = count * 1000f / dur; count = Math.min(count, 1800);
                Bitmap f0 = m.getFrameAtIndex(0); float k = Math.min(1f, (ch > 0 ? 1280f : 720f) / Math.max(f0.getWidth(), f0.getHeight()));
                int w = Math.max(16, Math.round(f0.getWidth() * k)) & ~1, h = Math.max(16, Math.round(f0.getHeight() * k)) & ~1; int[] px = new int[w * h];
                app.ultrazoom.sr.core.Evm e = new app.ultrazoom.sr.core.Evm(w, h); int bi = Math.max(0, Math.min(MainActivity.M_LOW.length - 1, pf.getInt("mBand", 1)));
                e.lowHz = MainActivity.M_LOW[bi]; e.highHz = Math.min(MainActivity.M_HIGH[bi], fps * 0.45f); e.alpha = MainActivity.M_ALPHA[Math.max(0, Math.min(MainActivity.M_ALPHA.length - 1, pf.getInt("mAlpha", 3)))]; e.color = pf.getInt("mType", 0) == 1;
                enc = new VideoEnc(out, w, h, Math.round(fps));
                for (int i = 0; i < count; i++) {
                    Bitmap b = i == 0 ? f0 : m.getFrameAtIndex(i); if (b == null) continue;
                    Bitmap sc = Bitmap.createScaledBitmap(b, w, h, true); sc.getPixels(px, 0, w, 0, 0, w, h); if (sc != b) sc.recycle(); b.recycle();
                    if (ch > 0) Channels.apply(px, w * h, ch); else e.process(px, 1f / fps);
                    enc.frame(px, (long) (i * 1e6 / fps));
                    final float f = (i + 1) / (float) count; if (i % 5 == 0) ui.post(new Runnable() { public void run() { view.progress = f; view.invalidate(); } });
                }
                enc.finish(); enc = null;
                String name = Store.stamp(ch > 0 ? "UZ_VIDEO" : "UZ_MOTION") + (ch > 0 ? "_" + Channels.TAGS[ch] : "");
                Store.saveFile(LabActivity.this, out, name + ".mp4", "video/mp4", android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/UltraZoom");
                float dom = ch > 0 ? 0 : e.dominantHz();
                say(Ui.s("Saved: ", "Salvato: ") + "Movies/UltraZoom/" + name + ".mp4" + (dom > 0 ? String.format(Locale.US, "  \u2248 %.2f Hz", dom) : ""));
            } catch (Throwable t) { say((ch > 0 ? Ui.s("Channel export failed: ", "Esportazione fallita: ") : Ui.s("Motion magnification failed: ", "Amplificazione fallita: ")) + t.getMessage()); }
            finally { if (enc != null) try { enc.finish(); } catch (Throwable t) { /* ignore */ } try { m.release(); } catch (Throwable t) { /* ignore */ } out.delete(); }
        } });
    }

    /** Decode evenly spaced frames of the visible region of a video into a YUV session. */
    private Session extract(Uri u, RectF vis, int maxF, File dir) throws Exception {
        MediaMetadataRetriever m = new MediaMetadataRetriever();
        try {
            m.setDataSource(this, u);
            String fc = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT);
            int count = fc == null ? 0 : Integer.parseInt(fc);
            if (count < 2) throw new Exception(Ui.s("frame count unavailable", "numero di frame non disponibile"));
            Bitmap f0 = m.getFrameAtIndex(0);
            int FW = f0.getWidth(), FH = f0.getHeight();
            int x0 = Math.max(0, (int) vis.left) & ~1, y0 = Math.max(0, (int) vis.top) & ~1;
            int w = (Math.min(FW, (int) Math.ceil(vis.right)) - x0) & ~1, h = (Math.min(FH, (int) Math.ceil(vis.bottom)) - y0) & ~1;
            if (w < 32 || h < 32) throw new Exception(Ui.s("area too small", "area troppo piccola"));
            int n = Math.min(maxF, count);
            Session s = new Session(); s.dir = dir; s.type = Session.YUV; s.w = w; s.h = h; s.cropX = 0; s.cropY = 0; s.cropW = w; s.cropH = h; s.fullW = w; s.fullH = h; s.mode = "VIDEO";
            int[] px = new int[w * h]; byte[] buf = new byte[w * h + 2 * (w / 2) * (h / 2)];
            int cw = w / 2, chh = h / 2, k = 0;
            for (int i = 0; i < n; i++) {
                int fi = (int) ((long) i * count / n);
                Bitmap b = i == 0 ? f0 : m.getFrameAtIndex(fi);
                if (b == null || b.getWidth() != FW || b.getHeight() != FH) continue;
                b.getPixels(px, 0, w, x0, y0, w, h); b.recycle();
                for (int q = 0; q < w * h; q++) { int c = px[q]; buf[q] = (byte) ((((c >> 16) & 255) * 77 + ((c >> 8) & 255) * 150 + (c & 255) * 29 + 128) >> 8); }
                for (int y = 0; y < chh; y++) for (int x = 0; x < cw; x++) {
                    int r = 0, g = 0, bl = 0;
                    for (int d = 0; d < 4; d++) { int c = px[(2 * y + (d >> 1)) * w + 2 * x + (d & 1)]; r += (c >> 16) & 255; g += (c >> 8) & 255; bl += c & 255; }
                    float yy = (0.299f * r + 0.587f * g + 0.114f * bl) * 0.25f;
                    int uu = Math.round(128 + (bl * 0.25f - yy) / 1.772f), vv = Math.round(128 + (r * 0.25f - yy) / 1.402f);
                    buf[w * h + y * cw + x] = (byte) Math.max(0, Math.min(255, uu)); buf[w * h + cw * chh + y * cw + x] = (byte) Math.max(0, Math.min(255, vv));
                }
                FileOutputStream o = new FileOutputStream(s.frame(k++));
                try { o.write(buf); } finally { o.close(); }
                final float f = 0.3f * (i + 1) / n;
                ui.post(new Runnable() { public void run() { view.progress = f; view.invalidate(); } });
            }
            s.n = k; s.save();
            return s;
        } finally { try { m.release(); } catch (Throwable t) { /* ignore */ } }
    }

    // ------------------------------------------------------------------ viewer
    final class Viewer extends View {
        String msg = ""; float progress = -1; Bitmap psfThumb;
        private Bitmap base, tile; private int baseStep = 1; private final RectF tileRect = new RectF(), dst = new RectF();
        private float scale = 1, ox, oy; private boolean fitted;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final ScaleGestureDetector sg; private final GestureDetector gd;
        private final Runnable render = new Runnable() { public void run() { renderNow(); } };

        Viewer(Context c) {
            super(c);
            sg = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(ScaleGestureDetector d) {
                    float ns = Math.max(minScale() * 0.8f, Math.min(16f, scale * d.getScaleFactor()));
                    float ix = ox + d.getFocusX() / scale, iy = oy + d.getFocusY() / scale;
                    scale = ns; ox = ix - d.getFocusX() / scale; oy = iy - d.getFocusY() / scale; clampView(); invalidate(); schedule(); return true;
                }
            });
            gd = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) { ox += dx / scale; oy += dy / scale; clampView(); invalidate(); schedule(); return true; }
                @Override public boolean onSingleTapUp(MotionEvent e) { if (pickStar && src != null) starAt(ox + e.getX() / scale, oy + e.getY() / scale); return true; }
                @Override public boolean onDoubleTap(MotionEvent e) {
                    float ix = ox + e.getX() / scale, iy = oy + e.getY() / scale;
                    scale = scale < 0.99f ? 1f : scale < 2.9f ? 3f : minScale();
                    ox = ix - e.getX() / scale; oy = iy - e.getY() / scale; clampView(); invalidate(); schedule(); return true;
                }
            });
        }

        float minScale() { return src == null ? 1 : Math.min(getWidth() / (float) src.w(), getHeight() / (float) src.h()); }

        void reset() { base = null; tile = null; fitted = false; psfThumb = null; invalidate(); loadBase(); }

        RectF visible() {
            if (src == null) return new RectF();
            return new RectF(Math.max(0, ox), Math.max(0, oy), Math.min(src.w(), ox + getWidth() / scale), Math.min(src.h(), oy + getHeight() / scale));
        }

        private void clampView() {
            if (src == null) return;
            float vw = getWidth() / scale, vh = getHeight() / scale;
            ox = vw >= src.w() ? (src.w() - vw) / 2 : Math.max(0, Math.min(src.w() - vw, ox));
            oy = vh >= src.h() ? (src.h() - vh) / 2 : Math.max(0, Math.min(src.h() - vh, oy));
        }

        private void loadBase() {
            final Src s = src;
            if (s == null) return;
            new Thread(new Runnable() { public void run() {
                try {
                    int step = 1; while ((long) (s.w() / step) * (s.h() / step) > 2500000L) step *= 2;
                    float[][] rgb = s.read(0, 0, s.w(), s.h(), step);
                    final Bitmap b = Store.toBitmap(rgb, (s.w() + step - 1) / step, (s.h() + step - 1) / step); final int st = step;
                    ui.post(new Runnable() { public void run() { if (s == src) { base = b; baseStep = st; invalidate(); schedule(); } } });
                } catch (final Throwable t) { ui.post(new Runnable() { public void run() { if (s == src && !openFallback()) { msg = Ui.s("Cannot show the image: ", "Impossibile mostrare l'immagine: ") + t; invalidate(); } } }); }
            } }).start();
        }

        void schedule() { ui.removeCallbacks(render); ui.postDelayed(render, 280); }

        private void renderNow() {
            final Src s = src;
            if (s == null || working || getWidth() == 0) return;
            final RectF v = visible();
            int step = 1; while (step * 2 <= 1f / scale + 1e-3f || (v.width() / step) * (v.height() / step) > 1300000f) step *= 2;
            if (!opsActive() && step >= baseStep) { if (tile != null) { tile = null; invalidate(); } return; }
            final int st = step, g = ++gen;
            final int x = Math.max(0, (int) v.left), y = Math.max(0, (int) v.top), w = Math.min(s.w() - x, (int) Math.ceil(v.width()) + 1), h = Math.min(s.h() - y, (int) Math.ceil(v.height()) + 1);
            if (w < 2 || h < 2) return;
            msg = opsActive() ? "…" : msg; invalidate();
            new Thread(new Runnable() { public void run() {
                try {
                    float[][] rgb = s.read(x, y, w, h, st);
                    int tw = (w + st - 1) / st, th = (h + st - 1) / st;
                    if (g != gen) return;
                    prepare(s);
                    applyOps(rgb, tw, th, st, x, y, new Deconv.Progress() { public void on(float f) { } public boolean cancelled() { return g != gen; } });
                    if (g != gen) return;
                    final Bitmap b = Store.toBitmap(rgb, tw, th);
                    ui.post(new Runnable() { public void run() { if (g == gen && s == src) { tile = b; tileRect.set(x, y, x + w, y + h); if ("…".equals(msg)) msg = ""; invalidate(); } } });
                } catch (Throwable t) { /* superseded or source closed */ }
            } }).start();
        }

        @Override public boolean onTouchEvent(MotionEvent e) { if (src == null) return true; sg.onTouchEvent(e); gd.onTouchEvent(e); return true; }

        @Override protected void onDraw(Canvas c) {
            c.drawColor(0xFF000000);
            if (src != null && !fitted && getWidth() > 0) { scale = minScale(); ox = 0; oy = 0; clampView(); fitted = true; }
            p.setFilterBitmap(scale < 2f);
            if (base != null && src != null) { dst.set((0 - ox) * scale, (0 - oy) * scale, (src.w() - ox) * scale, (src.h() - oy) * scale); c.drawBitmap(base, null, dst, p); }
            if (tile != null) { dst.set((tileRect.left - ox) * scale, (tileRect.top - oy) * scale, (tileRect.right - ox) * scale, (tileRect.bottom - oy) * scale); c.drawBitmap(tile, null, dst, p); }
            float w = getWidth(), h = getHeight();
            p.setTypeface(Ui.MONO);
            if (psfThumb != null && psfMode != 0) { dst.set(w - Ui.dp(70), Ui.dp(8), w - Ui.dp(8), Ui.dp(70)); p.setFilterBitmap(false); c.drawBitmap(psfThumb, null, dst, p); p.setStyle(Paint.Style.STROKE); p.setColor(0xFFFF2B1C); c.drawRect(dst, p); p.setStyle(Paint.Style.FILL); }
            if (src != null) { p.setTextAlign(Paint.Align.LEFT); p.setTextSize(Ui.dp(11)); p.setColor(0xCCFFFFFF); c.drawText(src.w() + "x" + src.h() + "  " + Math.round(scale * 100) + "%", Ui.dp(8), Ui.dp(18), p); }
            if (src == null && msg.length() > 0) { p.setTextAlign(Paint.Align.CENTER); p.setTextSize(Ui.dp(14)); p.setColor(0xFFFFFFFF); float ts = p.measureText(msg); if (ts > w - Ui.dp(16)) p.setTextSize(Ui.dp(14) * (w - Ui.dp(16)) / ts); c.drawText(msg, w / 2, h / 2, p); }
            else if (msg.length() > 0) {
                p.setTextAlign(Paint.Align.CENTER); p.setTextSize(Ui.dp(12)); float tw = Math.min(w, p.measureText(msg));
                p.setColor(0xAA000000); c.drawRect(w / 2 - tw / 2 - Ui.dp(6), h - Ui.dp(34), w / 2 + tw / 2 + Ui.dp(6), h - Ui.dp(14), p);
                p.setColor(0xFFFFFFFF); if (p.measureText(msg) > w) p.setTextSize(Ui.dp(12) * w / p.measureText(msg)); c.drawText(msg, w / 2, h - Ui.dp(20), p);
            }
            if (progress >= 0) { p.setColor(0xAA000000); c.drawRect(0, h - Ui.dp(5), w, h, p); p.setColor(0xFFFF2B1C); c.drawRect(0, h - Ui.dp(5), w * progress, h, p); }
        }
    }
}
