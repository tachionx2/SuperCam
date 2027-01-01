package app.ultrazoom.sr.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Calibrated models on the three-band quantities of Spectro: quantitative (linear in a set of features, each feature being
 * any formula, so polynomial and other non-linear terms are allowed) and classification (linear discriminant scores).
 * Models are fitted on the phone from labelled samples, or imported as coefficients (JSON or CSV) from any external tool
 * (multiple linear regression, PLS reduced to its regression vector, logistic regression, LDA ...).
 */
public final class Chemo {
    private Chemo() { }

    /** One labelled measurement: the referenced signal of an area (linear, before normalisation) with what the user said it is. */
    public static final class Sample {
        public String name = "", label = ""; public double value = Double.NaN; public double r, g, b; public long time; public boolean white, emission;
    }

    public static final int S_EMPTY = 0, S_QUANT = 1, S_CLASS = 2, S_IMPORTED = 3, S_ADJUSTED = 4;
    private static final int MAXC = 24;

    public static final int K_AUTO = 0, K_QUANT = 1, K_CLASS = 2;
    public static final int T_AUTO = 0, T_PLS = 1, T_FOREST = 2, T_SVM = 3, T_MLP = 4, T_BEST = 5;
    public static final String[] TRAIN = {"linear", "pls", "forest", "svm", "mlp", "best"};
    public static final int A_LINEAR = 0, A_MLP = 1, A_FOREST = 2, A_SVM = 3;
    public static final String[] ALGO = {"linear", "mlp", "forest", "svm"};
    private static final double MEM_H = 0.02, MEM_BETA = 4.0;   // width of the correction memory in (rn, gn, 0.1 log10 Y) and its weight against the model scores

    public static final class Model implements Spectro.Fn {
        public String name = "", unit = "", note = "";
        public int kind = K_AUTO, algo = A_LINEAR;
        /** Built on the normalised channels (shares of R+G+B, brightness factored out): all variables, absorbances included. */
        public boolean norm;
        /** How the phone builds the model from its samples (T_*), which method was finally used and the cross-validated error of each one tried. */
        public int train = T_AUTO; public String trained = "", cvNote = "";
        public boolean classify, emission, white, imported;
        public String[] features = new String[0]; public double intercept; public double[] coef = new double[0];
        public String[] classes = new String[0]; public double[] cIntercept = new double[0]; public double[][] cCoef = new double[0][];
        public double[] fMin, fMax; public double adjA = 0, adjB = 1;
        public double rmsec = Double.NaN, rmsecv = Double.NaN, r2cv = Double.NaN, accCv = Double.NaN; public int nFit;
        public final ArrayList<Sample> samples = new ArrayList<Sample>();
        public int status = S_EMPTY;
        // non-linear predictors (imported)
        double[] mu, sc;                                   // optional standardisation of the features
        double[][][] W; double[][] Bv; int[] act; double yMean = 0, yScale = 1;   // multilayer perceptron
        int[][] tl, tr, tf; double[][] tt; double[][][] tv; boolean aggSum; double[] base;   // tree ensemble
        int kern; double gamma = 1, coef0; int degree = 3; double[][] sv; double[][] dual; double[] rho; int[] nsv;   // support vector machine
        Map<String, Object> extra;                         // algorithm section of the imported file, written back unchanged
        // refinement of an imported model with phone samples
        public double[] cBias; public boolean memOn; public int memN; public double accBefore = Double.NaN, accAfter = Double.NaN;
        double[][] memX; double[] memY; int[] memC;
        private Spectro.Expr[] fx = new Spectro.Expr[0]; private int need, width = 1;
        private final ThreadLocal<double[][]> scratch = new ThreadLocal<double[][]>();

        /** Compile the feature formulas and check the sizes; throws IllegalArgumentException when the model is inconsistent. */
        public void compile() {
            Spectro.Expr[] e = new Spectro.Expr[features.length]; int nd = 0, p = e.length;
            for (int i = 0; i < p; i++) { e[i] = Spectro.compile(features[i]); nd |= e[i].need; }
            if (p == 0 || p > 64) throw new IllegalArgumentException("1..64 features needed");
            if (classify && (classes.length < 2 || classes.length > MAXC)) throw new IllegalArgumentException("2.." + MAXC + " classes needed");
            int k = classify ? classes.length : 1, wd = Math.max(p, k);
            if ((mu != null && mu.length != p) || (sc != null && sc.length != p)) throw new IllegalArgumentException("mean / scale need one value per feature");
            if (algo == A_LINEAR) {
                if (classify) {
                    if (cIntercept.length != k || cCoef.length != k) throw new IllegalArgumentException("one intercept and one coefficient row per class needed");
                    for (double[] r : cCoef) if (r == null || r.length != p) throw new IllegalArgumentException("each class needs " + p + " coefficients");
                } else if (coef.length != p) throw new IllegalArgumentException(p + " features but " + coef.length + " coefficients");
            } else if (algo == A_MLP) {
                if (W == null || W.length == 0 || Bv == null || Bv.length != W.length) throw new IllegalArgumentException("mlp: layers missing");
                int in = p; long tot = 0;
                for (int l = 0; l < W.length; l++) {
                    if (W[l].length == 0 || Bv[l].length != W[l].length) throw new IllegalArgumentException("mlp: layer " + (l + 1) + " has " + W[l].length + " rows of weights and " + Bv[l].length + " biases");
                    for (double[] r : W[l]) if (r.length != in) throw new IllegalArgumentException("mlp: layer " + (l + 1) + " expects " + in + " inputs");
                    in = W[l].length; wd = Math.max(wd, in); tot += (long) in * W[l][0].length;
                }
                if (tot > 400000) throw new IllegalArgumentException("mlp: too many weights (max 400000)");
                if (classify ? !(in == k || (k == 2 && in == 1)) : in != 1) throw new IllegalArgumentException("mlp: output layer has " + in + " units");
            } else if (algo == A_FOREST) {
                if (tl == null || tl.length == 0) throw new IllegalArgumentException("forest: no trees");
                long nodes = 0;
                for (int t = 0; t < tl.length; t++) {
                    int n = tl[t].length; nodes += n;
                    if (n == 0 || tr[t].length != n || tf[t].length != n || tt[t].length != n || tv[t].length != n) throw new IllegalArgumentException("forest: tree " + (t + 1) + " has arrays of different length");
                    for (int i = 0; i < n; i++) {
                        if (tl[t][i] >= 0) { if (tl[t][i] >= n || tr[t][i] < 0 || tr[t][i] >= n || tf[t][i] < 0 || tf[t][i] >= p) throw new IllegalArgumentException("forest: tree " + (t + 1) + " node " + i + " is not valid"); }
                        else if (tv[t][i] == null || tv[t][i].length != k) throw new IllegalArgumentException("forest: leaf values need " + k + " number(s)");
                    }
                }
                if (nodes > 600000) throw new IllegalArgumentException("forest: too many nodes (max 600000)");
                if (base != null && base.length != k) throw new IllegalArgumentException("forest: base needs " + k + " value(s)");
            } else {
                if (sv == null || sv.length == 0 || dual == null || rho == null) throw new IllegalArgumentException("svm: support vectors missing");
                if (sv.length > 20000) throw new IllegalArgumentException("svm: too many support vectors (max 20000)");
                for (double[] r : sv) if (r.length != p) throw new IllegalArgumentException("svm: support vectors need " + p + " values");
                int rows = classify && k > 2 ? k - 1 : 1;
                if (dual.length != rows) throw new IllegalArgumentException("svm: dual_coef needs " + rows + " row(s)");
                for (double[] r : dual) if (r.length != sv.length) throw new IllegalArgumentException("svm: dual_coef needs one value per support vector");
                if (rho.length != (classify && k > 2 ? k * (k - 1) / 2 : 1)) throw new IllegalArgumentException("svm: wrong number of intercepts");
                if (classify && k > 2) { if (nsv == null || nsv.length != k) throw new IllegalArgumentException("svm: n_support needs one value per class"); int t = 0; for (int q : nsv) t += q; if (t != sv.length) throw new IllegalArgumentException("svm: n_support does not add up"); }
                wd = Math.max(wd, sv.length);
            }
            fx = e; need = nd; width = wd;
        }

        public boolean ready() { return status != S_EMPTY && fx.length == features.length && features.length > 0; }
        public int need() { return need; }

        /** Rough number of operations per evaluated pixel: lets the caller thin out the map for heavy models. */
        public long cost() {
            long c = features.length * 8L;
            if (algo == A_MLP) for (double[][] w : W) c += (long) w.length * w[0].length;
            else if (algo == A_FOREST) c += tl.length * 14L;
            else if (algo == A_SVM) c += (long) sv.length * (features.length + 6);
            if (memOn && memX != null) c += memX.length * 12L;
            return c;
        }

        private double[][] buf() {
            double[][] b = scratch.get();
            if (b == null || b[0].length < width) { b = new double[][]{new double[width], new double[width], new double[Math.max(MAXC, 1)]}; scratch.set(b); }
            return b;
        }

        public double eval(double[] v, double[] st) {
            boolean mem = memOn && memX != null;
            if (algo == A_LINEAR && !mem && !classify) { double y = intercept; for (int i = 0; i < fx.length; i++) y += coef[i] * fx[i].eval(v, st); return adjA + adjB * y; }
            double[] out = scores(v, st);
            if (!classify) return out[0];
            int best = 0; for (int c = 1; c < classes.length; c++) if (out[c] > out[best]) best = c;
            return best;
        }

        /** Prediction from an already computed feature row (used by cross-validation): value, or class index. */
        double predictX(double[] row) {
            double[][] b = buf(); double[] out = raw(row, b);
            if (!classify) return out[0];
            int best = 0; for (int c = 1; c < classes.length; c++) if (out[c] > out[best]) best = c;
            return best;
        }

