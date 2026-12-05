# Spring AI Ingestion

Spring AI Ingestion keeps a vector store in step with the documents it was built from.
Run it as often as you like: unchanged files are skipped, edited files are replaced, and deleted files are removed, with nothing duplicated.

The project is incubating and experimental; nothing is released yet.

## Requirements

- Java 17.0.19 or newer, and Maven 3.9.1 or newer (the Maven wrapper is included).
- Spring AI `2.1.0`.
- A vector store that supports `upsert`: pgvector, Qdrant or Redis for any cleanup mode, Elasticsearch for every mode but `REPLACE_SOURCE`.

## Add the library

Nothing is published yet, so install it locally from the repository root:

```bash
./mvnw install -DskipTests -DskipITs
```

Then import both BOMs and add the modules you need, plus the Spring AI vector store and embedding model you use:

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

| Artifact | Content |
|---|---|
| `spring-ai-ingestion` | Readers, parsers, the splitter, the embedder and the ingestor |
| `spring-ai-ingestion-markdown` | The Markdown parser |
| `spring-ai-ingestion-jdbc` | [Ingestion state in PostgreSQL](jdbc-state.md) |
| `spring-ai-ingestion-spring-integration` | [Spring Integration sources](spring-integration.md): SFTP, S3, local folders |

## Build an ingestor

There is no auto-configuration yet, so build the ingestor yourself, for example as a bean:

```java
@Bean
VectorStoreIngestor ingestor(VectorStore vectorStore, EmbeddingModel embeddingModel, JdbcTemplate jdbcTemplate) {
    return VectorStoreIngestor.builder()
        .scope(IngestionScope.of("handbook"))
        .reader(FileSystemSourceReader.builder(Path.of("docs")).include("**/*.md").build())
        .parser(new MarkdownDocumentParser())
        .embedder(Embedder.builder(embeddingModel).build())
        .vectorStore(vectorStore)
        .cleanupMode(CleanupMode.INCREMENTAL)
        .stateRepository(new JdbcIngestionStateRepository(jdbcTemplate))
        .vectorSpace(VectorSpace.of("all-MiniLM-L6-v2", 384))
        .build();
}
```

- **`scope`** names the body of content. Every chunk is stored under it, so other content in the same store is never touched. Use one scope per folder.
- **`reader`** lists the files. A file's path relative to the folder, such as `guides/billing.md`, is its source id.
- **`parser`** reads a file into blocks: headings, paragraphs, lists, code.
- **The splitter** is not set, so the default `TokenSplitter` packs blocks into chunks of up to 512 tokens.
- **`embedder`** computes the vectors, in batches, before they are written with `upsert`.
- **`cleanupMode`** decides what happens to chunks of earlier runs; see [Cleanup Modes](cleanup-modes.md).
- **`stateRepository`** and **`vectorSpace`** let `INCREMENTAL` remember each file and never mix two embedding models in one scope. Create the [JDBC tables](jdbc-state.md) first.
- **`skipPolicy`**, not set here, decides whether a failed file stops the run: `SkipPolicy.never()` (the default), `always()` or `limit(n)`; see [How It Works](how-it-works.md#failures).

The ingestor recognizes pgvector, Qdrant, Redis and Elasticsearch by their class.
For a store wrapped in another class, say what it can do with `storeCapabilities(...)`.
On Redis, declare `parent_document_id` and `ingestion_run_id` as tag fields if you use `REPLACE_SOURCE`, which filters on them, and declare any other metadata key you want back in search results.
A Redis store built outside Spring needs `afterPropertiesSet()` before the first write, so its index exists.
In Spring AI 2.1.0 the Redis store logs a failed delete by id and carries on, so the ingestor isn't told about it: an edited file's old chunks, or a deleted file's chunks, could stay searchable while the state says they are gone. Watch the store's error log on Redis.

## Run it

```java
IngestionResult result = ingestor.ingest();
System.out.printf("added %d, updated %d, unchanged %d, failed %d%n",
        result.sourcesAdded(), result.sourcesUpdated(), result.sourcesUnchanged(), result.failed());
```

Run it again and nothing is duplicated; only changed files are embedded and written.
A file that fails stops the run with an `IngestionException` naming the file and the step, unless the skip policy says to skip it; see [How It Works](how-it-works.md#failures).
Run one ingestion at a time per scope.

## Current limits

- Only plain text and Markdown are parsed; other formats need a parser of your own.
- Sources are processed one at a time, and only one run may write a scope at a time; the library does not lock.
- There is no Spring Boot auto-configuration; you build the ingestor yourself.
- Spring Integration sources are tested with SFTP, S3 and local folders, not FTP or SMB, and their listings never count as complete.

## Next

- [How It Works](how-it-works.md): the pipeline, scopes, chunk ids, metadata and failures.
- [Cleanup Modes](cleanup-modes.md): replacing edits, skipping unchanged files, deleting removed ones.
- [Sources](sources.md): readers, parsers and the splitter.
- [JDBC State](jdbc-state.md) and [Spring Integration](spring-integration.md).
- [Moving from Spring AI's ETL Pipeline](migration.md).
- The samples in the repository: `samples/safe-reruns` and `samples/sftp-ingestion`.

## Feedback

The project is at an early stage, and we'd like to hear how it works for you.
Questions, ideas and use cases are welcome in [this discussion](https://github.com/spring-projects-experimental/spring-ai-ingestion/discussions/1), and bugs can go in an issue.
