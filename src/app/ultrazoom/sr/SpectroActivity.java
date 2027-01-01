package app.ultrazoom.sr;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import app.ultrazoom.sr.core.Chemo;
import app.ultrazoom.sr.core.Refract;
import app.ultrazoom.sr.core.Spectro;

/**
 * Three-band spectroscopy on a picture or a video frame: dark / white references, absorbance, chromaticity, published
 * colour indices, a free formula, false-colour map, area measurement with CSV log, pulse from a video.
 */
public class SpectroActivity extends Activity {
    private static final int T_INDEX = 0, T_NORM = 1, T_WHITE = 2, T_DARK = 3, T_AREA = 4, T_MAP = 5, T_SCALE = 6, T_FORMULA = 7, T_MEASURE = 8, T_SAVE = 9, T_PULSE = 10, T_MODEL = 11, T_SAMPLE = 12, T_REFR = 13;
    private static final int[] ORDER = {T_INDEX, T_MODEL, T_SAMPLE, T_NORM, T_WHITE, T_DARK, T_AREA, T_MAP, T_SCALE, T_FORMULA, T_MEASURE, T_SAVE, T_REFR, T_PULSE};
    private static final float[] AREAS = {0.02f, 0.05f, 0.10f, 0.20f, 0.50f, 1f};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private HandlerThread bgThread; private Handler bg;
    private SharedPreferences prefs;
    private SView view; private final Ui.LedButton[] tabs = new Ui.LedButton[14];
    private LabActivity.Src src; private Uri video;
    private float[][] pv; private int pw, ph; private float[] val; private Bitmap baseBmp, mapBmp;
    private float lo = 0, hi = 1;
    private final Spectro.Cal cal = new Spectro.Cal();
    private int group, item, areaIdx = 2, mapMode = 1; private boolean fixedScale;
    private String custom = "(G-R)/(G+R)";
    private Spectro.Expr expr; private String curName = ""; private String curInfo = ""; private boolean emission; private double pLo = Double.NaN, pHi = Double.NaN;
    private float roiX = 0.5f, roiY = 0.5f;
    private Spectro.Stat stat;
    private volatile int gen; private boolean working;
    private Chemo.Model model; private File modelFile;   // active calibrated model (null = plain index)

