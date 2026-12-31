-- PostgreSQL. Run with ON_ERROR_STOP against the intended Wildbook schema.
-- Take and verify a backup first. See mobile.md for the rollout order.
BEGIN;
SET LOCAL lock_timeout = '5s';

ALTER TABLE "ENCOUNTER"
    ADD COLUMN IF NOT EXISTS "MOBILEORIGINATORID" varchar(64),
    ADD COLUMN IF NOT EXISTS "MOBILEREVIEWERID" varchar(64);
ALTER TABLE "ANNOTATION"
    ADD COLUMN IF NOT EXISTS "MOBILEHELDBY" varchar(64),
    ADD COLUMN IF NOT EXISTS "MOBILEMATCHINTENT" boolean;

-- IF NOT EXISTS alone would silently accept a different column or default.
DO $verify$
DECLARE
    expected record;
BEGIN
    FOR expected IN SELECT * FROM (VALUES
        ('"ENCOUNTER"'::regclass, 'MOBILEORIGINATORID', 'character varying(64)'),
        ('"ENCOUNTER"'::regclass, 'MOBILEREVIEWERID', 'character varying(64)'),
        ('"ANNOTATION"'::regclass, 'MOBILEHELDBY', 'character varying(64)'),
        ('"ANNOTATION"'::regclass, 'MOBILEMATCHINTENT', 'boolean')
    ) AS cols(rel, col, typ)
    LOOP
        IF NOT EXISTS (
            SELECT 1 FROM pg_attribute
            WHERE attrelid = expected.rel AND attname = expected.col
              AND format_type(atttypid, atttypmod) = expected.typ
              AND NOT attisdropped AND NOT attnotnull AND NOT atthasdef
        ) THEN
            RAISE EXCEPTION 'Unexpected definition for %.%', expected.rel, expected.col;
        END IF;
    END LOOP;
END
$verify$;
COMMIT;
