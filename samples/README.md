# Samples

Each folder is a small Spring Boot application with its own README.
Samples are not part of the main build; install the library first, from the repository root:

```bash
./mvnw install -DskipTests -DskipITs
```

- [`safe-reruns`](safe-reruns/README.md): ingest a folder of Markdown pages into pgvector, run it again and again, and watch unchanged pages being skipped, edited pages replaced and deleted pages removed.
- [`sftp-ingestion`](sftp-ingestion/README.md): pull files from SFTP through Spring Integration, with persistent state and explicit deletion.
