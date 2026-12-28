package pl.qbanin.anyautodex;

/** Pure voice logic for PRIV-298: wake word, fallback Polish utterance parse,
 *  destructive-confirm flow, tiny JSON extract/escape and WAV encoding.
 *  No Android types, so it compiles and tests on a plain JVM. */
public final class DexVoice {
    private DexVoice() {}

    public static final String WAKE = "hej jarvis";
    public static final String WAKE_ALT = "hej dżarwis";

    public static final int UNKNOWN = 0, LAUNCH = 1, CLOSE = 2, CLOSE_ALL = 3,
            TYPE = 4, MOVE_LEFT = 5, MOVE_RIGHT = 6, RESIZE_SMALL = 7, RESIZE_BIG = 8,
            BACK = 9, CONFIRM = 10, CANCEL = 11;

    public static String normalize(String s) {
        if (s == null) return "";
        return s.trim().toLowerCase(java.util.Locale.ROOT).replaceAll("[.!?]+$", "")
                .replace(",", " ").replaceAll("\\s+", " ").trim();
    }

    public static boolean isWake(String partial) {
        String n = normalize(partial);
        return n.contains(WAKE) || n.contains(WAKE_ALT);
    }

    /** Local fallback when Hermes returns no action: "otwórz X", "zamknij X",
     *  "napisz X", "wszystko zamknij", "w lewo/w prawo", "mniejsze/większe",
     *  "wróć", "tak"/"nie". Returns {action, arg}. */
    public static int[] parseUtterance(String s) {
        String n = normalize(s);
        if (n.isEmpty()) return new int[]{UNKNOWN, 0, 0};
        if (n.equals("tak") || n.startsWith("tak ")) return new int[]{CONFIRM, 0, 0};
        if (n.equals("nie") || n.startsWith("nie ") || n.equals("anuluj")) return new int[]{CANCEL, 0, 0};
        if (n.contains("wszystko zamknij") || n.contains("zamknij wszystko")) return new int[]{CLOSE_ALL, 0, 0};
        if (n.startsWith("otwórz ") || n.startsWith("uruchom ")) return new int[]{LAUNCH, 0, n.indexOf(' ') + 1};
        if (n.startsWith("zamknij ")) return new int[]{CLOSE, 0, n.indexOf(' ') + 1};
        if (n.startsWith("napisz ")) return new int[]{TYPE, 0, n.indexOf(' ') + 1};
        if (n.contains("w lewo") || n.contains("przesuń w lewo")) return new int[]{MOVE_LEFT, 0, 0};
        if (n.contains("w prawo") || n.contains("przesuń w prawo")) return new int[]{MOVE_RIGHT, 0, 0};
        if (n.contains("mniejsze") || n.contains("zmały")) return new int[]{RESIZE_SMALL, 0, 0};
        if (n.contains("większe") || n.contains("powiększ")) return new int[]{RESIZE_BIG, 0, 0};
        if (n.equals("wróć") || n.equals("wstecz")) return new int[]{BACK, 0, 0};
        return new int[]{UNKNOWN, 0, 0};
    }

    public static String argOf(String s, int[] parsed) {
        if (parsed == null || parsed.length < 3 || parsed[2] <= 0 || s == null) return "";
        String n = normalize(s);
        return n.length() > parsed[2] ? n.substring(parsed[2]) : "";
    }

    public static boolean isDestructive(int action) {
        return action == CLOSE || action == CLOSE_ALL;
    }

    /** Extract a JSON string field, unescaping \" \\ \n. Null when absent. */
    public static String jsonString(String json, String key) {
        if (json == null || key == null) return null;
        String pat = "\"" + key + "\"";
        int i = json.indexOf(pat);
        if (i < 0) return null;
        int colon = json.indexOf(':', i + pat.length());
        if (colon < 0) return null;
        int q = json.indexOf('"', colon + 1);
        if (q < 0) return null;
        StringBuilder sb = new StringBuilder();
        for (int j = q + 1; j < json.length(); j++) {
            char c = json.charAt(j);
            if (c == '\\' && j + 1 < json.length()) {
                char e = json.charAt(++j);
                sb.append(e == 'n' ? '\n' : e == 't' ? '\t' : e);
            } else if (c == '"') {
                return sb.toString();
            } else {
                sb.append(c);
            }
        }
        return null;
    }

    public static String jsonEscape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }

    /** 44-byte WAV header for 16-bit mono PCM at {@code sampleRate}. */
    public static byte[] wavHeader(byte[] pcm, int sampleRate) {
        byte[] h = new byte[44];
        put(h, 0, "RIFF"); putInt(h, 4, 36 + pcm.length); put(h, 8, "WAVE");
        put(h, 12, "fmt "); putInt(h, 16, 16); putShort(h, 20, 1); putShort(h, 22, 1);
        putInt(h, 24, sampleRate); putInt(h, 28, sampleRate * 2); putShort(h, 32, 2);
        putShort(h, 34, 16); put(h, 36, "data"); putInt(h, 40, pcm.length);
        return h;
    }

    private static void put(byte[] b, int o, String s) {
        for (int i = 0; i < s.length(); i++) b[o + i] = (byte) s.charAt(i);
    }

    private static void putInt(byte[] b, int o, int v) {
        for (int i = 0; i < 4; i++) b[o + i] = (byte) (v >>> (8 * i));
    }

    private static void putShort(byte[] b, int o, int v) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >>> 8);
    }
}
