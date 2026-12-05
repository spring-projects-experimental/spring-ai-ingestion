# Spring Integration

Spring Integration already reaches SFTP servers, S3 buckets and local folders.
`MessageSourceReader` turns an adapter that delivers files or input streams into a reader (tested with SFTP, S3 and local folders), so the ingestor treats remote files like a local folder: stable ids, unchanged files skipped, edits replaced.

```xml
<dependency>
    <groupId>org.springframework.experimental.ai</groupId>
    <artifactId>spring-ai-ingestion-spring-integration</artifactId>
</dependency>
```

Add the adapter you need: `spring-integration-sftp` for SFTP, or `spring-cloud-aws-s3` for S3.
SFTP, S3 and local files are tested; FTP and SMB are not yet.

## Pull from SFTP

```java
@Bean(initMethod = "start", destroyMethod = "stop")
SftpStreamingMessageSource sftpMessages(CachingSessionFactory<DirEntry> sessions) {
    var messages = new SftpStreamingMessageSource(new RemoteFileTemplate<>(sessions),
            Comparator.comparing(DirEntry::getFilename));
    messages.setRemoteDirectory("/docs");
    messages.setFilter(new AcceptAllFileListFilter<>());   // the ingestor's state decides what changed
    messages.setMaxFetchSize(-1);
    return messages;
}

@Bean
MessageSourceReader sftpReader(SftpStreamingMessageSource messages) {
    return MessageSourceReader.builder(messages)
        .sourceId(message -> message.getHeaders().get(FileHeaders.REMOTE_DIRECTORY) + "/"
                + message.getHeaders().get(FileHeaders.REMOTE_FILE))
        .build();
}
```

Pass the reader to `VectorStoreIngestor.builder().reader(...)` and call `ingest()` for each pass.

- **`sourceId`** is required: map each file to a name that stays the same from pass to pass, such as its remote path. Two files mapped to one id fail the pass.
- **`version`** is optional. A stream adapter opens every file before the ingestor decides; when the version matches, the ingestor closes the stream unread, which saves parsing and may save the transfer. Without a version the file is read and its content hash decides, so an unchanged file is still never embedded. Use a version only when it changes with the content, such as an S3 ETag: a modified time and size miss an edit that keeps both.
- **Keep accept-once filters off**, so a file that failed is offered again and the state repository decides what changed.
- **Read each source before moving to the next.** Stream adapters hand over an open remote stream, released when the listing advances; don't collect sources to read later.

S3 works the same way with `S3StreamingMessageSource`, using the bucket and object key as the id and, if you like, the ETag as the version.
On S3, an unchanged pass still lists and opens every object: skipping saves parsing and embedding, not the requests.

## Deleting remote files

A pass ends when the adapter has nothing more to deliver, which doesn't prove it saw every file.
So these listings always report incomplete, and `FULL` never deletes missing remote files.
When you learn a file was removed, delete it by its source id:

```java
ingestor.delete(List.of("/docs/travel.txt"));
```

## Push file messages

A flow can also hand files to an ingestor that has no reader:

```java
Path root = Path.of("/data/inbox").toAbsolutePath().normalize();   // the folder the files come from

IntegrationFlow.from("fileInput")
    .handle(File.class, (file, headers) -> {
        Path path = file.toPath().toAbsolutePath().normalize();
        String id = root.relativize(path).toString().replace(File.separatorChar, '/');
        ingestor.ingest(List.of(DocumentSource.of(new FileSystemResource(path), id)));
        return null;
    })
    .get();
```

Process files and deletes for one scope one at a time, and arrange retry for failures.

## Watched folders

A file watch service reports deletions through the filter, not as messages.
Install `DeletionAwareFileListFilter` on a `FileReadingMessageSource` with CREATE, MODIFY and DELETE watch events; its callback receives each deleted path.
Queue those paths with the file messages, and handle the queue in one place per scope: recheck each path, ingest it if it is a regular file, and delete its source otherwise.

```java
class WatchedFolder {

    private final Queue<Path> pending = new ConcurrentLinkedQueue<>();
    private final Path root;
    private final FileReadingMessageSource adapter = new FileReadingMessageSource();
    private final DocumentIngestor ingestor;   // INCREMENTAL, skipPolicy never()

    WatchedFolder(Path root, DocumentIngestor ingestor) throws IOException {
        this.root = root.toRealPath();
        this.ingestor = ingestor;
        this.adapter.setDirectory(this.root.toFile());
        this.adapter.setUseWatchService(true);
        this.adapter.setWatchEvents(WatchEventType.CREATE, WatchEventType.MODIFY, WatchEventType.DELETE);
        this.adapter.setScanEachPoll(true);
        this.adapter.setFilter(new DeletionAwareFileListFilter(file -> this.pending.add(file.toPath())));
        // also set a BeanFactory, call afterPropertiesSet() and start() the adapter
    }

    // Call from one scheduled task, say every second. A failure stays at the head of
    // the queue and is retried on the next call.
    synchronized void poll() throws IOException {
        for (Message<File> message; (message = this.adapter.receive()) != null; ) {
            this.pending.add(message.getPayload().toPath());
        }
        for (Path path; (path = this.pending.peek()) != null; ) {
            reconcile(path.toAbsolutePath().normalize());
            this.pending.remove();
        }
    }

    // Deletes only when the path is really gone or no longer a regular file. Any other
    // I/O error is thrown, so the path stays queued and is retried.
    private void reconcile(Path path) throws IOException {
        String id = this.root.relativize(path).toString().replace(File.separatorChar, '/');
        BasicFileAttributes attributes = parentsAreDirectories(path) ? attributesOf(path) : null;
        if (attributes != null && attributes.isRegularFile()) {
            // No version: a watch event means the file changed, so let the content hash decide
            DocumentSource source = new DocumentSource(new FileSystemResource(path), id, null, null, Map.of());
            this.ingestor.ingest(List.of(source));
        }
        else {
            this.ingestor.delete(List.of(id));
        }
    }

    // From the root down, without following links: a parent that is missing, a file or a
    // symbolic link means the path is gone
    private boolean parentsAreDirectories(Path path) throws IOException {
        Deque<Path> parents = new ArrayDeque<>();
        for (Path parent = path.getParent(); parent != null && !parent.equals(this.root); parent = parent.getParent()) {
            parents.push(parent);
        }
        for (Path parent : parents) {
            BasicFileAttributes attributes = attributesOf(parent);
            if (attributes == null || !attributes.isDirectory()) {
                return false;
            }
        }
        return true;
    }

    // Null when the path doesn't exist
    private static BasicFileAttributes attributesOf(Path path) throws IOException {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        }
        catch (NoSuchFileException ex) {
            return null;
        }
    }

}
```

Production code should back off between retries and log the failure.
Watch events are not durable, so deletes missed while the application was down need their own reconciliation.

See `samples/sftp-ingestion` in the repository for a runnable SFTP setup.
