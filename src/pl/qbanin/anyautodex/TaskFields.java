package pl.qbanin.anyautodex;

/**
 * Reflection reads of hidden {@code TaskInfo} fields ({@code taskId}, {@code displayId},
 * {@code bounds}), no Android types, so they compile and test on a plain JVM
 * (see {@code tools/test.sh}).
 *
 * <p>The fields are declared on {@code android.app.TaskInfo}, but the binder proxy
 * returns {@code ActivityManager.RunningTaskInfo}, which extends it. A plain
 * {@code getDeclaredField} on the returned class therefore throws
 * {@code NoSuchFieldException} (PRIV-296: {@code dexWindowBounds()} always threw,
 * so snap and clamp never reached their resize/move code). Every read here walks
 * the superclass chain instead.
 */
public final class TaskFields {
    private TaskFields() {}

    /** The field's value, or {@code null} when the object or field is absent. */
    public static Object value(Object o, String name) {
        if (o == null) return null;
        for (Class<?> cls = o.getClass(); cls != null; cls = cls.getSuperclass()) {
            try {
                java.lang.reflect.Field f = cls.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(o);
            } catch (NoSuchFieldException e) {
                // declared higher up
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    /** The field as an {@code int}, or {@code def} when absent or not an int. */
    public static int intValue(Object o, String name, int def) {
        Object v = value(o, name);
        return v instanceof Integer ? (Integer) v : def;
    }

    /** True when some class in the chain declares {@code name}. */
    public static boolean hasField(Object o, String name) {
        if (o == null) return false;
        for (Class<?> cls = o.getClass(); cls != null; cls = cls.getSuperclass()) {
            try {
                cls.getDeclaredField(name);
                return true;
            } catch (NoSuchFieldException e) {
                // declared higher up
            }
        }
        return false;
    }

    /** First task in {@code tasks} whose {@code displayId} is {@code displayId}, or null. */
    public static Object firstOnDisplay(java.util.List<?> tasks, int displayId) {
        if (tasks == null) return null;
        for (Object task : tasks) {
            if (task != null && intValue(task, "displayId", -1) == displayId) return task;
        }
        return null;
    }
}
