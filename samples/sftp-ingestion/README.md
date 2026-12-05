# SFTP ingestion

Pull text files from an SFTP server into pgvector through Spring Integration, skip unchanged files on later runs, and delete a removed file by name.
It uses JDBC ingestion state and a small local embedding model, so no API keys are needed.

## What you need

- JDK 17.0.19 or newer, and Docker with Compose.
  The pinned SFTP image is amd64, so ARM hosts need Docker emulation.
- Network access on the first run, to download the embedding model (about 90 MB) into `~/.cache/spring-ai-ingestion-samples/onnx`.

## Run it

From the repository root:

```bash
./mvnw install -DskipTests -DskipITs
cd samples/sftp-ingestion
mkdir -p files && cp fixtures/*.txt files/
docker compose up -d --wait
../../mvnw package -DskipTests
java -jar target/sftp-ingestion.jar
```

The `files/` folder is served by the SFTP server as `/docs`.
The first run ingests all three files:

```
seen=3 added=3 updated=0 unchanged=0 deleted=0 chunks=3 failed=0
```

**Run again.** The state is in PostgreSQL, so nothing is embedded again:

```bash
java -jar target/sftp-ingestion.jar
# seen=3 added=0 updated=0 unchanged=3 deleted=0 chunks=0 failed=0
```

**Edit a file.** Only that file is written again:

```bash
printf 'Annual leave now includes thirty paid vacation days.\n' > files/leave.txt
java -jar target/sftp-ingestion.jar
# ... updated=1 unchanged=2 ...
```

**Search:**

```bash
java -jar target/sftp-ingestion.jar --sample.action=search --sample.query="How do I request vacation?"
```

**Remove a file.** A remote listing can't prove it saw every file, so a missing file is not deleted on its own.
Delete it by its source id instead:

```bash
rm files/travel.txt
java -jar target/sftp-ingestion.jar --sample.action=delete --sample.delete=/docs/travel.txt
```

To clean up, run `docker compose down` and `rm -r files`.

## How it works

[`IngestionConfiguration`](src/main/java/org/springframework/ai/ingestion/samples/sftp/IngestionConfiguration.java) wires a Spring Integration `SftpStreamingMessageSource` into a `MessageSourceReader`.
Each file's source id is its remote path, such as `/docs/leave.txt`.
There is no version, so each file is read on every pass and its content hash decides whether it changed; a modified time and size would miss an edit that keeps both.
The ingestor runs in `INCREMENTAL` mode with JDBC state.

The sample accepts unknown SSH host keys and uses demonstration passwords; use verified host keys and real credentials for your own server.
