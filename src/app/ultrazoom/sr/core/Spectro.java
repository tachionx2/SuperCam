package app.ultrazoom.sr.core;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * Three-band (R, G, B) spectroscopy: dark / white referencing, transmittance or reflectance, absorbance, chromaticity,
 * CIELAB / HSV, a formula language over those quantities, a catalogue of published indices, false-colour maps,
 * area statistics and camera photoplethysmography (CHROM, POS).
 */
public final class Spectro {
    private Spectro() { }

    // ------------------------------------------------------------------ variables of the formula language
    public static final String[] VARS = {"R", "G", "B", "rn", "gn", "bn", "AR", "AG", "AB", "L", "a", "b", "H", "S", "V", "C", "Y"};
    public static final int NV = VARS.length;
    public static final int NEED_ALL = 7;
    private static final int V_R = 0, V_RN = 3, V_AR = 6, V_L = 9, V_H = 12, V_C = 15, V_Y = 16;
    private static final int NEED_A = 1, NEED_LAB = 2, NEED_HSV = 4;
    private static final String[] FUN = {"log", "ln", "sqrt", "abs", "exp", "atan", "atan2", "min", "max", "pow"};
    private static final int[] ARITY = {1, 1, 1, 1, 1, 1, 2, 2, 2, 2};
    private static final int O_K = 0, O_V = 1, O_ADD = 2, O_SUB = 3, O_MUL = 4, O_DIV = 5, O_POW = 6, O_NEG = 7, O_F = 8;

    /** Anything that turns the quantities of one pixel (see VARS) into a number: a formula or a calibrated model. */
    public interface Fn { double eval(double[] v, double[] st); int need(); }

    /** A compiled formula (reverse Polish). */
    public static final class Expr implements Fn {
        public int need() { return need; }
        final int[] op, arg; final double[] k; public final int need; public final String text;
        Expr(int[] op, int[] arg, double[] k, int need, String text) { this.op = op; this.arg = arg; this.k = k; this.need = need; this.text = text; }

        public double eval(double[] v, double[] st) {
            int sp = 0;
            for (int i = 0; i < op.length; i++) {
                switch (op[i]) {
                    case O_K: st[sp++] = k[arg[i]]; break;
                    case O_V: st[sp++] = v[arg[i]]; break;
                    case O_ADD: sp--; st[sp - 1] += st[sp]; break;
                    case O_SUB: sp--; st[sp - 1] -= st[sp]; break;
                    case O_MUL: sp--; st[sp - 1] *= st[sp]; break;
                    case O_DIV: sp--; st[sp - 1] /= st[sp]; break;
                    case O_POW: sp--; st[sp - 1] = Math.pow(st[sp - 1], st[sp]); break;
                    case O_NEG: st[sp - 1] = -st[sp - 1]; break;
                    default:
                        switch (arg[i]) {
                            case 0: st[sp - 1] = Math.log10(st[sp - 1]); break;
                            case 1: st[sp - 1] = Math.log(st[sp - 1]); break;
                            case 2: st[sp - 1] = Math.sqrt(st[sp - 1]); break;
                            case 3: st[sp - 1] = Math.abs(st[sp - 1]); break;
                            case 4: st[sp - 1] = Math.exp(st[sp - 1]); break;
                            case 5: st[sp - 1] = Math.toDegrees(Math.atan(st[sp - 1])); break;
                            case 6: sp--; st[sp - 1] = Math.toDegrees(Math.atan2(st[sp - 1], st[sp])); break;
                            case 7: sp--; st[sp - 1] = Math.min(st[sp - 1], st[sp]); break;
                            case 8: sp--; st[sp - 1] = Math.max(st[sp - 1], st[sp]); break;
                            default: sp--; st[sp - 1] = Math.pow(st[sp - 1], st[sp]);
                        }
                }
            }
            return st[0];
        }
    }

