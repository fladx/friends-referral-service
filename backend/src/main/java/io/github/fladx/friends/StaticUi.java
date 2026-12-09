package io.github.fladx.friends;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.util.Map;

/** Serves the local site and the optional guided demo from the same origin as the API. */
final class StaticUi {
    private static final Map<String, Asset> ASSETS = Map.of(
            "/", new Asset("/site/index.html", "text/html; charset=utf-8"),
            "/assets/styles.css", new Asset("/site/styles.css", "text/css; charset=utf-8"),
            "/assets/app.js", new Asset("/site/app.js", "text/javascript; charset=utf-8"),
            "/demo", new Asset("/demo/index.html", "text/html; charset=utf-8"),
            "/demo/", new Asset("/demo/index.html", "text/html; charset=utf-8"),
            "/demo/styles.css", new Asset("/demo/styles.css", "text/css; charset=utf-8"),
            "/demo/app.js", new Asset("/demo/app.js", "text/javascript; charset=utf-8"));

    private StaticUi() {}

    static boolean serve(HttpExchange exchange) throws IOException {
        var asset = ASSETS.get(exchange.getRequestURI().getPath());
        if (asset == null) return false;
        var headers = exchange.getResponseHeaders();
        headers.set("Cache-Control", "no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Content-Security-Policy",
                "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; "
                        + "img-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'");
        String method = exchange.getRequestMethod();
        if (!method.equals("GET") && !method.equals("HEAD")) {
            headers.set("Allow", "GET, HEAD");
            exchange.sendResponseHeaders(405, -1);
            return true;
        }
        try (var source = StaticUi.class.getResourceAsStream(asset.file())) {
            if (source == null) {
                exchange.sendResponseHeaders(404, -1);
                return true;
            }
            headers.set("Content-Type", asset.contentType());
            if (method.equals("HEAD")) {
                exchange.sendResponseHeaders(200, -1);
            } else {
                byte[] body = source.readAllBytes();
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        }
        return true;
    }

    private record Asset(String file, String contentType) {}
}
