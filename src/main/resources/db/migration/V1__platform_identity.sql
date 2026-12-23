CREATE TABLE platform_identity (
    identity_id  uuid PRIMARY KEY DEFAULT uuidv7(),
    subject_type text NOT NULL DEFAULT 'HUMAN' CHECK (subject_type IN ('HUMAN', 'MACHINE')),
    status       text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUSPENDED', 'CLOSED')),
    display_name text,
    created_at   timestamptz NOT NULL DEFAULT now()
);

-- Invariant 14: an external identity links to at most one Platform Identity, enforced by the key, not by code.
CREATE TABLE authentication_method (
    provider    text NOT NULL,
    subject     text NOT NULL,
    identity_id uuid NOT NULL REFERENCES platform_identity,
    linked_at   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (provider, subject)
);