    private static final class Parser {
        final String s; int p; final ArrayList<int[]> code = new ArrayList<int[]>(); final ArrayList<Double> ks = new ArrayList<Double>(); int need, depth, maxDepth;
        Parser(String s) { this.s = s; }
        void emit(int o, int a, int d) { code.add(new int[]{o, a}); depth += d; if (depth > maxDepth) maxDepth = depth; }
        void ws() { while (p < s.length() && s.charAt(p) <= ' ') p++; }
        boolean eat(char c) { ws(); if (p < s.length() && s.charAt(p) == c) { p++; return true; } return false; }
        IllegalArgumentException err(String m) { return new IllegalArgumentException(m + " @" + (p + 1)); }
        void expr() { term(); for (;;) { if (eat('+')) { term(); emit(O_ADD, 0, -1); } else if (eat('-')) { term(); emit(O_SUB, 0, -1); } else return; } }
        void term() { unary(); for (;;) { if (eat('*')) { unary(); emit(O_MUL, 0, -1); } else if (eat('/')) { unary(); emit(O_DIV, 0, -1); } else return; } }
        void unary() { if (eat('-')) { unary(); emit(O_NEG, 0, 0); } else { eat('+'); power(); } }
        void power() { primary(); if (eat('^')) { unary(); emit(O_POW, 0, -1); } }
        void primary() {
            ws();
            if (p >= s.length()) throw err("unexpected end");
            char c = s.charAt(p);
            if (c == '(') { p++; expr(); if (!eat(')')) throw err("missing )"); return; }
            if ((c >= '0' && c <= '9') || c == '.') {
                int q = p; while (p < s.length() && ((s.charAt(p) >= '0' && s.charAt(p) <= '9') || s.charAt(p) == '.')) p++;
                if (p < s.length() && (s.charAt(p) == 'e' || s.charAt(p) == 'E')) { int r = p + 1; if (r < s.length() && (s.charAt(r) == '-' || s.charAt(r) == '+')) r++; if (r < s.length() && s.charAt(r) >= '0' && s.charAt(r) <= '9') { p = r; while (p < s.length() && s.charAt(p) >= '0' && s.charAt(p) <= '9') p++; } }
                double v; try { v = Double.parseDouble(s.substring(q, p)); } catch (NumberFormatException e) { throw err("bad number"); }
                ks.add(v); emit(O_K, ks.size() - 1, 1); return;
            }
            if (Character.isLetter(c)) {
                int q = p; while (p < s.length() && (Character.isLetterOrDigit(s.charAt(p)) || s.charAt(p) == '_')) p++;
                String id = s.substring(q, p);
                ws();
                if (p < s.length() && s.charAt(p) == '(') {
                    int f = -1; for (int i = 0; i < FUN.length; i++) if (FUN[i].equalsIgnoreCase(id)) f = i;
                    if (f < 0) throw err("unknown function " + id);
                    p++; int n = 0;
                    do { expr(); n++; } while (eat(',') || eat(';'));
                    if (!eat(')')) throw err("missing )");
                    if (n != ARITY[f]) throw err(id + ": " + ARITY[f] + " argument(s)");
                    emit(O_F, f, 1 - n); return;
                }
                for (int i = 0; i < NV; i++) if (VARS[i].equals(id)) {
                    if (i >= V_AR && i < V_L) need |= NEED_A; else if ((i >= V_L && i < V_H) || i == V_C) need |= NEED_LAB; else if (i >= V_H && i < V_C) need |= NEED_HSV;
                    emit(O_V, i, 1); return;
                }
                throw err("unknown name " + id);
            }
            throw err("unexpected '" + c + "'");
        }
    }

    public static Expr compile(String text) {
        String s = text.replace('\u2212', '-').replace('\u00D7', '*').replace('\u00B7', '*').replace('\u00F7', '/').replace("**", "^").trim();
        if (s.length() == 0) throw new IllegalArgumentException("empty formula");
        Parser ps = new Parser(s); ps.expr(); ps.ws();
        if (ps.p < s.length()) throw ps.err("unexpected '" + s.charAt(ps.p) + "'");
        if (ps.maxDepth > 30) throw new IllegalArgumentException("formula too deep");
        int n = ps.code.size(); int[] op = new int[n], arg = new int[n]; for (int i = 0; i < n; i++) { op[i] = ps.code.get(i)[0]; arg[i] = ps.code.get(i)[1]; }
        double[] k = new double[ps.ks.size()]; for (int i = 0; i < k.length; i++) k[i] = ps.ks.get(i);
        return new Expr(op, arg, k, ps.need, text);
    }

    // ------------------------------------------------------------------ calibration and per-pixel quantities
    /** References in linear light (0..1): mean of a dark frame / shaded area, mean of a white (or blank) reference. */
    public static final class Cal {
        public float[] dark, white; public boolean norm;
        public Cal copy() { Cal c = new Cal(); c.dark = dark == null ? null : dark.clone(); c.white = white == null ? null : white.clone(); c.norm = norm; return c; }
    }

