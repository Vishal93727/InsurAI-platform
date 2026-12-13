package org.junit.jupiter.api;
import org.junit.jupiter.api.function.Executable;
import java.util.Objects;
/** Signature-compatible subset of JUnit 5's Assertions, for running the project's tests where Maven is unavailable. */
public final class Assertions {
    private Assertions() {}
    private static void fail0(String m) { throw new AssertionError(m); }
    public static void fail(String m) { fail0(m); }
    public static void assertTrue(boolean c) { if (!c) fail0("expected true"); }
    public static void assertTrue(boolean c, String m) { if (!c) fail0(m); }
    public static void assertFalse(boolean c) { if (c) fail0("expected false"); }
    public static void assertFalse(boolean c, String m) { if (c) fail0(m); }
    public static void assertNull(Object o) { if (o != null) fail0("expected null but was " + o); }
    public static void assertNotNull(Object o) { if (o == null) fail0("expected not null"); }
    public static void assertEquals(Object e, Object a) { if (!Objects.equals(e, a)) fail0("expected <" + e + "> but was <" + a + ">"); }
    public static void assertEquals(Object e, Object a, String m) { if (!Objects.equals(e, a)) fail0(m + " ==> expected <" + e + "> but was <" + a + ">"); }
    public static void assertEquals(long e, long a) { if (e != a) fail0("expected <" + e + "> but was <" + a + ">"); }
    public static void assertEquals(int e, int a) { if (e != a) fail0("expected <" + e + "> but was <" + a + ">"); }
    public static void assertEquals(int e, int a, String m) { if (e != a) fail0(m + " ==> expected <" + e + "> but was <" + a + ">"); }
    public static void assertEquals(long e, Long a) { assertEquals((Object) Long.valueOf(e), (Object) a); }
    public static void assertEquals(Long e, long a) { assertEquals((Object) e, (Object) Long.valueOf(a)); }
    public static void assertEquals(Long e, Long a) { assertEquals((Object) e, (Object) a); }
    public static void assertEquals(int e, Integer a) { assertEquals((Object) Integer.valueOf(e), (Object) a); }
    public static void assertEquals(Integer e, int a) { assertEquals((Object) e, (Object) Integer.valueOf(a)); }
    public static void assertEquals(Integer e, Integer a) { assertEquals((Object) e, (Object) a); }
    public static void assertEquals(long e, long a, String m) { if (e != a) fail0(m + " ==> expected <" + e + "> but was <" + a + ">"); }
    public static void assertEquals(double e, double a, double d) { if (Math.abs(e - a) > d) fail0("expected <" + e + "> but was <" + a + ">"); }
    public static void assertNotEquals(Object u, Object a) { if (Objects.equals(u, a)) fail0("expected not equal to <" + u + ">"); }
    public static void assertSame(Object e, Object a) { if (e != a) fail0("expected same instance"); }
    public static <T extends Throwable> T assertThrows(Class<T> type, Executable ex) {
        try { ex.execute(); } catch (Throwable t) {
            if (type.isInstance(t)) return type.cast(t);
            throw new AssertionError("expected " + type.getName() + " but got " + t, t);
        }
        throw new AssertionError("expected " + type.getName() + " but nothing was thrown");
    }
    public static <T extends Throwable> T assertThrows(Class<T> type, Executable ex, String message) {
        try { ex.execute(); } catch (Throwable t) {
            if (type.isInstance(t)) return type.cast(t);
            throw new AssertionError(message + " ==> expected " + type.getName() + " but got " + t, t);
        }
        throw new AssertionError(message + " ==> expected " + type.getName() + " but nothing was thrown");
    }
    public static void assertDoesNotThrow(Executable ex) { try { ex.execute(); } catch (Throwable t) { throw new AssertionError("unexpected " + t, t); } }
}
