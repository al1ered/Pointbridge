import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

public class Check {
    public static void main(String[] args) {
        Harness.check("sends and counts", () -> {
            Session s = new Session();
            Harness.expect("sendAll(a, b, c)", 3, Main.sendAll(s, List.of("a", "b", "c")));
            Harness.expect("messages sent", List.of("a", "b", "c"), s.sent);
        });
        Harness.check("closes after success", () -> {
            Session s = new Session();
            Main.sendAll(s, List.of("hi"));
            Harness.expect("isClosed() after sending", true, s.isClosed());
        });
        Harness.check("closes after failure", () -> {
            Session s = new Session();
            try {
                Main.sendAll(s, List.of("a", "boom", "c"));
            } catch (RuntimeException expected) {
                // checked in the next check
            }
            Harness.expect("isClosed() after a failed send", true, s.isClosed());
            Harness.expect("messages sent before the failure", List.of("a"), s.sent);
        });
        Harness.check("wraps the error", () -> {
            try {
                Main.sendAll(new Session(), List.of("boom"));
                Harness.fail("sendAll with \"boom\" should throw UncheckedIOException");
            } catch (UncheckedIOException e) {
                Harness.expectTrue("the cause should be the IOException from send", e.getCause() instanceof IOException && e.getCause().getMessage().contains("boom"));
            }
        });
        Harness.finish();
    }
}
