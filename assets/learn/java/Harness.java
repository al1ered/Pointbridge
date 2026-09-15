import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;

/**
 * The hidden side of a Learn exercise: named checks with readable failures. An exercise's Check.java calls
 * {@link #check} once per check, in the order its exercise.md lists them, and {@link #finish} at the end. Each result goes
 * to the file named by the {@code learn.results} system property as one line: {@code start<TAB>name},
 * {@code pass<TAB>name}, {@code fail<TAB>name<TAB>message} or {@code error<TAB>name<TAB>message} (the student's code
 * threw). Messages have newlines escaped as \n. Checks judge behaviour, never how the code is written.
 */
public final class Harness {
    public interface Body { void run() throws Throwable; }

    /** A failed expectation: its message is shown to the student as is. */
    public static final class Failure extends RuntimeException {
        Failure(String message) { super(message, null, false, false); }
    }

    private static final PrintStream REAL_OUT = System.out;
    private static final InputStream REAL_IN = System.in;
    private static final int CAPTURE_LIMIT = 1_000_000;
    private static PrintStream results;

    private Harness() {}

    private static synchronized void emit(String kind, String name, String message) {
        if (results == null) {
            String file = System.getProperty("learn.results");
            try {
                results = file == null ? new PrintStream(OutputStream.nullOutputStream()) : new PrintStream(new FileOutputStream(file, true), true, StandardCharsets.UTF_8);
            } catch (IOException e) {
                results = new PrintStream(OutputStream.nullOutputStream());
            }
        }
        StringBuilder line = new StringBuilder(kind).append('\t').append(clean(name));
        if (message != null) line.append('\t').append(clean(message));
        results.println(line);
        results.flush();
    }

    private static String clean(String s) {
        return s.replace("\\", "\\\\").replace("\t", "    ").replace("\r", "").replace("\n", "\\n");
    }

    /** Runs one named check. An {@code expect…} that doesn't hold fails it; anything the student's code throws is reported as an error. */
    public static void check(String name, Body body) {
        emit("start", name, null);
        try {
            body.run();
            emit("pass", name, null);
        } catch (Failure f) {
            emit("fail", name, f.getMessage());
        } catch (Throwable t) {
            emit("error", name, describe(t));
        } finally {
            System.setOut(REAL_OUT);
            System.setIn(REAL_IN);
        }
    }

    /** Ends the program once every check ran, even if the student's code left threads running. */
    public static void finish() {
        REAL_OUT.flush();
        System.exit(0);
    }

    public static void fail(String message) { throw new Failure(message); }

    public static void expectTrue(String message, boolean condition) {
        if (!condition) throw new Failure(message);
    }

    /** {@code what} names the value, e.g. {@code "clamp(15, 0, 10)"}: the message reads "clamp(15, 0, 10) should be 10, but it was 15". */
    public static void expect(String what, Object expected, Object actual) {
        if (!same(expected, actual)) throw new Failure(what + " should be " + show(expected) + ", but it was " + show(actual));
    }

    public static void expectNear(String what, double expected, double actual, double tolerance) {
        if (Double.isNaN(actual) || Math.abs(expected - actual) > tolerance)
            throw new Failure(what + " should be " + expected + " (give or take " + tolerance + "), but it was " + actual);
    }

    /** Text compared line by line, ignoring trailing spaces on each line and blank lines at the end. */
    public static void expectText(String what, String expected, String actual) {
        if (actual == null) throw new Failure(what + " should be " + show(expected) + ", but it was null");
        if (!normalize(expected).equals(normalize(actual)))
            throw new Failure(what + " should be " + show(normalize(expected)) + ", but it was " + show(normalize(actual)));
    }

    /** Same elements in any order (counts matter). */
    public static void expectSameElements(String what, Collection<?> expected, Collection<?> actual) {
        if (actual == null) throw new Failure(what + " should contain " + show(expected) + ", but it was null");
        java.util.List<Object> left = new java.util.ArrayList<>(actual);
        boolean ok = expected.size() == actual.size();
        if (ok) for (Object e : expected) {
            if (!left.remove(e)) { ok = false; break; }
        }
        if (!ok) throw new Failure(what + " should contain " + show(expected) + " (in any order), but it was " + show(actual));
    }

    public static void expectThrows(String what, Class<? extends Throwable> type, Body body) {
        try {
            body.run();
        } catch (Throwable t) {
            Throwable real = t instanceof InvocationTargetException ite && ite.getCause() != null ? ite.getCause() : t;
            if (type.isInstance(real)) return;
            throw new Failure(what + " should throw " + type.getSimpleName() + ", but it threw " + real.getClass().getSimpleName()
                    + (real.getMessage() == null ? "" : ": " + real.getMessage()));
        }
        throw new Failure(what + " should throw " + type.getSimpleName() + ", but it returned normally");
    }

    /** What {@code body} prints to System.out (not shown in the run's output), with \r\n turned into \n. */
    public static String output(Body body) throws Throwable { return output(null, body); }

