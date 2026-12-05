# Sources

A reader lists what exists, a parser reads what's inside each source, and a splitter cuts it into chunks.

## Readers

### Files in a folder

`FileSystemSourceReader` lists the files in a folder and its subfolders:

```java
SourceReader reader = FileSystemSourceReader.builder(Path.of("docs"))
    .include("**/*.md", "**/*.txt")
    .exclude("drafts/**")
    .build();
```

- **Source id**: the path relative to the folder, with `/` on every operating system, such as `install/linux.md`.
- **Version**: the last-modified time and size, so `INCREMENTAL` can skip a file without opening it. Saving a file updates its time, so ordinary edits are seen. Only a change that keeps both is missed: a same-size edit whose old timestamp is put back, by `touch -r` or a sync tool that copies timestamps. If your files change that way, pass your own sources with no version, so the content hash decides.
- **Content type**: none; parsers go by the extension.

Patterns are globs on the relative path; `**/*.md` also matches files at the top level.
Symbolic links inside the folder are skipped.
A missing folder fails the run; a subfolder that can't be read is skipped and the listing reports itself incomplete, so `FULL` won't delete anything that run.
A folder excluded as a whole, with a pattern ending in `/**` such as `drafts/**`, isn't read at all, so it doesn't count.
An unreadable folder that is merely outside your include patterns still does: exclude it explicitly.

### Sources you build yourself

```java
List<DocumentSource> sources = List.of(
    DocumentSource.of(new ClassPathResource("faq/billing.md"), "faq/billing.md"),
    DocumentSource.of(UrlResource.from("https://example.com/terms.txt"), "terms.txt"));

ingestor.ingest(sources);
```

Pick source ids that stay the same from run to run and differ between sources.
Use the `DocumentSource` constructor to also set a version, a content type or metadata.

### Spring Integration

`MessageSourceReader` reads from a Spring Integration adapter that delivers files or input streams, tested with SFTP, S3 and local folders; see [Spring Integration](spring-integration.md).

### Writing a reader

`SourceReader.read()` returns a `SourceListing`, which you can make with `SourceListing.of(sources, complete)`.
Only report `complete` when the listing really covers everything; `FULL` deletes whatever is missing from a complete listing.

## Parsers

A parser reads a source once into a `ParsedDocument`: blocks of text plus a SHA-256 hash of the bytes it read.
The same bytes always give the same result.

- **`TextDocumentParser`** reads `text/plain`. Each paragraph becomes a block. It reads UTF-8 unless given another charset, and fails on invalid bytes instead of storing garbled text.
- **`MarkdownDocumentParser`**, in `spring-ai-ingestion-markdown`, reads `text/markdown`. Headings, paragraphs, list items and code become blocks, each with the headings it sits under. Links keep their text and drop the URL; HTML and horizontal rules are dropped; front matter and tables are read as ordinary text.
- **`CompositeDocumentParser`** gives each source to the first parser that supports it, by content type or else by file extension, with an optional fallback:

```java
DocumentParser parser = new CompositeDocumentParser(
        List.of(new MarkdownDocumentParser(), new TextDocumentParser()));
```

To write a parser, implement `DocumentParser`, and `Fingerprintable` if you use `INCREMENTAL` or `FULL`.
Files without a declared content type, such as those from `FileSystemSourceReader`, are routed by extension, and only `.md`, `.markdown` and `.txt` are known; a parser for other extensions must override `supports(...)`.
For a text format, `SourceText.read(source, charset)` reads the text strictly and hashes the bytes, and `ParsedDocument.of(...)` sets the content type; the ingestor adds `source` and `source_id`.
Give blocks text with `\n` line breaks only: the splitter keeps code lines whole by looking for `\n`.

## The splitter

`TokenSplitter` is the default:

```java
DocumentSplitter splitter = TokenSplitter.builder()
    .chunkSize(400)       // default 512
    .chunkOverlap(50)     // default 64; 0 turns it off
    .build();
```

- Whole blocks are packed into a chunk, in order, as long as it stays within the limit.
- A block too big on its own is cut, preferring sentence ends, into pieces that overlap by up to `chunkOverlap` tokens. Code is cut only between lines.
- No text is dropped and no character is broken.

Tokens are counted with `cl100k_base`, OpenAI's encoding; leave some room below your model's input limit.
Sentence ends are `.`, `?`, `!` and line breaks for now.

## The embedder

The `Embedder` sends chunks in batches of up to 7,372 tokens and 96 chunks; change that with `maxTokensPerBatch(...)` and `maxChunksPerBatch(...)`.

Vectors you already have, such as ones cached from an earlier run, can skip the model through `suppliedVectors(...)`.
It is asked for each chunk and returns that chunk's vector, or `null` to have the model embed it:

```java
Embedder embedder = Embedder.builder(embeddingModel)
    .suppliedVectors(chunk -> cache.get(embeddingModel.getEmbeddingContent(chunk)))
    .build();
```

Supply only vectors made by the same model with the same settings: the embedder can't tell vectors of two models apart, and mixing them makes search meaningless.
Key a cache by the text the model embeds, which may include metadata, not just the chunk text.
A supplied vector that is empty, not finite, or of another size than the others stops the run.
