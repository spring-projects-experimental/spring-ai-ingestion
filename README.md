# Spring AI Ingestion

[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](https://opensource.org/licenses/Apache-2.0)
[![Java Version](https://img.shields.io/badge/Java-17%2B-orange)](https://www.oracle.com/java/technologies/javase/jdk17-archive-downloads.html)

Spring AI Ingestion keeps a vector store in step with the documents it was built from.
Run it as often as you like: unchanged files are skipped, edited files are replaced, and files deleted from a folder are removed, with nothing duplicated along the way.

It is an incubating, experimental project built on [Spring AI](https://docs.spring.io/spring-ai/reference/); nothing is released yet.

## Why this project

Spring AI's ETL classes make a one-off load short and readable:

```java
vectorStore.add(splitter.apply(reader.get()));
```

Jobs that run again and again, every night or whenever files change, need a few more things: a stable name for each file, a stable id for each chunk, a record of what the last run wrote, and a safe way to remove the chunks of edited and deleted files.
Spring AI 2.1 provides the building blocks, such as `VectorStore.upsert`.
This project puts them together and tests them against real stores.

## What it looks like

```java
VectorStoreIngestor ingestor = VectorStoreIngestor.builder()
    .scope(IngestionScope.of("handbook"))
    .reader(FileSystemSourceReader.builder(Path.of("docs")).include("**/*.md", "**/*.markdown").build())
    .parser(new MarkdownDocumentParser())
    .embedder(Embedder.builder(embeddingModel).build())
    .vectorStore(vectorStore)                                   // pgvector, Qdrant, Redis or Elasticsearch
    .cleanupMode(CleanupMode.INCREMENTAL)                       // skip what didn't change
    .stateRepository(new JdbcIngestionStateRepository(jdbcTemplate))
    .vectorSpace(VectorSpace.of("all-MiniLM-L6-v2", 384))      // never mix two embedding models
    .build();

IngestionResult result = ingestor.ingest();
```

Run it again after editing one page of a twelve-page handbook, and only that page is read, embedded and written:

```java
result.sourcesUpdated();     // 1
result.sourcesUnchanged();   // 11, not opened, not embedded
result.chunksWritten();      // only that page's chunks
```

What every run guarantees:

- A chunk gets the same id on every run, so writing it again replaces it.
- New chunks are written before old ones are deleted, so a crash leaves extra rows until the next run, never a gap in search.
- A file that fails keeps its last good chunks, and a skip policy decides whether the run goes on.
- The result says what happened: sources added, updated, unchanged, deleted and failed, and the embedding tokens used.

## How it works

```
SourceReader → DocumentParser → DocumentSplitter → Embedder → VectorStore.upsert → cleanup
  "what exists"   "what's inside"   "cut into chunks"  "vectors"   "replace by id"     "remove stale"
                       └──────────── IngestionStateRepository: skip what didn't change ────────────┘
```

| Type | Role |
|---|---|
| `SourceReader`, `SourceListing` | List what exists, each as a `DocumentSource` with a stable `sourceId` and a cheap `version`, and say whether the listing is complete |
| `DocumentParser`, `ParsedDocument` | Turn bytes into structured blocks (headings, paragraphs, code) and hash the exact bytes read |
| `TokenSplitter` | Pack whole blocks into token-sized chunks, cutting inside a block only when it is too big |
| `Embedder` | Embed chunks in batches, pair each chunk with its own vector, and report token usage |
| `VectorStoreIngestor` | Run the pipeline: stable chunk ids, lineage metadata, write, clean up, report an `IngestionResult` |
| `CleanupMode` | Choose how much the ingestor cleans up (below) |
| `IngestionStateRepository` | Remember each source's version, hashes and chunk ids between runs: in memory or PostgreSQL |
| `MessageSourceReader` | Read files from a Spring Integration file adapter: SFTP, S3 or a local folder |

### Cleanup modes

| Mode | What it does | Needs |
|---|---|---|
| `NONE` | Write chunks with stable ids, never delete | pgvector, Qdrant, Redis or Elasticsearch |
| `REPLACE_SOURCE` | Delete each file's old chunks after writing its new ones; no state, so every file is embedded every run | pgvector, Qdrant or Redis |
| `INCREMENTAL` | Remember each file, so unchanged files are skipped and edits replace their old chunks; delete named sources with `delete(sourceIds)` | pgvector, Qdrant, Redis or Elasticsearch; a state repository and a vector space |
| `FULL` | Also delete sources missing from a complete listing, unless more than half the remembered sources would go | as `INCREMENTAL` |

See [Cleanup Modes](docs/cleanup-modes.md) for which one to use.

## Modules

All modules use the `org.springframework.experimental.ai` group id.

| Artifact | Content |
|---|---|
| `spring-ai-ingestion` | Readers, parsers, the splitter, the embedder and the ingestor, under `org.springframework.ai.ingestion` |
| `spring-ai-ingestion-markdown` | `MarkdownDocumentParser`, which keeps headings, lists and code blocks |
| `spring-ai-ingestion-jdbc` | `JdbcIngestionStateRepository`, ingestion state in PostgreSQL |
| `spring-ai-ingestion-spring-integration` | `MessageSourceReader` and `DeletionAwareFileListFilter`, for SFTP, S3 and watched folders |
| `spring-ai-ingestion-bom` | Versions of all of the above |

## Getting started

Nothing is published yet, so install the library locally first:

```bash
./mvnw install -DskipTests -DskipITs
```

Then import the Spring AI and Spring AI Ingestion BOMs and add the modules you need:

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>org.springframework.ai</groupId>
            <artifactId>spring-ai-bom</artifactId>
            <version>2.1.0</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
        <dependency>
            <groupId>org.springframework.experimental.ai</groupId>
            <artifactId>spring-ai-ingestion-bom</artifactId>
            <version>0.1.0-SNAPSHOT</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency>
        <groupId>org.springframework.experimental.ai</groupId>
        <artifactId>spring-ai-ingestion</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springframework.experimental.ai</groupId>
        <artifactId>spring-ai-ingestion-markdown</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springframework.experimental.ai</groupId>
        <artifactId>spring-ai-ingestion-jdbc</artifactId>
    </dependency>
</dependencies>
```

## Samples

Each sample is a small Spring Boot application with its own README.

| Sample | Shows |
|---|---|
| [`safe-reruns`](samples/safe-reruns/README.md) | A Markdown handbook in pgvector: edits, unchanged restarts and deleted pages, under `REPLACE_SOURCE`, `INCREMENTAL` or `FULL` |
| [`sftp-ingestion`](samples/sftp-ingestion/README.md) | Pulling files from SFTP through Spring Integration, with persistent state and explicit deletion |

## Documentation

Start with the [documentation overview](docs/index.md), then [How It Works](docs/how-it-works.md) and [Cleanup Modes](docs/cleanup-modes.md).

## Building

The build needs Java 17.0.19 or newer.

```bash
./mvnw clean verify               # build, all checks, unit and integration tests
./mvnw clean verify -DskipITs     # skip the integration tests
```

The integration tests use Testcontainers, so they need Docker, and no API keys.
To skip them use `-DskipITs`; `-DskipTests` on its own still runs them.
Local builds format the code; to only check formatting, add `-P'!format-apply,format-check'`.

## Feedback

This project is at an early stage, and we'd like to hear how it works for you.
Questions, ideas and use cases are welcome in [this discussion](https://github.com/spring-projects-experimental/spring-ai-ingestion/discussions/1), and bugs can go in an issue.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

Apache License 2.0.
