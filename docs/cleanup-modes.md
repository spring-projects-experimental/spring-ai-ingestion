# Cleanup Modes

The cleanup mode decides what the ingestor does about chunks that earlier runs wrote.

| Mode | What a re-run does | Needs |
|---|---|---|
| `NONE` (default) | Writes chunks with stable ids, never deletes | pgvector, Qdrant, Redis or Elasticsearch |
| `REPLACE_SOURCE` | Also deletes each source's old chunks after writing its new ones | pgvector, Qdrant or Redis |
| `INCREMENTAL` | Also remembers each source and skips unchanged ones | pgvector, Qdrant, Redis or Elasticsearch; a state repository and a vector space |
| `FULL` | Also deletes sources missing from a complete listing, within a guard | pgvector, Qdrant, Redis or Elasticsearch; a state repository and a vector space |

Which one to use:

- **`INCREMENTAL`** with [JDBC state](jdbc-state.md) suits most jobs: unchanged files cost nothing, and edits replace their old chunks.
- **`FULL`** when the reader sees everything in the scope, such as a local folder, and deleted files should leave search on their own.
- **`REPLACE_SOURCE`** when you don't want a state table and can afford to embed every file on every run.

Run 1 ingests `a.md` and `b.md`.
Before run 2, `a.md` is edited and `b.md` is deleted:

| After run 2 | `a.md` | `b.md` | Embedded in run 2 |
|---|---|---|---|
| `NONE` | New chunks, plus the old chunks of any text that changed | Kept | Every file |
| `REPLACE_SOURCE` | New chunks only | Kept | Every file |
| `INCREMENTAL` | New chunks only | Kept, unless you call `delete(List.of("b.md"))` | Only `a.md` |
| `FULL` | New chunks only | Removed | Only `a.md` |

Start each scope on an empty index when you use a cleanup mode, and keep one mode per scope.
Mixing modes in one scope is unsupported: `REPLACE_SOURCE`, for example, also deletes chunks an earlier `NONE` run wrote for the same source.
Chunks written by other tools are not recognized and are never cleaned up.

## New versions of a document

The ingestor replaces chunks by source id, so how you store versions decides what happens to the old one.
If version 2 of a policy replaces version 1 under the same id, such as the same file path, ingesting it replaces version 1's chunks under every mode except `NONE`.
If version 2 arrives as a new file next to version 1, it is a new source, and version 1 stays searchable until you delete its file and run `FULL`, or delete it by id under `INCREMENTAL` or `FULL` (see [Delete named sources](#delete-named-sources)).
Overlapping content in two different sources is not detected; both stay.

## NONE

Chunks get stable ids, so unchanged text is replaced rather than duplicated.
Nothing is ever deleted.

## REPLACE_SOURCE

For each source, the ingestor writes the new chunks, then deletes that source's chunks from earlier runs with a metadata filter: `parent_document_id` is the source's id and `ingestion_run_id` is not this run.
There is no state table, so every source is read and embedded again on every run, and a deleted file is never noticed.

- On Redis, declare `parent_document_id` and `ingestion_run_id` as tag fields when the index is created.
- On pgvector, a GIN index on `(metadata::jsonb) jsonb_path_ops` speeds up the delete on large tables.
- A source id may appear only once per run.

## INCREMENTAL

A state repository remembers each source's version, content hash, metadata, pipeline fingerprint and chunk ids.
On the next run a source is unchanged, and skipped, when its metadata and the parser and splitter settings are the same as last time and its version matches; a file is then not even opened.
Otherwise it is parsed, and still unchanged if its content hash matches.
A changed source is written again in full, and its chunks that are gone are deleted by id.
The ingestor in [Build an ingestor](index.md#build-an-ingestor) uses this mode.

- **State.** Use [`JdbcIngestionStateRepository`](jdbc-state.md) to survive restarts; `InMemoryIngestionStateRepository` suits tests.
- **Vector space.** Declare the embedding model's name and vector size. A run stops before writing if the model's vectors have another size than declared. A run with a different vector space than the scope's stops before writing anything: use a new scope and store for a new model, then switch searches over. The ingestor can't see which model an `EmbeddingModel` really calls, so change the name for a new model version or options too, even when the size stays the same; otherwise old and new vectors mix.
- **Settings changes.** Changing the parser or splitter settings changes their fingerprint, and every source is written again on the next run. Custom parsers and splitters must implement `Fingerprintable`.
- **Metadata** must be text, numbers, booleans, dates, or lists and maps of those, so a change can be detected. Use lists rather than arrays for values that should reach the embedding model: Spring AI's content formatter turns an array into an object name, not its items.
- **Interrupted runs.** A source is saved as unfinished before the store changes; the next run writes it again in full and removes the leftovers.
- **Deleted files** stay in the store until you delete them by id (below), or use `FULL`.

## FULL

`FULL` does everything `INCREMENTAL` does, then deletes the sources the state repository remembers but this run's listing did not include.
Add `.cleanupMode(CleanupMode.FULL)` to the builder above.

Two safety nets apply:

- **A complete listing.** Absence cleanup only runs after a `SourceListing` that reports itself complete, and closes without error. A folder that could not be read in full reports incomplete. A plain `List` passed to `ingest(...)` never counts as complete; use `SourceListing.of(sources, true)` to declare it. Under `FULL` the ingestor closes a listing you pass to `ingest(...)`, so don't close it again yourself.
- **A deletion limit.** By default no run deletes more than half the remembered sources; above that, nothing is deleted and the result says `GUARD_TRIPPED`. Set `.maxDeletionShare(1.0)` for an intended large deletion, or `0.0` to never delete by absence.

The scope is the deletion boundary: the listing must cover everything in the scope.
Give each folder, or each set of include and exclude patterns, its own scope.
Spring Integration listings of SFTP and S3 cannot prove they are complete, so there `FULL` behaves like `INCREMENTAL`.

### Read the deletion result

| `deletionByAbsence()` | Meaning |
|---|---|
| `NOT_REQUESTED` | Another mode, or an explicit `delete(...)` call |
| `RAN` | Cleanup ran; `sourcesAbsent()` sources were deleted |
| `INCOMPLETE_LISTING` | The listing wasn't complete, so nothing was counted or deleted |
| `GUARD_TRIPPED` | `sourcesAbsent()` sources are missing, but the limit kept them all |

## Delete named sources

When your application knows a source was removed, delete it by the source id used for ingestion, under `INCREMENTAL` or `FULL`:

```java
IngestionResult result = ingestor.delete(List.of("guides/travel.md"));
```

Its chunks and its state record are removed; the original file is not touched.
Unknown and repeated ids are harmless.
The deletion limit does not apply.
A failure stops the call; repeating it with the same ids finishes the job.

## Operating rules

- Run only one ingestion or deletion at a time per scope; the library does not lock.
- Keep the scope, state repository and vector store together across runs.
- To reprocess every source, delete the scope's rows from both state tables and clear its chunks, or start a new scope.
