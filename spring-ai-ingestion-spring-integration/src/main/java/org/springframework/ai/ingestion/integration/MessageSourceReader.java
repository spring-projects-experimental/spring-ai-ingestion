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

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;

import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.ai.ingestion.source.SourceListing;
import org.springframework.ai.ingestion.source.SourceReader;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.integration.IntegrationMessageHeaderAccessor;
import org.springframework.integration.core.MessageSource;
import org.springframework.integration.file.FileHeaders;
import org.springframework.integration.file.remote.AbstractRemoteFileStreamingMessageSource;
import org.springframework.messaging.Message;
import org.springframework.util.Assert;

/**
 * Lists file or stream messages from a polled Spring Integration source. Each pass
 * receives lazily until null or a repeated file. Listings are always incomplete: neither
 * ending proves full coverage.
 * <p>
 * File identity is its normalized absolute local path. Stream identity is the remote
 * directory and filename pair, both required headers. Different files mapped to the same
 * source id fail the pass. Ids must include enough path information to be unique. Source
 * metadata is empty and content type is unset; message ids and timestamps are not copied.
 * <p>
 * Stream adapters open remote content before ingestion can skip an unchanged source.
 * Consume each source before advancing the iterator, including calling hasNext again;
 * collecting stream sources for later use is unsupported. Closing a parser's stream,
 * advancing, or closing the listing releases both stream and closeable-resource header.
 * Cached sessions are marked dirty when reading, skipping, or closing the payload fails;
 * closing an unread stream normally leaves the session reusable. FTP is untested and may
 * need additional handling for unread transfers. Stream close may itself consume unread
 * network data.
 * <p>
 * Pass remote streaming adapters directly: their fetched cache is cleared at read().
 * Wrappers around adapters must arrange their own fresh listing. Use accept-all and
 * maxFetchSize=-1 to offer every remote file again, including failed ingestions. The
 * application manages filters and adapter lifecycle; local queues are not reset. Only one
 * listing may be active per reader, and the adapter must not also be polled elsewhere.
 * Close each listing, including on early exit.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public final class MessageSourceReader implements SourceReader {

	private final MessageSource<?> source;

	private final Function<Message<?>, String> sourceId;

	private final Function<Message<?>, @Nullable String> version;

	private final AtomicBoolean active = new AtomicBoolean();

	private MessageSourceReader(Builder builder) {
		this.source = builder.source;
		this.sourceId = Objects.requireNonNull(builder.sourceId);
		this.version = builder.version;
	}

	/**
	 * Start building a reader over messages carrying local files or input streams.
	 * @param <T> the payload type, File or InputStream; it lets a lambda returning
	 * {@code Message<InputStream>} be passed as the source
	 * @param source the adapter, configured and managed by the application
	 * @return a builder
	 * @since 0.1.0
	 */
	public static <T> Builder builder(MessageSource<T> source) {
		return new Builder(source);
	}

	@Override
	public SourceListing read() {
		Assert.state(this.active.compareAndSet(false, true), "Close the active listing before reading again");
		try {
			if (this.source instanceof AbstractRemoteFileStreamingMessageSource<?> remote) {
				remote.clearFetchedCache();
			}
			return new Listing();
		}
		catch (RuntimeException | Error ex) {
			this.active.set(false);
			throw ex;
		}
	}

	private static Object identity(Message<?> message) {
		if (message.getPayload() instanceof File file) {
			return file.toPath().toAbsolutePath().normalize();
		}
		Assert.isTrue(message.getPayload() instanceof InputStream, "Expected a File or InputStream payload");
		String directory = message.getHeaders().get(FileHeaders.REMOTE_DIRECTORY, String.class);
		String filename = message.getHeaders().get(FileHeaders.REMOTE_FILE, String.class);
		Assert.hasText(directory, "Stream messages require a remote directory header");
		Assert.hasText(filename, "Stream messages require a remote filename header");
		return new RemoteFile(directory, filename);
	}

	private record RemoteFile(String directory, String filename) {
	}

	private final class Listing implements SourceListing, Iterator<DocumentSource> {

		private final Set<Object> identities = new HashSet<>();

		private final Set<String> sourceIds = new HashSet<>();

		private @Nullable DocumentSource next;

		private @Nullable Closeable current;

		private boolean closed;

		@Override
		public Iterator<DocumentSource> iterator() {
			return this;
		}

		@Override
		public boolean hasNext() {
			if (this.next == null && !this.closed) {
				try {
					releaseCurrent();
					Message<?> message = MessageSourceReader.this.source.receive();
					Resource resource = message != null ? resource(message) : null;
					if (message == null || !this.identities.add(identity(message))) {
						close();
					}
					else {
						DocumentSource candidate = new DocumentSource(Objects.requireNonNull(resource),
								MessageSourceReader.this.sourceId.apply(message),
								MessageSourceReader.this.version.apply(message), null, Map.of());
						Assert.isTrue(this.sourceIds.add(candidate.sourceId()),
								() -> "Different files map to the same source id: " + candidate.sourceId());
						this.next = candidate;
					}
				}
				catch (RuntimeException | Error ex) {
					try {
						close();
					}
					catch (RuntimeException | Error cleanup) {
						if (cleanup != ex) {
							ex.addSuppressed(cleanup);
						}
					}
					throw ex;
				}
			}
			return this.next != null;
		}

		@Override
		public DocumentSource next() {
			if (!hasNext()) {
				throw new NoSuchElementException();
			}
			DocumentSource result = Objects.requireNonNull(this.next);
			this.next = null;
			return result;
		}

		@Override
		public boolean isComplete() {
			return false;
		}

		@Override
		public void close() {
			if (!this.closed) {
				this.closed = true;
				this.next = null;
				this.identities.clear();
				this.sourceIds.clear();
				try {
					releaseCurrent();
				}
				finally {
					MessageSourceReader.this.active.set(false);
				}
			}
		}

		private Resource resource(Message<?> message) {
			Object header = message.getHeaders().get(IntegrationMessageHeaderAccessor.CLOSEABLE_RESOURCE);
			this.current = header instanceof Closeable closeable ? closeable : null;
			InputStream stream = null;
			if (message.getPayload() instanceof InputStream payload) {
				stream = new ManagedInputStream(payload, this.current);
				this.current = stream;
			}
			Assert.isTrue(header == null || header instanceof Closeable, "closeableResource must be Closeable");
			if (message.getPayload() instanceof File file) {
				return new FileSystemResource(file);
			}
			Assert.notNull(stream, "Expected a File or InputStream payload");
			String remoteName = message.getHeaders().get(FileHeaders.REMOTE_FILE, String.class);
			Assert.hasText(remoteName, "Stream messages require a remote filename header");
			String filename = remoteName.substring(remoteName.lastIndexOf('/') + 1);
			return new InputStreamResource(stream, remoteName) {
				@Override
				public String getFilename() {
					return filename;
				}
			};
		}

		private void releaseCurrent() {
			Closeable resource = this.current;
			this.current = null;
			if (resource != null) {
				try {
					resource.close();
				}
				catch (IOException ex) {
					throw new UncheckedIOException("Failed to close message resources", ex);
				}
			}
		}

	}

	/**
	 * Builds a reader with explicit source identity and an optional version.
	 *
	 * @since 0.1.0
	 */
	public static final class Builder {

		private final MessageSource<?> source;

		private @Nullable Function<Message<?>, String> sourceId;

		private Function<Message<?>, @Nullable String> version = message -> null;

		private Builder(MessageSource<?> source) {
			Assert.notNull(source, "source must not be null");
			this.source = source;
		}

		/**
		 * Set the required stable id function; never use the message id or timestamp.
		 * @param sourceId maps a message to the exact id also used for explicit deletion
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder sourceId(Function<Message<?>, String> sourceId) {
			Assert.notNull(sourceId, "sourceId must not be null");
			this.sourceId = sourceId;
			return this;
		}

		/**
		 * Set a version function; the default returns null, requiring a content check.
		 * @param version a stable value that changes with content, or null when unknown
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder version(Function<Message<?>, @Nullable String> version) {
			Assert.notNull(version, "version must not be null");
			this.version = version;
			return this;
		}

		/**
		 * Build the reader.
		 * @return the reader
		 * @since 0.1.0
		 */
		public MessageSourceReader build() {
			Assert.state(this.sourceId != null, "A sourceId function is required");
			return new MessageSourceReader(this);
		}

	}

}