        /** Final outputs after every correction: out[0] = value (quantitative) or one score per class (higher = more likely). The array is a per-thread scratch buffer. */
        private double[] scores(double[] v, double[] st) {
            double[][] b = buf(); double[] x = b[0]; int p = fx.length, k = classify ? classes.length : 1;
            for (int i = 0; i < p; i++) { double f = fx[i].eval(v, st); if (Double.isNaN(f) || Double.isInfinite(f)) f = 0; x[i] = f; }
            double[] out = raw(null, b);
            boolean mem = memOn && memX != null;
            if (!classify) {
                double y = adjA + adjB * out[0];
                if (mem) { double m0 = v[3], m1 = v[4], m2 = 0.1 * Math.log10(Math.max(1e-4, v[16])), sw = 0, sr = 0;
                    for (int i = 0; i < memX.length; i++) { double[] q = memX[i]; double d0 = m0 - q[0], d1 = m1 - q[1], d2 = m2 - q[2], w = Math.exp(-(d0 * d0 + d1 * d1 + d2 * d2) / (2 * MEM_H * MEM_H)); sw += w; sr += w * memY[i]; }
                    y += sr / (sw + 0.5); }
                out[0] = y;
            } else {
                if (cBias != null && cBias.length == k) for (int c = 0; c < k; c++) out[c] += cBias[c];
                if (mem) { double m0 = v[3], m1 = v[4], m2 = 0.1 * Math.log10(Math.max(1e-4, v[16]));
                    for (int i = 0; i < memX.length; i++) { double[] q = memX[i]; double d0 = m0 - q[0], d1 = m1 - q[1], d2 = m2 - q[2]; out[memC[i]] += MEM_BETA * Math.exp(-(d0 * d0 + d1 * d1 + d2 * d2) / (2 * MEM_H * MEM_H)); } }
            }
            return out;
        }

        /** The bare predictor on a feature row (`row`, or the one already in the scratch buffer when null), before any refinement. */
        private double[] raw(double[] row, double[][] b) {
            double[] x = b[0], h = b[1], out = b[2]; int p = features.length, k = classify ? classes.length : 1;
            if (row != null) System.arraycopy(row, 0, x, 0, p);
            if (algo != A_LINEAR && (mu != null || sc != null)) for (int i = 0; i < p; i++) x[i] = (x[i] - (mu == null ? 0 : mu[i])) / (sc == null || sc[i] == 0 ? 1 : sc[i]);
            switch (algo) {
                case A_LINEAR:
                    if (classify) for (int c = 0; c < k; c++) { double s = cIntercept[c]; double[] w = cCoef[c]; for (int i = 0; i < p; i++) s += w[i] * x[i]; out[c] = s; }
                    else { double y = intercept; for (int i = 0; i < p; i++) y += coef[i] * x[i]; out[0] = y; }
                    break;
                case A_MLP: {
                    double[] a = x, z = h; int n = p;
                    for (int l = 0; l < W.length; l++) {
                        double[][] w = W[l]; double[] bb = Bv[l]; int m = w.length;
                        for (int j = 0; j < m; j++) { double s = bb[j]; double[] r = w[j]; for (int i = 0; i < n; i++) s += r[i] * a[i]; z[j] = s; }
                        switch (act[l]) {
                            case 1: for (int j = 0; j < m; j++) if (z[j] < 0) z[j] = 0; break;
                            case 2: for (int j = 0; j < m; j++) z[j] = Math.tanh(z[j]); break;
                            case 3: if (l < W.length - 1) for (int j = 0; j < m; j++) z[j] = 1 / (1 + Math.exp(-z[j])); break;   // on the output layer the logit itself is the score
                            default: break;                                                                                     // identity; softmax output: the logits are the scores
                        }
                        double[] t = a; a = z; z = t; n = m;
                    }
                    if (!classify) out[0] = a[0] * yScale + yMean;
                    else if (n == 1) { out[0] = 0; out[1] = a[0]; }
                    else System.arraycopy(a, 0, out, 0, k);
                    break;
                }
                case A_FOREST: {
                    for (int c = 0; c < k; c++) out[c] = 0;
                    for (int t = 0; t < tl.length; t++) {
                        int[] l = tl[t], r = tr[t], f = tf[t]; double[] th = tt[t]; int nd = 0;
                        while (l[nd] >= 0) nd = x[f[nd]] <= th[nd] ? l[nd] : r[nd];
                        double[] val = tv[t][nd]; for (int c = 0; c < k; c++) out[c] += val[c];
                    }
                    if (!aggSum) for (int c = 0; c < k; c++) out[c] /= tl.length;
                    if (base != null) for (int c = 0; c < k; c++) out[c] += base[c];
                    if (classify && !aggSum) for (int c = 0; c < k; c++) out[c] = Math.log(out[c] + 1e-6);   // averaged leaf probabilities
                    break;
                }
                default: {
                    int n = sv.length;
                    for (int i = 0; i < n; i++) {
                        double[] s = sv[i]; double d = 0;
                        if (kern == 0) { for (int j = 0; j < p; j++) { double q = x[j] - s[j]; d += q * q; } h[i] = Math.exp(-gamma * d); }
                        else { for (int j = 0; j < p; j++) d += x[j] * s[j]; h[i] = kern == 1 ? d : kern == 2 ? Math.pow(gamma * d + coef0, degree) : Math.tanh(gamma * d + coef0); }
                    }
                    if (!classify || k == 2) { double d = rho[0]; double[] a = dual[0]; for (int i = 0; i < n; i++) d += a[i] * h[i]; if (classify) { out[0] = -d; out[1] = d; } else out[0] = d; }
                    else {   // one-versus-one voting, layout of libsvm / scikit-learn
                        for (int c = 0; c < k; c++) out[c] = 0;
                        int q = 0, si = 0;
                        for (int i = 0; i < k; i++) {
                            int sj = si + nsv[i];
                            for (int j = i + 1; j < k; j++) {
                                double d = rho[q++];
                                for (int a = si; a < si + nsv[i]; a++) d += dual[j - 1][a] * h[a];
                                for (int a = sj; a < sj + nsv[j]; a++) d += dual[i][a] * h[a];
                                if (d > 0) out[i] += 2; else out[j] += 2;
                                sj += nsv[j];
                            }
                            si += nsv[i];
                        }
                    }
                }
            }
            return out;
        }

        /** Class probabilities (softmax of the final scores) for one set of quantities. */
        public double[] probabilities(double[] v) {
            double[] st = new double[64], o = scores(v.clone(), st); int k = classes.length; double[] p = new double[k]; double mx = Double.NEGATIVE_INFINITY, sum = 0;
            for (int c = 0; c < k; c++) mx = Math.max(mx, o[c]);
            for (int c = 0; c < k; c++) { p[c] = Math.exp(o[c] - mx); sum += p[c]; }
            for (int c = 0; c < k; c++) p[c] /= sum;
            return p;
        }

        /** True when a feature lies clearly outside the span seen during calibration (extrapolation). */
        public boolean outside(double[] v) {
            if (fMin == null || fMax == null || fMin.length != fx.length) return false;
            double[] st = new double[64], vv = v.clone();
            for (int i = 0; i < fx.length; i++) { double f = fx[i].eval(vv, st), span = Math.max(1e-9, fMax[i] - fMin[i]); if (f < fMin[i] - 0.15 * span || f > fMax[i] + 0.15 * span) return true; }
            return false;
        }

        /** Index of a class name (case-insensitive), or -1. */
        public int classIndex(String s) { for (int c = 0; c < classes.length; c++) if (classes[c].equalsIgnoreCase(s.trim())) return c; return -1; }

        /** True when samples are named by class (as opposed to carrying a number). */
        public boolean byClass() { return kind == K_CLASS || (kind == K_AUTO && classify && status != S_EMPTY); }
    }

    private static double[] memPoint(double[] v) { return new double[]{v[3], v[4], 0.1 * Math.log10(Math.max(1e-4, v[16]))}; }

    /** All quantities (see Spectro.VARS) of a stored sample. */
    public static void varsOf(Sample s, double[] v) { Spectro.vars((float) s.r, (float) s.g, (float) s.b, null, true, Spectro.NEED_ALL, v); }
    private static final Spectro.Cal NORM = new Spectro.Cal(); static { NORM.norm = true; }
    /** Quantities of a sample as a model sees them; `norm` = built on the normalised channels (brightness factored out). */
    public static void varsOf(Sample s, double[] v, boolean norm) { Spectro.vars((float) s.r, (float) s.g, (float) s.b, norm ? NORM : null, true, Spectro.NEED_ALL, v); }
    private static volatile boolean fitNorm;   // set by fit() / refine() for the helpers that build the design matrix

    // ------------------------------------------------------------------ what the user said
    /** "beer 5,2 %" -> label "beer", value 5.2; "extra virgin oil" -> label only; "12" -> value only. Returns {label, Double or null}. */
    public static Object[] parseLabel(String text) {
        String t = text == null ? "" : text.trim(); Double val = null; int i = 0, n = t.length();
        while (i < n) {
            char c = t.charAt(i);
            boolean neg = c == '-' && i + 1 < n && Character.isDigit(t.charAt(i + 1)) && (i == 0 || t.charAt(i - 1) == ' ');
            if (Character.isDigit(c) || neg) {
                int j = neg ? i + 1 : i; boolean dot = false;
                while (j < n && (Character.isDigit(t.charAt(j)) || (!dot && (t.charAt(j) == '.' || t.charAt(j) == ',') && j + 1 < n && Character.isDigit(t.charAt(j + 1))))) { if (!Character.isDigit(t.charAt(j))) dot = true; j++; }
                try { val = Double.parseDouble(t.substring(i, j).replace(',', '.')); } catch (NumberFormatException e) { val = null; }
                if (val != null) { String rest = (t.substring(0, i) + " " + t.substring(j)).replaceAll("(?i)\\bper\\s*cento\\b|\\bpercent\\b|%", " "); t = rest.replaceAll("\\s+", " ").trim(); break; }
            }
            i++;
        }
        return new Object[]{t, val};
    }

