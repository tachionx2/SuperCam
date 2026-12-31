import app.ultrazoom.sr.core.*;
import java.io.File;
public class Dbg {
    public static void main(String[] a) throws Exception {
        Session s = Session.load(new File(a[0]));
        int gw = s.w / 2, gh = s.h / 2;
        Align.Pyr rp = Align.pyramid(s.gray(0), gw, gh);
        System.out.println("levels " + rp.n);
        for (int k = 1; k < Math.min(s.n, 8); k++) {
            Align.Pyr cp = Align.pyramid(s.gray(k), gw, gh);
            Align.Flow f = Align.align(rp, cp, Integer.parseInt(a[1]), true);
            int c = (f.ny / 2) * f.nx + f.nx / 2;
            double sx = 0, sy = 0; for (int i = 0; i < f.dx.length; i++) { sx += f.dx[i]; sy += f.dy[i]; }
            System.out.printf("k=%d center %.3f %.3f  mean %.3f %.3f  corner %.3f %.3f conf %.2f%n", k, f.dx[c], f.dy[c], sx / f.dx.length, sy / f.dx.length, f.dx[0], f.dy[0], f.conf[c]);
        }
    }
}
