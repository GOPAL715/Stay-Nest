package com.staynest.api.integration;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;

import java.io.IOException;

/**
 * Base class for tests that need a REAL PostgreSQL 16 server.
 *
 * <p>Docker and Testcontainers are not available in this environment, so the
 * database is provided by {@code embedded-postgres}, which extracts the actual
 * PostgreSQL binaries and runs a genuine {@code postgres} server process. This
 * gives genuine PostgreSQL behaviour — MVCC, row-level locking and, crucially,
 * exclusion constraints — rather than a substitute database.
 *
 * <p>The full real migration chain (V001-V014) is applied by Liquibase, so
 * these tests exercise the actual production schema, not a hand-built fake.
 *
 * <p>One server process is shared by the test JVM (starting PostgreSQL is
 * expensive); each subclass points at its own isolated database via
 * {@link #registerPostgres(DynamicPropertyRegistry, String)}.
 */
@SpringBootTest
@ActiveProfiles("test")
public abstract class AbstractPostgresIntegrationTest {

    private static final EmbeddedPostgres POSTGRES = startPostgres();

    private static EmbeddedPostgres startPostgres() {
        try {
            return EmbeddedPostgres.builder().start();
        } catch (IOException e) {
            throw new IllegalStateException(
                    "Unable to start embedded PostgreSQL for integration tests", e);
        }
    }

    /**
     * Points the Spring context at an isolated database on the shared server.
     * The schema for it is created exclusively by the Liquibase migration chain.
     *
     * @param databaseName unique, lowercase database name for this test class
     */
    protected static void registerPostgres(DynamicPropertyRegistry registry, String databaseName) {
        String database = ("staynest_it_" + databaseName)
                .toLowerCase()
                .replaceAll("[^a-z0-9_]", "_");

        createDatabaseIfAbsent(database);

        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", database));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "postgres");
    }

    /**
     * EmbeddedPostgres only guarantees the default "postgres" database, so each
     * test class database is created explicitly. Liquibase then builds the real
     * schema (V001-V014) inside it.
     */
    private static void createDatabaseIfAbsent(String database) {
        try (java.sql.Connection connection = java.sql.DriverManager.getConnection(
                POSTGRES.getJdbcUrl("postgres", "postgres"), "postgres", "postgres");
             java.sql.Statement statement = connection.createStatement()) {

            try (java.sql.ResultSet rs = statement.executeQuery(
                    "SELECT 1 FROM pg_database WHERE datname = '" + database + "'")) {
                if (rs.next()) {
                    return; // already created by a previous context load
                }
            }
            statement.execute("CREATE DATABASE " + database);
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException("Unable to create test database " + database, e);
        }
    }
}