    // ------------------------------------------------------------------ lifecycle
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this); prefs = Ui.prefs(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Ui.bg); getWindow().setNavigationBarColor(Ui.bg);
        if (!Ui.dark) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        bgThread = new HandlerThread("uz-spectro"); bgThread.start(); bg = new Handler(bgThread.getLooper());
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(Ui.bg); root.setFitsSystemWindows(true);
        LinearLayout top = new LinearLayout(this);
        top.addView(btn("\u25C4 CAM", "", new Runnable() { public void run() { finish(); } }), lp(0, Ui.dp(40), 1));
        Ui.LedButton mb = btn(Ui.s("MEASURE", "MISURA"), "\u25C9", new Runnable() { public void run() { takeMeasure(); } }); mb.on = true;
        top.addView(mb, lp(0, Ui.dp(40), 1.2f));
        top.addView(btn(Ui.s("IMAGE", "IMMAGINE"), "", new Runnable() { public void run() { pickDoc("image/*", 1); } }), lp(0, Ui.dp(40), 1.3f));
        top.addView(btn("VIDEO", "", new Runnable() { public void run() { pickDoc("video/*", 2); } }), lp(0, Ui.dp(40), 1));
        top.addView(btn("CSV", "", new Runnable() { public void run() { exportDialog(); } }), lp(0, Ui.dp(40), 0.8f));
        top.addView(btn("?", "", new Runnable() { public void run() { guide(); } }), lp(0, Ui.dp(40), 0.6f));
        root.addView(top, lp(-1, -2, 0));
        view = new SView(this);
        root.addView(view, lp(-1, 0, 1));
        LinearLayout tr = new LinearLayout(this);
        String[] caps = {Ui.s("INDEX", "INDICE"), Ui.s("NORMALISE", "NORMALIZZA"), Ui.s("WHITE REF", "RIF. BIANCO"), Ui.s("DARK REF", "RIF. NERO"), "AREA", Ui.s("MAP", "MAPPA"), Ui.s("SCALE", "SCALA"),
                "FORMULA", Ui.s("MEASURE", "MISURA"), Ui.s("SAVE MAP", "SALVA MAPPA"), Ui.s("PULSE", "POLSO"), Ui.s("PROJECT", "PROGETTO"), Ui.s("SAMPLE", "CAMPIONE"), Ui.s("REFRACTION", "RIFRAZIONE")};
        for (int kk = 0; kk < ORDER.length; kk++) {
            final int id = ORDER[kk], k = id;
            tabs[k] = btn(caps[k], "-", new Runnable() { public void run() { tabClick(id); } });
            tr.addView(tabs[k], lp(Ui.dp(k == T_INDEX ? 150 : k == T_MODEL ? 120 : 86), Ui.dp(48), 0));
        }
        HorizontalScrollView hs = new HorizontalScrollView(this); hs.setHorizontalScrollBarEnabled(false); hs.addView(tr);
        root.addView(hs, lp(-1, -2, 0));
        setContentView(root);

        group = clamp(prefs.getInt("spGroup", 1), 0, Spectro.G_CUSTOM); item = prefs.getInt("spItem", 0); custom = prefs.getString("spCustom", custom);
        cal.norm = prefs.getBoolean("spNorm", false); cal.white = parse3(prefs.getString("spWhite", "")); cal.dark = parse3(prefs.getString("spDark", ""));
        areaIdx = clamp(prefs.getInt("spArea", 2), 0, AREAS.length - 1); mapMode = clamp(prefs.getInt("spMap", 1), 0, 2); fixedScale = prefs.getBoolean("spFixed", false);
        String mf = prefs.getString("spModel", "");
        if (mf.length() > 0 && new File(mf).exists()) try { model = Chemo.fromJson(readFile(new File(mf))); modelFile = new File(mf); } catch (Throwable t) { model = null; modelFile = null; }
        select();
        String tif = getIntent().getStringExtra("tif"), img = getIntent().getStringExtra("img");
        boolean ok = false;
        if (tif != null && new File(tif).exists()) try { setSrc(new LabActivity.TiffSrc(new File(tif)), null); ok = true; } catch (Throwable t) { /* fall through */ }
        if (!ok && img != null && new File(img).exists()) try { setSrc(new LabActivity.DecSrc(new java.io.FileInputStream(img)), null); ok = true; } catch (Throwable t) { /* fall through */ }
        if (!ok) view.msg = Ui.s("Open a picture or a video (IMAGE / VIDEO)", "Apri una foto o un video (IMMAGINE / VIDEO)");
        refresh();
    }

    @Override protected void onDestroy() { super.onDestroy(); gen++; bgThread.quitSafely(); final LabActivity.Src s = src; src = null; if (s != null) try { s.close(); } catch (Throwable t) { /* ignore */ } }

    private static int clamp(int v, int a, int b) { return v < a ? a : v > b ? b : v; }

    private static float[] parse3(String s) {
        try { String[] p = s.split(","); if (p.length != 3) return null; return new float[]{Float.parseFloat(p[0]), Float.parseFloat(p[1]), Float.parseFloat(p[2])}; } catch (Throwable t) { return null; }
    }

    private static String str3(float[] a) { return a == null ? "" : a[0] + "," + a[1] + "," + a[2]; }

    private Ui.LedButton btn(String cap, String val, final Runnable a) {
        Ui.LedButton b = new Ui.LedButton(this, cap, val); b.showLed = false;
        b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { a.run(); } });
        return b;
    }

    private static LinearLayout.LayoutParams lp(int w, int h, float wt) { return new LinearLayout.LayoutParams(w, h, wt); }

    private void say(final String m) { ui.post(new Runnable() { public void run() { view.msg = m; view.invalidate(); } }); }

    // ------------------------------------------------------------------ selection of the quantity
    /** Resolve group / item / custom formula into the compiled expression and remember it for the live view of the camera screen. */
    private void select() {
        Spectro.Preset[] g = group == Spectro.G_CUSTOM ? new Spectro.Preset[0] : Spectro.group(group);
        try {
            if (group == Spectro.G_CUSTOM || g.length == 0) {
                expr = Spectro.compile(custom); curName = custom; curInfo = Ui.s("Your formula", "La tua formula"); emission = false; pLo = pHi = Double.NaN; group = Spectro.G_CUSTOM;
            } else {
                item = clamp(item, 0, g.length - 1); Spectro.Preset p = g[item];
                expr = Spectro.compile(p.formula); curName = Ui.it ? p.nameIt : p.nameEn; curInfo = (Ui.it ? p.it : p.en) + "\n= " + p.formula; emission = p.emission; pLo = p.lo; pHi = p.hi;
            }
        } catch (IllegalArgumentException e) {
            expr = Spectro.compile("G"); curName = "G"; curInfo = String.valueOf(e.getMessage()); emission = false; pLo = pHi = Double.NaN;
        }
        prefs.edit().putInt("spGroup", group).putInt("spItem", item).putString("spCustom", custom).putBoolean("spNorm", cal.norm).putString("spWhite", str3(cal.white)).putString("spDark", str3(cal.dark))
                .putInt("spArea", areaIdx).putInt("spMap", mapMode).putBoolean("spFixed", fixedScale)
                .putString("spLiveFormula", expr.text).putString("spLiveName", curName).putBoolean("spLiveEmission", emission)
                .putFloat("spLiveLo", (float) pLo).putFloat("spLiveHi", (float) pHi)
                .putString("spModel", modelFile == null ? "" : modelFile.getAbsolutePath()).putString("spLiveModel", model != null && model.ready() && modelFile != null ? modelFile.getAbsolutePath() : "").apply();
    }

    /** What is computed for every pixel: the calibrated model when one is active and fitted, otherwise the chosen index. */
    private Spectro.Fn fn() { return model != null && model.ready() ? model : expr; }
    private boolean modelOn() { return model != null && model.ready(); }
    private boolean emissionNow() { return modelOn() ? model.emission : emission; }

    private void chooseIndex() {
        final String[] gs = Ui.it ? Spectro.GROUPS_IT : Spectro.GROUPS_EN;
        new Ui.Dlg(this).setTitle(Ui.s("Application", "Applicazione")).setItems(gs, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                if (w == Spectro.G_CUSTOM) { formulaDialog(); return; }
                final int g = w; final Spectro.Preset[] ps = Spectro.group(g); String[] names = new String[ps.length];
                for (int k = 0; k < ps.length; k++) names[k] = (Ui.it ? ps[k].nameIt : ps[k].nameEn) + (ps[k].formula.length() <= 26 && !ps[k].formula.equals(ps[k].nameEn) ? "   =  " + ps[k].formula : "");
                new Ui.Dlg(SpectroActivity.this).setTitle(gs[g]).setItems(names, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d2, int w2) { group = g; item = w2; if (modelOn()) { model = null; modelFile = null; } select(); view.msg = curInfo; refresh(); recompute(false); }
                }).show();
            }
        }).show();
    }

    private void formulaDialog() {
        final EditText e = new EditText(this); e.setSingleLine(false); e.setText(expr != null ? expr.text : custom); e.setSelection(e.getText().length());
        e.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        new Ui.Dlg(this).setTitle("FORMULA").setView(e)
                .setMessage(Ui.s("Names: R G B (signal), rn gn bn (share of the sum), AR AG AB (absorbance), L a b C (CIELAB), H S V, Y.\nOperators + - * / ^ ( ).  Functions: log (base 10), ln, sqrt, abs, exp, atan, atan2(y,x), min, max, pow.",
                        "Nomi: R G B (segnale), rn gn bn (quota sulla somma), AR AG AB (assorbanza), L a b C (CIELAB), H S V, Y.\nOperatori + - * / ^ ( ).  Funzioni: log (base 10), ln, sqrt, abs, exp, atan, atan2(y,x), min, max, pow."))
                .setNegativeButton(Ui.s("Cancel", "Annulla"), null)
                .setPositiveButton("OK", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    String f = e.getText().toString().trim();
                    try { Spectro.compile(f); custom = f; group = Spectro.G_CUSTOM; if (modelOn()) { model = null; modelFile = null; } select(); view.msg = ""; refresh(); recompute(false); }
                    catch (IllegalArgumentException ex) { view.msg = Ui.s("Formula not valid: ", "Formula non valida: ") + ex.getMessage(); view.invalidate(); }
                } }).show();
    }

    private void tabClick(int id) {
        if (working) return;
        switch (id) {
            case T_INDEX: chooseIndex(); return;
            case T_FORMULA: formulaDialog(); return;
            case T_MODEL: modelDialog(); return;
            case T_SAMPLE: sampleDialog("", ""); return;
            case T_REFR: refractionDialog(); return;
            case T_NORM:
                if (model != null) {   // a project decides for itself: its variables are built either on the absolute or on the normalised channels
                    if (model.imported) { view.msg = Ui.s("Imported model: it uses the channels it was built with (", "Modello importato: usa i canali con cui \u00E8 stato creato (") + (model.norm ? Ui.s("normalised", "normalizzati") : Ui.s("absolute", "assoluti")) + ")"; view.invalidate(); return; }
                    model.norm = !model.norm; view.msg = model.norm ? Ui.s("Project on NORMALISED channels: every variable (shares, absorbances, colour) is built on R, G, B divided by their sum, after dark and white. Brightness, lamp power and sensor gain no longer matter.", "Progetto su canali NORMALIZZATI: ogni variabile (quote, assorbanze, colore) \u00E8 costruita su R, G, B divisi per la loro somma, dopo nero e bianco. Luminosit\u00E0, potenza della lampada e guadagno del sensore non contano pi\u00F9.") : Ui.s("Project on ABSOLUTE channels (brightness counts)", "Progetto su canali ASSOLUTI (la luminosit\u00E0 conta)");
                    refresh(); refit(); return;
                }
                cal.norm = !cal.norm; view.msg = cal.norm ? Ui.s("R, G, B are now shares of their sum: brightness and shading are removed, only the colour remains", "R, G, B sono ora quote della loro somma: luminosit\u00E0 e ombre spariscono, resta solo il colore") : ""; break;
            case T_WHITE: case T_DARK: {
                boolean w = id == T_WHITE;
                if ((w ? cal.white : cal.dark) != null) { if (w) cal.white = null; else cal.dark = null; view.msg = Ui.s("Reference removed", "Riferimento rimosso"); break; }
                if (stat == null || stat.n == 0) { view.msg = Ui.s("Tap the reference area first", "Tocca prima l'area di riferimento"); view.invalidate(); return; }
                float[] r = {(float) stat.raw[0], (float) stat.raw[1], (float) stat.raw[2]};
                if (w) {
                    float[] d = cal.dark; boolean okW = true; for (int k = 0; k < 3; k++) if (r[k] - (d == null ? 0 : d[k]) < 0.004f) okW = false;
                    if (!okW) { view.msg = Ui.s("That area is too dark to be a white reference", "Quell'area \u00E8 troppo scura per fare da bianco"); view.invalidate(); return; }
                    if (r[0] > 0.97f || r[1] > 0.97f || r[2] > 0.97f) view.msg = Ui.s("White set, but it is saturated: lower the exposure for accurate values", "Bianco impostato, ma \u00E8 saturo: riduci l'esposizione per valori accurati");
                    else view.msg = Ui.s("White set from the selected area: signal = (S \u2212 dark) / (white \u2212 dark)", "Bianco impostato dall'area scelta: segnale = (S \u2212 nero) / (bianco \u2212 nero)");
                    cal.white = r;
                } else { cal.dark = r; view.msg = Ui.s("Dark set from the selected area (lens covered or light off)", "Nero impostato dall'area scelta (obiettivo coperto o luce spenta)"); }
                break;
            }
            case T_AREA: areaIdx = (areaIdx + 1) % AREAS.length; select(); refresh(); recompute(true); return;
            case T_MAP: mapMode = (mapMode + 1) % 3; select(); refresh(); view.invalidate(); return;
            case T_SCALE: fixedScale = !fixedScale; break;
            case T_MEASURE: measureDialog(); return;
            case T_SAVE: saveMap(); return;
            case T_PULSE: pulse(); return;
            default: return;
        }
        select(); refresh(); recompute(false);
    }

    private void refresh() {
        tabs[T_INDEX].set(curName.length() > 20 ? curName.substring(0, 19) + "\u2026" : curName, !modelOn()); tabs[T_INDEX].setAlpha(modelOn() ? 0.45f : 1f);
        tabs[T_MODEL].set(model == null ? "\u2013" : (model.name.length() > 15 ? model.name.substring(0, 14) + "\u2026" : model.name), modelOn());
        tabs[T_SAMPLE].set(model == null ? "\u2013" : "+ " + model.samples.size(), model != null); tabs[T_SAMPLE].setAlpha(model == null ? 0.4f : 1f);
        tabs[T_NORM].set((model != null ? model.norm : cal.norm) ? "\u03A3 ON" : "OFF", model != null ? model.norm : cal.norm); tabs[T_NORM].setAlpha(model != null && model.imported ? 0.5f : 1f);
        tabs[T_WHITE].set(cal.white != null ? (emissionNow() ? Ui.s("unused", "non usato") : "OK") : Ui.s("set", "imposta"), cal.white != null && !emissionNow());
        tabs[T_DARK].set(cal.dark != null ? "OK" : Ui.s("set", "imposta"), cal.dark != null);
        tabs[T_AREA].set(AREAS[areaIdx] >= 1f ? Ui.s("ALL", "TUTTO") : Math.round(AREAS[areaIdx] * 100) + "%", false);
        tabs[T_MAP].set(mapMode == 0 ? "OFF" : mapMode == 1 ? "60%" : "100%", mapMode > 0);
        boolean canFix = !Double.isNaN(pLo) && !Double.isNaN(pHi) && !modelOn();
        tabs[T_SCALE].set(fixedScale && canFix ? Ui.s("FIXED", "FISSA") : "AUTO", fixedScale && canFix); tabs[T_SCALE].setAlpha(canFix ? 1f : 0.4f);
        tabs[T_FORMULA].set(group == Spectro.G_CUSTOM ? "ON" : Ui.s("edit", "scrivi"), group == Spectro.G_CUSTOM);
        tabs[T_MEASURE].set("+ CSV", true); tabs[T_SAVE].set("JPEG", false);
        tabs[T_REFR].set(prefs.getFloat("rfWater", 0) > 0 ? Ui.s("water set", "acqua ok") : "n", prefs.getFloat("rfWater", 0) > 0);
        tabs[T_PULSE].set("\u25B6 BPM", true); tabs[T_PULSE].setVisibility(video != null ? View.VISIBLE : View.GONE);
        view.invalidate();
    }

    // ------------------------------------------------------------------ sources
    private void pickDoc(String mime, int rc) {
        if (working) return;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT); i.addCategory(Intent.CATEGORY_OPENABLE); i.setType(mime);
        try { startActivityForResult(i, rc); } catch (Throwable t) { view.msg = String.valueOf(t.getMessage()); view.invalidate(); }
    }

    /** Open the measuring camera: one picture of the sample, taken with fixed settings if the user fixed them. */
    private void takeMeasure() {
        if (working) return;
        try {
            // what the measuring camera shows live: the same quantity (index, formula or model), references and scale as this screen
            final boolean mo = modelOn(); Spectro.Cal c = cal.copy(); if (mo) c.norm = model.norm;
            SnapActivity.liveFn = fn(); SnapActivity.liveCal = c; SnapActivity.liveEm = emissionNow(); SnapActivity.liveName = mo ? model.name : curName;
            boolean cls = mo && model.classify; SnapActivity.liveLo = cls ? 0 : !mo && fixedScale ? pLo : Double.NaN; SnapActivity.liveHi = cls ? Math.max(1, model.classes.length - 1) : !mo && fixedScale ? pHi : Double.NaN;
            SnapActivity.liveHeavy = mo && model.algo != Chemo.A_LINEAR;
            SnapActivity.liveReader = new SnapActivity.Reader() { public String text(Spectro.Stat s) { try { return resultText(s); } catch (Throwable t) { return ""; } } };
            Intent i = new Intent(this, SnapActivity.class); i.putExtra("area", AREAS[areaIdx]); startActivityForResult(i, 5);
        } catch (Throwable t) { view.msg = String.valueOf(t.getMessage()); view.invalidate(); }
    }

    /** After a measurement picture: show it, measure the centre square and, if a project is open, ask at once what the sample is. */
    private void measured(String path, String note) {
        try { setSrc(new LabActivity.DecSrc(new java.io.FileInputStream(path)), null); }
        catch (Throwable t) { view.msg = Ui.s("Cannot open the measurement: ", "Impossibile aprire la misura: ") + t.getMessage(); refresh(); return; }
        view.msg = Ui.s("Measurement taken (", "Misura presa (") + note + ")" + (model == null ? Ui.s(". Open or create a PROJECT to collect samples and build a model.", ". Apri o crea un PROGETTO per raccogliere campioni e costruire un modello.") : "");
        refresh(); final int g0 = gen;
        if (model != null) ui.postDelayed(new Runnable() { int tries; public void run() {
            if (isFinishing() || working) return; if (stat != null && stat.n > 0) { sampleDialog("", ""); return; }
            if (++tries < 40) ui.postDelayed(this, 150);
        } }, 250);
    }

    @Override protected void onActivityResult(int rc, int res, Intent data) {
        if (rc == 5) { if (res == RESULT_OK && data != null && data.getStringExtra("file") != null) measured(data.getStringExtra("file"), String.valueOf(data.getStringExtra("note"))); return; }
        if (rc == 3) {   // speech: fill the sample form with what was heard, the user confirms with Add
            java.util.ArrayList<String> r = res == RESULT_OK && data != null ? data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS) : null;
            if (r == null || r.isEmpty()) { sampleDialog("", ""); return; }
            if (model != null && model.byClass()) { heardClass(r.get(0)); return; }
            Object[] o = Chemo.parseLabel(r.get(0)); Double val = (Double) o[1];
            sampleDialog((String) o[0], val == null ? "" : (val == Math.rint(val) ? String.valueOf(val.longValue()) : String.valueOf(val))); return;
        }
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri u = data.getData();
        if (rc == 4) { importModel(u); return; }
        if (rc == 1) {
            try { setSrc(new LabActivity.DecSrc(getContentResolver().openInputStream(u)), null); view.msg = ""; }
            catch (Throwable t) { view.msg = Ui.s("Cannot open image: ", "Impossibile aprire l'immagine: ") + t.getMessage(); }
            refresh();
        } else if (rc == 2) {
            view.msg = Ui.s("Opening video\u2026", "Apertura video\u2026"); view.invalidate();
            bg.post(new Runnable() { public void run() {
                MediaMetadataRetriever m = new MediaMetadataRetriever();
                try {
                    m.setDataSource(SpectroActivity.this, u);
                    Bitmap f = null; try { f = m.getFrameAtIndex(0); } catch (Throwable t) { /* older codecs */ }
                    if (f == null) f = m.getFrameAtTime(0);
                    if (f == null) throw new Exception("no frame");
                    final Bitmap fb = f.getConfig() == Bitmap.Config.ARGB_8888 ? f : f.copy(Bitmap.Config.ARGB_8888, false);
                    ui.post(new Runnable() { public void run() { setSrc(new LabActivity.BmpSrc(fb), u); view.msg = Ui.s("First frame shown. Tap the skin area, then PULSE", "Primo fotogramma. Tocca l'area di pelle, poi POLSO"); refresh(); } });
                } catch (final Throwable t) { say(Ui.s("Cannot open video: ", "Impossibile aprire il video: ") + t.getMessage()); }
                finally { try { m.release(); } catch (Throwable t) { /* ignore */ } }
            } });
        }
    }

    private void setSrc(LabActivity.Src s, Uri vid) {
        gen++;
        final LabActivity.Src old = src;
        src = s; video = vid; pv = null; val = null; baseBmp = null; mapBmp = null; stat = null; roiX = roiY = 0.5f; view.reset();
        if (old != null && old != s) bg.post(new Runnable() { public void run() { try { old.close(); } catch (Throwable t) { /* ignore */ } } });
        recompute(false);
    }

    // ------------------------------------------------------------------ computation
    private int[] roiRect(int W, int H) {
        float a = AREAS[areaIdx];
        if (a >= 1f) return new int[]{0, 0, W, H};
        int side = Math.max(4, Math.round(Math.min(W, H) * a)), x = clamp(Math.round(roiX * W) - side / 2, 0, Math.max(0, W - side)), y = clamp(Math.round(roiY * H) - side / 2, 0, Math.max(0, H - side));
        return new int[]{x, y, Math.min(side, W), Math.min(side, H)};
    }

    /** Recompute the map (unless only the area moved) and the area measurement, off the UI thread. */
    private void recompute(final boolean areaOnly) {
        final LabActivity.Src s = src; final Spectro.Fn e = fn();
        if (s == null || e == null) return;
        final boolean mo = modelOn(), cls = mo && model.classify;
        final int g = ++gen; final Spectro.Cal c = cal.copy(); if (mo) c.norm = model.norm; final boolean em = emissionNow();
        final boolean fix = cls || (!mo && fixedScale && !Double.isNaN(pLo) && !Double.isNaN(pHi)); final double flo = cls ? 0 : pLo, fhi = cls ? Math.max(1, model.classes.length - 1) : pHi;
        bg.post(new Runnable() { public void run() {
            try {
                if (g != gen) return;
                final int W = s.w(), H = s.h();
                float[][] p = pv; int w = pw, h = ph; Bitmap bb = null;
                if (p == null) {
                    int step = 1; while ((long) (W / step) * (H / step) > 1000000L) step *= 2;
                    p = s.read(0, 0, W, H, step); w = (W + step - 1) / step; h = (H + step - 1) / step; bb = Store.toBitmap(p, w, h);
                }
                if (g != gen) return;
                float[] v = null; Bitmap mb = null; float l = 0, hh = 1; int mw = w, mh = h;
                if (!areaOnly || val == null) {
                    long cost = e instanceof Chemo.Model ? ((Chemo.Model) e).cost() : 60; int sub = 1; while ((long) (w / sub) * (h / sub) * cost > 250000000L && sub < 16) sub++;
                    float[][] pp = p;
                    if (sub > 1) { mw = (w + sub - 1) / sub; mh = (h + sub - 1) / sub; pp = new float[3][mw * mh]; for (int ch = 0; ch < 3; ch++) for (int y = 0; y < mh; y++) for (int x = 0; x < mw; x++) pp[ch][y * mw + x] = p[ch][Math.min(h - 1, y * sub) * w + Math.min(w - 1, x * sub)]; }
                    v = new float[mw * mh]; Spectro.map(pp, mw * mh, c, em, e, v);
                    if (fix) { l = (float) flo; hh = (float) fhi; } else { float[] r = Spectro.range(v, mw * mh); l = r[0]; hh = r[1]; }
                    int[] px = new int[mw * mh]; Spectro.colorize(v, mw * mh, l, hh, px); mb = Bitmap.createBitmap(px, mw, mh, Bitmap.Config.ARGB_8888);
                    if (sub > 1) { Bitmap big = Bitmap.createScaledBitmap(mb, w, h, false); mb.recycle(); mb = big; }
                }
                if (g != gen) return;
                int[] rr = roiRect(W, H); int st = 1; while ((long) (rr[2] / st) * (rr[3] / st) > 400000L) st *= 2;
                float[][] reg = s.read(rr[0], rr[1], rr[2], rr[3], st); final Spectro.Stat stt = Spectro.measure(reg, reg[0].length, c, em, e);
                final float[][] fp = p; final int fw = w, fh = h; final Bitmap fbb = bb, fmb = mb; final float[] fv = v; final float fl = l, fhh = hh;
                ui.post(new Runnable() { public void run() {
                    if (g != gen || s != src) return;
                    pv = fp; pw = fw; ph = fh; if (fbb != null) baseBmp = fbb;
                    if (fv != null) { val = fv; mapBmp = fmb; lo = fl; hi = fhh; }
                    stat = stt; view.warn = warning(stt); view.invalidate();
                } });
            } catch (OutOfMemoryError t) { say(Ui.s("Out of memory", "Memoria insufficiente")); }
            catch (Throwable t) { if (g == gen) say(Ui.s("Cannot read the image: ", "Impossibile leggere l'immagine: ") + t); }
        } });
    }

    /** Conditions under which the active model should not be trusted for this measurement. */
    private String warning(Spectro.Stat s) {
        if (!modelOn() || s == null || s.n == 0) return "";
        String w = "";
        if (model.white && cal.white == null) w = Ui.s("This model was calibrated with a white reference: set WHITE REF", "Questo modello \u00E8 stato calibrato con il bianco: imposta RIF. BIANCO");
        else if (model.outside(plainVars(s))) w = Ui.s("Outside the calibrated range: extrapolated value", "Fuori dal campo di calibrazione: valore estrapolato");
        return w;
    }

    /** Quantities of the measured area as a model sees them (referenced signal; on the normalised channels if the model was built that way). */
    private double[] plainVars(Spectro.Stat s) { double[] v = new double[Spectro.NV]; Spectro.Cal nc = null; if (model != null && model.norm) { nc = new Spectro.Cal(); nc.norm = true; } Spectro.vars((float) s.sig[0], (float) s.sig[1], (float) s.sig[2], nc, true, Spectro.NEED_ALL, v); return v; }

    /** Result line: value with unit, or class with its probability. */
    private String resultText(Spectro.Stat s) {
        if (!modelOn()) return curName + " = " + num(s.value) + "  \u00B1 " + num(s.sd);
        if (!model.classify) return model.name + " = " + num(s.value) + (model.unit.length() > 0 ? " " + model.unit : "") + (Double.isNaN(model.rmsecv) ? "" : "  (\u00B1 " + num(model.rmsecv) + ")");
        int k = Math.max(0, Math.min(model.classes.length - 1, (int) Math.round(s.value))); double[] pr = model.probabilities(plainVars(s));
        return model.name + ": " + model.classes[k] + String.format(Locale.US, "  %.0f%%", pr[k] * 100);
    }

    static String readFile(File f) throws java.io.IOException { java.io.InputStream is = new java.io.FileInputStream(f); try { return readText(is); } finally { is.close(); } }

    static String readText(java.io.InputStream is) throws java.io.IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); byte[] b = new byte[8192]; int n;
        while ((n = is.read(b)) > 0) { o.write(b, 0, n); if (o.size() > 16000000) throw new java.io.IOException("file too large"); }
        return new String(o.toByteArray(), "UTF-8");
    }

    // ------------------------------------------------------------------ calibrated models
    private File modelsDir() { File d = new File(getFilesDir(), "spmodels"); d.mkdirs(); return d; }

    private void saveModel() throws java.io.IOException {
        if (model == null) return;
        if (modelFile == null) modelFile = new File(modelsDir(), "m" + System.currentTimeMillis() + ".json");
        Writer o = new OutputStreamWriter(new FileOutputStream(modelFile), "UTF-8"); try { o.write(Chemo.toJson(model, true)); } finally { o.close(); }
    }

    private String summary(Chemo.Model m) {
        switch (m.status) {
            case Chemo.S_QUANT: return String.format(Locale.US, Ui.s("%d samples \u00B7 RMSEC %s \u00B7 RMSECV %s \u00B7 R\u00B2cv %.3f \u00B7 uses %s", "%d campioni \u00B7 RMSEC %s \u00B7 RMSECV %s \u00B7 R\u00B2cv %.3f \u00B7 usa %s"), m.nFit, num(m.rmsec), num(m.rmsecv), m.r2cv, java.util.Arrays.toString(m.features)) + methodLine(m);
            case Chemo.S_CLASS: return String.format(Locale.US, Ui.s("%d samples \u00B7 %d classes \u00B7 cross-validated accuracy %.0f%% \u00B7 uses %s", "%d campioni \u00B7 %d classi \u00B7 accuratezza in validazione incrociata %.0f%% \u00B7 usa %s"), m.nFit, m.classes.length, m.accCv * 100, java.util.Arrays.toString(m.features)) + methodLine(m);
            case Chemo.S_IMPORTED: return Ui.s("Imported model", "Modello importato") + " (" + algoName(m) + ") \u00B7 " + (m.classify ? m.classes.length + Ui.s(" classes: ", " classi: ") + java.util.Arrays.toString(m.classes) : m.features.length + Ui.s(" variables", " variabili")) + "\n" + Ui.s("SAMPLE confirms or corrects a result and refines the model", "CAMPIONE conferma o corregge un risultato e affina il modello");
            case Chemo.S_ADJUSTED:
                if (m.classify) return String.format(Locale.US, Ui.s("Imported (%s), refined with %d phone samples \u00B7 correct on them: %.0f%% before, %.0f%% now \u00B7 local memory %s \u00B7 classes unchanged", "Importato (%s), affinato con %d campioni del telefono \u00B7 corretti su questi: %.0f%% prima, %.0f%% ora \u00B7 memoria locale %s \u00B7 classi invariate"), algoName(m), m.nFit, m.accBefore * 100, m.accAfter * 100, m.memOn ? Ui.s("on", "attiva") : Ui.s("off", "non attiva"));
                return String.format(Locale.US, Ui.s("Imported (%s), refined with %d phone samples: y = %.3f + %.3f\u00B7model \u00B7 residual %s \u00B7 local memory %s", "Importato (%s), affinato con %d campioni del telefono: y = %.3f + %.3f\u00B7modello \u00B7 residuo %s \u00B7 memoria locale %s"), algoName(m), m.nFit, m.adjA, m.adjB, num(m.memOn ? m.accAfter : m.rmsec), m.memOn ? Ui.s("on", "attiva") : Ui.s("off", "non attiva"));
            default: return String.format(Locale.US, Ui.s("%d samples: at least 3 with a value (quantity) or 2 different names (classes) are needed", "%d campioni: ne servono almeno 3 con un valore (quantit\u00E0) oppure 2 nomi diversi (classi)"), m.samples.size());
        }
    }

    private static String methodLine(Chemo.Model m) {
        String l = "\n" + Ui.s("Method: ", "Metodo: ") + trainedName(m.trained.length() > 0 ? m.trained : Chemo.TRAIN[0]);
        if ("n<8".equals(m.cvNote)) l += Ui.s(" (the chosen method needs 8 samples)", " (il metodo scelto richiede 8 campioni)");
        else if (m.cvNote.length() > 0) l += "\n" + Ui.s("Cross-validation: ", "Validazione incrociata: ") + m.cvNote;
        return l;
    }

    private static String algoName(Chemo.Model m) { return m.algo == Chemo.A_MLP ? Ui.s("neural network", "rete neurale") : m.algo == Chemo.A_FOREST ? Ui.s("tree ensemble", "foresta di alberi") : m.algo == Chemo.A_SVM ? "SVM" : Ui.s("linear", "lineare"); }

    private void activate(Chemo.Model m, File f) { model = m; modelFile = f; select(); view.msg = m == null ? "" : m.name + "\n" + summary(m); refresh(); recompute(false); }

    private void modelDialog() {
        final File[] files = modelsDir().listFiles(); final java.util.ArrayList<File> fl = new java.util.ArrayList<File>(); final java.util.ArrayList<String> items = new java.util.ArrayList<String>();
        items.add(Ui.s("\u2013 no model (use INDEX) \u2013", "\u2013 nessun modello (usa INDICE) \u2013"));
        if (files != null) { java.util.Arrays.sort(files); for (File f : files) try {
            Chemo.Model m = Chemo.fromJson(readFile(f)); fl.add(f);
            items.add(m.name + (m.unit.length() > 0 ? " [" + m.unit + "]" : "") + "   " + (m.status == Chemo.S_EMPTY ? Ui.s("to calibrate", "da calibrare") : m.classify ? Ui.s("classes", "classi") : Ui.s("quantity", "quantit\u00E0")) + " \u00B7 n " + m.samples.size());
        } catch (Throwable t) { /* unreadable file: skip */ } }
        final int nModels = fl.size();
        items.add(Ui.s("+ New project (collect samples, build the model here)", "+ Nuovo progetto (raccogli campioni, crea qui il modello)")); items.add(Ui.s("Import model (JSON, or CSV coefficients)", "Importa modello (JSON, o coefficienti CSV)"));
        if (model != null) {
            items.add(Ui.s("Export model and data", "Esporta modello e dati")); items.add(Ui.s("Samples (list, delete)", "Campioni (elenco, elimina)"));
            items.add(model.imported ? Ui.s("Discard the imported model, build one from the phone samples only", "Scarta il modello importato, creane uno dai soli campioni del telefono") : Ui.s("Rebuild the model now", "Ricalcola ora il modello")); items.add(Ui.s("Delete this project", "Elimina questo progetto"));
            if (!model.imported) { items.add(Ui.s("Method: ", "Metodo: ") + methodName(model.train)); items.add(Ui.s("Channels: ", "Canali: ") + (model.norm ? Ui.s("NORMALISED (brightness factored out)", "NORMALIZZATI (luminosit\u00E0 esclusa)") : Ui.s("absolute", "assoluti")) + "\n" + Ui.s("Tap to switch: the model is rebuilt from the same samples", "Tocca per cambiare: il modello viene ricalcolato dagli stessi campioni")); }
        }
        new Ui.Dlg(this).setTitle(Ui.s("Projects and models", "Progetti e modelli")).setItems(items.toArray(new String[0]), new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                if (w == 0) { activate(null, null); return; }
                if (w <= nModels) { try { activate(Chemo.fromJson(readFile(fl.get(w - 1))), fl.get(w - 1)); } catch (Throwable t) { view.msg = String.valueOf(t.getMessage()); view.invalidate(); } return; }
                int a = w - nModels - 1;
                if (a == 0) newModelDialog();
                else if (a == 1) pickDoc("*/*", 4);
                else if (a == 2) exportModel();
                else if (a == 3) samplesDialog();
                else if (a == 6) methodDialog();
                else if (a == 7) tabClick(T_NORM);
                else if (a == 4) { if (model.imported) { model.imported = false; if (model.kind == Chemo.K_AUTO) model.kind = model.classify ? Chemo.K_CLASS : Chemo.K_QUANT; } refit(); }
                else if (a == 5) new Ui.Dlg(SpectroActivity.this).setMessage(Ui.s("Delete the model \"", "Eliminare il modello \"") + model.name + Ui.s("\" and its samples?", "\" e i suoi campioni?")).setNegativeButton(Ui.s("Cancel", "Annulla"), null)
                        .setPositiveButton(Ui.s("Delete", "Elimina"), new DialogInterface.OnClickListener() { public void onClick(DialogInterface d2, int w2) { if (modelFile != null) modelFile.delete(); activate(null, null); } }).show();
            }
        }).show();
    }

    /** Rebuild the active model from its samples (can take seconds with many samples and the non-linear methods): off the UI thread. */
    private void refit() {
        final Chemo.Model m = model; if (m == null || working) return;
        working = true; view.msg = Ui.s("Building the model\u2026", "Calcolo del modello\u2026"); view.invalidate();
        bg.post(new Runnable() { public void run() {
            String err = null; Chemo.Model c = null;
            try { c = Chemo.fromJson(Chemo.toJson(m, true)); Chemo.fit(c); } catch (Throwable t) { err = String.valueOf(t); }   // work on a copy: the screen keeps using the old model meanwhile
            final String fe = err; final Chemo.Model fc = c;
            ui.post(new Runnable() { public void run() {
                working = false;
                if (model != m) return;
                if (fc != null && fe == null) model = fc;
                try { saveModel(); } catch (Throwable t) { /* shown below */ }
                select(); view.msg = fe != null ? fe : model.name + "\n" + summary(model); refresh(); recompute(false);
            } });
        } });
    }

    private static final int[] METHODS = {Chemo.T_AUTO, Chemo.T_PLS, Chemo.T_FOREST, Chemo.T_SVM, Chemo.T_MLP, Chemo.T_BEST};

    private static String methodName(int t) {
        switch (t) {
            case Chemo.T_PLS: return "PLS";
            case Chemo.T_FOREST: return Ui.s("Random forest", "Foresta casuale");
            case Chemo.T_SVM: return Ui.s("SVM (Gaussian kernel)", "SVM (nucleo gaussiano)");
            case Chemo.T_MLP: return Ui.s("Neural network", "Rete neurale");
            case Chemo.T_BEST: return Ui.s("Best of all (cross-validation)", "Il migliore di tutti (validazione incrociata)");
            default: return Ui.s("Linear, automatic variables", "Lineare, variabili automatiche");
        }
    }

    private static String trainedName(String t) { for (int k = 0; k < Chemo.TRAIN.length; k++) if (Chemo.TRAIN[k].equals(t)) return methodName(k); return t; }

    private void methodDialog() {
        String[] items = new String[METHODS.length]; String[] hint = {
                Ui.s("few samples, simple laws", "pochi campioni, leggi semplici"), Ui.s("correlated variables, classic chemometrics", "variabili correlate, chemometria classica"), Ui.s("robust, irregular laws, 30+ samples", "robusta, leggi irregolari, 30+ campioni"),
                Ui.s("smooth non-linear laws", "leggi non lineari regolari"), Ui.s("flexible, 40+ samples", "flessibile, 40+ campioni"), Ui.s("tries all five, keeps the most accurate", "li prova tutti e cinque, tiene il pi\u00F9 accurato")};
        for (int k = 0; k < METHODS.length; k++) items[k] = (model.train == METHODS[k] ? "\u25CF " : "\u25CB ") + methodName(METHODS[k]) + "\n      " + hint[k];
        new Ui.Dlg(this).setTitle(Ui.s("How to build the model", "Come costruire il modello")).setItems(items, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { model.train = METHODS[w]; refit(); } }).show();
    }

    /** The samples of the active project, newest first; tapping one offers to delete it. */
    private void samplesDialog() {
        final int n = model.samples.size();
        if (n == 0) { view.msg = Ui.s("No samples yet: tap an area and press SAMPLE", "Ancora nessun campione: tocca un'area e premi CAMPIONE"); view.invalidate(); return; }
        String[] items = new String[n]; SimpleDateFormat df = new SimpleDateFormat("dd/MM HH:mm", Locale.US);
        for (int k = 0; k < n; k++) { Chemo.Sample q = model.samples.get(n - 1 - k);
            items[k] = (n - k) + ".  " + (q.label.length() > 0 ? q.label : "") + (Double.isNaN(q.value) ? "" : (q.label.length() > 0 ? "  " : "") + num(q.value) + (model.unit.length() > 0 ? " " + model.unit : "")) + (q.name.length() > 0 ? "  (" + q.name + ")" : "") + "   " + df.format(new Date(q.time)); }
        new Ui.Dlg(this).setTitle(model.name + ": " + n + Ui.s(" samples", " campioni")).setItems(items, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            final int idx = n - 1 - w;
            new Ui.Dlg(SpectroActivity.this).setMessage(Ui.s("Delete sample ", "Eliminare il campione ") + (idx + 1) + "?").setNegativeButton(Ui.s("Cancel", "Annulla"), null)
                    .setPositiveButton(Ui.s("Delete", "Elimina"), new DialogInterface.OnClickListener() { public void onClick(DialogInterface d2, int w2) { if (idx < model.samples.size()) { model.samples.remove(idx); refit(); } } }).show();
        } }).setPositiveButton("OK", null).show();
    }

    // ------------------------------------------------------------------ refractive index from a dot pattern behind a glass
    private void refractionDialog() {
        final float water = prefs.getFloat("rfWater", 0), dist = prefs.getFloat("rfDist", 10f);
        String[] items = {Ui.s("Measure the selected area", "Misura l'area scelta"), Ui.s("Set the selected area as WATER (zero)", "Imposta l'area scelta come ACQUA (zero)") + (water > 0 ? String.format(Locale.US, "   [%.4f]", water) : ""),
                String.format(Locale.US, Ui.s("Camera distance: %.0f glass radii", "Distanza della fotocamera: %.0f raggi del bicchiere"), dist), Ui.s("Save the pattern to print", "Salva il motivo da stampare"), Ui.s("How it works", "Come funziona")};
        new Ui.Dlg(this).setTitle(Ui.s("Refractive index", "Indice di rifrazione")).setItems(items, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            if (w == 0) refraction(false); else if (w == 1) refraction(true);
            else if (w == 2) { final EditText e = new EditText(SpectroActivity.this); e.setSingleLine(true); e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL); e.setText(String.valueOf(Math.round(dist)));
                new Ui.Dlg(SpectroActivity.this).setTitle(Ui.s("Distance lens - glass, divided by the glass radius", "Distanza obiettivo - bicchiere, divisa per il raggio del bicchiere")).setView(e).setNegativeButton(Ui.s("Cancel", "Annulla"), null)
                        .setPositiveButton("OK", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d2, int w2) { try { float v = Float.parseFloat(e.getText().toString().replace(',', '.')); if (v >= 2 && v <= 200) prefs.edit().putFloat("rfDist", v).apply(); } catch (Throwable t) { /* keep */ } } }).show(); }
            else if (w == 3) { try { int pw2 = 2400, ph2 = 1600; Bitmap b = Bitmap.createBitmap(Refract.pattern(pw2, ph2), pw2, ph2, Bitmap.Config.ARGB_8888); Store.saveBitmap(SpectroActivity.this, b, "UZ_PATTERN_REFRACTION", 100); b.recycle(); view.msg = Ui.s("Saved in Pictures/UltraZoom: print it (any size) or show it on another screen", "Salvato in Pictures/UltraZoom: stampalo (a qualsiasi misura) o mostralo su un altro schermo"); } catch (Throwable t) { view.msg = String.valueOf(t); } view.invalidate(); }
            else new Ui.Dlg(SpectroActivity.this).setTitle(Ui.s("Refractive index", "Indice di rifrazione")).setMessage(Ui.s(
                    "A round glass full of liquid is a lens, but only sideways: it stretches what is behind it horizontally by about n/(2-n) and not vertically. The pattern is a lattice of dots: the app measures the horizontal and the vertical spacing of the dots seen through the liquid and takes their ratio, which depends only on the refractive index n.\n\n1. Print the pattern and fix it against the back of a straight, round, thin-walled glass, dots upright.\n2. Phone on a stand, level with the glass, 20-40 cm away, glass centred. Fill with WATER, take a picture, open it here, choose a small AREA in the middle of the glass (central third, 6 or more dots across) on one band of dots, then 'Set as WATER'.\n3. Without moving anything, replace the water with the liquid up to the same level, take a picture, tap the same area, 'Measure'.\n\nThe alcohol figure is valid only for water + alcohol with nothing else (spirits such as vodka or gin, 20 \u00B0C, up to about 65 % vol). Sugar raises the index much more than alcohol: beer, wine, liqueurs and soft drinks cannot be read this way. Expect a few % vol of uncertainty.",
                    "Un bicchiere rotondo pieno di liquido \u00E8 una lente, ma solo in orizzontale: allarga ci\u00F2 che sta dietro di circa n/(2-n) in larghezza e per niente in altezza. Il motivo \u00E8 un reticolo di punti: l'app misura il passo orizzontale e quello verticale dei punti visti attraverso il liquido e ne fa il rapporto, che dipende solo dall'indice di rifrazione n.\n\n1. Stampa il motivo e fissalo contro il retro di un bicchiere diritto, rotondo, a parete sottile, con i punti diritti.\n2. Telefono su un supporto, all'altezza del bicchiere, a 20-40 cm, bicchiere al centro. Riempi d'ACQUA, scatta, apri qui la foto, scegli un'AREA piccola al centro del bicchiere (terzo centrale, 6 o pi\u00F9 punti in larghezza) su una sola fascia di punti, poi 'Imposta come ACQUA'.\n3. Senza muovere nulla, sostituisci l'acqua con il liquido fino allo stesso livello, scatta, tocca la stessa area, 'Misura'.\n\nIl valore di alcol vale solo per acqua + alcol senza altro (distillati come vodka o gin, 20 \u00B0C, fino a circa 65 % vol). Lo zucchero alza l'indice molto pi\u00F9 dell'alcol: birra, vino, liquori e bibite non si possono leggere cos\u00EC. Aspettati qualche % vol di incertezza.")).setPositiveButton("OK", null).show();
        } }).show();
    }

    private void refraction(final boolean asWater) {
        final LabActivity.Src s = src; if (s == null || working) return;
        if (AREAS[areaIdx] >= 1f) { view.msg = Ui.s("Choose a small AREA in the middle of the glass first", "Scegli prima un'AREA piccola al centro del bicchiere"); view.invalidate(); return; }
        final int[] rr = roiRect(s.w(), s.h()); final float water = prefs.getFloat("rfWater", 0), dist = prefs.getFloat("rfDist", 10f);
        bg.post(new Runnable() { public void run() {
            try {
                int st = 1; while ((long) (rr[2] / st) * (rr[3] / st) > 360000L) st++;
                float[][] reg = s.read(rr[0], rr[1], rr[2], rr[3], st); int w = (rr[2] + st - 1) / st, h = (rr[3] + st - 1) / st; float[] lum = new float[w * h];
                for (int i = 0; i < w * h; i++) lum[i] = 0.25f * reg[0][i] + 0.5f * reg[1][i] + 0.25f * reg[2][i];
                Refract.Reading r = Refract.measure(lum, w, h); String m;
                if (!r.ok) m = Ui.s("No regular dot pattern found in the area: move it onto one band of dots, 6 or more dots across", "Nell'area non trovo un motivo regolare di punti: spostala su una sola fascia di punti, 6 o pi\u00F9 in larghezza");
                else if (asWater) { prefs.edit().putFloat("rfWater", (float) r.ratio).apply(); m = String.format(Locale.US, Ui.s("WATER set: horizontal / vertical spacing = %.4f (theory for this distance %.3f)", "ACQUA impostata: passo orizzontale / verticale = %.4f (teoria per questa distanza %.3f)"), r.ratio, Refract.ratioFor(Refract.N_WATER, dist)); }
                else {
                    double n = Refract.index(r.ratio, water, dist), al = Refract.ethanol(n);
                    String alc = al < 0 ? Ui.s("below water: check the set-up", "sotto l'acqua: controlla la disposizione") : al >= 100 ? Ui.s("above the readable range (over about 65 % vol, or sugar)", "oltre il campo leggibile (pi\u00F9 di circa 65 % vol, o zucchero)") : String.format(Locale.US, Ui.s("if only water + alcohol: about %.0f %% vol", "se solo acqua + alcol: circa %.0f %% vol"), al);
                    m = String.format(Locale.US, "%s = %.4f%s\nn \u2248 %.4f   \u2192  %s", Ui.s("spacing ratio", "rapporto dei passi"), r.ratio, water > 0 ? String.format(Locale.US, Ui.s("  (%+.2f %% against water)", "  (%+.2f %% rispetto all'acqua)"), (r.ratio / water - 1) * 100) : Ui.s("  (no water zero: less accurate)", "  (senza zero con l'acqua: meno accurato)"), n, alc);
                }
                final String fm = m; ui.post(new Runnable() { public void run() { view.msg = fm; refresh(); } });
            } catch (Throwable t) { say(String.valueOf(t)); }
        } });
    }

    private void newModelDialog() {
        LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); int pad = Ui.dp(18); l.setPadding(pad, 0, pad, 0);
        final EditText n = new EditText(this); n.setSingleLine(true); n.setHint(Ui.s("Name (e.g. sugar content, oil type)", "Nome (es. contenuto di zucchero, tipo di olio)"));
        final EditText u = new EditText(this); u.setSingleLine(true); u.setHint(Ui.s("Unit, for a quantity (e.g. g/L, %)", "Unit\u00E0, per una quantit\u00E0 (es. g/L, %)"));
        l.addView(n); l.addView(u);
        DialogInterface.OnClickListener mk = new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            String name = n.getText().toString().trim(); if (name.length() == 0) { view.msg = Ui.s("The model needs a name", "Il modello ha bisogno di un nome"); view.invalidate(); return; }
            Chemo.Model m = new Chemo.Model(); m.name = name; m.kind = w == DialogInterface.BUTTON_POSITIVE ? Chemo.K_QUANT : Chemo.K_CLASS; m.unit = m.kind == Chemo.K_QUANT ? u.getText().toString().trim() : ""; model = m; modelFile = null;
            try { saveModel(); } catch (Throwable t) { view.msg = String.valueOf(t); }
            activate(m, modelFile);
        } };
        new Ui.Dlg(this).setTitle(Ui.s("New model", "Nuovo modello")).setView(l)
                .setMessage(Ui.s("What should it tell you? A QUANTITY (a number, e.g. a concentration) or a CLASS (a type, e.g. real / adulterated). Then measure known samples and add them with SAMPLE.", "Che cosa deve dirti? Una QUANTIT\u00C0 (un numero, es. una concentrazione) o una CLASSE (una tipologia, es. vero / adulterato). Poi misura campioni noti e aggiungili con CAMPIONE."))
                .setNegativeButton(Ui.s("Cancel", "Annulla"), null).setNeutralButton(Ui.s("CLASS", "CLASSE"), mk).setPositiveButton(Ui.s("QUANTITY", "QUANTIT\u00C0"), mk).show();
    }

    private void addSample(Spectro.Stat s, String name, String label, double value) {
        Chemo.Sample q = new Chemo.Sample(); q.name = name; q.label = label; q.value = value; q.r = s.sig[0]; q.g = s.sig[1]; q.b = s.sig[2]; q.time = System.currentTimeMillis();
        q.emission = emissionNow(); q.white = cal.white != null && !q.emission;
        model.samples.add(q); refit();
    }

    /** Classes a sample of the active model may belong to: fixed for an imported model, those seen so far otherwise. */
    private java.util.ArrayList<String> knownClasses() {
        java.util.ArrayList<String> l = new java.util.ArrayList<String>();
        if (model.imported || (model.classify && model.status != Chemo.S_EMPTY)) for (String c : model.classes) l.add(c);
        if (!model.imported) for (Chemo.Sample q : model.samples) if (q.label.length() > 0 && !l.contains(q.label)) l.add(q.label);
        return l;
    }

    /**
     * Tell the active model what the measured area really is. With a fitted model the prediction is shown first, so this is
     * also how a result is confirmed or corrected. `name` / `value` pre-fill the form (e.g. from speech).
     */
    private void sampleDialog(String name, String value) {
        if (model == null) { view.msg = Ui.s("Choose or create a MODEL first", "Scegli o crea prima un MODELLO"); view.invalidate(); return; }
        final Spectro.Stat s = stat;
        if (s == null || s.n == 0) { view.msg = Ui.s("Tap the sample area first", "Tocca prima l'area del campione"); view.invalidate(); return; }
        final String pred = modelOn() ? Ui.s("Predicted  ", "Predetto  ") + resultText(s).substring(model.name.length()).replaceFirst("^[ :=]+", "") : null;
        if (model.byClass()) {
            final java.util.ArrayList<String> cls = knownClasses(); final java.util.ArrayList<String> items = new java.util.ArrayList<String>();
            int predicted = modelOn() && model.classify ? Math.max(0, Math.min(model.classes.length - 1, (int) Math.round(s.value))) : -1;
            for (String c : cls) items.add((predicted >= 0 && c.equals(model.classes[predicted]) ? "\u2713  " : "     ") + c);
            final int nc = cls.size(); final boolean canAdd = !model.imported;
            if (canAdd) items.add(Ui.s("+ New class\u2026", "+ Nuova classe\u2026"));
            items.add(Ui.s("\uD83C\uDFA4 Say it", "\uD83C\uDFA4 Dillo a voce"));
            new Ui.Dlg(this).setTitle(pred != null ? pred + Ui.s("  \u2014 what is it really?", "  \u2014 che cos'\u00E8 davvero?") : Ui.s("What is this sample?", "Che cos'\u00E8 questo campione?"))
                    .setItems(items.toArray(new String[0]), new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                        if (w < nc) addSample(s, "", cls.get(w), Double.NaN);
                        else if (canAdd && w == nc) newClassDialog(s, "");
                        else listen();
                    } }).setNegativeButton(Ui.s("Cancel", "Annulla"), null).show();
            return;
        }
        LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); int pad = Ui.dp(18); l.setPadding(pad, 0, pad, 0);
        final EditText n = new EditText(this); n.setSingleLine(true); n.setHint(Ui.s("Sample name (optional)", "Nome del campione (facoltativo)")); n.setText(name);
        final EditText v = new EditText(this); v.setSingleLine(true); v.setHint(Ui.s("True value", "Valore vero") + (model.unit.length() > 0 ? " [" + model.unit + "]" : "")); v.setText(value);
        v.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
        l.addView(n); l.addView(v);
        new Ui.Dlg(this).setTitle(pred != null ? pred : Ui.s("Known sample for \"", "Campione noto per \"") + model.name + "\"").setView(l)
                .setNeutralButton(Ui.s("\uD83C\uDFA4 Voice", "\uD83C\uDFA4 Voce"), new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { listen(); } })
                .setNegativeButton(Ui.s("Cancel", "Annulla"), null)
                .setPositiveButton(Ui.s("Add", "Aggiungi"), new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    String nm = n.getText().toString().trim(), vs = v.getText().toString().trim().replace(',', '.'); double val = Double.NaN;
                    if (vs.length() > 0) try { val = Double.parseDouble(vs); } catch (NumberFormatException e) { val = Double.NaN; }
                    if (Double.isNaN(val)) { view.msg = Ui.s("A numeric value is needed for this model", "Per questo modello serve un valore numerico"); view.invalidate(); return; }
                    addSample(s, nm, model.kind == Chemo.K_AUTO ? nm.toLowerCase(Locale.getDefault()) : "", val);
                } }).show();
    }

    private void newClassDialog(final Spectro.Stat s, String text) {
        final EditText n = new EditText(this); n.setSingleLine(true); n.setText(text); n.setSelection(n.getText().length());
        new Ui.Dlg(this).setTitle(Ui.s("New class", "Nuova classe")).setView(n).setNegativeButton(Ui.s("Cancel", "Annulla"), null)
                .setPositiveButton(Ui.s("Add", "Aggiungi"), new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    String c = n.getText().toString().trim().toLowerCase(Locale.getDefault()); if (c.length() == 0) return;
                    for (String k : knownClasses()) if (k.equalsIgnoreCase(c)) c = k;
                    addSample(s, "", c, Double.NaN);
                } }).show();
    }

    private static int editDistance(String a, String b) {
        int[] p = new int[b.length() + 1], q = new int[b.length() + 1]; for (int j = 0; j <= b.length(); j++) p[j] = j;
        for (int i = 1; i <= a.length(); i++) { q[0] = i; for (int j = 1; j <= b.length(); j++) q[j] = Math.min(Math.min(q[j - 1], p[j]) + 1, p[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1)); int[] t = p; p = q; q = t; }
        return p[b.length()];
    }

    /** What was heard, for a class model: the known class it most resembles is proposed and must be confirmed. */
    private void heardClass(String heard) {
        final Spectro.Stat s = stat; if (s == null || model == null) return;
        final String h = heard.trim().toLowerCase(Locale.getDefault()); String best = null; int bd = Integer.MAX_VALUE;
        for (String c : knownClasses()) { String k = c.toLowerCase(Locale.getDefault()); int d = k.equals(h) ? 0 : (h.contains(k) || k.contains(h)) && Math.min(h.length(), k.length()) >= 3 ? 1 : editDistance(h, k) + 1; if (d < bd) { bd = d; best = c; } }
        final String match = best != null && bd <= Math.max(2, best.length() / 4) + 1 ? best : null;
        if (match == null && model.imported) { view.msg = Ui.s("\"" + heard + "\" is not one of the classes of this model", "\"" + heard + "\" non \u00E8 una delle classi di questo modello"); view.invalidate(); sampleDialog("", ""); return; }
        if (match == null) { newClassDialog(s, h); return; }
        new Ui.Dlg(this).setTitle(Ui.s("Heard: ", "Ho capito: ") + heard).setMessage(Ui.s("Add this sample as  \"", "Aggiungere questo campione come  \"") + match + "\" ?")
                .setNegativeButton(Ui.s("No", "No"), new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { sampleDialog("", ""); } })
                .setPositiveButton("OK", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { addSample(s, "", match, Double.NaN); } }).show();
    }

    private void listen() {
        Intent i = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, Ui.it ? "it-IT" : Locale.getDefault().toLanguageTag());
        i.putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, model != null && model.byClass() ? Ui.s("Say the class, e.g. \"extra virgin\"", "Di' la classe, es. \"extravergine\"") : Ui.s("Say the value, e.g. \"sample two, 5.2\"", "Di' il valore, es. \"campione due, 5,2\""));
        try { startActivityForResult(i, 3); } catch (Throwable t) { view.msg = Ui.s("Speech recognition is not available on this phone: type it", "Il riconoscimento vocale non \u00E8 disponibile su questo telefono: scrivilo"); view.invalidate(); sampleDialog("", ""); }
    }

    private void exportModel() {
        if (model == null) return;
        try {
            String base = model.name.replaceAll("[^\\p{L}\\p{N} _-]", "").trim().replace(' ', '_'); if (base.length() == 0) base = "model"; String stamp = Store.stamp("UZ_MODEL_" + base);
            File t = new File(getCacheDir(), "exp.tmp");
            Writer o = new OutputStreamWriter(new FileOutputStream(t), "UTF-8"); try { o.write(Chemo.toJson(model, true)); } finally { o.close(); }
            Store.saveFile(this, t, stamp + ".json", "application/json", MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/UltraZoom");
            o = new OutputStreamWriter(new FileOutputStream(t), "UTF-8"); try { o.write(Chemo.datasetCsv(model)); } finally { o.close(); }
            Store.saveFile(this, t, stamp + "_data.csv", "text/csv", MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/UltraZoom"); t.delete();
            view.msg = Ui.s("Saved in Download/UltraZoom: ", "Salvati in Download/UltraZoom: ") + stamp + ".json, " + stamp + "_data.csv";
        } catch (Throwable t) { view.msg = Ui.s("Export failed: ", "Esportazione fallita: ") + t.getMessage(); }
        view.invalidate();
    }

    private void importModel(Uri u) {
        try {
            String name = "model"; android.database.Cursor c = getContentResolver().query(u, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null) { try { if (c.moveToFirst() && c.getString(0) != null) name = c.getString(0).replaceAll("\\.[A-Za-z0-9]+$", ""); } finally { c.close(); } }
            java.io.InputStream is = getContentResolver().openInputStream(u); String text; try { text = readText(is); } finally { is.close(); }
            String t = text.trim(); if (t.startsWith("\uFEFF")) t = t.substring(1).trim();
            Chemo.Model m = t.startsWith("{") ? Chemo.fromJson(t) : Chemo.fromCsv(t, name);
            if (m.features.length == 0 && m.samples.size() == 0) throw new IllegalArgumentException(Ui.s("no coefficients and no samples in the file", "nel file non ci sono n\u00E9 coefficienti n\u00E9 campioni"));
            if (m.name.length() == 0 || m.name.equals("model")) m.name = name;
            if (!m.imported) Chemo.fit(m);
            model = m; modelFile = null; saveModel(); activate(m, modelFile);
        } catch (Throwable t) { view.msg = Ui.s("Cannot import the model: ", "Impossibile importare il modello: ") + t.getMessage(); view.invalidate(); }
    }

    static String num(double x) {
        if (Double.isNaN(x) || Double.isInfinite(x)) return "\u2013";
        double a = Math.abs(x);
        return String.format(Locale.US, a >= 1000 ? "%.0f" : a >= 100 ? "%.1f" : a >= 10 ? "%.2f" : a >= 1 ? "%.3f" : "%.4f", x);
    }

    // ------------------------------------------------------------------ measurements log
    private File logFile() { return new File(getFilesDir(), "spectro.csv"); }

    private int logCount() { File f = logFile(); if (!f.exists()) return 0; int n = -1; try { java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f)); try { while (r.readLine() != null) n++; } finally { r.close(); } } catch (Throwable t) { return 0; } return Math.max(0, n); }

    private void measureDialog() {
        final Spectro.Stat s = stat;
        if (s == null || s.n == 0) { view.msg = Ui.s("Nothing measured yet", "Nessuna misura disponibile"); view.invalidate(); return; }
        final EditText e = new EditText(this); e.setSingleLine(true); e.setText(prefs.getString("spSample", "")); e.setSelection(e.getText().length());
        new Ui.Dlg(this).setTitle(Ui.s("Sample name", "Nome del campione")).setView(e)
                .setMessage(resultText(s))
                .setNegativeButton(Ui.s("Cancel", "Annulla"), null)
                .setPositiveButton(Ui.s("Add to CSV", "Aggiungi al CSV"), new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    String name = e.getText().toString().replace(';', ',').replace('\n', ' ').trim(); prefs.edit().putString("spSample", name).apply();
                    try {
                        File f = logFile(); boolean fresh = !f.exists() || f.length() == 0;
                        Writer o = new OutputStreamWriter(new FileOutputStream(f, true), "UTF-8");
                        try {
                            if (fresh) o.write("time;sample;index;formula;value;pixel_mean;pixel_sd;pixels;R;G;B;rn;gn;bn;A_R;A_G;A_B;L;a;b;C;H;S;Y;raw_R;raw_G;raw_B;white_R;white_G;white_B;dark_R;dark_G;dark_B;normalised;emission\n");
                            StringBuilder b = new StringBuilder();
                            b.append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append(';').append(name).append(';').append((modelOn() ? model.name : curName).replace(';', ',')).append(';').append((modelOn() ? java.util.Arrays.toString(model.features) : expr.text).replace(';', ',')).append(';');
                            b.append(csv(s.value)).append(';').append(csv(s.mean)).append(';').append(csv(s.sd)).append(';').append(s.n);
                            double[] v = s.v; int[] order = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 15, 12, 13, 16};
                            for (int k = 0; k < order.length; k++) b.append(';').append(csv(v[order[k]]));
                            for (int k = 0; k < 3; k++) b.append(';').append(csv(s.raw[k]));
                            for (int k = 0; k < 3; k++) b.append(';').append(cal.white == null ? "" : csv(cal.white[k]));
                            for (int k = 0; k < 3; k++) b.append(';').append(cal.dark == null ? "" : csv(cal.dark[k]));
                            b.append(';').append(cal.norm ? 1 : 0).append(';').append(emission ? 1 : 0).append('\n');
                            o.write(b.toString());
                        } finally { o.close(); }
                        view.msg = String.format(Locale.US, Ui.s("Measurement %d stored. CSV exports the table", "Misura %d registrata. CSV esporta la tabella"), logCount());
                    } catch (Throwable t) { view.msg = String.valueOf(t); }
                    view.invalidate();
                } }).show();
    }

    private static String csv(double x) { return Double.isNaN(x) || Double.isInfinite(x) ? "" : String.format(Locale.US, "%.6g", x); }

    private void exportDialog() {
        final int n = logCount();
        if (n == 0) { view.msg = Ui.s("No measurements yet: tap an area, then MEASURE", "Nessuna misura: tocca un'area, poi MISURA"); view.invalidate(); return; }
        new Ui.Dlg(this).setTitle("CSV").setMessage(String.format(Locale.US, Ui.s("%d measurements stored", "%d misure registrate"), n))
                .setNegativeButton(Ui.s("Cancel", "Annulla"), null)
                .setNeutralButton(Ui.s("Export and clear", "Esporta e svuota"), new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { export(true); } })
                .setPositiveButton(Ui.s("Export", "Esporta"), new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { export(false); } }).show();
    }

    private void export(boolean clear) {
        try {
            String name = Store.stamp("UZ_SPECTRO") + ".csv";
            Store.saveFile(this, logFile(), name, "text/csv", MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/UltraZoom");
            if (clear) logFile().delete();
            view.msg = Ui.s("Saved: ", "Salvato: ") + "Download/UltraZoom/" + name;
        } catch (Throwable t) { view.msg = Ui.s("Export failed: ", "Esportazione fallita: ") + t.getMessage(); }
        view.invalidate();
    }

    private void saveMap() {
        final Bitmap m = mapBmp, b0 = baseBmp;
        if (m == null || b0 == null) return;
        try {
            Bitmap out = Bitmap.createBitmap(m.getWidth(), m.getHeight(), Bitmap.Config.ARGB_8888); Canvas c = new Canvas(out); Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            c.drawBitmap(b0, 0, 0, null); p.setAlpha(mapMode == 1 ? 153 : 255); c.drawBitmap(m, 0, 0, p); p.setAlpha(255);
            float ts = Math.max(14f, m.getWidth() / 48f), bw = ts * 0.9f, x1 = m.getWidth() - ts * 0.5f, x0 = x1 - bw, y0 = ts * 2.2f, y1 = m.getHeight() - ts * 2.2f;
            for (int y = (int) y0; y < y1; y++) { p.setColor(Spectro.color(1f - (y - y0) / (y1 - y0))); c.drawRect(x0, y, x1, y + 1, p); }
            p.setTypeface(Ui.MONO); p.setTextSize(ts); p.setColor(0xFFFFFFFF); p.setShadowLayer(ts * 0.25f, 0, 0, 0xFF000000); p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(num(hi), x1, y0 - ts * 0.4f, p); c.drawText(num(lo), x1, y1 + ts * 1.1f, p);
            p.setTextAlign(Paint.Align.LEFT); c.drawText(stat != null ? resultText(stat) : curName, ts * 0.6f, ts * 1.4f, p);
            String name = Store.stamp("UZ_SPECTRO"); Store.saveBitmap(this, out, name, 95); out.recycle();
            view.msg = Ui.s("Saved: ", "Salvata: ") + "Pictures/UltraZoom/" + name + ".jpg";
        } catch (Throwable t) { view.msg = String.valueOf(t); }
        view.invalidate();
    }

    // ------------------------------------------------------------------ pulse from a video
    private void pulse() {
        if (working || video == null || src == null) return;
        final Uri u = video; final int[] rr = roiRect(src.w(), src.h()); final int W = src.w(), H = src.h();
        working = true; view.msg = Ui.s("Reading the video\u2026", "Lettura del video\u2026"); view.progress = 0; view.invalidate();
        bg.post(new Runnable() { public void run() {
            MediaMetadataRetriever m = new MediaMetadataRetriever(); String res; File out = new File(getCacheDir(), "pulse.csv");
            try {
                m.setDataSource(SpectroActivity.this, u);
                String fc = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT), du = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                int count = fc == null ? 0 : Integer.parseInt(fc); long dur = du == null ? 0 : Long.parseLong(du);
                if (count < 90 || dur <= 0) throw new Exception(Ui.s("at least 3 seconds of video are needed", "servono almeno 3 secondi di video"));
                double fps = count * 1000.0 / dur; count = Math.min(count, 900);
                double[] r = new double[count], g = new double[count], b = new double[count]; int n = 0;
                for (int i = 0; i < count; i++) {
                    Bitmap f = m.getFrameAtIndex(i); if (f == null) continue;
                    float kx = f.getWidth() / (float) W, ky = f.getHeight() / (float) H;
                    int x = clamp(Math.round(rr[0] * kx), 0, f.getWidth() - 2), y = clamp(Math.round(rr[1] * ky), 0, f.getHeight() - 2), w = clamp(Math.round(rr[2] * kx), 2, f.getWidth() - x), h = clamp(Math.round(rr[3] * ky), 2, f.getHeight() - y);
                    int stp = Math.max(1, (int) Math.sqrt(w * (double) h / 40000.0)); int[] px = new int[w * h]; f.getPixels(px, 0, w, x, y, w, h); f.recycle();
                    double sr = 0, sg = 0, sb = 0; int c = 0;
                    for (int yy = 0; yy < h; yy += stp) for (int xx = 0; xx < w; xx += stp) { int q = px[yy * w + xx]; sr += (q >> 16) & 255; sg += (q >> 8) & 255; sb += q & 255; c++; }
                    r[n] = sr / c; g[n] = sg / c; b[n] = sb / c; n++;
                    final float pr = (i + 1) / (float) count; if (i % 5 == 0) ui.post(new Runnable() { public void run() { view.progress = pr; view.invalidate(); } });
                }
                if (n < 90) throw new Exception(Ui.s("too few frames could be read", "troppo pochi fotogrammi leggibili"));
                r = java.util.Arrays.copyOf(r, n); g = java.util.Arrays.copyOf(g, n); b = java.util.Arrays.copyOf(b, n);
                double[] p = Spectro.pulse(r, g, b, fps);
                Writer o = new OutputStreamWriter(new FileOutputStream(out), "UTF-8");
                try { o.write("t_s;R;G;B\n"); for (int i = 0; i < n; i++) o.write(String.format(Locale.US, "%.4f;%.4f;%.4f;%.4f\n", i / fps, r[i], g[i], b[i])); } finally { o.close(); }
                String name = Store.stamp("UZ_PULSE") + ".csv";
                Store.saveFile(SpectroActivity.this, out, name, "text/csv", MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/UltraZoom");
                boolean weak = Math.max(p[1], p[3]) < 0.25;
                res = String.format(Locale.US, "CHROM %.0f bpm (%.0f%%)   POS %.0f bpm (%.0f%%)   G %.0f bpm\n%s\n%s", p[0], p[1] * 100, p[2], p[3] * 100, p[4],
                        weak ? Ui.s("Weak signal: result not reliable (steady light, still subject, larger skin area)", "Segnale debole: risultato non affidabile (luce costante, soggetto fermo, area di pelle pi\u00F9 grande)")
                             : Ui.s("% = share of the 42-240 bpm power at the peak", "% = quota della potenza 42-240 bpm concentrata nel picco"),
                        Ui.s("Series: ", "Serie: ") + "Download/UltraZoom/" + name);
            } catch (Throwable t) { res = Ui.s("Pulse analysis failed: ", "Analisi del polso fallita: ") + t.getMessage(); }
            finally { try { m.release(); } catch (Throwable t) { /* ignore */ } out.delete(); }
            final String fr = res;
            ui.post(new Runnable() { public void run() { working = false; view.progress = -1; view.msg = fr; view.invalidate(); } });
        } });
    }

    // ------------------------------------------------------------------ guide
    private void guide() {
        String en = "QUICK START - MEASURE A SAMPLE\n1. PROJECT: create one (QUANTITY for a number, CLASS for a kind).\n2. MEASURE (top): the camera opens. Put the sample inside the square. Press SETTINGS once to FIX exposure, ISO and white balance (they stay fixed for all the next measurements, also on other days), then MEASURE.\n3. The app asks at once what the sample is (its class, or its true value): it goes into the list of the project.\nLIVE: in the measuring camera the value of the square is shown all the time, and MAP paints the whole picture with the chosen quantity, live.\nNORM: with a project open it decides whether the project is built on normalised channels (R, G, B divided by their sum after dark and white; absorbances and colour too): use it when the light or the distance can change.\n4. Repeat for every sample. From 8 samples on, PROJECT > Method lets you choose linear, PLS, forest, SVM, neural network or the best one. With the model active, every new MEASURE shows the prediction.\nIMAGE and VIDEO do the same with files from the gallery.\n\nCURRENT INDEX\n" + curName + "\n" + curInfo + "\n\n"
                + "HOW TO MEASURE\n1. Lock the exposure on the camera screen (manual shutter, ISO and white balance) so that every picture is comparable.\n"
                + "2. DARK REF: tap an area with no light (lens covered, or lamp off) and press DARK REF. It removes the sensor offset and stray light.\n"
                + "3. WHITE REF: tap a white card (reflection) or the empty cuvette / water (transmission) and press WHITE REF. From then on signal = (S - dark) / (white - dark) and the absorbance is -log10 of it.\n"
                + "4. Tap the sample: the value of the area appears. MEASURE stores it with a name; CSV exports the table for calibration.\n"
                + "References are kept until removed and also drive the live view (CHANNEL > SPECTRO on the camera screen).\n\n"
                + "NORMALISE\nReplaces R, G, B with R/(R+G+B) etc. Dividing by the sum or by the mean is the same thing (a factor 3). It removes brightness, shadows and distance; ratio indices are unaffected.\n\n"
                + "UV FLUORESCENCE (365 nm)\nWork in the dark with a UV-pass filtered lamp and, if possible, a yellow or UV-blocking filter on the lens. Use only the dark reference: the white reference is ignored for this group. Keep exposure fixed.\n"
                + "Typical emission colours (indicative, never a proof): chlorophyll deep red; extra-virgin olive oil red-orange, refined or oxidised oils blue-white; porphyrins in sebum orange-red; urine pale yellow-green; semen and saliva blue-white; blood dark (it absorbs, no glow); optical brighteners in detergents and paper intense blue; honey varies with origin. Many different substances glow alike: three bands cannot identify a stain, they can only locate and compare it.\n\n"
                + "CALIBRATED MODELS\nPROJECT > New: measure known samples and add each with SAMPLE (type or say what it is: a value for quantities, a name for classes). From 3 values or 2 classes the phone fits the model, picks the variables by cross-validation and shows the error; every new sample refines it. In PROJECT > Method you choose how the model is built: linear, PLS, random forest, SVM, neural network, or the best of all by cross-validation (the non-linear ones need 8 samples, and many more to be reliable). Each project keeps its own samples; PROJECT > Samples lists and deletes them. A model replaces the INDEX and also drives the live view.\n"
                + "Export writes the model (JSON) and the data table (CSV, one line per sample with all quantities) to Download/UltraZoom, for training on a computer. Import reads a JSON with name, unit, features (formulas), coef and intercept (or classes, class_coef, class_intercept; optional mean and scale for standardised coefficients), or a CSV with one line per term: term;coefficient. A PLS model is imported as its final regression vector. Non-linear models are imported too: neural networks (MLP), tree ensembles (random forest, extra trees, gradient boosting) and support vector machines, written by the Python tool uz_model_export.py from scikit-learn. With an imported model, SAMPLE shows the prediction and lets you confirm or correct it: the model is refined (offset and slope, or one offset per class, plus a local memory of the corrections) while its classes never change.\n\n"
                + "LIMITS\nNormal pictures are processed by the phone (white balance, tone curve, colour matrix): values are repeatable on one phone with fixed settings, not absolute. Water, moisture and polymer type need near infrared and cannot be measured with R, G, B.";
        String it = "PER INIZIARE - MISURARE UN CAMPIONE\n1. PROGETTO: creane uno (QUANTITÀ per un numero, CLASSE per una tipologia).\n2. MISURA (in alto): si apre la fotocamera. Metti il campione dentro il riquadro. Premi una volta SETTAGGI per FISSARE esposizione, ISO e bilanciamento del bianco (restano fissi per tutte le misure successive, anche nei giorni dopo), poi MISURA.\n3. L'app chiede subito che cos'è il campione (la sua classe, oppure il suo valore vero): finisce nell'elenco del progetto.\nDAL VIVO: nella fotocamera di misura il valore del riquadro si legge sempre, e MAPPA colora tutta l'immagine con la grandezza scelta, in tempo reale.\nNORM: con un progetto aperto decide se il progetto \u00E8 costruito sui canali normalizzati (R, G, B divisi per la loro somma dopo nero e bianco; anche assorbanze e colore): usalo quando la luce o la distanza possono cambiare.\n4. Ripeti per ogni campione. Da 8 campioni in poi, PROGETTO > Metodo permette di scegliere lineare, PLS, foresta, SVM, rete neurale oppure il migliore. Con il modello attivo, ogni nuova MISURA mostra la predizione.\nIMMAGINE e VIDEO fanno lo stesso con file della galleria.\n\nINDICE ATTUALE\n" + curName + "\n" + curInfo + "\n\n"
                + "COME SI MISURA\n1. Blocca l'esposizione nella schermata di scatto (tempo, ISO e bilanciamento del bianco manuali), cos\u00EC ogni foto \u00E8 confrontabile.\n"
                + "2. RIF. NERO: tocca un'area senza luce (obiettivo coperto, o lampada spenta) e premi RIF. NERO. Toglie l'offset del sensore e la luce parassita.\n"
                + "3. RIF. BIANCO: tocca un cartoncino bianco (riflessione) oppure la cuvetta vuota / l'acqua (trasmissione) e premi RIF. BIANCO. Da quel momento segnale = (S - nero) / (bianco - nero) e l'assorbanza \u00E8 il suo -log10.\n"
                + "4. Tocca il campione: compare il valore dell'area. MISURA lo registra con un nome; CSV esporta la tabella per la calibrazione.\n"
                + "I riferimenti restano finch\u00E9 non li togli e valgono anche per la vista dal vivo (CANALE > SPETTRO nella schermata di scatto).\n\n"
                + "NORMALIZZA\nSostituisce R, G, B con R/(R+G+B) ecc. Dividere per la somma o per la media \u00E8 la stessa cosa (un fattore 3). Toglie luminosit\u00E0, ombre e distanza; gli indici a rapporto non cambiano.\n\n"
                + "FLUORESCENZA UV (365 nm)\nLavora al buio con una lampada UV filtrata e, se possibile, un filtro giallo o anti-UV sull'obiettivo. Usa solo il riferimento nero: per questo gruppo il bianco \u00E8 ignorato. Esposizione fissa.\n"
                + "Colori di emissione tipici (indicativi, mai una prova): clorofilla rosso cupo; olio extravergine rosso-arancio, oli raffinati o ossidati bianco-blu; porfirine del sebo arancio-rosso; urina giallo-verde pallido; sperma e saliva bianco-blu; sangue scuro (assorbe, non emette); sbiancanti ottici di detersivi e carta blu intenso; il miele varia con l'origine. Molte sostanze diverse emettono in modo simile: tre bande non identificano una macchia, permettono solo di localizzarla e confrontarla.\n\n"
                + "MODELLI CALIBRATI\nPROGETTO > Nuovo: misura campioni noti e aggiungili con CAMPIONE (scrivi o di' che cosa sono: un valore per le quantit\u00E0, un nome per le classi). Da 3 valori o 2 classi il telefono calcola il modello, sceglie le variabili con la validazione incrociata e mostra l'errore; ogni nuovo campione lo affina. In PROGETTO > Metodo scegli come costruire il modello: lineare, PLS, foresta casuale, SVM, rete neurale, o il migliore di tutti in validazione incrociata (i non lineari richiedono 8 campioni, e molti di pi\u00F9 per essere affidabili). Ogni progetto conserva i propri campioni; PROGETTO > Campioni li elenca e li elimina. Un modello sostituisce l'INDICE e vale anche per la vista dal vivo.\n"
                + "Esporta scrive il modello (JSON) e la tabella dei dati (CSV, una riga per campione con tutte le grandezze) in Download/UltraZoom, per l'addestramento al computer. Importa legge un JSON con name, unit, features (formule), coef e intercept (oppure classes, class_coef, class_intercept; facoltativi mean e scale per coefficienti standardizzati), o un CSV con una riga per termine: termine;coefficiente. Un modello PLS si importa come vettore di regressione finale. Si importano anche i modelli non lineari: reti neurali (MLP), foreste di alberi (random forest, extra trees, gradient boosting) e macchine a vettori di supporto, scritti dallo strumento Python uz_model_export.py a partire da scikit-learn. Con un modello importato, CAMPIONE mostra la predizione e ti lascia confermarla o correggerla: il modello viene affinato (offset e pendenza, oppure un offset per classe, pi\u00F9 una memoria locale delle correzioni) e le sue classi non cambiano mai.\n\n"
                + "LIMITI\nLe foto normali sono elaborate dal telefono (bilanciamento del bianco, curva dei toni, matrice colore): i valori sono ripetibili su un telefono a impostazioni fisse, non assoluti. Acqua, umidit\u00E0 e tipo di polimero richiedono il vicino infrarosso e non si misurano con R, G, B.";
        new Ui.Dlg(this).setTitle(Ui.s("Spectroscopy", "Spettroscopia")).setMessage(Ui.it ? it : en).setPositiveButton("OK", null).show();
    }

    // ------------------------------------------------------------------ viewer
    private final class SView extends View {
        String msg = "", warn = ""; float progress = -1;
        private float zoom = 1, ox, oy;   // user zoom and pan (view pixels) on top of the fit-to-view transform
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG); private final Matrix mx = new Matrix(), inv = new Matrix(); private final RectF r = new RectF();
        private final ScaleGestureDetector sg; private final GestureDetector gd;

        SView(Context c) {
            super(c);
            sg = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(ScaleGestureDetector d) {
                    float nz = Math.max(1f, Math.min(16f, zoom * d.getScaleFactor())), k = nz / zoom, fx = d.getFocusX() - getWidth() / 2f, fy = d.getFocusY() - getHeight() / 2f;
                    ox = fx - (fx - ox) * k; oy = fy - (fy - oy) * k; zoom = nz; limit(); invalidate(); return true;
                }
            });
            gd = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(MotionEvent e) { return true; }
                @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) { if (zoom > 1.01f) { ox -= dx; oy -= dy; limit(); invalidate(); } return true; }
                @Override public boolean onDoubleTap(MotionEvent e) { zoom = 1; ox = oy = 0; invalidate(); return true; }
                @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                    if (baseBmp == null || working) return true;
                    matrix(); mx.invert(inv); float[] pt = {e.getX(), e.getY()}; inv.mapPoints(pt);
                    roiX = Math.max(0f, Math.min(1f, pt[0] / pw)); roiY = Math.max(0f, Math.min(1f, pt[1] / ph));
                    if ("".equals(msg) || msg.indexOf('\n') < 0) msg = ""; invalidate(); recompute(true); return true;
                }
            });
        }

        void reset() { zoom = 1; ox = oy = 0; invalidate(); }

        private void limit() { float mxo = getWidth() * (zoom - 1) / 2f, myo = getHeight() * (zoom - 1) / 2f; ox = Math.max(-mxo, Math.min(mxo, ox)); oy = Math.max(-myo, Math.min(myo, oy)); }

        private void matrix() {
            float w = getWidth(), h = getHeight(), s = Math.min(w / pw, h / ph) * zoom;
            mx.reset(); mx.postTranslate(-pw / 2f, -ph / 2f); mx.postScale(s, s); mx.postTranslate(w / 2f + ox, h / 2f + oy);
        }

        @Override public boolean onTouchEvent(MotionEvent e) { sg.onTouchEvent(e); gd.onTouchEvent(e); return true; }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), ts = Ui.dp(12);
            c.drawColor(0xFF000000);
            Bitmap b0 = baseBmp, m = mapBmp;
            if (b0 != null && pw > 0) {
                matrix(); p.setAlpha(255); c.drawBitmap(b0, mx, p);
                if (m != null && mapMode > 0) { p.setAlpha(mapMode == 1 ? 153 : 255); c.drawBitmap(m, mx, p); p.setAlpha(255); }
                if (AREAS[areaIdx] < 1f && src != null) {
                    int[] rr = roiRect(src.w(), src.h()); float k = pw / (float) src.w();
                    r.set(rr[0] * k, rr[1] * k, (rr[0] + rr[2]) * k, (rr[1] + rr[3]) * k); mx.mapRect(r);
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Ui.dp(3)); p.setColor(0xFF000000); c.drawRect(r, p); p.setStrokeWidth(Ui.dp(1.5f)); p.setColor(0xFFFFFFFF); c.drawRect(r, p); p.setStyle(Paint.Style.FILL);
                }
                if (m != null && mapMode > 0) {   // colour bar
                    float x1 = w - Ui.dp(6), x0 = x1 - Ui.dp(10), y0 = Ui.dp(26), y1 = h - Ui.dp(96);
                    for (int y = (int) y0; y < y1; y += 2) { p.setColor(Spectro.color(1f - (y - y0) / (y1 - y0))); c.drawRect(x0, y, x1, y + 2, p); }
                    p.setTypeface(Ui.MONO); p.setTextSize(ts); p.setTextAlign(Paint.Align.RIGHT); p.setColor(0xFFFFFFFF); p.setShadowLayer(Ui.dp(3), 0, 0, 0xFF000000);
                    c.drawText(num(hi), x1, y0 - Ui.dp(5), p); c.drawText(num(lo), x1, y1 + ts + Ui.dp(3), p); p.clearShadowLayer();
                }
            }
            // read-out strip
            p.setTypeface(Ui.MONO); p.setTextAlign(Paint.Align.LEFT);
            Spectro.Stat s = stat;
            if (s != null && s.n > 0) {
                float y = h - Ui.dp(8), lh = ts * 1.45f;
                p.setColor(0xB0000000); c.drawRect(0, h - lh * 3 - Ui.dp(warn.length() > 0 ? 40 : 22), w, h, p);
                p.setColor(0xFFB8B8B8); p.setTextSize(ts);
                double[] v = s.v;
                c.drawText(String.format(Locale.US, "%s %s  %s %s  \u03A3 %s  n %d", Ui.s("white", "bianco"), cal.white != null && !emissionNow() ? "\u2713" : "\u2013", Ui.s("dark", "nero"), cal.dark != null ? "\u2713" : "\u2013", cal.norm && !modelOn() ? "on" : "off", s.n), Ui.dp(8), y, p);
                c.drawText("A   " + num(v[6]) + "  " + num(v[7]) + "  " + num(v[8]) + "    L*a*b* " + String.format(Locale.US, "%.0f %.0f %.0f", v[9], v[10], v[11]), Ui.dp(8), y - lh, p);
                c.drawText("RGB " + num(v[0]) + "  " + num(v[1]) + "  " + num(v[2]), Ui.dp(8), y - lh * 2, p);
                p.setColor(0xFFFFFFFF); p.setTextSize(Ui.dp(17));
                c.drawText(resultText(s), Ui.dp(8), y - lh * 3, p);
                if (warn.length() > 0) { p.setTextSize(ts); p.setColor(0xFFFFB020); c.drawText(warn, Ui.dp(8), y - lh * 3 - Ui.dp(21), p); }
            }
            if (msg != null && msg.length() > 0) {
                p.setTextSize(Ui.dp(13)); p.setColor(0xFFFFFFFF); p.setShadowLayer(Ui.dp(3), 0, 0, 0xFF000000);
                float y = Ui.dp(20), maxW = w - Ui.dp(34);
                for (String para : msg.split("\n")) {
                    int st = 0;
                    while (st < para.length()) { int n = p.breakText(para, st, para.length(), true, maxW, null); if (n <= 0) break; int e = st + n; if (e < para.length()) { int sp = para.lastIndexOf(' ', e); if (sp > st) e = sp + 1; } c.drawText(para.substring(st, e).trim(), Ui.dp(8), y, p); y += Ui.dp(17); st = e; }
                }
                p.clearShadowLayer();
            }
            if (progress >= 0) { p.setColor(Ui.led); c.drawRect(0, 0, w * progress, Ui.dp(3), p); }
        }
    }
}
