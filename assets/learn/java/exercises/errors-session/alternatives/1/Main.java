import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

public class Main {
    static int sendAll(Session session, List<String> messages) {
        int sent = 0;
        try {
            for (String m : messages) {
                session.send(m);
                sent++;
            }
        } catch (IOException e) {
            throw new UncheckedIOException("send failed", e);
        } finally {
            session.close();
        }
        return sent;
    }
}
