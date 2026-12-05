/*
 * Copyright 2026-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.springframework.ai.ingestion.integration;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import org.springframework.ai.ingestion.ingestor.DocumentIngestor;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.integration.core.MessageSource;
import org.springframework.messaging.Message;
import org.springframework.util.Assert;

/**
 * Tested application recipe, kept out of the library API. A fixed-delay task calls
 * {@link #poll()}, and its error handler reports thrown failures. Use one instance for
 * all producers writing a scope, an INCREMENTAL ingestor, and fail-fast ingestion. The
 * application owns the adapter lifecycle and configures its canonical root and watch
 * filter separately. Queue entries and retry state are process-local.
 *
 * @author Soby Chacko
 */
final class WatchIngestionRecipe {

	private final Path root;

	private final MessageSource<File> messages;

	private final DocumentIngestor ingestor;

	private final LongSupplier nanoTime;

	private final Queue<Path> pending = new ConcurrentLinkedQueue<>();

	private boolean waiting;

	private long retryAt;

	private long retrySeconds = 1;

	WatchIngestionRecipe(Path root, MessageSource<File> messages, DocumentIngestor ingestor, LongSupplier nanoTime)
			throws IOException {
		this.root = root.toRealPath();
		Assert.isTrue(Files.isDirectory(this.root), "root must be a directory");
		this.messages = messages;
		this.ingestor = ingestor;
		this.nanoTime = nanoTime;
	}

	void submit(File file) {
		Path path = file.toPath().toAbsolutePath().normalize();
		Assert.isTrue(path.startsWith(this.root) && !path.equals(this.root), "File must be below the watched root");
		this.pending.add(path);
	}

	synchronized void poll() {
		// Poll during backoff too: a delete-only poll still enqueues work.
		for (int i = 0; i < 100; i++) {
			Message<File> message = this.messages.receive();
			if (message == null) {
				break;
			}
			submit(message.getPayload());
		}
		if (this.waiting && this.nanoTime.getAsLong() - this.retryAt < 0) {
			return;
		}
		for (int i = 0; i < 100; i++) {
			Path path = this.pending.peek();
			if (path == null) {
				return;
			}
			try {
				reconcile(path);
				this.pending.remove();
				this.waiting = false;
				this.retrySeconds = 1;
			}
			catch (RuntimeException ex) {
				this.retryAt = this.nanoTime.getAsLong() + TimeUnit.SECONDS.toNanos(this.retrySeconds);
				this.retrySeconds = Math.min(30, this.retrySeconds * 2);
				this.waiting = true;
				throw ex;
			}
		}
	}

	// Checked from the root down, without following links: a parent that is missing, a
	// file, or a symbolic link means the path is gone. Any other error is thrown, so the
	// path stays queued.
	private boolean parentsAreDirectories(Path path) {
		Deque<Path> parents = new ArrayDeque<>();
		for (Path parent = path.getParent(); parent != null && !parent.equals(this.root); parent = parent.getParent()) {
			parents.push(parent);
		}
		for (Path parent : parents) {
			try {
				if (!Files.readAttributes(parent, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isDirectory()) {
					return false;
				}
			}
			catch (NoSuchFileException ex) {
				return false;
			}
			catch (IOException ex) {
				throw new UncheckedIOException("Cannot inspect " + parent, ex);
			}
		}
		return true;
	}

	private void reconcile(Path path) {
		String sourceId = this.root.relativize(path).toString().replace(File.separatorChar, '/');
		if (!parentsAreDirectories(path)) {
			this.ingestor.delete(List.of(sourceId));
			return;
		}
		BasicFileAttributes attributes;
		try {
			attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
		}
		catch (NoSuchFileException ex) {
			this.ingestor.delete(List.of(sourceId));
			return;
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Cannot inspect " + path, ex);
		}
		if (attributes.isRegularFile()) {
			// No version: a watch event means the file changed, and the content hash
			// catches an edit that keeps the modified time and size
			DocumentSource source = new DocumentSource(new FileSystemResource(path), sourceId, null, null, Map.of());
			var result = this.ingestor.ingest(List.of(source));
			Assert.state(result.failed() == 0, "Watch ingestion reported skipped failures for " + sourceId);
		}
		else {
			this.ingestor.delete(List.of(sourceId));
		}
	}

}
