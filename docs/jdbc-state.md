# JDBC State

`JdbcIngestionStateRepository` keeps ingestion state in PostgreSQL, so `INCREMENTAL` and `FULL` still skip unchanged sources after a restart.
The state can share pgvector's database or live in its own; only PostgreSQL is supported for now.

```xml
<dependency>
    <groupId>org.springframework.experimental.ai</groupId>
    <artifactId>spring-ai-ingestion-jdbc</artifactId>
</dependency>
```

Your application supplies the PostgreSQL driver and a `DataSource`.

## Create the tables

The library never creates tables for you.
Run the bundled script once, or copy it into your own migrations:

```java
new ResourceDatabasePopulator(new ClassPathResource(JdbcIngestionStateRepository.POSTGRESQL_SCHEMA))
    .execute(dataSource);

IngestionStateRepository stateRepository = new JdbcIngestionStateRepository(new JdbcTemplate(dataSource));
```

| Table | Keeps |
|---|---|
| `AI_INGESTION_RECORD` | Each source's version, hashes, fingerprint, chunk ids and whether its last write finished |
| `AI_INGESTION_VECTOR_SPACE` | The embedding model and vector size of each scope |

## Transactions

Run ingestion and deletion outside a Spring transaction, on connections with auto-commit on, as a connection pool gives by default.
The repository refuses to save inside a transaction: the vector store writes outside it, so a rollback would bring back state that no longer matches the store.
Each save is a single statement, committed before the ingestor changes the store.

A state failure stops the run at `IngestionStage.STATE`; the skip policy never covers it.
Keep the state as long as you keep the vectors: it holds the chunk ids needed for cleanup.
