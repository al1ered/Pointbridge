import java.util.Optional;

public class Main {
    static Optional<String> serverName(Client client) {
        return Optional.ofNullable(client)
                .map(Client::connection)
                .map(Client.Connection::server)
                .map(Client.Server::name)
                .map(String::strip)
                .filter(n -> !n.isEmpty());
    }
}
