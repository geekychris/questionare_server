package com.example.questionnaire.security;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/** A tiny discovery endpoint for tests: one server per JVM, so Spring contexts can share it. */
public final class StubProvider {

    public static final String ISSUER = "https://auth.example.test";
    private static StubProvider instance;

    public final AtomicInteger hits = new AtomicInteger();
    private final HttpServer server;

    private StubProvider() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/.well-known/openid-configuration", ex -> {
            hits.incrementAndGet();
            byte[] body = document(ISSUER).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
    }

    public static synchronized StubProvider get() {
        try {
            if (instance == null) {
                instance = new StubProvider();
            }
            return instance;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public static String document(String issuer) {
        return """
                {"issuer":"%1$s",
                 "authorization_endpoint":"%1$s/oidc/authorize",
                 "token_endpoint":"%1$s/oidc/token",
                 "jwks_uri":"%1$s/oidc/keys",
                 "userinfo_endpoint":"%1$s/oidc/userinfo",
                 "end_session_endpoint":"%1$s/oidc/end_session"}""".formatted(issuer);
    }
}
