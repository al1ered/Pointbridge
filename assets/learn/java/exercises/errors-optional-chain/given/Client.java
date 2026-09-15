public record Client(Client.Connection connection) {
    public record Connection(Server server) {}

    public record Server(String name) {}
}
