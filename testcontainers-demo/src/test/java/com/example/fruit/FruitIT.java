package com.example.fruit;

import io.quarkus.test.junit.QuarkusIntegrationTest;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;

/**
 * Full integration test running against the packaged application.
 *
 * Quarkus DevServices automatically starts three containers via Testcontainers:
 *   1. PostgreSQL  — persists fruits
 *   2. Kafka       — receives FruitCreated events published on fruit creation
 *   3. Keycloak    — issues JWTs; POST /fruits requires a valid Bearer token
 *
 * On OpenShift the container runtime is rootless Podman, reached via
 * DOCKER_HOST=unix:///tmp/podman/podman.sock (injected by runner config.toml).
 * No test-code change is needed; Testcontainers picks up DOCKER_HOST transparently.
 *
 * DevServices properties are injected as Java system properties into the failsafe
 * JVM by the Quarkus Maven plugin (DevServicesContext.ContextAware is NOT called
 * for @QuarkusIntegrationTest — that interface only works in @QuarkusTest).
 */
@QuarkusIntegrationTest
class FruitIT {

    // ── Security ──────────────────────────────────────────────────────────────

    @Test
    void unauthenticatedCreateIsRejected() {
        given()
            .contentType(ContentType.JSON)
            .body("{\"name\": \"forbidden-fruit\"}")
        .when()
            .post("/fruits")
        .then()
            .statusCode(401);
    }

    // ── Happy path: PostgreSQL + Kafka + Keycloak in one flow ─────────────────

    @Test
    void authenticatedCreatePersistsAndPublishesKafkaEvent() {
        String token = obtainToken("alice", "alice");

        // Create a fruit — requires a valid Keycloak Bearer token (proves Keycloak).
        given()
            .header("Authorization", "Bearer " + token)
            .contentType(ContentType.JSON)
            .body("{\"name\": \"mango\"}")
        .when()
            .post("/fruits")
        .then()
            .statusCode(200)
            .body("id", notNullValue())
            .body("name", is("mango"));

        // GET /fruits is public; at least one fruit must exist (proves PostgreSQL).
        given()
        .when()
            .get("/fruits")
        .then()
            .statusCode(200)
            .body("size()", greaterThan(0));

        // Wait for the FruitCreated event to arrive via Kafka (proves Kafka).
        // The event is consumed by FruitEventConsumer and exposed via GET /fruit-events.
        await()
            .atMost(Duration.ofSeconds(30))
            .pollInterval(Duration.ofSeconds(1))
            .until(this::mangoEventReceived);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private boolean mangoEventReceived() {
        List<Map<String, Object>> events = given()
            .when()
                .get("/fruit-events")
            .then()
                .statusCode(200)
                .extract()
                .jsonPath()
                .getList("$");

        return events.stream()
            .anyMatch(e -> "mango".equals(e.get("fruitName"))
                && "FruitCreated".equals(e.get("eventType")));
    }

    private String obtainToken(String username, String password) {
        // The Quarkus Maven plugin injects DevServices config as system properties
        // into the failsafe JVM. Try the known Keycloak property keys.
        String authServerUrl = resolveAuthServerUrl();
        String tokenEndpoint = authServerUrl + "/protocol/openid-connect/token";
        System.out.println("[FruitIT] Requesting token from: " + tokenEndpoint);

        // Use Java's native HttpClient to avoid RestAssured prepending the app baseUri.
        try {
            String formData = "grant_type=password&username=" + username + "&password=" + password
                    + "&client_id=quarkus-client&client_secret=secret";

            HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder()
                    .uri(URI.create(tokenEndpoint))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(formData))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );

            System.out.println("[FruitIT] Token response status: " + response.statusCode());

            if (response.statusCode() != 200) {
                throw new RuntimeException("Token request failed: "
                    + response.statusCode() + " " + response.body());
            }

            // Extract access_token from JSON (simple parse — no extra library needed).
            String body = response.body();
            int start = body.indexOf("\"access_token\":\"") + 16;
            int end = body.indexOf("\"", start);
            return body.substring(start, end);

        } catch (Exception e) {
            throw new RuntimeException("Failed to obtain token from " + tokenEndpoint, e);
        }
    }

    private static String resolveAuthServerUrl() {
        // Quarkus Maven plugin sets these system properties for the failsafe JVM.
        String url = System.getProperty("quarkus.oidc.auth-server-url");
        if (url != null) {
            System.out.println("[FruitIT] using quarkus.oidc.auth-server-url=" + url);
            return url;
        }

        url = System.getProperty("client.quarkus.oidc.auth-server-url");
        if (url != null) {
            System.out.println("[FruitIT] using client.quarkus.oidc.auth-server-url=" + url);
            return url;
        }

        String base = System.getProperty("keycloak.url");
        if (base != null) {
            String realm = System.getProperty("keycloak.realms", "quarkus").split(",")[0].trim();
            url = base + "/realms/" + realm;
            System.out.println("[FruitIT] constructed keycloakUrl=" + url);
            return url;
        }

        // Dump all relevant system properties to aid diagnosis.
        System.getProperties().forEach((k, v) -> {
            String key = k.toString();
            if (key.contains("keycloak") || key.contains("oidc") || key.contains("auth")) {
                System.out.println("[FruitIT] sysprop " + key + "=" + v);
            }
        });

        throw new IllegalStateException(
            "Cannot determine Keycloak auth server URL from system properties. "
            + "Check [FruitIT] sysprop lines above for available properties.");
    }
}
