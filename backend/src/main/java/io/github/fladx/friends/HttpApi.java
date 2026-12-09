package io.github.fladx.friends;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

final class HttpApi implements HttpHandler {
    private static final System.Logger LOG = System.getLogger(HttpApi.class.getName());
    private static final int BODY_LIMIT = 8192;
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern UUID_TEXT = Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    private static final Pattern DECIDE = Pattern.compile("/api/friend-requests/([^/]+)/decision");
    private static final Pattern DELETE = Pattern.compile("/api/friends/([^/]+)");

    private final Database database;
    private final Referrals referrals = new Referrals();
    private final Friendships friendships = new Friendships();

    HttpApi(Database database) {
        this.database = database;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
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
            write(exchange, response);
        }
    }

    private Response route(HttpExchange exchange) throws SQLException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        return switch (path) {
            case "/api/health" -> {
                requireMethod(exchange, method, "GET");
                database.transaction(c -> Database.first(c, "SELECT 1", row -> row.getInt(1)));
                yield ok(Map.of("status", "UP"));
            }
            case "/api/users" -> {
                requireMethod(exchange, method, "GET", "POST");
                yield method.equals("GET") ? findUser(exchange) : register(exchange);
            }
            case "/api/referrals/code" -> {
                requireMethod(exchange, method, "GET");
                var actor = actorId(exchange);
                // Looking up the code also checks that the user exists.
                yield database.transaction(c -> ok(referrals.code(c, actor)));
            }
            case "/api/referrals/invitees" -> {
                requireMethod(exchange, method, "GET");
                yield forUser(actorId(exchange), (c, actor) -> ok(referrals.invitees(c, actor)));
            }
            case "/api/friend-requests" -> {
                requireMethod(exchange, method, "POST");
                yield sendRequest(exchange);
            }
            case "/api/friend-requests/incoming" -> {
                requireMethod(exchange, method, "GET");
                boolean includeSender = "sender".equals(queryParam(exchange, "include"));
                yield forUser(actorId(exchange), (c, actor) -> includeSender
                        ? ok(friendships.incomingWithSender(c, actor))
                        : ok(friendships.incoming(c, actor)));
            }
            case "/api/friends" -> {
                requireMethod(exchange, method, "GET");
                yield forUser(actorId(exchange), (c, actor) -> ok(friendships.list(c, actor)));
            }
            default -> routeById(exchange, path, method);
        };
    }

    private Response routeById(HttpExchange exchange, String path, String method) throws SQLException {
        var decisionPath = DECIDE.matcher(path);
        if (decisionPath.matches()) {
            requireMethod(exchange, method, "PUT");
            return decideRequest(exchange, decisionPath.group(1));
        }

        var deletePath = DELETE.matcher(path);
        if (deletePath.matches()) {
            requireMethod(exchange, method, "DELETE");
            var actor = actorId(exchange);
            var friend = Input.capture(() -> uuid(deletePath.group(1), "id"));
            return forUser(actor, (c, user) -> {
                friendships.remove(c, user, friend.require());
                return new Response(204, null);
            });
        }
        throw ApiFailure.missing("ROUTE_NOT_FOUND", "Маршрут не найден.");
    }

    private Response register(HttpExchange exchange) throws SQLException {
        var json = body(exchange);
        var login = validLogin(field(json, "login", true));
        var code = field(json, "referralCode", false);
        return database.transaction(c -> ok(referrals.register(c, login, code)));
    }

    private Response findUser(HttpExchange exchange) throws SQLException {
        var actor = actorId(exchange);
        var login = Input.capture(() -> validLogin(queryParam(exchange, "login")));
        return forUser(actor, (c, user) -> ok(Accounts.byLogin(c, login.require())));
    }

    private Response sendRequest(HttpExchange exchange) throws SQLException {
        var actor = actorId(exchange);
        var recipient = Input.capture(() -> uuid(field(body(exchange), "recipientId", true), "recipientId"));
        return forUser(actor, (c, user) -> ok(friendships.send(c, user, recipient.require())));
    }

    private Response decideRequest(HttpExchange exchange, String rawId) throws SQLException {
        var actor = actorId(exchange);
        var input = Input.capture(() -> new DecisionInput(uuid(rawId, "id"), readDecision(body(exchange))));
        return forUser(actor, (c, user) -> {
            var request = input.require();
            return ok(friendships.decide(c, user, request.id(), request.decision()));
        });
    }

    @FunctionalInterface
    private interface UserAction {
        Response run(Connection connection, UUID actor) throws SQLException;
    }

    private Response forUser(UUID actor, UserAction action) throws SQLException {
        return database.transaction(c -> {
            Accounts.requireExisting(c, actor);
            return action.run(c, actor);
        });
    }

    private static UUID actorId(HttpExchange exchange) {
        List<String> supplied = exchange.getRequestHeaders().get("X-User-Id");
        if (supplied == null || supplied.size() != 1 || !UUID_TEXT.matcher(supplied.getFirst()).matches()) {
            throw ApiFailure.unauthenticated();
        }
        return UUID.fromString(supplied.getFirst());
    }

    private static Friendships.Decision readDecision(JsonNode json) {
        return switch (field(json, "decision", true)) {
            case "accept" -> Friendships.Decision.ACCEPT;
            case "reject" -> Friendships.Decision.REJECT;
            default -> throw ApiFailure.bad("INVALID_DECISION", "Укажите accept или reject.");
        };
    }

    private static JsonNode body(HttpExchange exchange) {
        try {
            byte[] raw = exchange.getRequestBody().readNBytes(BODY_LIMIT + 1);
            if (raw.length > BODY_LIMIT) throw ApiFailure.bad("BODY_TOO_LARGE", "Тело запроса больше 8 КиБ.");
            var json = JSON.readTree(raw);
            if (json != null && json.isObject()) return json;
        } catch (JsonProcessingException error) {
            throw ApiFailure.bad("INVALID_JSON", "Ожидается корректный JSON-объект.");
        } catch (IOException error) {
            throw ApiFailure.bad("INVALID_BODY", "Не удалось прочитать тело запроса.");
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

    private static void write(HttpExchange exchange, Response response) throws IOException {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        if (response.status() == 204) {
            exchange.sendResponseHeaders(204, -1);
            return;
        }

        byte[] body = JSON.writeValueAsBytes(response.body());
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(response.status(), body.length);
        exchange.getResponseBody().write(body);
    }

    private static Response ok(Object body) {
        return new Response(200, body);
    }

    private record Response(int status, Object body) {}

    private record DecisionInput(UUID id, Friendships.Decision decision) {}

    // Decode before opening JDBC and report input errors only after the user is recognized.
    private record Input<T>(T value, ApiFailure error) {
        static <T> Input<T> capture(Supplier<T> decode) {
            try {
                return new Input<>(decode.get(), null);
            } catch (ApiFailure error) {
                return new Input<>(null, error);
            }
        }

        T require() {
            if (error != null) throw error;
            return value;
        }
    }
}
