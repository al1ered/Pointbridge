import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public class Session implements AutoCloseable {
    final List<String> sent = new ArrayList<>();
    private boolean closed;

    void send(String message) throws IOException {
        if (closed) throw new IOException("session is closed");
        if (message.equals("boom")) throw new IOException("connection reset while sending boom");
        sent.add(message);
    }

    boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        closed = true;
    }
}
