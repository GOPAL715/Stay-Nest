package com.staynest.api.integration;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Gate test for the Phase 2 concurrency work.
 *
 * Proves that a REAL PostgreSQL server can actually be started in this
 * environment. Every other database-integrity test in this phase depends on
 * this, so it is kept deliberately small and independent of Spring.
 */
class EmbeddedPostgresSmokeTest {

    @Test
    void startsRealPostgresAndAnswersQueries() throws Exception {
        try (EmbeddedPostgres pg = EmbeddedPostgres.builder().start()) {

            try (Connection conn = DriverManager.getConnection(
                    pg.getJdbcUrl("postgres", "postgres"), "postgres", "postgres");
                 Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT version()")) {

                assertThat(rs.next()).isTrue();
                String version = rs.getString(1);

                // A real PostgreSQL engine answered, not an in-memory substitute.
                assertThat(version).contains("PostgreSQL");
                System.out.println("[smoke] embedded PostgreSQL version: " + version);
            }
        }
    }
}
