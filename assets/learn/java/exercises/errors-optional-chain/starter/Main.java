import java.util.Optional;

public class Main {
    static Optional<String> serverName(Client client) {
        // TODO
        return Optional.of(client.connection().server().name());
    }
}
