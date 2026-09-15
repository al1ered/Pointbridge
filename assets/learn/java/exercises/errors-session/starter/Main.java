import java.io.IOException;
import java.util.List;

public class Main {
    static int sendAll(Session session, List<String> messages) {
        // TODO
        int sent = 0;
        for (String m : messages) {
            try {
                session.send(m);
                sent++;
            } catch (IOException e) {
                // ignored
            }
        }
        return sent;
    }
}
