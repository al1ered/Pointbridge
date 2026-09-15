import java.util.Optional;

public class Check {
    public static void main(String[] args) {
        Harness.check("full chain", () -> Harness.expect("serverName(client on \" hypixel \")", Optional.of("hypixel"), Main.serverName(new Client(new Client.Connection(new Client.Server(" hypixel "))))));
        Harness.check("missing links", () -> {
            Harness.expect("serverName(null)", Optional.empty(), Main.serverName(null));
            Harness.expect("serverName(no connection)", Optional.empty(), Main.serverName(new Client(null)));
            Harness.expect("serverName(no server)", Optional.empty(), Main.serverName(new Client(new Client.Connection(null))));
            Harness.expect("serverName(no name)", Optional.empty(), Main.serverName(new Client(new Client.Connection(new Client.Server(null)))));
        });
        Harness.check("blank names", () -> Harness.expect("serverName(blank name)", Optional.empty(), Main.serverName(new Client(new Client.Connection(new Client.Server("   "))))));
        Harness.finish();
    }
}
