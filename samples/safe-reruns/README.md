# Safe re-runs

Ingest a folder of twelve Markdown pages, a made-up product handbook, into pgvector, then run it again and again.
Unchanged pages are skipped, edited pages are replaced, and deleted pages are removed, with nothing duplicated.

## What you need

- JDK 17.0.19 or newer, and Docker running.
- Network access on the first run, to download a small local embedding model (about 90 MB) into `~/.cache/spring-ai-ingestion-samples/onnx`.
  No account or API key is needed.

## Run it

Install the library from the repository root, then start from the original pages and a fresh database:

```bash
./mvnw install -DskipTests -DskipITs
cd samples/safe-reruns
git checkout -- docs && docker compose down
alias run='../../mvnw -q spring-boot:run -Dspring-boot.run.arguments=--sample.cleanup-mode=full'
```

Spring Boot starts pgvector from `compose.yaml` and keeps it between runs, so each run sees what the one before wrote.
The outputs below show only the lines that matter at each step.

**1. First run.** Every page is new.

```
run
  pages seen: 12, pages written: 12, chunks written: 26
  added: 12, updated: 0, unchanged: 0
Rows in the store: 26
```

**2. Run again.** Nothing changed, so nothing is opened, embedded or written.

```
run
  added: 0, updated: 0, unchanged: 12
Rows in the store: 26
```

**3. Edit a page.** In `docs/billing.md`, change "on the first of each month" to "on the third working day of each month".

```
run
  added: 0, updated: 1, unchanged: 11
```

**4. Delete a page.** Its chunks are removed from the store and from search.

```
rm docs/limits.md
run
  absent: 1, deleted: 1, deletion by absence: RAN
Rows in the store: 24
```

**5. Empty the folder by mistake.** More than half the pages would go, so the guard keeps them all.

```
mkdir -p /tmp/empty
../../mvnw -q spring-boot:run -Dspring-boot.run.arguments="--sample.cleanup-mode=full --sample.docs=/tmp/empty"
  absent: 11, deleted: 0, deletion by absence: GUARD_TRIPPED
```

Add `--sample.max-deletion-share=1.0` when a large deletion is intended.

To clean up, run `git checkout -- docs && docker compose down`.

## Other modes

`sample.cleanup-mode` also accepts `replace-source`, which replaces edited pages with no state table but embeds every page on every run, and `incremental`, which skips unchanged pages but leaves deleted ones in place.
Start from a fresh database (`docker compose down`) when switching modes.
Add `--sample.query=limits` to any run to search the store afterwards.

## How it works

Everything is wired by hand in [`IngestionConfiguration`](src/main/java/org/springframework/ai/ingestion/samples/safereruns/IngestionConfiguration.java): a folder reader, the Markdown parser, a splitter with small chunks so short pages still make several, the local embedding model, pgvector in a table named `safe_reruns`, and JDBC state for `incremental` and `full`.

To look at the stored chunks while the database is running:

```bash
docker compose exec pgvector psql -U ingestion -c "select metadata->>'source_id', count(*) from safe_reruns group by 1 order by 1"
```
