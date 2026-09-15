import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

public class Main {
    static int sendAll(Session session, List<String> messages) {
        try (session) {
            int sent = 0;
            for (String m : messages) {
                session.send(m);
                sent++;
            }
            return sent;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
