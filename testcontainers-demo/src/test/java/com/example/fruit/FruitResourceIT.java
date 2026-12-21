package com.example.fruit;

import io.quarkus.test.junit.QuarkusIntegrationTest;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;

/**
 * Integration test that runs against the packaged application.
 *
 * Quarkus DevServices automatically starts a PostgreSQL container via
 * Testcontainers. In a GitLab CI job on OpenShift the container runtime
 * is rootless Podman, reached via DOCKER_HOST=unix:///tmp/podman/podman.sock
 * (set by the runner config.toml). No code change is needed — Testcontainers
 * uses the DOCKER_HOST environment variable transparently.
 */
@QuarkusIntegrationTest
class FruitResourceIT {

    @Test
    void addAndListFruits() {
        // Add a fruit
        given()
            .contentType(ContentType.JSON)
            .body("{\"name\": \"apple\"}")
        .when()
            .post("/fruits")
        .then()
            .statusCode(200)
            .body("id", notNullValue())
            .body("name", is("apple"));

        // List should contain at least the one we just added
        given()
        .when()
            .get("/fruits")
        .then()
            .statusCode(200)
            .body("size()", greaterThan(0));
    }
}