    /** Like {@link #output(Body)} with {@code stdin} as System.in. */
    public static String output(String stdin, Body body) throws Throwable {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream() {
            @Override public synchronized void write(byte[] b, int off, int len) {
                if (count + len > CAPTURE_LIMIT) throw new Failure("Your code printed more than 1 MB; is a loop printing forever?");
                super.write(b, off, len);
            }
            @Override public synchronized void write(int b) {
                if (count + 1 > CAPTURE_LIMIT) throw new Failure("Your code printed more than 1 MB; is a loop printing forever?");
                super.write(b);
            }
        };
        PrintStream capture = new PrintStream(buffer, true, StandardCharsets.UTF_8);
        System.setOut(capture);
        if (stdin != null) System.setIn(new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)));
        try {
            body.run();
        } finally {
            capture.flush();
            System.setOut(REAL_OUT);
            System.setIn(REAL_IN);
        }
        return buffer.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    /** Bytes allocated on this thread while {@code body} runs, or -1 when the JVM can't tell. Run it warm (loop first). */
    public static long allocated(Body body) throws Throwable {
        java.lang.management.ThreadMXBean bean = java.lang.management.ManagementFactory.getThreadMXBean();
        if (!(bean instanceof com.sun.management.ThreadMXBean sun) || !sun.isThreadAllocatedMemorySupported()) { body.run(); return -1; }
        long id = Thread.currentThread().threadId();
        long before = sun.getThreadAllocatedBytes(id);
        body.run();
        return sun.getThreadAllocatedBytes(id) - before;
    }

    static String normalize(String text) {
        String[] lines = text.replace("\r\n", "\n").split("\n", -1);
        StringBuilder b = new StringBuilder();
        for (String l : lines) b.append(l.stripTrailing()).append('\n');
        String s = b.toString();
        while (s.endsWith("\n")) s = s.substring(0, s.length() - 1);
        return s;
    }

    static boolean same(Object a, Object b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a.getClass().isArray() && b.getClass().isArray()) return Objects.deepEquals(a, b);
        if (a instanceof Number x && b instanceof Number y && isWhole(x) && isWhole(y)) return x.longValue() == y.longValue();
        return a.equals(b);
    }

    private static boolean isWhole(Number n) {
        return n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte;
    }

    /** A value as the student would write it: strings quoted, chars in single quotes, arrays and collections expanded. */
    public static String show(Object v) {
        if (v == null) return "null";
        if (v instanceof String s) return "\"" + (s.length() > 300 ? s.substring(0, 300) + "…" : s).replace("\n", "\\n") + "\"";
        if (v instanceof Character c) return "'" + c + "'";
        if (v instanceof Float f) return f + "f";
        if (v instanceof Long l) return l + "L";
        if (v instanceof Object[] a) return Arrays.deepToString(a);
        if (v instanceof int[] a) return Arrays.toString(a);
        if (v instanceof long[] a) return Arrays.toString(a);
        if (v instanceof double[] a) return Arrays.toString(a);
        if (v instanceof float[] a) return Arrays.toString(a);
        if (v instanceof boolean[] a) return Arrays.toString(a);
        if (v instanceof char[] a) return Arrays.toString(a);
        if (v instanceof byte[] a) return Arrays.toString(a);
        if (v instanceof Collection<?> c) {
            StringBuilder b = new StringBuilder("[");
            Iterator<?> it = c.iterator();
            for (int i = 0; it.hasNext(); i++) {
                if (i > 0) b.append(", ");
                if (i == 20) { b.append("…"); break; }
                b.append(show(it.next()));
            }
            return b.append(']').toString();
        }
        if (v instanceof Map<?, ?> m) {
            StringBuilder b = new StringBuilder("{");
            int i = 0;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (i > 0) b.append(", ");
                if (i++ == 20) { b.append("…"); break; }
                b.append(show(e.getKey())).append('=').append(show(e.getValue()));
            }
            return b.append('}').toString();
        }
        String s = String.valueOf(v);
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }

    /** "Your code threw ArithmeticException: / by zero (Main.java:12)". */
    static String describe(Throwable t) {
        Throwable real = t;
        while ((real instanceof InvocationTargetException || real instanceof java.util.concurrent.ExecutionException
                || real instanceof java.util.concurrent.CompletionException) && real.getCause() != null) real = real.getCause();
        String where = where(real);
        if (real instanceof StackOverflowError) return "Your code called itself forever (StackOverflowError)" + where + ". Check the case where the recursion should stop.";
        if (real instanceof OutOfMemoryError) return "Your code used more memory than the exercise allows (OutOfMemoryError)" + where + ".";
        String message = real.getMessage();
        return "Your code threw " + real.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message) + where;
    }

    private static String where(Throwable t) {
        for (StackTraceElement e : t.getStackTrace()) {
            String file = e.getFileName(), cls = e.getClassName();
            if (file == null || file.equals("Check.java") || file.equals("Harness.java")) continue;
            if (cls.startsWith("java.") || cls.startsWith("jdk.") || cls.startsWith("sun.")) continue;
            return " (" + file + ":" + e.getLineNumber() + ")";
        }
        return "";
    }
}
