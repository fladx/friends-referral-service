package io.github.fladx.friends;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.sql.SQLException;
import java.util.concurrent.Executors;

public final class Main {
    private static final System.Logger LOG = System.getLogger(Main.class.getName());

    private Main() {}

    public static void main(String[] args) throws IOException, SQLException {
        var database = new Database(env("DB_URL", "jdbc:postgresql://localhost:5432/friends"),
                env("DB_USER", "friends"), env("DB_PASSWORD", "friends-local-only"));
        // Check that the schema has been initialized, even if it contains no users.
        database.transaction(c -> Database.first(c, "SELECT 1 FROM app_user LIMIT 1", row -> row.getInt(1)));

        var address = new InetSocketAddress(env("HTTP_HOST", "127.0.0.1"), Integer.parseInt(env("HTTP_PORT", "8080")));
        var server = HttpServer.create(address, 64);
        var executor = Executors.newFixedThreadPool(16);
        server.setExecutor(executor);
        server.createContext("/", new HttpApi(database));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(2);
            executor.shutdown();
        }));
        server.start();
        LOG.log(System.Logger.Level.INFO, "Local HTTP API listening on " + address);
    }

    private static String env(String name, String fallback) {
        return System.getenv().getOrDefault(name, fallback);
    }
}
