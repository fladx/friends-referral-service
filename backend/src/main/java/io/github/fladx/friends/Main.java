package io.github.fladx.friends;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

public final class Main {
    private static final System.Logger LOG = System.getLogger(Main.class.getName());
    private static final int BODY_LIMIT = 8192;
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern UUID_TEXT = Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    private static final Pattern DECIDE = Pattern.compile("/api/friend-requests/([^/]+)/decision");
    private static final Pattern DELETE = Pattern.compile("/api/friends/([^/]+)");

    private final Database database;
    private final Referrals referrals = new Referrals();
    private final Friendships friendships = new Friendships();

    private Main(Database database) { this.database = database; }

    public static void main(String[] args) throws IOException, SQLException {
        var database = new Database(env("DB_URL", "jdbc:postgresql://localhost:5432/friends"),
                env("DB_USER", "friends"), env("DB_PASSWORD", "friends-local-only"));
        var app = new Main(database);
        database.transaction(connection -> Database.first(connection, "SELECT count(*) FROM app_user", row -> row.getLong(1)));
        var address = new InetSocketAddress(env("HTTP_HOST", "127.0.0.1"), Integer.parseInt(env("HTTP_PORT", "8080")));
        var server = HttpServer.create(address, 64);
        var executor = Executors.newFixedThreadPool(16);
        server.setExecutor(executor);
        server.createContext("/", app::serve);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(2);
            executor.shutdown();
        }));
        server.start();
        LOG.log(System.Logger.Level.INFO, "Local demo HTTP API listening on " + address);
    }

    private void serve(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (StaticUi.serve(exchange)) return;
            Response response;
            try {
                response = route(exchange);
            } catch (ApiFailure error) {
                response = new Response(error.status, Map.of("code", error.code, "message", error.getMessage()));
            } catch (RuntimeException | SQLException error) {
                LOG.log(System.Logger.Level.ERROR, "Request failed", error);
                response = new Response(500, Map.of("code", "INTERNAL_ERROR", "message", "Запрос не выполнен."));
            }
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            if (response.status == 204) {
                exchange.sendResponseHeaders(204, -1);
            } else {
                byte[] body = JSON.writeValueAsBytes(response.body);
                exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
                exchange.sendResponseHeaders(response.status, body.length);
                exchange.getResponseBody().write(body);
            }
        }
    }

    private Response route(HttpExchange exchange) throws IOException, SQLException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        switch (path) {
            case "/api/health" -> {
                requireMethod(exchange, method, "GET");
                database.transaction(c -> Database.first(c, "SELECT 1", row -> row.getInt(1)));
                return ok(Map.of("status", "UP"));
            }
            case "/api/users" -> {
                requireMethod(exchange, method, "GET", "POST");
                if (method.equals("GET")) {
                    return database.transaction(c -> {
                        actor(c, exchange);
                        return ok(referrals.findUser(c, validLogin(queryParam(exchange, "login"))));
                    });
                }
                var json = body(exchange);
                var login = validLogin(field(json, "login", true));
                var code = field(json, "referralCode", false);
                return database.transaction(c -> ok(referrals.register(c, login, code)));
            }
            case "/api/referrals/code" -> {
                requireMethod(exchange, method, "GET");
                return database.transaction(c -> ok(referrals.code(c, actor(c, exchange))));
            }
            case "/api/referrals/invitees" -> {
                requireMethod(exchange, method, "GET");
                return database.transaction(c -> ok(referrals.invitees(c, actor(c, exchange))));
            }
            case "/api/friend-requests" -> {
                requireMethod(exchange, method, "POST");
                return database.transaction(c -> {
                    var sender = actor(c, exchange);
                    // Parse before acquiring any row locks.
                    return ok(friendships.send(c, sender, readRecipient(exchange)));
                });
            }
            case "/api/friend-requests/incoming" -> {
                requireMethod(exchange, method, "GET");
                boolean includeSender = "sender".equals(queryParam(exchange, "include"));
                return database.transaction(c -> {
                    var owner = actor(c, exchange);
                    return includeSender ? ok(friendships.incomingWithSender(c, owner))
                            : ok(friendships.incoming(c, owner));
                });
            }
            case "/api/friends" -> {
                requireMethod(exchange, method, "GET");
                return database.transaction(c -> ok(friendships.list(c, actor(c, exchange))));
            }
            default -> {
                var decisionPath = DECIDE.matcher(path);
                if (decisionPath.matches()) {
                    requireMethod(exchange, method, "PUT");
                    return database.transaction(c -> {
                        var recipient = actor(c, exchange);
                        var id = uuid(decisionPath.group(1), "id");
                        var decision = readDecision(exchange);
                        return ok(friendships.decide(c, recipient, id, decision));
                    });
                }
                var deletePath = DELETE.matcher(path);
                if (deletePath.matches()) {
                    requireMethod(exchange, method, "DELETE");
                    return database.transaction(c -> {
                        friendships.remove(c, actor(c, exchange), uuid(deletePath.group(1), "id"));
                        return new Response(204, null);
                    });
                }
                throw ApiFailure.missing("ROUTE_NOT_FOUND", "Маршрут не найден.");
            }
        }
    }

    private UUID actor(Connection connection, HttpExchange exchange) throws SQLException {
        List<String> supplied = exchange.getRequestHeaders().get("X-User-Id");
        if (supplied == null || supplied.size() != 1 || !UUID_TEXT.matcher(supplied.getFirst()).matches()) {
            throw ApiFailure.unauthenticated();
        }
        var id = UUID.fromString(supplied.getFirst());
        referrals.requireUser(connection, id);
        return id;
    }

    private static UUID readRecipient(HttpExchange exchange) {
        return uuid(field(protectedBody(exchange), "recipientId", true), "recipientId");
    }

    private static String readDecision(HttpExchange exchange) {
        return switch (field(protectedBody(exchange), "decision", true)) {
            case "accept" -> "accepted";
            case "reject" -> "rejected";
            default -> throw ApiFailure.bad("INVALID_DECISION", "Укажите accept или reject.");
        };
    }

    private static JsonNode protectedBody(HttpExchange exchange) {
        try { return body(exchange); }
        catch (IOException error) { throw ApiFailure.bad("INVALID_BODY", "Не удалось прочитать тело запроса."); }
    }

    private static JsonNode body(HttpExchange exchange) throws IOException {
        byte[] raw = exchange.getRequestBody().readNBytes(BODY_LIMIT + 1);
        if (raw.length > BODY_LIMIT) throw ApiFailure.bad("BODY_TOO_LARGE", "Тело запроса больше 8 КиБ.");
        try {
            var json = JSON.readTree(raw);
            if (json != null && json.isObject()) return json;
        } catch (JsonProcessingException error) {
            throw ApiFailure.bad("INVALID_JSON", "Ожидается корректный JSON-объект.");
        }
        throw ApiFailure.bad("INVALID_JSON", "Ожидается JSON-объект.");
    }

    private static String field(JsonNode object, String name, boolean required) {
        var value = object.get(name);
        if (value == null || value.isNull()) {
            if (!required) return null;
        } else if (value.isTextual()) {
            return value.textValue();
        }
        throw ApiFailure.bad("INVALID_FIELD", "Поле " + name + " должно быть строкой.");
    }

    private static UUID uuid(String text, String field) {
        if (!UUID_TEXT.matcher(text).matches()) throw ApiFailure.bad("INVALID_UUID", "Поле " + field + " должно быть UUID.");
        return UUID.fromString(text);
    }

    private static String validLogin(String input) {
        String login = input == null ? "" : input.strip();
        if (login.isEmpty() || login.codePointCount(0, login.length()) > 80
                || login.codePoints().anyMatch(Character::isISOControl)) {
            throw ApiFailure.bad("INVALID_LOGIN", "Логин должен содержать от 1 до 80 символов без управляющих знаков.");
        }
        return login;
    }

    private static String queryParam(HttpExchange exchange, String key) {
        String query = exchange.getRequestURI().getRawQuery();
        if (query == null) return null;
        try {
            for (String part : query.split("&")) {
                String[] pair = part.split("=", 2);
                if (key.equals(URLDecoder.decode(pair[0], StandardCharsets.UTF_8))) {
                    return pair.length == 2 ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8) : "";
                }
            }
        } catch (IllegalArgumentException error) {
            throw ApiFailure.bad("INVALID_QUERY", "Некорректные параметры запроса.");
        }
        return null;
    }

    private static void requireMethod(HttpExchange exchange, String actual, String... expected) {
        if (!List.of(expected).contains(actual)) {
            exchange.getResponseHeaders().set("Allow", String.join(", ", expected));
            throw new ApiFailure(405, "METHOD_NOT_ALLOWED", "Метод не поддерживается.");
        }
    }

    private static Response ok(Object body) { return new Response(200, body); }
    private static String env(String name, String fallback) { return System.getenv().getOrDefault(name, fallback); }
    private record Response(int status, Object body) {}
}
