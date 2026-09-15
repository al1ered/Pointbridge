public class Main {
    static int parsePort(String text) {
        int port;
        try {
            port = Integer.parseInt(text.strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Not a port: \"" + text + "\"", e);
        }
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Port out of range: \"" + text + "\"");
        return port;
    }
}