    // ------------------------------------------------------------------ fitting
    private static final String[][] Q_ABS = {{"AG"}, {"AR"}, {"AB"}, {"a"}, {"b"}, {"L"}, {"rn"}, {"gn"}, {"bn"}, {"AR", "AG", "AB"}, {"rn", "gn"}, {"a", "b"}, {"L", "a", "b"}, {"AR", "AG", "AB", "rn", "gn"}, {"AR", "AG", "AB", "AR^2", "AG^2", "AB^2"}};
    private static final String[][] Q_EM = {{"G"}, {"R"}, {"B"}, {"Y"}, {"rn"}, {"gn"}, {"bn"}, {"rn", "gn"}, {"R", "G", "B"}, {"rn", "gn", "Y"}};
    private static final String[][] C_ABS = {{"rn", "gn"}, {"a", "b"}, {"AR", "AG", "AB"}, {"L", "a", "b"}, {"rn", "gn", "AR", "AG", "AB"}};
    private static final String[][] C_EM = {{"rn", "gn"}, {"rn", "gn", "Y"}, {"R", "G", "B"}};
    private static final double[] LAMBDA = {1e-6, 1e-3, 1e-2, 1e-1};

    /**
     * (Re)build the model from its samples. A model imported as coefficients keeps them and only gets a bias (1-2 samples)
     * or slope-and-bias (3 or more) correction from the samples that carry a value; classification imports are left untouched.
     */
    private static void fitLinear(Model m) {
        int n = m.samples.size(), nv = 0; ArrayList<String> labs = new ArrayList<String>();
        for (Sample s : m.samples) { if (!Double.isNaN(s.value)) nv++; if (s.label.length() > 0 && !labs.contains(s.label)) labs.add(s.label); }
        m.status = S_EMPTY; m.adjA = 0; m.adjB = 1; m.rmsec = m.rmsecv = m.r2cv = m.accCv = Double.NaN; m.nFit = 0;
        boolean em = n > 0 && m.samples.get(n - 1).emission; m.emission = em; boolean wh = n > 0; for (Sample s : m.samples) wh &= s.white; m.white = wh && !em;
        boolean quant = m.kind == K_QUANT ? nv >= 3 : m.kind == K_CLASS ? false : nv >= 3 && nv * 5 >= n * 3;
        m.algo = A_LINEAR; m.extra = null; m.mu = m.sc = null; m.cBias = null; m.memOn = false; m.memX = null;
        if (quant) {
            ArrayList<Sample> use = new ArrayList<Sample>(); for (Sample s : m.samples) if (!Double.isNaN(s.value)) use.add(s);
            double[] y = new double[nv]; for (int i = 0; i < nv; i++) y[i] = use.get(i).value;
            double sy = 0, my = mean(y); for (double q : y) sy += (q - my) * (q - my);
            if (sy < 1e-12) quant = false;
            else {
                String[][] sets = em ? Q_EM : Q_ABS; double best = Double.POSITIVE_INFINITY; int bs = -1, bl = 0; double[][] cv = new double[sets.length][LAMBDA.length];
                for (int si = 0; si < sets.length; si++) {
                    int p = sets[si].length; if (p > nv - 2) { java.util.Arrays.fill(cv[si], Double.POSITIVE_INFINITY); continue; }
                    double[][] X = design(use, sets[si]);
                    for (int li = 0; li < LAMBDA.length; li++) { cv[si][li] = cvRidge(X, y, LAMBDA[li]); if (cv[si][li] < best) best = cv[si][li]; }
                }
                // parsimony: the first (simplest) set within 5 % of the best cross-validated error
                for (int si = 0; si < sets.length && bs < 0; si++) for (int li = LAMBDA.length - 1; li >= 0; li--) if (cv[si][li] <= best * 1.05 + 1e-12) { bs = si; bl = li; break; }
                if (bs < 0) return;
                double[][] X = design(use, sets[bs]); double[] w = ridge(X, y, LAMBDA[bl], null);
                m.classify = false; m.features = sets[bs].clone(); m.coef = java.util.Arrays.copyOf(w, w.length - 1); m.intercept = w[w.length - 1];
                double se = 0; for (int i = 0; i < nv; i++) { double e = predict(w, X[i]) - y[i]; se += e * e; }
                m.rmsec = Math.sqrt(se / nv); m.rmsecv = cv[bs][bl]; m.r2cv = 1 - m.rmsecv * m.rmsecv * nv / sy; m.nFit = nv;
                span(m, X); m.compile(); m.status = S_QUANT; return;
            }
        }
        if (m.kind != K_QUANT && labs.size() >= 2 && labs.size() <= MAXC) {
            ArrayList<Sample> use = new ArrayList<Sample>(); for (Sample s : m.samples) if (s.label.length() > 0) use.add(s);
            int nu = use.size(); if (nu < 3) return;
            int[] cls = new int[nu]; for (int i = 0; i < nu; i++) cls[i] = labs.indexOf(use.get(i).label);
            String[][] sets = em ? C_EM : C_ABS; double best = -1; int bs = -1, bl = 0; double[] lam = {1e-1, 1e-2, 1e-3};
            for (int si = 0; si < sets.length; si++) {
                double[][] X = design(use, sets[si]);
                for (int li = 0; li < lam.length; li++) { double a = cvLda(X, cls, labs.size(), lam[li]); if (a > best + 1e-9) { best = a; bs = si; bl = li; } }
            }
            if (bs < 0) return;
            double[][] X = design(use, sets[bs]); double[][] w = lda(X, cls, labs.size(), lam[bl], null);
            m.classify = true; m.features = sets[bs].clone(); m.classes = labs.toArray(new String[0]); int p = sets[bs].length;
            m.cCoef = new double[labs.size()][]; m.cIntercept = new double[labs.size()];
            for (int c = 0; c < labs.size(); c++) { m.cCoef[c] = java.util.Arrays.copyOf(w[c], p); m.cIntercept[c] = w[c][p]; }
            m.accCv = best; m.nFit = nu; span(m, X); m.compile(); m.status = S_CLASS;
        }
    }

    private static final String[] F_ABS = {"AR", "AG", "AB", "rn", "gn", "L", "a", "b"}, F_EM = {"R", "G", "B", "rn", "gn", "Y"};

    /**
     * (Re)build the model from its samples with the method chosen in m.train: linear with automatic choice of the variables
     * (ridge / LDA), PLS, random forest, least-squares SVM with Gaussian kernel, small neural network, or the best of all by
     * cross-validation. An imported model is refined instead (see refine). Needs 8 samples for the non-linear methods.
     */
    public static void fit(Model m) {
        fitNorm = m.norm;
        if (m.imported) { refine(m); return; }
        fitLinear(m); m.trained = TRAIN[T_AUTO]; m.cvNote = "";
        if (m.train == T_AUTO || m.status == S_EMPTY) return;
        final boolean quant = m.status == S_QUANT; ArrayList<Sample> use = new ArrayList<Sample>(); List<String> labs = java.util.Arrays.asList(m.classes.clone());
        for (Sample s : m.samples) if (quant ? !Double.isNaN(s.value) : labs.contains(s.label)) use.add(s);
        int n = use.size(); if (n < 8) { m.cvNote = "n<8"; return; }
        String[] feats = m.emission ? F_EM : F_ABS; double[][] X = design(use, feats); double[] y = new double[n]; int[] cls = new int[n]; int k = quant ? 1 : labs.size();
        for (int i = 0; i < n; i++) { if (quant) y[i] = use.get(i).value; else cls[i] = labs.indexOf(use.get(i).label); }
        double sy = 0, my = mean(y); for (double q : y) sy += (q - my) * (q - my);
        double best = quant ? m.rmsecv : 1 - m.accCv; StringBuilder note = new StringBuilder(TRAIN[T_AUTO] + " " + fmt(best, quant));
        int[] cand = m.train == T_BEST ? new int[]{T_PLS, T_SVM, T_FOREST, T_MLP} : new int[]{m.train}; Model win = null; double winCv = 0; int winAlg = T_AUTO;
        for (int alg : cand) {
            double[][] grid = grid(alg, X[0].length, n); double cvBest = Double.POSITIVE_INFINITY; double[] hpBest = grid[0];
            for (double[] hp : grid) { double e = crossVal(alg, hp, X, y, cls, k, quant, feats, labs); if (e < cvBest - 1e-12) { cvBest = e; hpBest = hp; } }
            note.append(" \u00B7 ").append(TRAIN[alg]).append(' ').append(fmt(cvBest, quant));
            boolean take = m.train != T_BEST ? true : quant ? cvBest < (win == null ? best : winCv) * 0.97 : cvBest < (win == null ? best : winCv) - 0.02;
            if (take) { win = trainOne(alg, hpBest, X, y, cls, k, quant, feats, labs, null); winCv = cvBest; winAlg = alg; }
        }
        m.cvNote = note.toString();
        if (win == null) return;
        m.algo = win.algo; m.features = win.features; m.coef = win.coef; m.intercept = win.intercept; m.cCoef = win.cCoef; m.cIntercept = win.cIntercept; m.classify = !quant;
        m.mu = win.mu; m.sc = win.sc; m.W = win.W; m.Bv = win.Bv; m.act = win.act; m.yMean = win.yMean; m.yScale = win.yScale; m.tl = win.tl; m.tr = win.tr; m.tf = win.tf; m.tt = win.tt; m.tv = win.tv; m.aggSum = win.aggSum; m.base = win.base;
        m.kern = win.kern; m.gamma = win.gamma; m.coef0 = win.coef0; m.degree = win.degree; m.sv = win.sv; m.dual = win.dual; m.rho = win.rho; m.nsv = win.nsv;
        span(m, X); m.compile(); m.trained = TRAIN[winAlg]; m.nFit = n;
        double[] v = new double[Spectro.NV], st = new double[64]; double se = 0; int ok = 0;
        for (int i = 0; i < n; i++) { varsOf(use.get(i), v, m.norm); double o = m.eval(v, st); if (quant) se += (o - y[i]) * (o - y[i]); else if ((int) o == cls[i]) ok++; }
        if (quant) { m.rmsec = Math.sqrt(se / n); m.rmsecv = winCv; m.r2cv = sy > 0 ? 1 - winCv * winCv * n / sy : Double.NaN; } else m.accCv = 1 - winCv;
    }

    private static String fmt(double e, boolean quant) { return quant ? String.format(Locale.US, "%.3g", e) : String.format(Locale.US, "%.0f%%", (1 - e) * 100); }

