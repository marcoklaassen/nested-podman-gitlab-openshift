package com.example.fruit;

import io.quarkus.test.common.DevServicesContext;
import io.quarkus.test.junit.QuarkusIntegrationTest;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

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
 */
@QuarkusIntegrationTest
class FruitIT implements DevServicesContext.ContextAware {

    private String keycloakAuthServerUrl;

    @Override
    public void setIntegrationTestContext(DevServicesContext context) {
        // Quarkus Keycloak DevServices exposes the test-client realm URL under the
        // "client." prefix key — different from the app's own quarkus.oidc.auth-server-url.
        // Fallback: construct from keycloak.url + keycloak.realms (also in DevServicesContext).
        keycloakAuthServerUrl = context.devServicesProperties()
                .get("client.quarkus.oidc.auth-server-url");
        if (keycloakAuthServerUrl == null) {
            String base = context.devServicesProperties().get("keycloak.url");
            String realms = context.devServicesProperties().getOrDefault("keycloak.realms", "quarkus");
            if (base != null) {
                keycloakAuthServerUrl = base + "/realms/" + realms.split(",")[0].trim();
            }
        }
    }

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
        // keycloakAuthServerUrl is e.g. http://localhost:PORT/realms/quarkus
        String tokenEndpoint = keycloakAuthServerUrl + "/protocol/openid-connect/token";
        // Pass the absolute URL to RestAssured — it overrides the default baseUri.
        return given()
            .contentType("application/x-www-form-urlencoded")
            .formParam("grant_type", "password")
            .formParam("username", username)
            .formParam("password", password)
            .formParam("client_id", "quarkus-client")
            .formParam("client_secret", "secret")
        .when()
            .post(tokenEndpoint)
        .then()
            .statusCode(200)
            .extract()
            .jsonPath()
            .getString("access_token");
    }
}
