-- Access lifecycle: every person has access until a date; the owner has none (NULL = no limit).
ALTER TABLE platform_identity ADD COLUMN is_owner boolean NOT NULL DEFAULT false;
ALTER TABLE platform_identity ADD COLUMN access_until timestamptz;
-- Smallest "days left" reminder already sent for the current access_until; NULL after each extension.
ALTER TABLE platform_identity ADD COLUMN reminded_at_days integer;

UPDATE platform_identity SET access_until = now() + interval '6 months';

ALTER TABLE platform_identity ADD CONSTRAINT owner_has_no_end CHECK (NOT is_owner OR access_until IS NULL);
ALTER TABLE platform_identity ADD CONSTRAINT others_have_an_end CHECK (is_owner OR access_until IS NOT NULL);
-- One owner per platform.
CREATE UNIQUE INDEX one_owner ON platform_identity (is_owner) WHERE is_owner;