    private static double[][] grid(int alg, int p, int n) {
        if (alg == T_PLS) { int a = Math.max(1, Math.min(6, Math.min(p, n - 3))); double[][] g = new double[a][]; for (int i = 0; i < a; i++) g[i] = new double[]{i + 1}; return g; }
        if (alg == T_SVM) return new double[][]{{0.05, 1e-3}, {0.2, 1e-3}, {0.8, 1e-3}, {0.05, 1e-1}, {0.2, 1e-1}, {0.8, 1e-1}};
        return new double[][]{{0}};
    }

    /** Cross-validated error (RMSE, or share of wrong classes): leave-one-out up to 20 samples, otherwise 5 groups. */
    private static double crossVal(int alg, double[] hp, double[][] X, double[] y, int[] cls, int k, boolean quant, String[] feats, List<String> labs) {
        int n = X.length, kf = n <= 20 ? n : 5; double se = 0; int wrong = 0; double[] out = new double[Math.max(1, k)];
        for (int f = 0; f < kf; f++) {
            boolean[] skip = new boolean[n]; for (int i = f; i < n; i += kf) skip[i] = true;
            Model c = trainOne(alg, hp, X, y, cls, k, quant, feats, labs, skip);
            for (int i = 0; i < n; i++) if (skip[i]) { double o = c.predictX(X[i]); if (quant) se += (o - y[i]) * (o - y[i]); else if ((int) o != cls[i]) wrong++; }
        }
        return quant ? Math.sqrt(se / n) : wrong / (double) n;
    }

    private static Model trainOne(int alg, double[] hp, double[][] Xall, double[] yall, int[] call, int k, boolean quant, String[] feats, List<String> labs, boolean[] skip) {
        int nAll = Xall.length, p = Xall[0].length, n = 0; for (int i = 0; i < nAll; i++) if (skip == null || !skip[i]) n++;
        double[][] X = new double[n][]; double[] y = new double[n]; int[] c = new int[n]; int q = 0;
        for (int i = 0; i < nAll; i++) if (skip == null || !skip[i]) { X[q] = Xall[i]; y[q] = yall[i]; c[q] = call[i]; q++; }
        Model m = new Model(); m.features = feats.clone(); m.classify = !quant; m.classes = labs.toArray(new String[0]); m.kind = quant ? K_QUANT : K_CLASS;
        double[] mu = new double[p], sc = new double[p];
        for (double[] r : X) for (int j = 0; j < p; j++) mu[j] += r[j] / n;
        for (double[] r : X) for (int j = 0; j < p; j++) sc[j] += (r[j] - mu[j]) * (r[j] - mu[j]) / n;
        for (int j = 0; j < p; j++) sc[j] = Math.max(1e-9, Math.sqrt(sc[j]));
        double[][] Z = new double[n][p]; for (int i = 0; i < n; i++) for (int j = 0; j < p; j++) Z[i][j] = (X[i][j] - mu[j]) / sc[j];
        double my = 0; for (double t : y) my += t / n;
        if (alg == T_PLS) {
            int nc = (int) hp[0]; m.algo = A_LINEAR;
            if (quant) { double[] yc = new double[n]; for (int i = 0; i < n; i++) yc[i] = y[i] - my; double[] b = pls(Z, yc, nc); m.coef = new double[p]; m.intercept = my; for (int j = 0; j < p; j++) { m.coef[j] = b[j] / sc[j]; m.intercept -= m.coef[j] * mu[j]; } }
            else { m.cCoef = new double[k][p]; m.cIntercept = new double[k];
                for (int cc = 0; cc < k; cc++) { double mt = 0; double[] t = new double[n]; for (int i = 0; i < n; i++) { t[i] = c[i] == cc ? 1 : 0; mt += t[i] / n; } for (int i = 0; i < n; i++) t[i] -= mt; double[] b = pls(Z, t, nc); m.cIntercept[cc] = mt; for (int j = 0; j < p; j++) { m.cCoef[cc][j] = b[j] / sc[j]; m.cIntercept[cc] -= m.cCoef[cc][j] * mu[j]; } } }
        } else if (alg == T_SVM) {
            m.algo = A_SVM; m.mu = mu; m.sc = sc; m.kern = 0; m.gamma = hp[0] / p * 4; double lam = hp[1];
            if (quant) { double[] t = new double[n]; for (int i = 0; i < n; i++) t[i] = y[i] - my; m.sv = Z; m.dual = new double[][]{kridge(Z, t, m.gamma, lam)}; m.rho = new double[]{my}; }
            else {   // samples ordered by class, one least-squares machine per pair of classes
                int[] cnt = new int[k]; for (int i = 0; i < n; i++) cnt[c[i]]++; int[] start = new int[k]; for (int cc = 1; cc < k; cc++) start[cc] = start[cc - 1] + cnt[cc - 1];
                double[][] S = new double[n][]; int[] fill = start.clone(); for (int i = 0; i < n; i++) S[fill[c[i]]++] = Z[i];
                m.sv = S; m.nsv = cnt;
                if (k == 2) { double[] t = new double[n]; double mt = 0; for (int i = 0; i < n; i++) { t[i] = i < cnt[0] ? -1 : 1; mt += t[i] / n; } for (int i = 0; i < n; i++) t[i] -= mt; m.dual = new double[][]{kridge(S, t, m.gamma, lam)}; m.rho = new double[]{mt}; m.nsv = null; }
                else { m.dual = new double[k - 1][n]; m.rho = new double[k * (k - 1) / 2]; int pi = 0;
                    for (int a = 0; a < k; a++) for (int b = a + 1; b < k; b++, pi++) {
                        int na = cnt[a], nb = cnt[b]; if (na == 0 || nb == 0) { m.rho[pi] = na == 0 ? -1 : 1; continue; }
                        double[][] P = new double[na + nb][]; double[] t = new double[na + nb]; double mt = (na - nb) / (double) (na + nb);
                        for (int i = 0; i < na; i++) { P[i] = S[start[a] + i]; t[i] = 1 - mt; } for (int i = 0; i < nb; i++) { P[na + i] = S[start[b] + i]; t[na + i] = -1 - mt; }
                        double[] al = kridge(P, t, m.gamma, lam); m.rho[pi] = mt;
                        for (int i = 0; i < na; i++) m.dual[b - 1][start[a] + i] = al[i]; for (int i = 0; i < nb; i++) m.dual[a][start[b] + i] = al[na + i];
                    } }
            }
        } else if (alg == T_FOREST) {
            m.algo = A_FOREST; int nt = 60; m.tl = new int[nt][]; m.tr = new int[nt][]; m.tf = new int[nt][]; m.tt = new double[nt][]; m.tv = new double[nt][][]; java.util.Random rnd = new java.util.Random(1);
            int mtry = quant ? Math.max(1, (p + 2) / 3) : Math.max(1, (int) Math.round(Math.sqrt(p)));
            for (int t = 0; t < nt; t++) { int[] idx = new int[n]; for (int i = 0; i < n; i++) idx[i] = rnd.nextInt(n); Tree tb = new Tree(X, y, c, k, quant, mtry, rnd); tb.grow(idx, 0);
                int nn = tb.left.size(); m.tl[t] = new int[nn]; m.tr[t] = new int[nn]; m.tf[t] = new int[nn]; m.tt[t] = new double[nn]; m.tv[t] = new double[nn][];
                for (int i = 0; i < nn; i++) { m.tl[t][i] = tb.left.get(i); m.tr[t][i] = tb.right.get(i); m.tf[t][i] = tb.feat.get(i); m.tt[t][i] = tb.thr.get(i); m.tv[t][i] = tb.val.get(i); } }
        } else {
            m.algo = A_MLP; m.mu = mu; m.sc = sc; int H = 8, K = quant ? 1 : k; double ys = 0; for (double t : y) ys += (t - my) * (t - my) / n; ys = Math.max(1e-9, Math.sqrt(ys));
            double[][] T = new double[n][K]; for (int i = 0; i < n; i++) { if (quant) T[i][0] = (y[i] - my) / ys; else T[i][c[i]] = 1; }
            double[][][] W = mlp(Z, T, H, !quant); m.W = new double[][][]{W[0], W[1]}; m.Bv = new double[][]{W[2][0], W[3][0]}; m.act = new int[]{2, quant ? 0 : 4}; if (quant) { m.yMean = my; m.yScale = ys; }
        }
        m.compile(); m.status = quant ? S_QUANT : S_CLASS; return m;
    }

    /** PLS1 (NIPALS) on centred, scaled data: regression vector in the scaled space. */
    private static double[] pls(double[][] Z0, double[] y0, int nc) {
        int n = Z0.length, p = Z0[0].length; double[][] Z = new double[n][]; for (int i = 0; i < n; i++) Z[i] = Z0[i].clone(); double[] y = y0.clone();
        double[][] Wm = new double[nc][p], Pm = new double[nc][p]; double[] qv = new double[nc]; int used = 0;
        for (int a = 0; a < nc; a++) {
            double[] w = new double[p]; double nw = 0; for (int j = 0; j < p; j++) { double sum = 0; for (int i = 0; i < n; i++) sum += Z[i][j] * y[i]; w[j] = sum; nw += sum * sum; }
            if (nw < 1e-20) break; nw = Math.sqrt(nw); for (int j = 0; j < p; j++) w[j] /= nw;
            double[] t = new double[n]; double tt = 0; for (int i = 0; i < n; i++) { double sum = 0; for (int j = 0; j < p; j++) sum += Z[i][j] * w[j]; t[i] = sum; tt += sum * sum; }
            if (tt < 1e-20) break;
            double[] pl = new double[p]; for (int j = 0; j < p; j++) { double sum = 0; for (int i = 0; i < n; i++) sum += Z[i][j] * t[i]; pl[j] = sum / tt; }
            double q = 0; for (int i = 0; i < n; i++) q += y[i] * t[i]; q /= tt;
            for (int i = 0; i < n; i++) { for (int j = 0; j < p; j++) Z[i][j] -= t[i] * pl[j]; y[i] -= q * t[i]; }
            Wm[a] = w; Pm[a] = pl; qv[a] = q; used++;
        }
        double[] b = new double[p]; if (used == 0) return b;
        double[][] A = new double[used][used + 1];   // solve (P'W) r = q, then b = W r
        for (int i = 0; i < used; i++) { for (int j = 0; j < used; j++) { double sum = 0; for (int f = 0; f < p; f++) sum += Pm[i][f] * Wm[j][f]; A[i][j] = sum; } A[i][used] = qv[i]; }
        double[] r = solve(A, used); for (int j = 0; j < used; j++) for (int f = 0; f < p; f++) b[f] += Wm[j][f] * r[j];
        return b;
    }

