package com.staynest.api.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies the V014 Liquibase migration actually took effect on a real
 * PostgreSQL database: the btree_gist extension is installed, both exclusion
 * constraints exist with the intended definition, and the pre-check
 * changeset completed.
 */
class BookingOverlapConstraintMigrationIT extends AbstractPostgresIntegrationTest {

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registerPostgres(registry, "v014_migration");
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("V014 changesets are recorded as successfully applied")
    void v014ChangesetsAreApplied() {
        // The explicit id: attribute in the changeset header is what Liquibase
        // records, so both V014 changesets appear under these identifiers.
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM databasechangelog "
                        + "WHERE id IN ('V014-booking-overlap-exclusion-precheck', "
                        + "'V014-booking-overlap-exclusion')",
                Integer.class);

        assertThat(count).as("both V014 changesets recorded").isEqualTo(2);
    }

    @Test
    @DisplayName("btree_gist extension is installed")
    void btreeGistExtensionIsInstalled() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pg_extension WHERE extname = 'btree_gist'",
                Integer.class);

        assertThat(count).isEqualTo(1);
    }

    @Test
    @DisplayName("Both exclusion constraints exist and use a half-open daterange")
    void exclusionConstraintsExist() {
        String definition = jdbcTemplate.queryForObject(
                "SELECT pg_get_constraintdef(oid) FROM pg_constraint "
                        + "WHERE conname = 'ex_bookings_property_dates_overlap'",
                String.class);

        assertThat(definition)
                .contains("EXCLUDE")
                .contains("property_id")
                .contains("daterange")
                .contains("&&")
                // Half-open interval: [) not [].
                .contains("'[)'")
                // Partial constraint preserving existing status semantics.
                .contains("PENDING")
                .contains("CONFIRMED");
    }

    @Test
    @DisplayName("The property_availability constraint covers all rows")
    void availabilityConstraintExists() {
        String definition = jdbcTemplate.queryForObject(
                "SELECT pg_get_constraintdef(oid) FROM pg_constraint "
                        + "WHERE conname = 'ex_property_availability_dates_overlap'",
                String.class);

        assertThat(definition)
                .contains("EXCLUDE")
                .contains("property_id")
                .contains("daterange")
                .contains("'[)'");
    }
}
