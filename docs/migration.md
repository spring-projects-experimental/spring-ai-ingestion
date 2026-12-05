# Moving from Spring AI's ETL Pipeline

A typical job with Spring AI's own classes:

```java
Resource[] files = new PathMatchingResourcePatternResolver().getResources("file:docs/**/*.md");
List<Document> documents = new MarkdownDocumentReader(List.of(files), MarkdownDocumentReaderConfig.defaultConfig()).get();
List<Document> chunks = TokenTextSplitter.builder().withChunkSize(512).build().apply(documents);
vectorStore.add(chunks);
```

The same job on the ingestor:

```java
VectorStoreIngestor ingestor = VectorStoreIngestor.builder()
    .scope(IngestionScope.of("handbook"))
    .reader(FileSystemSourceReader.builder(Path.of("docs")).include("**/*.md").build())
    .parser(new MarkdownDocumentParser())
    .splitter(TokenSplitter.builder().chunkSize(512).build())
    .embedder(Embedder.builder(embeddingModel).build())
    .vectorStore(vectorStore)
    .cleanupMode(CleanupMode.REPLACE_SOURCE)
    .build();

IngestionResult result = ingestor.ingest();
```

## What changes on the next run

| | Spring AI's ETL classes | The ingestor |
|---|---|---|
| Chunk ids | Random on every run | The same for the same text in the same file and scope |
| Running twice | Each run adds a new set of chunks | Chunks are replaced; `INCREMENTAL` skips unchanged files |
| Editing a file | The earlier chunks are kept too | Old chunks are deleted after the new ones are written |
| Deleting a file | Its chunks are kept | `FULL` removes it after a complete listing, or delete it by id |
| One file fails | The exception reaches the caller | The file and step are named; the skip policy can skip it |
| After the run | No result object | An `IngestionResult` with counts, failures and token usage |
| Embedding | Inside the store's `add` | The `Embedder`, before `upsert` |

## Mapping the classes

| Spring AI | The ingestor |
|---|---|
| `TextReader` | `TextDocumentParser`, with `FileSystemSourceReader` to list the files |
| `MarkdownDocumentReader` | `MarkdownDocumentParser`, in `spring-ai-ingestion-markdown` |
| `TokenTextSplitter` | `TokenSplitter` |
| `VectorStore.add(...)` | `VectorStoreIngestor` with an `Embedder` |
| A reader's extra metadata | Metadata on a `DocumentSource` |

`TokenSplitter` takes `chunkSize` and `chunkOverlap`.
Its overlap defaults to 64 tokens and applies only inside a block too big for one chunk.
It has no minimum chunk length or chunk limit, since it never drops text, and its tokenizer and sentence ends are fixed for now.

`MarkdownDocumentParser` doesn't cut the file itself: headings, paragraphs, list items and code, indented code included, become blocks, quoted text is kept as paragraphs, and the cutting is left to the splitter.
HTML blocks are dropped; see [Parsers](sources.md#parsers) for the full rules.

## Why the classes differ

- **Readers and parsers.** A Spring AI reader takes one file and returns it already cut into documents. Here a reader lists a whole location, gives each file an id that stays the same between runs, and says whether the listing was complete; a separate parser reads each file once, keeps its structure as blocks, and hashes its bytes.
- **`TextReader`** returns the whole file as one document. `TextDocumentParser` returns one block per paragraph and stops on bytes that aren't valid in the charset, naming the file.
- **`MarkdownDocumentReader`** returns a document per heading section, with code blocks and quotes as documents of their own. `MarkdownDocumentParser` returns the whole file as blocks, headings and indented code included, reads UTF-8, and leaves cutting to the splitter.
- **`TokenTextSplitter`** splits each document's text by token count, with a minimum chunk length (five characters by default) and a maximum number of chunks. `TokenSplitter` packs whole blocks, has neither setting, and keeps every piece of text.
- **`EmbeddingModel.embed(documents, options, batchingStrategy)`** batches by tokens through a `BatchingStrategy`. The `Embedder` batches by tokens and by count, reports token usage in the result, checks that each batch returns one vector per chunk, and names the chunk or batch at fault.
- **`DocumentReader`, `DocumentTransformer`, `DocumentWriter`** can be chained freely. `VectorStoreIngestor` has a fixed pipeline that adds stable ids and a skip policy for files that fail; it has no place for custom transformers yet.

## Metadata your application reads

`parent_document_id`, `chunk_index` and `total_chunks` keep Spring AI's key names, with different values:

- `parent_document_id` is the same for a source on every run, not random.
- `chunk_index` and `total_chunks` count across the whole file, not per heading section.
- `source` is the path relative to the folder.
- `title`, `category` and `lang`, which `MarkdownDocumentReader` sets, are not written.

## Moving an existing index

Chunks written before you switched have ids the ingestor didn't assign, so it never recognizes or deletes them.
Start on an empty table or index, or clear the old chunks first, and switch your application over once the first run has finished.

Only plain text and Markdown are read for now; keep other formats on your current pipeline, in a table or index of their own.