    /** Kernel ridge / least-squares SVM with a Gaussian kernel: solves (K + lambda n I) alpha = t. */
    private static double[] kridge(double[][] Z, double[] t, double gamma, double lam) {
        int n = Z.length, p = Z[0].length; double[][] A = new double[n][n + 1];
        for (int i = 0; i < n; i++) { for (int j = i; j < n; j++) { double d = 0; for (int f = 0; f < p; f++) { double e = Z[i][f] - Z[j][f]; d += e * e; } double kv = Math.exp(-gamma * d); A[i][j] = kv; A[j][i] = kv; } A[i][i] += lam * n; A[i][n] = t[i]; }
        return solve(A, n);
    }

    /** One CART tree of a random forest. */
    private static final class Tree {
        final double[][] X; final double[] y; final int[] c; final int k, mtry; final boolean quant; final java.util.Random rnd;
        final ArrayList<Integer> left = new ArrayList<Integer>(), right = new ArrayList<Integer>(), feat = new ArrayList<Integer>(); final ArrayList<Double> thr = new ArrayList<Double>(); final ArrayList<double[]> val = new ArrayList<double[]>();
        Tree(double[][] X, double[] y, int[] c, int k, boolean quant, int mtry, java.util.Random rnd) { this.X = X; this.y = y; this.c = c; this.k = k; this.quant = quant; this.mtry = mtry; this.rnd = rnd; }

        private double[] leaf(int[] idx) { double[] v = new double[quant ? 1 : k]; if (quant) { for (int i : idx) v[0] += y[i] / idx.length; } else { for (int i : idx) v[c[i]] += 1.0 / idx.length; } return v; }

        private double impurity(double s, double s2, double[] cnt, int n) { if (n == 0) return 0; if (quant) return s2 - s * s / n; double g = 0; for (double q : cnt) g += q * q; return n - g / n; }

        int grow(final int[] idx, int depth) {
            int node = left.size(); left.add(-1); right.add(-1); feat.add(-2); thr.add(0.0); val.add(leaf(idx));
            int n = idx.length; if (depth >= 9 || n < (quant ? 4 : 2)) return node;
            double s = 0, s2 = 0; double[] cnt = new double[quant ? 1 : k]; for (int i : idx) { if (quant) { s += y[i]; s2 += y[i] * y[i]; } else cnt[c[i]]++; }
            double parent = impurity(s, s2, cnt, n); if (parent < 1e-12) return node;
            int p = X[0].length, bf = -1; double bt = 0, bg = 1e-9;
            int[] fs = new int[p]; for (int j = 0; j < p; j++) fs[j] = j; for (int j = 0; j < mtry; j++) { int r = j + rnd.nextInt(p - j); int t = fs[j]; fs[j] = fs[r]; fs[r] = t; }
            Integer[] ord = new Integer[n];
            for (int fi = 0; fi < mtry; fi++) {
                final int f = fs[fi]; for (int i = 0; i < n; i++) ord[i] = idx[i];
                java.util.Arrays.sort(ord, new java.util.Comparator<Integer>() { public int compare(Integer a, Integer b) { return Double.compare(X[a][f], X[b][f]); } });
                double ls = 0, ls2 = 0; double[] lc = new double[cnt.length], rc = cnt.clone();
                for (int i = 0; i < n - 1; i++) {
                    int a = ord[i]; if (quant) { ls += y[a]; ls2 += y[a] * y[a]; } else { lc[c[a]]++; rc[c[a]]--; }
                    double xa = X[a][f], xb = X[ord[i + 1]][f]; if (xb - xa < 1e-12) continue;
                    double g = parent - impurity(ls, ls2, lc, i + 1) - impurity(s - ls, s2 - ls2, rc, n - i - 1);
                    if (g > bg) { bg = g; bf = f; bt = 0.5 * (xa + xb); }
                }
            }
            if (bf < 0) return node;
            int nl = 0; for (int i : idx) if (X[i][bf] <= bt) nl++;
            if (nl == 0 || nl == n) return node;
            int[] li = new int[nl], ri = new int[n - nl]; int a = 0, b = 0; for (int i : idx) { if (X[i][bf] <= bt) li[a++] = i; else ri[b++] = i; }
            feat.set(node, bf); thr.set(node, bt); int l = grow(li, depth + 1); int r = grow(ri, depth + 1); left.set(node, l); right.set(node, r);
            return node;
        }
    }

    /** One hidden layer (tanh), full-batch Adam with weight decay; returns {W1 [H][p], W2 [K][H], {b1}, {b2}}. */
    private static double[][][] mlp(double[][] Z, double[][] T, int H, boolean softmax) {
        int n = Z.length, p = Z[0].length, K = T[0].length; java.util.Random rnd = new java.util.Random(1);
        double[][] W1 = new double[H][p], W2 = new double[K][H]; double[] b1 = new double[H], b2 = new double[K];
        for (double[] r : W1) for (int j = 0; j < p; j++) r[j] = rnd.nextGaussian() * Math.sqrt(1.0 / p);
        for (double[] r : W2) for (int j = 0; j < H; j++) r[j] = rnd.nextGaussian() * Math.sqrt(1.0 / H);
        int np = H * p + H + K * H + K; double[] mo = new double[np], ve = new double[np], g = new double[np]; double lr = 0.02, wd = 2e-3, b1m = 0.9, b2m = 0.999;
        double[] h = new double[H], o = new double[K], dh = new double[H];
        int epochs = Math.max(400, Math.min(2500, 300000 / Math.max(1, n)));
        for (int ep = 1; ep <= epochs; ep++) {
            java.util.Arrays.fill(g, 0);
            for (int i = 0; i < n; i++) {
                double[] x = Z[i];
                for (int a = 0; a < H; a++) { double sum = b1[a]; double[] r = W1[a]; for (int j = 0; j < p; j++) sum += r[j] * x[j]; h[a] = Math.tanh(sum); }
                double mx = Double.NEGATIVE_INFINITY; for (int c = 0; c < K; c++) { double sum = b2[c]; double[] r = W2[c]; for (int a = 0; a < H; a++) sum += r[a] * h[a]; o[c] = sum; mx = Math.max(mx, sum); }
                if (softmax) { double z = 0; for (int c = 0; c < K; c++) { o[c] = Math.exp(o[c] - mx); z += o[c]; } for (int c = 0; c < K; c++) o[c] /= z; }
                java.util.Arrays.fill(dh, 0);
                for (int c = 0; c < K; c++) { double d = (o[c] - T[i][c]) / n; int off = H * p + H + c * H; for (int a = 0; a < H; a++) { g[off + a] += d * h[a]; dh[a] += d * W2[c][a]; } g[H * p + H + K * H + c] += d; }
                for (int a = 0; a < H; a++) { double d = dh[a] * (1 - h[a] * h[a]); int off = a * p; for (int j = 0; j < p; j++) g[off + j] += d * x[j]; g[H * p + a] += d; }
            }
            double c1 = 1 - Math.pow(b1m, ep), c2 = 1 - Math.pow(b2m, ep), step = lr * (ep > epochs * 0.7 ? 0.3 : 1);
            for (int q = 0; q < np; q++) {
                boolean bias = (q >= H * p && q < H * p + H) || q >= H * p + H + K * H; double w;
                if (q < H * p) w = W1[q / p][q % p]; else if (q < H * p + H) w = b1[q - H * p]; else if (q < H * p + H + K * H) { int r = q - H * p - H; w = W2[r / H][r % H]; } else w = b2[q - H * p - H - K * H];
                double gr = g[q] + (bias ? 0 : wd * w); mo[q] = b1m * mo[q] + (1 - b1m) * gr; ve[q] = b2m * ve[q] + (1 - b2m) * gr * gr; w -= step * (mo[q] / c1) / (Math.sqrt(ve[q] / c2) + 1e-8);
                if (q < H * p) W1[q / p][q % p] = w; else if (q < H * p + H) b1[q - H * p] = w; else if (q < H * p + H + K * H) { int r = q - H * p - H; W2[r / H][r % H] = w; } else b2[q - H * p - H - K * H] = w;
            }
        }
        return new double[][][]{W1, W2, {b1}, {b2}};
    }

