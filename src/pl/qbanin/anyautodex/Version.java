package pl.qbanin.anyautodex;

/**
 * Dotted version names, compared numerically (0.10 &gt; 0.9). Pure: no Android types, so it
 * compiles and tests on a plain JVM (see {@code tools/test.sh}).
 */
final class Version {
    private Version() {
    }

    static int compare(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? num(x[i]) : 0, q = i < y.length ? num(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }

    /** The leading number of a version segment ("10-beta" -&gt; 10, "x" -&gt; 0). */
    static int num(String s) {
        try {
            return Integer.parseInt(s.replaceAll("[^0-9].*$", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
