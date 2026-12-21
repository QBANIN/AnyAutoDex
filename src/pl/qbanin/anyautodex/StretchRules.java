package pl.qbanin.anyautodex;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The "stretch portrait apps" decisions {@link Stretch} makes. Pure: takes the SDK level as a
 * parameter instead of reading {@code Build.VERSION}, so it compiles and tests on a plain JVM
 * (see {@code tools/test.sh}).
 */
final class StretchRules {
    private StretchRules() {
    }

    /** True where the setting works app by app (Android 15). */
    static boolean byApp(int sdkInt) {
        return sdkInt == 35;
    }

    /** The setting can do something here (Android 15+). */
    static boolean available(int sdkInt) {
        return sdkInt >= 35;
    }

    /**
     * Apps AnyAuto stretched before that no longer need the override: {@code stretched} minus
     * {@code want}. The inputs are not modified.
     */
    static Set<String> pendingRemoval(Collection<String> stretched, Collection<String> want) {
        Set<String> remove = new LinkedHashSet<>(stretched);
        remove.removeAll(want);
        return remove;
    }
}