    /**
     * Refine an imported model with the samples measured on this phone, without changing what it can predict.
     * Quantities: offset (1-2 samples) or slope and offset (3 or more). Classes: one additive offset per class score.
     * On top, a local memory of the corrections (kernel on chromaticity and brightness) is switched on only when
     * leave-one-out shows it does not make the phone samples worse.
     */
    private static void refine(Model m) {
        m.adjA = 0; m.adjB = 1; m.cBias = null; m.memOn = false; m.memX = null; m.memY = null; m.memC = null; m.memN = 0; m.accBefore = m.accAfter = Double.NaN; m.status = S_IMPORTED;
        try { m.compile(); } catch (IllegalArgumentException e) { m.status = S_EMPTY; return; }
        double[] v = new double[Spectro.NV], st = new double[64];
        ArrayList<Sample> use = new ArrayList<Sample>();
        if (!m.classify) {
            for (Sample s : m.samples) if (!Double.isNaN(s.value)) use.add(s);
            int n = use.size(); if (n == 0) return;
            double[] y = new double[n], p = new double[n]; double[][] X = new double[n][];
            for (int i = 0; i < n; i++) { varsOf(use.get(i), v, m.norm); X[i] = memPoint(v); p[i] = m.eval(v, st); y[i] = use.get(i).value; }
            double my = mean(y), mp = mean(p), sxy = 0, sxx = 0; for (int i = 0; i < n; i++) { sxy += (p[i] - mp) * (y[i] - my); sxx += (p[i] - mp) * (p[i] - mp); }
            double b = n >= 3 && sxx > 1e-12 ? sxy / sxx : 1; if (b < 0.2 || b > 5) b = 1;
            m.adjB = b; m.adjA = my - b * mp; m.status = S_ADJUSTED; m.nFit = n;
            double[] res = new double[n]; double se0 = 0, se1 = 0;
            for (int i = 0; i < n; i++) { res[i] = y[i] - (m.adjA + b * p[i]); se0 += res[i] * res[i]; }
            for (int i = 0; i < n; i++) { double sw = 0, sr = 0; for (int j = 0; j < n; j++) if (j != i) { double w = kern(X[i], X[j]); sw += w; sr += w * res[j]; } double e = res[i] - sr / (sw + 0.5); se1 += e * e; }
            m.rmsec = Math.sqrt(se0 / n); m.accBefore = m.rmsec; m.accAfter = Math.sqrt(se1 / n);
            if (n >= 4 && se1 < se0 * 0.9) { m.memOn = true; m.memX = X; m.memY = res; m.memN = n; }
            return;
        }
        for (Sample s : m.samples) if (m.classIndex(s.label) >= 0) use.add(s);
        int n = use.size(), k = m.classes.length; if (n == 0) return;
        double[][] sc = new double[n][k], X = new double[n][]; int[] c = new int[n]; int ok0 = 0;
        for (int i = 0; i < n; i++) { varsOf(use.get(i), v, m.norm); X[i] = memPoint(v); System.arraycopy(m.scores(v, st), 0, sc[i], 0, k); c[i] = m.classIndex(use.get(i).label); if (argmax(sc[i], null, k) == c[i]) ok0++; }
        // class offsets: penalised multinomial likelihood, so that a few corrections move the scores only a little
        double[] bias = new double[k], pr = new double[k];
        for (int it = 0; it < 300; it++) {
            double[] g = new double[k];
            for (int i = 0; i < n; i++) { double mx = Double.NEGATIVE_INFINITY, sum = 0; for (int q = 0; q < k; q++) mx = Math.max(mx, sc[i][q] + bias[q]); for (int q = 0; q < k; q++) { pr[q] = Math.exp(sc[i][q] + bias[q] - mx); sum += pr[q]; } for (int q = 0; q < k; q++) g[q] += (q == c[i] ? 1 : 0) - pr[q] / sum; }
            for (int q = 0; q < k; q++) bias[q] += 0.5 * (g[q] - 1.0 * bias[q]) / (n + 1.0);
        }
        double mb = mean(bias); for (int q = 0; q < k; q++) bias[q] -= mb;
        int ok1 = 0, ok2 = 0; double[] t = new double[k];
        for (int i = 0; i < n; i++) {
            if (argmax(sc[i], bias, k) == c[i]) ok1++;
            for (int q = 0; q < k; q++) t[q] = sc[i][q] + bias[q];
            for (int j = 0; j < n; j++) if (j != i) t[c[j]] += MEM_BETA * kern(X[i], X[j]);
            if (argmax(t, null, k) == c[i]) ok2++;
        }
        if (ok1 >= ok0) m.cBias = bias; else ok1 = ok0;
        m.status = S_ADJUSTED; m.nFit = n; m.accBefore = ok0 / (double) n; m.accAfter = Math.max(ok1, ok2) / (double) n;
        if (n >= 4 && ok2 >= ok1) { m.memOn = true; m.memX = X; m.memC = c; m.memN = n; }
    }

    private static double kern(double[] a, double[] b) { double d0 = a[0] - b[0], d1 = a[1] - b[1], d2 = a[2] - b[2]; return Math.exp(-(d0 * d0 + d1 * d1 + d2 * d2) / (2 * MEM_H * MEM_H)); }

    private static int argmax(double[] s, double[] add, int k) { int b = 0; double bv = Double.NEGATIVE_INFINITY; for (int q = 0; q < k; q++) { double x = s[q] + (add == null ? 0 : add[q]); if (x > bv) { bv = x; b = q; } } return b; }

    private static double mean(double[] a) { double s = 0; for (double x : a) s += x; return a.length == 0 ? 0 : s / a.length; }

    private static double[][] design(List<Sample> ss, String[] feats) {
        Spectro.Expr[] e = new Spectro.Expr[feats.length]; for (int i = 0; i < e.length; i++) e[i] = Spectro.compile(feats[i]);
        double[][] X = new double[ss.size()][e.length]; double[] v = new double[Spectro.NV], st = new double[64];
        for (int r = 0; r < X.length; r++) { varsOf(ss.get(r), v, fitNorm); for (int i = 0; i < e.length; i++) { double f = e[i].eval(v, st); X[r][i] = Double.isNaN(f) || Double.isInfinite(f) ? 0 : f; } }
        return X;
    }

    private static void span(Model m, double[][] X) {
        int p = X[0].length; m.fMin = new double[p]; m.fMax = new double[p];
        for (int i = 0; i < p; i++) { double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY; for (double[] r : X) { lo = Math.min(lo, r[i]); hi = Math.max(hi, r[i]); } m.fMin[i] = lo; m.fMax[i] = hi; }
    }

    private static double predict(double[] w, double[] x) { double y = w[w.length - 1]; for (int i = 0; i < x.length; i++) y += w[i] * x[i]; return y; }

    /** Ridge regression on standardised features; returns raw-unit coefficients followed by the intercept. `skip` leaves rows out. */
    private static double[] ridge(double[][] X, double[] y, double lambda, boolean[] skip) {
        int n = X.length, p = X[0].length, m = 0; double[] mu = new double[p], sd = new double[p]; double my = 0;
        for (int r = 0; r < n; r++) if (skip == null || !skip[r]) { m++; my += y[r]; for (int i = 0; i < p; i++) mu[i] += X[r][i]; }
        my /= m; for (int i = 0; i < p; i++) mu[i] /= m;
        for (int r = 0; r < n; r++) if (skip == null || !skip[r]) for (int i = 0; i < p; i++) { double d = X[r][i] - mu[i]; sd[i] += d * d; }
        for (int i = 0; i < p; i++) sd[i] = Math.max(1e-9, Math.sqrt(sd[i] / m));
        double[][] A = new double[p][p + 1];
        for (int r = 0; r < n; r++) if (skip == null || !skip[r]) for (int i = 0; i < p; i++) { double zi = (X[r][i] - mu[i]) / sd[i]; A[i][p] += zi * (y[r] - my); for (int j = 0; j < p; j++) A[i][j] += zi * (X[r][j] - mu[j]) / sd[j]; }
        for (int i = 0; i < p; i++) A[i][i] += lambda * m;
        double[] b = solve(A, p), w = new double[p + 1]; double c = my;
        for (int i = 0; i < p; i++) { w[i] = b[i] / sd[i]; c -= w[i] * mu[i]; }
        w[p] = c; return w;
    }

    private static boolean[][] folds(int n) {
        int k = n <= 40 ? n : 10; boolean[][] f = new boolean[k][n];
        for (int i = 0; i < n; i++) f[i % k][i] = true;
        return f;
    }

    private static double cvRidge(double[][] X, double[] y, double lambda) {
        double se = 0; int n = X.length;
        for (boolean[] out : folds(n)) { double[] w = ridge(X, y, lambda, out); for (int i = 0; i < n; i++) if (out[i]) { double e = predict(w, X[i]) - y[i]; se += e * e; } }
        return Math.sqrt(se / n);
    }

    /** Regularised linear discriminant analysis with equal priors; returns per class the raw-unit coefficients followed by the intercept. */
    private static double[][] lda(double[][] X, int[] cls, int k, double lambda, boolean[] skip) {
        int n = X.length, p = X[0].length, m = 0; double[] mu = new double[p], sd = new double[p];
        for (int r = 0; r < n; r++) if (skip == null || !skip[r]) { m++; for (int i = 0; i < p; i++) mu[i] += X[r][i]; }
        for (int i = 0; i < p; i++) mu[i] /= m;
        for (int r = 0; r < n; r++) if (skip == null || !skip[r]) for (int i = 0; i < p; i++) { double d = X[r][i] - mu[i]; sd[i] += d * d; }
        for (int i = 0; i < p; i++) sd[i] = Math.max(1e-9, Math.sqrt(sd[i] / m));
        double[][] cm = new double[k][p]; int[] cn = new int[k];
        for (int r = 0; r < n; r++) if (skip == null || !skip[r]) { cn[cls[r]]++; for (int i = 0; i < p; i++) cm[cls[r]][i] += (X[r][i] - mu[i]) / sd[i]; }
        for (int c = 0; c < k; c++) if (cn[c] > 0) for (int i = 0; i < p; i++) cm[c][i] /= cn[c];
        double[][] S = new double[p][p];
        for (int r = 0; r < n; r++) if (skip == null || !skip[r]) for (int i = 0; i < p; i++) { double di = (X[r][i] - mu[i]) / sd[i] - cm[cls[r]][i]; for (int j = 0; j < p; j++) S[i][j] += di * ((X[r][j] - mu[j]) / sd[j] - cm[cls[r]][j]); }
        for (int i = 0; i < p; i++) { for (int j = 0; j < p; j++) S[i][j] /= Math.max(1, m - k); S[i][i] += lambda; }
        double[][] w = new double[k][p + 1];
        for (int c = 0; c < k; c++) {
            if (cn[c] == 0) { w[c][p] = -1e9; continue; }
            double[][] A = new double[p][p + 1]; for (int i = 0; i < p; i++) { System.arraycopy(S[i], 0, A[i], 0, p); A[i][p] = cm[c][i]; }
            double[] b = solve(A, p); double c0 = 0;
            for (int i = 0; i < p; i++) c0 -= 0.5 * cm[c][i] * b[i];
            for (int i = 0; i < p; i++) { w[c][i] = b[i] / sd[i]; c0 -= w[c][i] * mu[i]; }
            w[c][p] = c0;
        }
        return w;
    }