    private static final float[] LIN = new float[4097];
    static { for (int i = 0; i <= 4096; i++) { double s = i / 4096.0; LIN[i] = (float) (s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4)); } }

    /** sRGB-encoded value (0..1) to linear light. */
    public static float lin(float s) { return LIN[s <= 0 ? 0 : s >= 1 ? 4096 : (int) (s * 4096f + 0.5f)]; }

    private static double fl(double t) { return t > 0.008856 ? Math.cbrt(t) : 7.787 * t + 16.0 / 116.0; }

    /**
     * Fill v[] (see VARS) from one linear-light pixel. Signal = (S - dark) / (white - dark) when a white reference is set and
     * `emission` is false (reflectance / transmittance); otherwise S - dark (relative intensity, e.g. fluorescence).
     */
    public static void vars(float lr, float lg, float lb, Cal c, boolean emission, int need, double[] v) {
        double r = lr, g = lg, b = lb;
        if (c != null && c.dark != null) { r -= c.dark[0]; g -= c.dark[1]; b -= c.dark[2]; }
        if (c != null && c.white != null && !emission) {
            double wr = c.white[0], wg = c.white[1], wb = c.white[2];
            if (c.dark != null) { wr -= c.dark[0]; wg -= c.dark[1]; wb -= c.dark[2]; }
            r /= Math.max(1e-5, wr); g /= Math.max(1e-5, wg); b /= Math.max(1e-5, wb);
        }
        if (r < 0) r = 0; if (g < 0) g = 0; if (b < 0) b = 0;
        double sum = r + g + b, rn, gn, bn;
        if (sum > 1e-9) { rn = r / sum; gn = g / sum; bn = b / sum; } else { rn = gn = bn = 1.0 / 3; }
        v[V_RN] = rn; v[V_RN + 1] = gn; v[V_RN + 2] = bn;
        // Normalised channels: from here on the signal is 3 x the shares (a neutral grey or white gives 1, 1, 1 whatever its brightness), so that
        // absorbances, CIELAB, HSV and Y too no longer depend on how much light there is or on the gain of the sensor.
        if (c != null && c.norm) { r = 3 * rn; g = 3 * gn; b = 3 * bn; }
        v[V_Y] = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        if ((need & NEED_A) != 0) { v[V_AR] = -Math.log10(Math.max(1e-4, r)); v[V_AR + 1] = -Math.log10(Math.max(1e-4, g)); v[V_AR + 2] = -Math.log10(Math.max(1e-4, b)); }
        if ((need & NEED_LAB) != 0) {
            double X = (0.4124564 * r + 0.3575761 * g + 0.1804375 * b) / 0.95047, Yy = 0.2126729 * r + 0.7151522 * g + 0.0721750 * b, Z = (0.0193339 * r + 0.1191920 * g + 0.9503041 * b) / 1.08883;
            double fx = fl(X), fy = fl(Yy), fz = fl(Z);
            v[V_L] = 116 * fy - 16; v[V_L + 1] = 500 * (fx - fy); v[V_L + 2] = 200 * (fy - fz); v[V_C] = Math.hypot(v[V_L + 1], v[V_L + 2]);
        }
        if ((need & NEED_HSV) != 0) {
            double mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b)), d = mx - mn, h = 0;
            if (d > 1e-9) { if (mx == r) h = ((g - b) / d) % 6; else if (mx == g) h = (b - r) / d + 2; else h = (r - g) / d + 4; h *= 60; if (h < 0) h += 360; }
            v[V_H] = h; v[V_H + 1] = mx > 1e-9 ? d / mx : 0; v[V_H + 2] = mx;
        }
        if (c != null && c.norm) { v[V_R] = rn; v[V_R + 1] = gn; v[V_R + 2] = bn; } else { v[V_R] = r; v[V_R + 1] = g; v[V_R + 2] = b; }   // with NORM: R, G, B are the shares themselves (they add up to 1)
    }

    // ------------------------------------------------------------------ catalogue
    public static final class Preset {
        public final int group; public final String nameEn, nameIt, formula, en, it; public final double lo, hi; public final boolean emission;
        Preset(int group, String nameEn, String nameIt, String formula, double lo, double hi, boolean emission, String en, String it) { this.group = group; this.nameEn = nameEn; this.nameIt = nameIt; this.formula = formula; this.lo = lo; this.hi = hi; this.emission = emission; this.en = en; this.it = it; }
    }

    public static final String[] GROUPS_EN = {"BASIC", "VEGETATION", "PIGMENTS", "SKIN", "FOOD", "UV FLUOR.", "FORMULA"};
    public static final String[] GROUPS_IT = {"BASE", "VEGETAZIONE", "PIGMENTI", "PELLE", "CIBO", "FLUOR. UV", "FORMULA"};
    public static final int G_CUSTOM = 6;
    private static final double N = Double.NaN;
    public static final Preset[] PRESETS = {
            new Preset(0, "R", "R", "R", N, N, false, "Red band signal", "Segnale della banda rossa"),
            new Preset(0, "G", "G", "G", N, N, false, "Green band signal", "Segnale della banda verde"),
            new Preset(0, "B", "B", "B", N, N, false, "Blue band signal", "Segnale della banda blu"),
            new Preset(0, "r = R/\u03A3", "r = R/\u03A3", "rn", 0, 1, false, "Red chromaticity: share of red, independent of intensity", "Cromaticit\u00E0 rossa: quota di rosso, indipendente dall'intensit\u00E0"),
            new Preset(0, "g = G/\u03A3", "g = G/\u03A3", "gn", 0, 1, false, "Green chromaticity", "Cromaticit\u00E0 verde"),
            new Preset(0, "b = B/\u03A3", "b = B/\u03A3", "bn", 0, 1, false, "Blue chromaticity", "Cromaticit\u00E0 blu"),
            new Preset(0, "A(R)", "A(R)", "AR", 0, 2, false, "Absorbance in the red band, -log10(signal/white)", "Assorbanza nella banda rossa, -log10(segnale/bianco)"),
            new Preset(0, "A(G)", "A(G)", "AG", 0, 2, false, "Absorbance in the green band", "Assorbanza nella banda verde"),
            new Preset(0, "A(B)", "A(B)", "AB", 0, 2, false, "Absorbance in the blue band", "Assorbanza nella banda blu"),
            new Preset(0, "Y", "Y", "Y", N, N, false, "Luminance (photometric weight of the three bands)", "Luminanza (peso fotometrico delle tre bande)"),
            new Preset(0, "H\u00B0", "H\u00B0", "H", 0, 360, false, "Hue angle, degrees", "Tinta, in gradi"),
            new Preset(0, "S", "S", "S", 0, 1, false, "Saturation", "Saturazione"),
            new Preset(0, "L*", "L*", "L", 0, 100, false, "CIELAB lightness (absolute only with a white reference)", "Chiarezza CIELAB (assoluta solo con il bianco di riferimento)"),
            new Preset(0, "a*", "a*", "a", -60, 60, false, "CIELAB green(-) / red(+)", "CIELAB verde(-) / rosso(+)"),
            new Preset(0, "b*", "b*", "b", -60, 60, false, "CIELAB blue(-) / yellow(+)", "CIELAB blu(-) / giallo(+)"),
            new Preset(0, "C*", "C*", "C", 0, 100, false, "CIELAB chroma", "Croma CIELAB"),
            new Preset(1, "NGRDI", "NGRDI", "(G-R)/(G+R)", -0.5, 0.5, false, "Normalised green-red difference: green biomass, vigour", "Differenza normalizzata verde-rosso: biomassa verde, vigore"),
            new Preset(1, "VARI", "VARI", "(G-R)/(G+R-B)", -1, 1, false, "Visible atmospherically resistant index (Gitelson 2002): vegetation fraction", "Indice visibile resistente all'atmosfera (Gitelson 2002): frazione di vegetazione"),
            new Preset(1, "GLI", "GLI", "(2*G-R-B)/(2*G+R+B)", -0.5, 0.5, false, "Green leaf index (Louhaichi 2001)", "Indice foglia verde (Louhaichi 2001)"),
            new Preset(1, "ExG", "ExG", "2*gn-rn-bn", -0.5, 1, false, "Excess green (Woebbecke 1995): separates plant from soil", "Eccesso di verde (Woebbecke 1995): separa pianta e suolo"),
            new Preset(1, "ExR", "ExR", "1.4*rn-gn", -0.5, 1, false, "Excess red: soil, senescence, ripening", "Eccesso di rosso: suolo, senescenza, maturazione"),
            new Preset(1, "ExGR", "ExGR", "3*gn-2.4*rn-bn", -1, 1.5, false, "Excess green minus excess red", "Eccesso di verde meno eccesso di rosso"),
            new Preset(1, "RGBVI", "RGBVI", "(G^2-B*R)/(G^2+B*R)", -1, 1, false, "RGB vegetation index (Bendig 2015): biomass", "Indice di vegetazione RGB (Bendig 2015): biomassa"),
            new Preset(1, "MGRVI", "MGRVI", "(G^2-R^2)/(G^2+R^2)", -1, 1, false, "Modified green-red index (Bendig 2015)", "Indice verde-rosso modificato (Bendig 2015)"),
            new Preset(1, "VEG", "VEG", "G/(R^0.667*B^0.333)", 0, 3, false, "Vegetative index (Hague 2006)", "Indice vegetativo (Hague 2006)"),
            new Preset(1, "TGI", "TGI", "G-0.39*R-0.61*B", -0.2, 0.3, false, "Triangular greenness index (Hunt 2013): chlorophyll", "Indice triangolare di verde (Hunt 2013): clorofilla"),
            new Preset(1, "IKAW", "IKAW", "(R-B)/(R+B)", -1, 1, false, "Kawashima index: leaf chlorophyll (inverse)", "Indice di Kawashima: clorofilla fogliare (inverso)"),
            new Preset(1, "NGBDI", "NGBDI", "(G-B)/(G+B)", -1, 1, false, "Normalised green-blue difference", "Differenza normalizzata verde-blu"),
            new Preset(2, "Chlorophyll \u2248 A(R)\u2212A(G)", "Clorofilla \u2248 A(R)\u2212A(G)", "AR-AG", -0.5, 1, false, "Chlorophyll absorbs red and lets green through: rises with chlorophyll (leaves, green oils). Indicative", "La clorofilla assorbe il rosso e lascia il verde: cresce con la clorofilla (foglie, oli verdi). Indicativo"),
            new Preset(2, "Carotenoids \u2248 A(B)\u2212A(G)", "Carotenoidi \u2248 A(B)\u2212A(G)", "AB-AG", -0.5, 1.5, false, "Carotenoids and other yellow pigments absorb blue. Indicative", "Carotenoidi e altri pigmenti gialli assorbono il blu. Indicativo"),
            new Preset(2, "Anthocyanins \u2248 A(G)\u2212A(R)", "Antociani \u2248 A(G)\u2212A(R)", "AG-AR", -0.5, 1.5, false, "Anthocyanins (red-purple) and haemoglobin absorb green. Indicative", "Antociani (rosso-viola) ed emoglobina assorbono il verde. Indicativo"),
            new Preset(2, "Yellow-brown A(B)\u2212A(R)", "Giallo-bruno A(B)\u2212A(R)", "AB-AR", -0.5, 2, false, "Yellow-brown colour: browning, caramel, ageing", "Colore giallo-bruno: imbrunimento, caramello, invecchiamento"),
            new Preset(2, "Mean absorbance", "Assorbanza media", "(AR+AG+AB)/3", 0, 2, false, "Overall darkness / concentration", "Scurezza complessiva / concentrazione"),
            new Preset(3, "Erythema log(R/G)", "Eritema log(R/G)", "AG-AR", -0.1, 0.6, false, "Erythema index (Diffey / Dawson): haemoglobin absorbs green, not red", "Indice di eritema (Diffey / Dawson): l'emoglobina assorbe il verde, non il rosso"),
            new Preset(3, "R/G", "R/G", "R/G", 0.8, 2.5, false, "Red/green ratio: redness, little affected by melanin", "Rapporto rosso/verde: arrossamento, poco sensibile alla melanina"),
            new Preset(3, "a* (redness)", "a* (rossore)", "a", 0, 30, false, "CIELAB a*: standard measure of skin redness", "CIELAB a*: misura standard del rossore cutaneo"),
            new Preset(3, "Melanin \u2248 100\u00B7A(R)", "Melanina \u2248 100\u00B7A(R)", "100*AR", 0, 100, false, "Red-band absorbance: pigmentation (a true melanin index also needs near infrared)", "Assorbanza nel rosso: pigmentazione (il vero indice di melanina usa anche il vicino infrarosso)"),
            new Preset(3, "ITA\u00B0", "ITA\u00B0", "atan2(L-50,b)", -30, 70, false, "Individual typology angle: skin tone class (needs a white reference)", "Angolo tipologico individuale: classe di fototipo (serve il bianco di riferimento)"),
            new Preset(3, "b* (yellow)", "b* (giallo)", "b", 0, 40, false, "Yellowness: bilirubin, carotene, tanning", "Giallo: bilirubina, carotene, abbronzatura"),
            new Preset(4, "Hue H\u00B0", "Tinta H\u00B0", "H", 0, 180, false, "Hue: ripening of fruit and vegetables (green 120 -> yellow 60 -> red 0)", "Tinta: maturazione di frutta e verdura (verde 120 -> giallo 60 -> rosso 0)"),
            new Preset(4, "a*/b*", "a*/b*", "a/b", -1, 2, false, "Ripeness ratio used for tomato, citrus, meat", "Rapporto di maturazione usato per pomodoro, agrumi, carne"),
            new Preset(4, "Browning BI", "Imbrunimento BI", "100*((a+1.75*L)/(5.645*L+a-3.012*b)-0.31)/0.172", 0, 150, false, "Browning index (Maskan 2001): cut fruit, frying, drying", "Indice di imbrunimento (Maskan 2001): frutta tagliata, frittura, essiccazione"),
            new Preset(4, "Yellowness YI", "Giallo YI", "142.86*b/L", 0, 150, false, "Yellowness index: oils, flour, dairy", "Indice di giallo: oli, farine, latticini"),
            new Preset(4, "Wine hue \u2248 A(B)/A(G)", "Vino: tonalit\u00E0 \u2248 A(B)/A(G)", "AB/AG", 0.3, 2, false, "Approximates A420/A520: rises as red wine ages or oxidises (transmitted light; white = empty glass or water)", "Approssima A420/A520: cresce con l'evoluzione o l'ossidazione del vino rosso (luce trasmessa; bianco = bicchiere vuoto o acqua)"),
            new Preset(4, "Wine intensity \u2248 \u03A3A", "Vino: intensit\u00E0 \u2248 \u03A3A", "AR+AG+AB", 0, 5, false, "Approximates colour intensity A420+A520+A620", "Approssima l'intensit\u00E0 colorante A420+A520+A620"),
            new Preset(4, "Honey / syrup colour \u2248 A(G)", "Miele / sciroppi: colore \u2248 A(G)", "AG", 0, 2, false, "Green-band absorbance in transmission: a darkness scale in the spirit of Pfund", "Assorbanza nel verde in trasmissione: scala di scurezza nello spirito della Pfund"),
            new Preset(4, "Oil: green over yellow", "Olio: verde su giallo", "(AR-AG)/(AB-AG)", -0.5, 1.5, false, "Chlorophyll over carotenoid absorbance in transmission: higher in green, fresh olive oils", "Assorbanza da clorofilla su quella da carotenoidi in trasmissione: pi\u00F9 alta negli oli d'oliva verdi e freschi"),
            new Preset(5, "Red share", "Quota rossa", "rn", 0, 1, true, "Red emission share: chlorophyll (~680 nm), porphyrins", "Quota di emissione rossa: clorofilla (~680 nm), porfirine"),
            new Preset(5, "Green share", "Quota verde", "gn", 0, 1, true, "Green-yellow emission share: flavins, urine, some dyes", "Quota di emissione verde-gialla: flavine, urina, alcuni coloranti"),
            new Preset(5, "Blue share", "Quota blu", "bn", 0, 1, true, "Blue emission share: oxidation products and refined oils, optical brighteners, collagen", "Quota di emissione blu: prodotti di ossidazione e oli raffinati, sbiancanti ottici, collagene"),
            new Preset(5, "R/B", "R/B", "R/B", 0, 3, true, "Red over blue emission: high in extra-virgin olive oil (chlorophyll), low in refined or oxidised oils", "Emissione rossa su blu: alta nell'extravergine (clorofilla), bassa negli oli raffinati o ossidati"),
            new Preset(5, "R/G", "R/G", "R/G", 0, 3, true, "Orange-red over green: porphyrins in sebum and dental plaque", "Arancio-rosso su verde: porfirine nel sebo e nella placca dentale"),
            new Preset(5, "G/B", "G/B", "G/B", 0, 3, true, "Green over blue: yellow-green emitters against a blue-white background", "Verde su blu: emettitori giallo-verdi su fondo bianco-blu"),
            new Preset(5, "Intensity", "Intensit\u00E0", "Y", N, N, true, "Total fluorescence intensity (keep the exposure fixed to compare)", "Intensit\u00E0 totale di fluorescenza (esposizione fissa per confrontare)"),
            new Preset(5, "Emission hue H\u00B0", "Tinta di emissione H\u00B0", "H", 0, 360, true, "Colour of the emitted light", "Colore della luce emessa"),
    };

    public static Preset[] group(int g) { ArrayList<Preset> l = new ArrayList<Preset>(); for (Preset q : PRESETS) if (q.group == g) l.add(q); return l.toArray(new Preset[0]); }

    // ------------------------------------------------------------------ maps and statistics
    /** Index value for every pixel of sRGB-encoded planes (0..1). */
    public static void map(final float[][] rgb, int n, final Cal c, final boolean emission, final Fn e, final float[] out) {
        final int need = e.need();
        final int CH = 4096;
        Par.range(0, (n + CH - 1) / CH, new Par.Body() {
            public void run(int blk) {
                double[] v = new double[NV], st = new double[64]; int end = Math.min(out.length, (blk + 1) * CH);
                for (int i = blk * CH; i < end; i++) { vars(lin(rgb[0][i]), lin(rgb[1][i]), lin(rgb[2][i]), c, emission, need, v); out[i] = (float) e.eval(v, st); }
            }
        });
    }

    /** Robust display range (2nd..98th percentile of the finite values). */
    public static float[] range(float[] val, int n) {
        int step = Math.max(1, n / 20000), m = 0; float[] s = new float[n / step + 1];
        for (int i = 0; i < n; i += step) { float x = val[i]; if (!Float.isNaN(x) && !Float.isInfinite(x)) s[m++] = x; }
        if (m < 8) return new float[]{0, 1};
        Arrays.sort(s, 0, m); float lo = s[(int) (m * 0.02f)], hi = s[Math.min(m - 1, (int) (m * 0.98f))];
        if (hi - lo < 1e-6f) { hi = lo + 1e-6f + Math.abs(lo) * 1e-3f; }
        return new float[]{lo, hi};
    }

    private static final int[] RAMP = {0x000033, 0x0033CC, 0x00AACC, 0x00CC55, 0xDDDD00, 0xFF7700, 0xCC0000, 0xFFDDDD};
    private static final int[] LUT = new int[256];
    static { for (int i = 0; i < 256; i++) { float t = i / 255f * (RAMP.length - 1); int k = Math.min(RAMP.length - 2, (int) t); float f = t - k; int a = RAMP[k], b = RAMP[k + 1];
        int r = Math.round(((a >> 16) & 255) * (1 - f) + ((b >> 16) & 255) * f), g = Math.round(((a >> 8) & 255) * (1 - f) + ((b >> 8) & 255) * f), bl = Math.round((a & 255) * (1 - f) + (b & 255) * f);
        LUT[i] = 0xFF000000 | r << 16 | g << 8 | bl; } }

    /** False colour of a normalised value (0..1): dark blue, cyan, green, yellow, orange, red, pale. */
    public static int color(float t) { return Float.isNaN(t) ? 0xFF404040 : LUT[t <= 0 ? 0 : t >= 1 ? 255 : (int) (t * 255f)]; }

    public static void colorize(float[] val, int n, float lo, float hi, int[] argb) { float k = 1f / (hi - lo); for (int i = 0; i < n; i++) argb[i] = color((val[i] - lo) * k); }

    /** Index value of every 8-bit ARGB pixel (live preview). */
    public static void valuesArgb(int[] px, int n, Cal c, boolean emission, Fn e, float[] out, double[] v, double[] st) {
        final int need = e.need();
        for (int i = 0; i < n; i++) {
            int a = px[i];
            vars(LIN[((a >> 16) & 255) * 4096 / 255], LIN[((a >> 8) & 255) * 4096 / 255], LIN[(a & 255) * 4096 / 255], c, emission, need, v);
            out[i] = (float) e.eval(v, st);
        }
    }

    /** Result of an area measurement. */
    public static final class Stat {
        public int n; public double value, mean, sd; public final double[] raw = new double[3]; public final double[] v = new double[NV];
        /** Referenced signal of the area mean (R, G, B before any normalisation): what a calibration sample stores. */
        public final double[] sig = new double[3];
    }

    /**
     * Measure an area: `value` is the index of the mean signal (the right figure for calibration), `mean` and `sd` describe the
     * pixel-by-pixel index, `raw` is the mean linear signal before any reference (used to set dark / white), `v` all quantities of the mean.
     */
    public static Stat measure(float[][] rgb, int n, Cal c, boolean emission, Fn e) {
        final int need = e.need();
        Stat s = new Stat(); double[] v = new double[NV], st = new double[64]; double a = 0, a2 = 0, r = 0, g = 0, b = 0; int m = 0;
        for (int i = 0; i < n; i++) {
            float lr = lin(rgb[0][i]), lg = lin(rgb[1][i]), lb = lin(rgb[2][i]); r += lr; g += lg; b += lb;
            vars(lr, lg, lb, c, emission, need, v); double x = e.eval(v, st);
            if (!Double.isNaN(x) && !Double.isInfinite(x)) { a += x; a2 += x * x; m++; }
        }
        s.n = n; if (n == 0) return s;
        s.raw[0] = r / n; s.raw[1] = g / n; s.raw[2] = b / n;
        vars((float) s.raw[0], (float) s.raw[1], (float) s.raw[2], c, emission, NEED_A | NEED_LAB | NEED_HSV, s.v);
        double[] vv = s.v.clone(); s.value = e.eval(vv, st);
        Cal plain = c == null ? null : c.copy(); if (plain != null) plain.norm = false;
        double[] t = new double[NV]; vars((float) s.raw[0], (float) s.raw[1], (float) s.raw[2], plain, emission, 0, t); s.sig[0] = t[0]; s.sig[1] = t[1]; s.sig[2] = t[2];
        if (m > 0) { s.mean = a / m; s.sd = Math.sqrt(Math.max(0, a2 / m - s.mean * s.mean)); } else { s.mean = Double.NaN; s.sd = Double.NaN; }
        return s;
    }

    // ------------------------------------------------------------------ camera photoplethysmography
    /**
     * Pulse rate from the mean R, G, B of a skin area over time. Returns {bpm CHROM, quality, bpm POS, quality, bpm green only, quality};
     * quality = share of the 0.7-4 Hz power lying within 0.1 Hz of the peak. CHROM: de Haan & Jeanne 2013; POS: Wang et al. 2017
     * (here with one projection over the whole clip instead of a sliding window).
     */
    public static double[] pulse(double[] r, double[] g, double[] b, double fps) {
        int n = r.length; double[] out = new double[6];
        if (n < 60 || fps < 5) return out;
        int win = Math.max(8, (int) Math.round(fps * 1.6)) | 1;
        double[] rn = norm(r, win), gn = norm(g, win), bn = norm(b, win);
        double fLo = 0.7, fHi = Math.min(4.0, fps * 0.45), df = 1.0 / 240; int nf = (int) ((fHi - fLo) / df) + 1;
        double[][] spec = new double[6][nf];   // re/im of rn, gn, bn
        for (int k = 0; k < nf; k++) {
            double w = 2 * Math.PI * (fLo + k * df) / fps, cr = 0, sr = 0, cg = 0, sg = 0, cb = 0, sb = 0;
            for (int i = 0; i < n; i++) { double hw = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (n - 1)), c = Math.cos(w * i) * hw, s = Math.sin(w * i) * hw; cr += rn[i] * c; sr += rn[i] * s; cg += gn[i] * c; sg += gn[i] * s; cb += bn[i] * c; sb += bn[i] * s; }
            spec[0][k] = cr; spec[1][k] = sr; spec[2][k] = cg; spec[3][k] = sg; spec[4][k] = cb; spec[5][k] = sb;
        }
        double[][] comb = {{3, -2, 0}, {1.5, 1, -1.5}, {0, 1, -1}, {-2, 1, 1}, {0, 1, 0}};
        double[][] pw = new double[5][nf]; double[] tot = new double[5]; double[][] re = new double[5][nf], im = new double[5][nf];
        for (int j = 0; j < 5; j++) for (int k = 0; k < nf; k++) {
            re[j][k] = comb[j][0] * spec[0][k] + comb[j][1] * spec[2][k] + comb[j][2] * spec[4][k]; im[j][k] = comb[j][0] * spec[1][k] + comb[j][1] * spec[3][k] + comb[j][2] * spec[5][k];
            pw[j][k] = re[j][k] * re[j][k] + im[j][k] * im[j][k]; tot[j] += pw[j][k];
        }
        double aC = Math.sqrt(tot[0] / Math.max(1e-30, tot[1])), aP = Math.sqrt(tot[2] / Math.max(1e-30, tot[3]));
        double[] pc = new double[nf], pp = new double[nf];
        for (int k = 0; k < nf; k++) {
            double x = re[0][k] - aC * re[1][k], y = im[0][k] - aC * im[1][k]; pc[k] = x * x + y * y;
            x = re[2][k] + aP * re[3][k]; y = im[2][k] + aP * im[3][k]; pp[k] = x * x + y * y;
        }
        peak(pc, fLo, df, out, 0); peak(pp, fLo, df, out, 2); peak(pw[4], fLo, df, out, 4);
        return out;
    }

    private static double[] norm(double[] a, int win) {
        int n = a.length, h = win / 2; double[] o = new double[n], cs = new double[n + 1];
        for (int i = 0; i < n; i++) cs[i + 1] = cs[i] + a[i];
        for (int i = 0; i < n; i++) { int lo = Math.max(0, i - h), hi = Math.min(n, i + h + 1); double m = (cs[hi] - cs[lo]) / (hi - lo); o[i] = m > 1e-9 ? a[i] / m - 1 : 0; }
        return o;
    }

    private static void peak(double[] p, double fLo, double df, double[] out, int o) {
        int best = 0; double tot = 0; for (int k = 0; k < p.length; k++) { tot += p[k]; if (p[k] > p[best]) best = k; }
        int w = (int) Math.round(0.1 / df); double in = 0; for (int k = Math.max(0, best - w); k <= Math.min(p.length - 1, best + w); k++) in += p[k];
        out[o] = (fLo + best * df) * 60; out[o + 1] = tot > 0 ? in / tot : 0;
    }
}
