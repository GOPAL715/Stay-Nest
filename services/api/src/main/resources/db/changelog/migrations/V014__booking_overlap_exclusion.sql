-- liquibase formatted sql

-- changeset staynest:V014-booking-overlap-exclusion-precheck id:014-booking-overlap-exclusion-precheck splitStatements:false endDelimiter:;
-- ============================================================================
-- DATA SAFETY PRE-CHECK
--
-- This migration adds database-level exclusion constraints that make it
-- IMPOSSIBLE to store two overlapping reservations for the same property.
--
-- If existing data already violates those rules the constraint creation below
-- would fail. Rather than silently deleting or rewriting anybody's booking,
-- we detect the offenders here and abort with a precise, actionable report.
--
-- Interval model: half-open [check_in_date, check_out_date)
-- Two bookings overlap when  a.check_in < b.check_out AND a.check_out > b.check_in
--
-- Blocking statuses (per existing BookingServiceImpl semantics):
--   PENDING, CONFIRMED   -> reserve inventory
--   COMPLETED, CANCELLED -> do NOT reserve inventory
--
-- splitStatements:false is required so Liquibase sends the whole
-- dollar-quoted DO block to PostgreSQL as one statement instead of splitting
-- it on the semicolons inside the PL/pgSQL body.
-- ============================================================================

DO $$
DECLARE
    booking_overlaps TEXT;
    availability_overlaps TEXT;
BEGIN
    -- ── bookings: PENDING / CONFIRMED only ────────────────────────────────────
    SELECT string_agg(
               format('booking %s property=%s [%s -> %s) status=%s',
                      a.id, a.property_id, a.check_in_date, a.check_out_date, a.status),
               E'\n  ')
      INTO booking_overlaps
      FROM bookings a
      JOIN bookings b
        ON a.property_id = b.property_id
       AND a.id <> b.id
       AND a.check_in_date < b.check_out_date
       AND a.check_out_date > b.check_in_date
     WHERE a.status IN ('PENDING', 'CONFIRMED')
       AND b.status IN ('PENDING', 'CONFIRMED');

    IF booking_overlaps IS NOT NULL THEN
        RAISE EXCEPTION USING
            MESSAGE = 'V014 aborted: existing overlapping PENDING/CONFIRMED bookings found:'
                      || E'\n  ' || booking_overlaps
                      || E'\nNo data was modified. Resolve these overlaps manually, then re-run the migration.';
    END IF;

    -- ── property_availability: every row reserves inventory ──────────────────
    SELECT string_agg(
               format('availability %s property=%s [%s -> %s) reason=%s',
                      a.id, a.property_id, a.start_date, a.end_date, a.reason),
               E'\n  ')
      INTO availability_overlaps
      FROM property_availability a
      JOIN property_availability b
        ON a.property_id = b.property_id
       AND a.id <> b.id
       AND a.start_date < b.end_date
       AND a.end_date > b.start_date;

    IF availability_overlaps IS NOT NULL THEN
        RAISE EXCEPTION USING
            MESSAGE = 'V014 aborted: existing overlapping property_availability rows found:'
                      || E'\n  ' || availability_overlaps
                      || E'\nNo data was modified. Resolve these overlaps manually, then re-run the migration.';
    END IF;

    RAISE NOTICE 'V014 pre-check passed: no existing overlapping reservations found.';
END
$$;


-- changeset staynest:V014-booking-overlap-exclusion id:014-booking-overlap-exclusion
-- ============================================================================
-- btree_gist supplies the GiST operator class for the UUID (property_id)
-- equality operator, so property_id and the date range can live in one
-- exclusion constraint.
--
-- The constraint is PARTIAL (WHERE status IN ('PENDING','CONFIRMED')) so that
-- CANCELLED and COMPLETED bookings can be kept as historical records and must
-- not occupy any dates. This preserves the existing business rules exactly.
-- ============================================================================

CREATE EXTENSION IF NOT EXISTS btree_gist;

-- Bookings: no two inventory-holding bookings may overlap on the same property.
ALTER TABLE bookings
    ADD CONSTRAINT ex_bookings_property_dates_overlap
    EXCLUDE USING gist (
        property_id WITH =,
        daterange(check_in_date, check_out_date, '[)') WITH &&
    )
    WHERE (status IN ('PENDING', 'CONFIRMED'));

-- Availability blocks: these reserve inventory too (host blocks + BOOKED blocks),
-- so the same guarantee is required here. All reasons are covered because any
-- row in this table prevents another reservation covering the same dates.
ALTER TABLE property_availability
    ADD CONSTRAINT ex_property_availability_dates_overlap
    EXCLUDE USING gist (
        property_id WITH =,
        daterange(start_date, end_date, '[)') WITH &&
    );

-- ============================================================================
-- INDEXING NOTE
--
-- The two GiST indexes created implicitly by the exclusion constraints above
-- already index (property_id, <date range>) and are what the engine uses to
-- detect conflicts, so they make the existing B-tree
--     idx_bookings_dates (property_id, check_in_date, check_out_date)
--     idx_property_availability_dates (property_id, start_date, end_date)
-- largely redundant for overlap checks.
--
-- Those B-tree indexes are intentionally NOT dropped here: they are declared in
-- V002/V004 and other queries (availability calendar, booking history) still
-- use them, and removing pre-existing indexes is out of scope for this phase.
-- No new index is created, so no duplicate index is introduced.
-- ============================================================================

-- rollback
-- ALTER TABLE property_availability DROP CONSTRAINT ex_property_availability_dates_overlap;
-- ALTER TABLE bookings            DROP CONSTRAINT ex_bookings_property_dates_overlap;