    private static double cvLda(double[][] X, int[] cls, int k, double lambda) {
        int n = X.length, ok = 0;
        for (boolean[] out : folds(n)) {
            double[][] w = lda(X, cls, k, lambda, out);
            for (int i = 0; i < n; i++) if (out[i]) { int best = 0; double bv = Double.NEGATIVE_INFINITY; for (int c = 0; c < k; c++) { double s = predict(w[c], X[i]); if (s > bv) { bv = s; best = c; } } if (best == cls[i]) ok++; }
        }
        return ok / (double) n;
    }

    /** Gauss elimination with partial pivoting on an augmented p x (p+1) matrix. */
    private static double[] solve(double[][] A, int p) {
        for (int c = 0; c < p; c++) {
            int piv = c; for (int r = c + 1; r < p; r++) if (Math.abs(A[r][c]) > Math.abs(A[piv][c])) piv = r;
            double[] t = A[c]; A[c] = A[piv]; A[piv] = t;
            double d = A[c][c]; if (Math.abs(d) < 1e-14) { A[c][c] = d = 1e-14; }
            for (int r = c + 1; r < p; r++) { double f = A[r][c] / d; if (f != 0) for (int j = c; j <= p; j++) A[r][j] -= f * A[c][j]; }
        }
        double[] x = new double[p];
        for (int r = p - 1; r >= 0; r--) { double s = A[r][p]; for (int j = r + 1; j < p; j++) s -= A[r][j] * x[j]; x[r] = s / A[r][r]; }
        return x;
    }

    // ------------------------------------------------------------------ files
    private static double num(Object o, double def) { return o instanceof Number ? ((Number) o).doubleValue() : def; }
    private static String str(Object o, String def) { return o == null ? def : o.toString(); }
    private static boolean bool(Object o) { return o instanceof Boolean && (Boolean) o; }
    @SuppressWarnings("unchecked") private static List<Object> list(Object o) { return o instanceof List ? (List<Object>) o : new ArrayList<Object>(); }
    private static double[] nums(Object o) { List<Object> l = list(o); double[] a = new double[l.size()]; for (int i = 0; i < a.length; i++) a[i] = num(l.get(i), Double.NaN); return a; }

    /**
     * Read a model. Accepted keys: name, unit, note, type ("quant" | "class"), features [formulas], intercept, coef [..];
     * for classes: classes [names], class_intercept [..], class_coef [[..] per class]; optional mean [..] and scale [..]
     * when the coefficients refer to standardised features ((x - mean) / scale); or simply "formula": "...".
     * Internal keys written by toJson (samples, statistics, spans) are read back too.
     */
    @SuppressWarnings("unchecked")
    public static Model fromJson(String text) {
        Object root = Json.parse(text);
        if (!(root instanceof Map)) throw new IllegalArgumentException("a JSON object is expected");
        Map<String, Object> o = (Map<String, Object>) root; Model m = new Model();
        m.name = str(o.get("name"), "model"); m.unit = str(o.get("unit"), ""); m.note = str(o.get("note"), "");
        m.emission = bool(o.get("emission")); m.white = bool(o.get("white"));
        if (o.get("formula") != null) { m.features = new String[]{str(o.get("formula"), "")}; m.coef = new double[]{1}; m.intercept = 0; }
        else {
            List<Object> f = list(o.get("features")); m.features = new String[f.size()]; for (int i = 0; i < f.size(); i++) m.features[i] = str(f.get(i), "");
            String type = str(o.get("type"), o.get("classes") != null ? "class" : "quant").toLowerCase(Locale.US);
            m.classify = type.startsWith("class");
            double[] mu = o.get("mean") != null ? nums(o.get("mean")) : null, sc = o.get("scale") != null ? nums(o.get("scale")) : null; int p = m.features.length;
            if ((mu != null && mu.length != p) || (sc != null && sc.length != p)) throw new IllegalArgumentException("mean / scale need one value per feature");
            String al = str(o.get("algorithm"), "linear").toLowerCase(Locale.US);
            m.algo = al.startsWith("mlp") || al.startsWith("neural") || al.equals("nn") ? A_MLP : al.contains("forest") || al.contains("tree") || al.contains("boost") ? A_FOREST : al.startsWith("sv") ? A_SVM : A_LINEAR;
            if (m.algo != A_LINEAR) {
                List<Object> cl = list(o.get("classes")); m.classes = new String[cl.size()]; for (int i = 0; i < cl.size(); i++) m.classes[i] = str(cl.get(i), "");
                m.mu = mu; m.sc = sc; int k = m.classify ? m.classes.length : 1;
                if (m.algo == A_MLP) {
                    List<Object> ls = list(o.get("layers")); int nl = ls.size(); m.W = new double[nl][][]; m.Bv = new double[nl][]; m.act = new int[nl];
                    for (int l = 0; l < nl; l++) { if (!(ls.get(l) instanceof Map)) throw new IllegalArgumentException("mlp: each layer is an object with W, b, activation"); Map<String, Object> q = (Map<String, Object>) ls.get(l);
                        m.W[l] = matrix(q.get("W")); m.Bv[l] = nums(q.get("b")); m.act[l] = actOf(str(q.get("activation"), l == nl - 1 ? "identity" : "relu")); }
                    m.yMean = num(o.get("y_mean"), 0); m.yScale = num(o.get("y_scale"), 1);
                } else if (m.algo == A_FOREST) {
                    List<Object> ts = list(o.get("trees")); int nt = ts.size(); m.tl = new int[nt][]; m.tr = new int[nt][]; m.tf = new int[nt][]; m.tt = new double[nt][]; m.tv = new double[nt][][];
                    m.aggSum = str(o.get("aggregate"), "mean").toLowerCase(Locale.US).startsWith("sum");
                    for (int t = 0; t < nt; t++) { if (!(ts.get(t) instanceof Map)) throw new IllegalArgumentException("forest: each tree is an object"); Map<String, Object> q = (Map<String, Object>) ts.get(t);
                        m.tl[t] = ints(q.get(q.containsKey("children_left") ? "children_left" : "left")); m.tr[t] = ints(q.get(q.containsKey("children_right") ? "children_right" : "right")); m.tf[t] = ints(q.get("feature")); m.tt[t] = nums(q.get("threshold"));
                        List<Object> vl = list(q.get("value")); m.tv[t] = new double[vl.size()][];
                        for (int i = 0; i < vl.size(); i++) { double[] val = vl.get(i) instanceof List ? nums(vl.get(i)) : new double[]{num(vl.get(i), 0)};
                            if (m.classify && !m.aggSum && val.length == k) { double sum = 0; for (double x : val) sum += x; if (sum > 0 && Math.abs(sum - 1) > 1e-9) for (int c = 0; c < k; c++) val[c] /= sum; }
                            m.tv[t][i] = val; } }
                    Object b = o.get("base"); if (b != null) m.base = b instanceof List ? nums(b) : new double[]{num(b, 0)};
                } else {
                    String kn = str(o.get("kernel"), "rbf").toLowerCase(Locale.US); m.kern = kn.startsWith("lin") ? 1 : kn.startsWith("poly") ? 2 : kn.startsWith("sig") ? 3 : 0;
                    m.gamma = num(o.get("gamma"), 1); m.coef0 = num(o.get("coef0"), 0); m.degree = (int) num(o.get("degree"), 3); m.sv = matrix(o.get("support_vectors"));
                    List<Object> dc = list(o.get("dual_coef")); m.dual = dc.size() > 0 && dc.get(0) instanceof List ? matrix(o.get("dual_coef")) : new double[][]{nums(o.get("dual_coef"))};
                    Object ic = o.get("intercept"); m.rho = ic instanceof List ? nums(ic) : new double[]{num(ic, 0)}; if (o.get("n_support") != null) m.nsv = ints(o.get("n_support"));
                }
                m.extra = new LinkedHashMap<String, Object>();
                for (String key : new String[]{"mean", "scale", "layers", "y_mean", "y_scale", "trees", "aggregate", "base", "kernel", "gamma", "coef0", "degree", "support_vectors", "dual_coef", "intercept", "n_support"}) if (o.containsKey(key)) m.extra.put(key, o.get(key));
            } else if (m.classify) {
                List<Object> cl = list(o.get("classes")); m.classes = new String[cl.size()]; for (int i = 0; i < cl.size(); i++) m.classes[i] = str(cl.get(i), "");
                m.cIntercept = nums(o.get("class_intercept")); List<Object> rows = list(o.get("class_coef")); m.cCoef = new double[rows.size()][];
                for (int c = 0; c < rows.size(); c++) m.cCoef[c] = nums(rows.get(c));
                if (m.cIntercept.length == 0) m.cIntercept = new double[m.classes.length];
                if (m.classes.length == 2 && m.cCoef.length == 1 && m.cIntercept.length <= 2) {   // binary logistic regression: one row = score of the second class
                    double b = m.cIntercept.length > 0 ? m.cIntercept[m.cIntercept.length - 1] : 0; m.cCoef = new double[][]{new double[p], m.cCoef[0]}; m.cIntercept = new double[]{0, b};
                }
                for (int c = 0; c < m.cCoef.length; c++) unscale(m.cCoef[c], m.cIntercept, c, mu, sc);
            } else {
                m.coef = nums(o.get("coef")); double[] ic = {num(o.get("intercept"), 0)}; unscale(m.coef, ic, 0, mu, sc); m.intercept = ic[0];
            }
        }
        if (o.get("feature_min") != null) m.fMin = nums(o.get("feature_min")); if (o.get("feature_max") != null) m.fMax = nums(o.get("feature_max"));
        m.rmsec = num(o.get("rmsec"), Double.NaN); m.rmsecv = num(o.get("rmsecv"), Double.NaN); m.r2cv = num(o.get("r2cv"), Double.NaN); m.accCv = num(o.get("accuracy_cv"), Double.NaN);
        m.adjA = num(o.get("adj_a"), 0); m.adjB = num(o.get("adj_b"), 1); m.nFit = (int) num(o.get("n_fit"), 0);
        m.train = (int) Math.max(0, Math.min(T_BEST, num(o.get("train"), T_AUTO))); m.trained = str(o.get("trained"), ""); m.cvNote = str(o.get("cv_note"), "");
        m.norm = o.containsKey("normalised") && Boolean.TRUE.equals(o.get("normalised"));
        m.kind = o.containsKey("kind") ? (int) num(o.get("kind"), K_AUTO) : m.features.length > 0 ? (m.classify ? K_CLASS : K_QUANT) : K_AUTO;
        for (Object so : list(o.get("samples"))) if (so instanceof Map) {
            Map<String, Object> q = (Map<String, Object>) so; Sample s = new Sample(); s.name = str(q.get("name"), ""); s.label = str(q.get("label"), ""); s.value = num(q.get("value"), Double.NaN);
            s.r = num(q.get("R"), 0); s.g = num(q.get("G"), 0); s.b = num(q.get("B"), 0); s.time = (long) num(q.get("time"), 0); s.white = bool(q.get("white")); s.emission = bool(q.get("emission")); m.samples.add(s);
        }
        m.imported = o.containsKey("imported") ? bool(o.get("imported")) : m.features.length > 0;
        if (m.features.length > 0) { m.compile(); m.status = o.containsKey("status") ? (int) num(o.get("status"), S_IMPORTED) : S_IMPORTED; }
        if (m.imported && m.features.length > 0 && m.samples.size() > 0) refine(m);
        return m;
    }

