# How It Works

An ingestion run takes sources, turns each one into chunks, and writes the chunks to a vector store.

```mermaid
flowchart LR
    R[Reader] -->|sources| P[Parser]
    P -->|blocks| S[Splitter]
    S -->|chunks| I[Ids and metadata]
    I --> E[Embedder]
    E -->|chunks with vectors| V[(Vector store)]
```

- **Source**: one thing to ingest, such as a file. A `DocumentSource` holds the resource, a stable source id, a version that changes with the content, a content type, and metadata to copy onto every chunk.
- **Reader**: lists the sources of one run. You can also pass sources to `ingest(...)` yourself.
- **Parser**: reads a source into blocks and hashes the exact bytes it read.
- **Splitter**: packs blocks into token-sized chunks.
- **Embedder**: turns chunks into vectors with a Spring AI `EmbeddingModel`, checking that each chunk gets its own vector.
- **Ingestor**: `VectorStoreIngestor` runs all of this for each source, in order, and returns an `IngestionResult`.

## Scope

A scope names one body of content, such as `handbook`.
Every chunk is stored under its scope, and the scope is part of each chunk's id, so two scopes in one store never touch each other's chunks.
The scope is a single string; put a tenant or index in it if you need to, such as `acme/handbook`.
Keep it the same from run to run: a new scope makes every chunk new.

## Chunk ids

A chunk's id is a UUID made from the scope, the source id, a hash of the chunk's text, and how many identical chunks came before it in the same source.
The same text in the same source gets the same id on every run, so writing it again replaces it.
A repeated paragraph still gets its own id.
Renaming or moving a file gives it a new source id, and so new chunk ids.
The default id setup of pgvector, Qdrant and Redis takes UUIDs; a pgvector table set up for integer ids (`PgIdType.INTEGER`) can't.

## Metadata

The ingestor writes these keys on every chunk:

| Key | Holds |
|---|---|
| `source` | Where the content came from, such as a file path |
| `source_id` | The stable id of the source |
| `scope` | The scope the chunk was written under |
| `content_type` | The media type, such as `text/markdown` |
| `parent_document_id` | One id per source within its scope |
| `chunk_index`, `total_chunks` | The chunk's position, and the source's chunk count |
| `ingestion_run_id` | The run that wrote the chunk |

These keys are stored but never embedded, so a new run id never changes a vector.
Your own metadata from the `DocumentSource` is copied onto every chunk, and embedded or not depending on the embedding model's metadata mode.
You can set `source` and `content_type` yourself; the other keys always take the ingestor's value, because cleanup depends on them.

## The result

A run that finishes returns an `IngestionResult`:

- `sourcesSeen()`, `sourcesWritten()`, `chunksWritten()`: the sources the run looked at, the sources whose chunks it wrote, and how many chunks. Under `NONE` and `REPLACE_SOURCE`, `sourcesWritten()` is the only count of what was written.
- `sourcesAdded()`, `sourcesUpdated()`, `sourcesUnchanged()`: under `INCREMENTAL` and `FULL`.
- `sourcesDeleted()`, `sourcesAbsent()`, `deletionByAbsence()`: deletions; see [Cleanup Modes](cleanup-modes.md#read-the-deletion-result).
- `failures()`: sources skipped after a failure, with the step and the exception.
- `tokenUsage()`: the tokens the embedding model used.

## Failures

A failure of one source goes to the `SkipPolicy`: a file that cannot be read, parsed or split, or a chunk the embedder rejects for its content (no text, or too big for a batch).

- `SkipPolicy.never()`, the default, stops the run with an `IngestionException` naming the run, the source and the step.
- `SkipPolicy.always()` skips the source and goes on.
- `SkipPolicy.limit(n)` skips up to `n` sources, then stops.

A skipped source keeps its last good chunks.
A file that cannot be read counts even when the cause is a lost connection, so prefer `limit(n)` to `always()` for remote sources.
A failing embedding model, supplied-vectors lookup, vector store, cleanup or state repository always stops the run, since skipping would only hide it.
A run that stops returns no result; what it wrote before stopping stays written.

New chunks are always written before old ones are deleted.
A crash in between leaves extra rows until the next run, never a gap in search.
