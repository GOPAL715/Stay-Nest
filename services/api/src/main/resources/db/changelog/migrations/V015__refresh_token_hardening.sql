-- liquibase formatted sql

-- ============================================================================
-- Phase 3 — Authentication / session hardening.
--
-- Extends the EXISTING refresh_tokens table (created in V001) rather than
-- introducing a parallel session table, so historical rows and the existing
-- unique constraints stay meaningful.
--
-- Adds:
--   token_hash    cryptographic hash of the refresh token (never the raw value)
--   family_id     rotation family — lets us detect token reuse
--   replaced_by   successor token in the rotation chain (audit trail)
--   revoked_at    when the session was revoked (auditability)
--
-- Existing rows are backfilled: their raw token value is hashed into
-- token_hash and each is placed in its own family, so already-issued sessions
-- keep working across the upgrade. No data is deleted.
-- ============================================================================


-- changeset staynest:V015-refresh-token-hardening-columns id:015-refresh-token-hardening-columns
ALTER TABLE refresh_tokens
    ADD COLUMN IF NOT EXISTS token_hash VARCHAR(64),
    ADD COLUMN IF NOT EXISTS family_id UUID,
    ADD COLUMN IF NOT EXISTS replaced_by UUID,
    ADD COLUMN IF NOT EXISTS revoked_at TIMESTAMP WITH TIME ZONE;
-- New sessions store ONLY token_hash; the raw token is never persisted.
-- The legacy `token` column is therefore relaxed to nullable. Existing rows
-- keep their value, so nothing is lost and pre-V015 sessions still resolve.
ALTER TABLE refresh_tokens
    ALTER COLUMN token DROP NOT NULL;

-- Lookup index for the hot path: presented token -> stored hash.
CREATE INDEX IF NOT EXISTS idx_refresh_tokens_token_hash ON refresh_tokens (token_hash);

-- Rotation-family lookups (reuse detection revokes a whole family).
CREATE INDEX IF NOT EXISTS idx_refresh_tokens_family_id ON refresh_tokens (family_id);


-- changeset staynest:V015-refresh-token-backfill id:015-refresh-token-backfill
-- Backfill existing sessions so the migration is non-destructive.
--
-- Uses the built-in md5() rather than pgcrypto's digest() to avoid adding a
-- database extension. That is safe HERE SPECIFICALLY because this is a
-- one-time, server-side backfill of already-issued 128-bit UUID tokens: it
-- never runs at request time, and it is not the algorithm protecting new
-- sessions. New sessions are hashed at runtime with a keyed HMAC-SHA-256
-- (see RefreshTokenHasher), which is what actually resists offline cracking.
--
-- Pre-V015 rows are looked up by their raw `token` value (see
-- AuthServiceImpl.findRefreshToken's legacy fallback), so the backfilled hash
-- only needs to be a stable fingerprint — not a security boundary.
--
-- Each pre-existing row becomes its own family: they were issued before
-- families existed and cannot be linked, so they are treated independently
-- rather than being incorrectly grouped.
UPDATE refresh_tokens
SET token_hash = md5(token),
    family_id  = id
WHERE token_hash IS NULL;

-- rollback
-- DROP INDEX IF EXISTS idx_refresh_tokens_family_id;
-- DROP INDEX IF EXISTS idx_refresh_tokens_token_hash;
-- ALTER TABLE refresh_tokens
--     DROP COLUMN IF EXISTS revoked_at,
--     DROP COLUMN IF EXISTS replaced_by,
--     DROP COLUMN IF EXISTS family_id,
--     DROP COLUMN IF EXISTS token_hash;