    private static List<Object> rows(double[][] a) { List<Object> l = new ArrayList<Object>(); for (double[] r : a) l.add(r); return l; }
    private static double[] dbl(int[] a) { double[] d = new double[a.length]; for (int i = 0; i < a.length; i++) d[i] = a[i]; return d; }

    /** Write the non-linear predictor in the same form the importer reads. */
    private static void section(Model m, Map<String, Object> o) {
        if (m.mu != null) o.put("mean", m.mu); if (m.sc != null) o.put("scale", m.sc);
        if (m.algo == A_MLP) {
            String[] an = {"identity", "relu", "tanh", "logistic", "softmax"}; List<Object> ls = new ArrayList<Object>();
            for (int l = 0; l < m.W.length; l++) { Map<String, Object> q = new LinkedHashMap<String, Object>(); q.put("W", rows(m.W[l])); q.put("b", m.Bv[l]); q.put("activation", an[m.act[l]]); ls.add(q); }
            o.put("layers", ls); o.put("y_mean", m.yMean); o.put("y_scale", m.yScale);
        } else if (m.algo == A_FOREST) {
            List<Object> ts = new ArrayList<Object>();
            for (int t = 0; t < m.tl.length; t++) { Map<String, Object> q = new LinkedHashMap<String, Object>(); q.put("children_left", dbl(m.tl[t])); q.put("children_right", dbl(m.tr[t])); q.put("feature", dbl(m.tf[t])); q.put("threshold", m.tt[t]); q.put("value", rows(m.tv[t])); ts.add(q); }
            o.put("aggregate", m.aggSum ? "sum" : "mean"); if (m.base != null) o.put("base", m.base); o.put("trees", ts);
        } else {
            o.put("kernel", new String[]{"rbf", "linear", "poly", "sigmoid"}[m.kern]); o.put("gamma", m.gamma); o.put("coef0", m.coef0); o.put("degree", m.degree);
            o.put("support_vectors", rows(m.sv)); o.put("dual_coef", rows(m.dual)); o.put("intercept", m.rho); if (m.nsv != null) o.put("n_support", dbl(m.nsv));
        }
    }

    private static double[][] matrix(Object o) { List<Object> l = list(o); double[][] a = new double[l.size()][]; for (int i = 0; i < a.length; i++) a[i] = nums(l.get(i)); return a; }
    private static int[] ints(Object o) { List<Object> l = list(o); int[] a = new int[l.size()]; for (int i = 0; i < a.length; i++) a[i] = (int) Math.round(num(l.get(i), -1)); return a; }
    private static int actOf(String s) { String t = s.toLowerCase(Locale.US); return t.startsWith("relu") ? 1 : t.startsWith("tanh") ? 2 : t.startsWith("logistic") || t.startsWith("sigmoid") ? 3 : t.startsWith("softmax") ? 4 : 0; }

    private static void unscale(double[] w, double[] ic, int k, double[] mu, double[] sc) {
        if (mu == null && sc == null) return;
        for (int i = 0; i < w.length; i++) { double s = sc == null ? 1 : sc[i], u = mu == null ? 0 : mu[i]; if (s == 0) s = 1; w[i] /= s; ic[k] -= w[i] * u; }
    }

    public static String toJson(Model m, boolean withSamples) {
        Map<String, Object> o = new LinkedHashMap<String, Object>();
        o.put("name", m.name); o.put("unit", m.unit); o.put("note", m.note); o.put("type", m.classify ? "class" : "quant"); o.put("kind", m.kind); o.put("normalised", m.norm); o.put("algorithm", ALGO[m.algo]); o.put("train", m.train); o.put("trained", m.trained); o.put("cv_note", m.cvNote);
        List<Object> f = new ArrayList<Object>(); for (String s : m.features) f.add(s); o.put("features", f);
        if (m.classify) { List<Object> c = new ArrayList<Object>(); for (String s : m.classes) c.add(s); o.put("classes", c); }
        if (m.algo != A_LINEAR) section(m, o);
        else if (m.classify) { o.put("class_intercept", m.cIntercept); List<Object> rows = new ArrayList<Object>(); for (double[] r : m.cCoef) rows.add(r); o.put("class_coef", rows); }
        else { o.put("intercept", m.intercept); o.put("coef", m.coef); }
        if (!m.classify) { o.put("adj_a", m.adjA); o.put("adj_b", m.adjB); }
        if (m.fMin != null) o.put("feature_min", m.fMin); if (m.fMax != null) o.put("feature_max", m.fMax);
        o.put("rmsec", m.rmsec); o.put("rmsecv", m.rmsecv); o.put("r2cv", m.r2cv); o.put("accuracy_cv", m.accCv); o.put("n_fit", m.nFit);
        o.put("emission", m.emission); o.put("white", m.white); o.put("imported", m.imported); o.put("status", m.status);
        if (withSamples) {
            List<Object> l = new ArrayList<Object>();
            for (Sample s : m.samples) { Map<String, Object> q = new LinkedHashMap<String, Object>(); q.put("name", s.name); q.put("label", s.label); q.put("value", s.value); q.put("R", s.r); q.put("G", s.g); q.put("B", s.b); q.put("white", s.white); q.put("emission", s.emission); q.put("time", s.time); l.add(q); }
            o.put("samples", l);
        }
        StringBuilder b = new StringBuilder(); Json.write(o, b); return b.toString();
    }

    /**
     * Coefficient table: one term per line, "term;coefficient" (quantitative) or "term;classA;classB;..." with the class names
     * in a first line starting with "feature" or "term". The term "intercept" (or "bias", "const") is the constant. Separators ; , or tab.
     */
    public static Model fromCsv(String text, String name) {
        Model m = new Model(); m.name = name; ArrayList<String> feats = new ArrayList<String>(); ArrayList<double[]> rows = new ArrayList<double[]>(); double[] ic = null; String[] head = null;
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim(); if (line.length() == 0 || line.startsWith("#")) continue;
            String sep = line.indexOf(';') >= 0 ? ";" : line.indexOf('\t') >= 0 ? "\t" : ",";
            String[] c = line.split(sep, -1); for (int i = 0; i < c.length; i++) c[i] = c[i].trim().replace("\"", "");
            if (c.length < 2) throw new IllegalArgumentException("line without coefficient: " + line);
            String key = c[0].toLowerCase(Locale.US);
            if (rows.isEmpty() && ic == null && head == null && (key.equals("feature") || key.equals("term") || key.equals("variable") || key.equals("name"))) { head = c; continue; }
            double[] v = new double[c.length - 1];
            try { for (int i = 1; i < c.length; i++) v[i - 1] = Double.parseDouble(sep.equals(",") ? c[i] : c[i].replace(',', '.')); } catch (NumberFormatException e) { throw new IllegalArgumentException("not a number in: " + line); }
            if (key.equals("intercept") || key.equals("bias") || key.equals("const") || key.equals("constant") || key.equals("(intercept)") || key.equals("intercetta")) ic = v; else { feats.add(c[0]); rows.add(v); }
        }
        if (rows.isEmpty()) throw new IllegalArgumentException("no coefficients found");
        int k = rows.get(0).length; for (double[] r : rows) if (r.length != k) throw new IllegalArgumentException("lines with a different number of columns");
        if (ic != null && ic.length != k) throw new IllegalArgumentException("the intercept line needs " + k + " value(s)");
        m.features = feats.toArray(new String[0]); int p = m.features.length;
        if (k == 1) { m.coef = new double[p]; for (int i = 0; i < p; i++) m.coef[i] = rows.get(i)[0]; m.intercept = ic == null ? 0 : ic[0]; }
        else {
            m.classify = true; m.classes = new String[k]; for (int c = 0; c < k; c++) m.classes[c] = head != null && head.length == k + 1 ? head[c + 1] : "class " + (c + 1);
            m.cCoef = new double[k][p]; m.cIntercept = new double[k]; for (int c = 0; c < k; c++) { for (int i = 0; i < p; i++) m.cCoef[c][i] = rows.get(i)[c]; m.cIntercept[c] = ic == null ? 0 : ic[c]; }
        }
        m.imported = true; m.compile(); m.status = S_IMPORTED; return m;
    }

    /** Training table for external tools: one line per sample with every quantity of the formula language. */
    public static String datasetCsv(Model m) {
        StringBuilder b = new StringBuilder("name;label;value;white_ref;emission"); for (String s : Spectro.VARS) b.append(';').append(s.equals("a") ? "a_lab" : s.equals("b") ? "b_lab" : s); b.append('\n');
        double[] v = new double[Spectro.NV];
        for (Sample s : m.samples) {
            varsOf(s, v); b.append(s.name.replace(';', ',')).append(';').append(s.label.replace(';', ',')).append(';').append(Double.isNaN(s.value) ? "" : String.format(Locale.US, "%.6g", s.value)).append(';').append(s.white ? 1 : 0).append(';').append(s.emission ? 1 : 0);
            for (int i = 0; i < Spectro.NV; i++) b.append(';').append(String.format(Locale.US, "%.6g", v[i]));
            b.append('\n');
        }
        return b.toString();
    }
}
