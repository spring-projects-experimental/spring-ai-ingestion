-- What the ingestor remembers about each source it wrote under CleanupMode.INCREMENTAL or FULL.
-- One row per scope and source id; see IngestionRecord for what each column means.
-- id hashes the length-prefixed scope and source id with SHA-256; scope_key hashes
-- only the length-prefixed scope. Both fit the indexes even when the names are long.
-- The full scope and source id are retained, and scope lookups also match the full name.
CREATE TABLE IF NOT EXISTS AI_INGESTION_RECORD (
    id                   VARCHAR(64)  NOT NULL PRIMARY KEY,
    scope_key            VARCHAR(64)  NOT NULL,
    scope                TEXT         NOT NULL,
    source_id            TEXT         NOT NULL,
    version              TEXT,
    content_hash         TEXT         NOT NULL,
    metadata_hash        TEXT         NOT NULL,
    pipeline_fingerprint TEXT         NOT NULL,
    chunk_ids            TEXT[]       NOT NULL,
    pending_chunk_ids    TEXT[]       NOT NULL,
    finished             BOOLEAN      NOT NULL,
    run_id               TEXT         NOT NULL,
    updated_at           TIMESTAMPTZ  NOT NULL
);

-- Find all records in one scope without indexing its potentially long name.
CREATE INDEX IF NOT EXISTS AI_INGESTION_RECORD_SCOPE_IDX ON AI_INGESTION_RECORD (scope_key);

-- The embedding model and vector size each scope was written with, keyed the same way.
CREATE TABLE IF NOT EXISTS AI_INGESTION_VECTOR_SPACE (
    id          VARCHAR(64)  NOT NULL PRIMARY KEY,
    scope       TEXT         NOT NULL,
    model       TEXT         NOT NULL,
    dimensions  INTEGER      NOT NULL
);
