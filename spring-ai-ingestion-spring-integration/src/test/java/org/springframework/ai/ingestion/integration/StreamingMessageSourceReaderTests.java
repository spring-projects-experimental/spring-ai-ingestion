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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.Embedder;
import org.springframework.ai.ingestion.embed.VectorSpace;
import org.springframework.ai.ingestion.ingestor.CleanupMode;
import org.springframework.ai.ingestion.ingestor.DeletionByAbsence;
import org.springframework.ai.ingestion.ingestor.HashingEmbeddingModel;
import org.springframework.ai.ingestion.ingestor.IngestionException;
import org.springframework.ai.ingestion.ingestor.RecordingStore;
import org.springframework.ai.ingestion.ingestor.StoreCapabilities;
import org.springframework.ai.ingestion.ingestor.VectorStoreIngestor;
import org.springframework.ai.ingestion.parsing.TextDocumentParser;
import org.springframework.ai.ingestion.source.SourceListing;
import org.springframework.ai.ingestion.state.InMemoryIngestionStateRepository;
import org.springframework.integration.IntegrationMessageHeaderAccessor;
import org.springframework.integration.core.MessageSource;
import org.springframework.integration.file.FileHeaders;
import org.springframework.integration.file.remote.AbstractFileInfo;
import org.springframework.integration.file.remote.AbstractRemoteFileStreamingMessageSource;
import org.springframework.integration.file.remote.RemoteFileTemplate;
import org.springframework.integration.file.remote.session.CachingSessionFactory;
import org.springframework.integration.file.remote.session.Session;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Stream ownership through parsing, unchanged skips, pass boundaries, and failures.
 *
 * @author Soby Chacko
 */
class StreamingMessageSourceReaderTests {

	@Test
	void parsingClosesStreamBeforeSessionOnlyOnceAndPreservesTheFilename() throws IOException {
		Transfer transfer = new Transfer();
		try (SourceListing listing = reader(transfer.message("folder/guide.txt")).build().read()) {
			var source = listing.iterator().next();
			assertThat(source.resource().getFilename()).isEqualTo("guide.txt");
			new TextDocumentParser().parse(source);
			assertThat(transfer.events).containsExactly("stream", "session");
			assertThatThrownBy(() -> source.resource().getInputStream()).isInstanceOf(IllegalStateException.class);
		}
		assertThat(transfer.events).containsExactly("stream", "session");
	}

	@Test
	void unchangedIngestionClosesAnUnreadStreamAndItsSession() {
		List<Transfer> transfers = new ArrayList<>();
		RecordingStore store = new RecordingStore();
		AtomicInteger receives = new AtomicInteger();
		// One file per pass: every second receive ends the pass
		var reader = MessageSourceReader.builder(() -> {
			if (receives.getAndIncrement() % 2 == 1) {
				return null;
			}
			Transfer transfer = new Transfer();
			transfers.add(transfer);
			return transfer.message("a.txt");
		}).sourceId(m -> "a").version(m -> "v1").build();
		VectorStoreIngestor ingestor = ingestor(reader, store);
		assertThat(ingestor.ingest().sourcesAdded()).isEqualTo(1);

		assertThat(ingestor.ingest().sourcesUnchanged()).isEqualTo(1);

		assertThat(store.calls).containsExactly("upsert");
		assertThat(transfers).hasSize(2);
		assertThat(transfers.get(0).events).containsExactly("stream", "session");
		assertThat(transfers.get(1).reads).isZero();
		assertThat(transfers.get(1).events).containsExactly("stream", "session");
	}

	@Test
	void fullNeverDeletesByAbsenceFromMessagePassesEvenWhenTheyAreEmpty() {
		Transfer transfer = new Transfer();
		RecordingStore store = new RecordingStore();
		VectorStoreIngestor ingestor = ingestorBuilder(reader(transfer.message("a.txt")).build(), store)
			.cleanupMode(CleanupMode.FULL)
			.maxDeletionShare(1.0)
			.build();
		assertThat(ingestor.ingest().deletionByAbsence()).isEqualTo(DeletionByAbsence.INCOMPLETE_LISTING);
		assertThat(ingestor.ingest().deletionByAbsence()).isEqualTo(DeletionByAbsence.INCOMPLETE_LISTING);
		assertThat(store.calls).containsExactly("upsert");
		assertThat(transfer.events).containsExactly("stream", "session");
	}

	@Test
	void advancingClosesThePreviousUnreadStreamBeforeReceivingTheNext() throws IOException {
		Transfer first = new Transfer();
		Transfer second = new Transfer();
		AtomicInteger calls = new AtomicInteger();
		var reader = MessageSourceReader.builder(() -> {
			if (calls.getAndIncrement() == 0) {
				return first.message("a.txt");
			}
			assertThat(first.events).containsExactly("stream", "session");
			return second.message("b.txt");
		}).sourceId(m -> m.getHeaders().get(FileHeaders.REMOTE_FILE, String.class)).build();
		try (SourceListing listing = reader.read()) {
			var iterator = listing.iterator();
			InputStream old = iterator.next().resource().getInputStream();
			iterator.next();
			assertThatThrownBy(old::read).isInstanceOf(IOException.class).hasMessageContaining("before advancing");
		}
		assertThat(second.events).containsExactly("stream", "session");
	}

	@ParameterizedTest
	@ValueSource(strings = { "buffered", "yielded", "repeat", "collision" })
	void everyExitClosesAllReceivedStreams(String exit) {
		Transfer first = new Transfer();
		Transfer second = new Transfer();
		var builder = reader(first.message("a.txt"), second.message(exit.equals("repeat") ? "a.txt" : "b.txt"));
		if (exit.equals("collision")) {
			builder.sourceId(m -> "same");
		}
		try (SourceListing listing = builder.build().read()) {
			var iterator = listing.iterator();
			if (exit.equals("buffered")) {
				iterator.hasNext();
			}
			else {
				iterator.next();
				if (exit.equals("collision")) {
					assertThatIllegalArgumentException().isThrownBy(iterator::hasNext);
				}
				else if (!exit.equals("yielded")) {
					assertThat(iterator.hasNext()).isFalse();
				}
			}
		}
		assertThat(first.events).containsExactly("stream", "session");
		assertThat(second.events).hasSize(exit.equals("repeat") || exit.equals("collision") ? 2 : 0);
	}

	@ParameterizedTest
	@ValueSource(strings = { "sourceId", "version", "directory", "filename", "owner" })
	void mappingAndHeaderErrorsCloseTheStreamAndAnyValidOwner(String stage) {
		Transfer transfer = new Transfer();
		MessageBuilder<InputStream> message = MessageBuilder.fromMessage(transfer.message("a.txt"));
		if (stage.equals("directory")) {
			message.removeHeaders(FileHeaders.REMOTE_DIRECTORY);
		}
		if (stage.equals("filename")) {
			message.removeHeaders(FileHeaders.REMOTE_FILE);
		}
		if (stage.equals("owner")) {
			message.setHeader(IntegrationMessageHeaderAccessor.CLOSEABLE_RESOURCE, "wrong");
		}
		var builder = reader(message.build());
		IllegalStateException failure = new IllegalStateException("mapping");
		if (stage.equals("sourceId")) {
			builder.sourceId(m -> {
				throw failure;
			});
		}
		if (stage.equals("version")) {
			builder.version(m -> {
				throw failure;
			});
		}
		try (SourceListing listing = builder.build().read()) {
			assertThatThrownBy(() -> listing.iterator().hasNext()).isInstanceOf(RuntimeException.class);
		}
		assertThat(transfer.events)
			.containsExactlyElementsOf(stage.equals("owner") ? List.of("stream") : List.of("stream", "session"));
	}

	@Test
	void aParserFailureClosesTheSessionAndTheIngestorsListing() {
		Transfer transfer = new Transfer();
		transfer.readFailure = new IOException("broken transfer");
		var reader = reader(transfer.message("a.txt")).build();
		assertThatThrownBy(() -> ingestor(reader, new RecordingStore()).ingest())
			.isInstanceOf(IngestionException.class);
		assertThat(transfer.events).containsExactly("stream", "dirty", "session");
		try (SourceListing next = reader.read()) {
			assertThat(next.iterator().hasNext()).isFalse();
		}
	}

	@Test
	void mappingFailureRemainsPrimaryWhenBothClosesFail() {
		Transfer transfer = new Transfer();
		transfer.streamCloseFailure = new IOException("stream close");
		transfer.sessionCloseFailure = new IllegalStateException("session close");
		IllegalArgumentException failure = new IllegalArgumentException("mapper");
		var reader = reader(transfer.message("a.txt")).sourceId(m -> {
			throw failure;
		}).build();
		try (SourceListing listing = reader.read()) {
			assertThatThrownBy(() -> listing.iterator().hasNext()).isSameAs(failure);
		}
		assertThat(failure.getSuppressed()).hasSize(1);
		assertThat(failure.getSuppressed()[0]).isInstanceOf(UncheckedIOException.class)
			.hasCause(transfer.streamCloseFailure);
		assertThat(transfer.streamCloseFailure.getSuppressed()).containsExactly(transfer.sessionCloseFailure);
		assertThat(transfer.events).containsExactly("stream", "dirty", "session");
		try (SourceListing next = reader.read()) {
			assertThat(next.iterator().hasNext()).isFalse();
		}
	}

	@Test
	void aCloseFailureStopsPollingButStillReleasesTheReaderGuard() {
		Transfer transfer = new Transfer();
		transfer.sessionCloseFailure = new IllegalStateException("session close");
		AtomicInteger calls = new AtomicInteger();
		var reader = MessageSourceReader.builder(() -> {
			calls.incrementAndGet();
			return transfer.message("a.txt");
		}).sourceId(m -> "a").build();
		try (SourceListing listing = reader.read()) {
			listing.iterator().next();
			assertThatThrownBy(() -> listing.iterator().hasNext()).isSameAs(transfer.sessionCloseFailure);
		}
		assertThat(calls).hasValue(1);
		try (SourceListing next = reader.read()) {
			assertThat(next.isComplete()).isFalse();
		}
	}

	@Test
	void aStreamWithoutASessionIsStillClosedAndAnAliasedHeaderIsNotClosedTwice() {
		for (boolean alias : List.of(false, true)) {
			Transfer transfer = new Transfer();
			var message = MessageBuilder.fromMessage(transfer.message("a.txt"))
				.setHeader(IntegrationMessageHeaderAccessor.CLOSEABLE_RESOURCE, alias ? transfer.stream : null)
				.build();
			try (SourceListing listing = reader(message).build().read()) {
				listing.iterator().next();
			}
			assertThat(transfer.events).containsExactly("stream");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "unread", "complete", "read-failure", "skip-failure", "close-failure" })
	@SuppressWarnings("unchecked")
	void cachedSessionsAreReusedAfterSuccessfulClosesAndDiscardedAfterIoFailure(String operation) throws Exception {
		List<Transfer> connections = new ArrayList<>();
		CachingSessionFactory<String> cache = new CachingSessionFactory<>(() -> {
			Transfer connection = new Transfer();
			connections.add(connection);
			return (Session<String>) connection.session;
		}, 1);
		try {
			Session<String> session = cache.getSession();
			Transfer connection = connections.get(0);
			var message = MessageBuilder.fromMessage(connection.message("a.txt"))
				.setHeader(IntegrationMessageHeaderAccessor.CLOSEABLE_RESOURCE, session)
				.build();
			SourceListing listing = reader(message).build().read();
			try {
				var source = listing.iterator().next();
				if (operation.equals("complete")) {
					new TextDocumentParser().parse(source);
				}
				else if (operation.equals("read-failure")) {
					connection.readFailure = new IOException("read");
					InputStream stream = source.resource().getInputStream();
					assertThatThrownBy(stream::read).isSameAs(connection.readFailure);
				}
				else if (operation.equals("skip-failure")) {
					connection.skipFailure = new IOException("skip");
					InputStream stream = source.resource().getInputStream();
					assertThatThrownBy(() -> stream.skip(1)).isSameAs(connection.skipFailure);
				}
				else if (operation.equals("close-failure")) {
					connection.streamCloseFailure = new IOException("close");
				}
			}
			finally {
				if (operation.equals("close-failure")) {
					assertThatThrownBy(listing::close).isInstanceOf(UncheckedIOException.class)
						.hasCause(connection.streamCloseFailure);
				}
				else {
					listing.close();
				}
			}
			try (Session<String> next = cache.getSession()) {
				assertThat(next.isOpen()).isTrue();
				assertThat(connections).hasSize(operation.endsWith("failure") ? 2 : 1);
			}
		}
		finally {
			cache.destroy();
		}
	}

	@Test
	void eachRemotePassClearsTheFetchedCacheAndAFailedResetReleasesTheGuard() {
		TestRemoteSource source = new TestRemoteSource();
		var reader = MessageSourceReader.builder(source).sourceId(m -> "a").build();
		try (SourceListing first = reader.read()) {
			assertThat(source.clears).isEqualTo(1);
			assertThatIllegalStateException().isThrownBy(reader::read);
			assertThat(source.clears).isEqualTo(1);
		}
		source.failClear = true;
		assertThatIllegalStateException().isThrownBy(reader::read).withMessage("reset");
		source.failClear = false;
		try (SourceListing next = reader.read()) {
			assertThat(source.clears).isEqualTo(3);
		}
	}

	@SafeVarargs
	private static MessageSourceReader.Builder reader(Message<InputStream>... messages) {
		var queue = new ArrayDeque<>(List.of(messages));
		return MessageSourceReader.builder((MessageSource<InputStream>) queue::poll)
			.sourceId(m -> m.getHeaders().get(FileHeaders.REMOTE_FILE, String.class));
	}

	private static VectorStoreIngestor ingestor(MessageSourceReader reader, RecordingStore store) {
		return ingestorBuilder(reader, store).build();
	}

	private static VectorStoreIngestor.Builder ingestorBuilder(MessageSourceReader reader, RecordingStore store) {
		return VectorStoreIngestor.builder()
			.scope(IngestionScope.of("streams"))
			.reader(reader)
			.parser(new TextDocumentParser())
			.vectorStore(store)
			.storeCapabilities(new StoreCapabilities(true, true))
			.embedder(Embedder.builder(new HashingEmbeddingModel(3)).build())
			.vectorSpace(VectorSpace.of("fixed", 3))
			.stateRepository(new InMemoryIngestionStateRepository())
			.cleanupMode(CleanupMode.INCREMENTAL);
	}

	private static class Transfer {

		final List<String> events = new ArrayList<>();

		int reads;

		IOException readFailure;

		IOException skipFailure;

		IOException streamCloseFailure;

		RuntimeException sessionCloseFailure;

		final InputStream stream = new InputStream() {
			private final InputStream bytes = new ByteArrayInputStream("content".getBytes(StandardCharsets.UTF_8));

			@Override
			public int read() throws IOException {
				reads++;
				if (readFailure != null) {
					throw readFailure;
				}
				return this.bytes.read();
			}

			@Override
			public long skip(long count) throws IOException {
				if (skipFailure != null) {
					throw skipFailure;
				}
				return this.bytes.skip(count);
			}

			@Override
			public void close() throws IOException {
				events.add("stream");
				if (streamCloseFailure != null) {
					throw streamCloseFailure;
				}
			}
		};

		final Session<?> session = (Session<?>) Proxy.newProxyInstance(Session.class.getClassLoader(),
				new Class<?>[] { Session.class }, (proxy, method, args) -> {
					if (method.getName().equals("dirty")) {
						this.events.add("dirty");
						return null;
					}
					if (method.getName().equals("close")) {
						this.events.add("session");
						if (this.sessionCloseFailure != null) {
							throw this.sessionCloseFailure;
						}
						return null;
					}
					if (method.getName().equals("isOpen")) {
						return !this.events.contains("session");
					}
					if (method.getName().equals("finalizeRaw")) {
						return true;
					}
					if (method.getName().equals("hashCode")) {
						return System.identityHashCode(proxy);
					}
					if (method.getName().equals("equals")) {
						return proxy == args[0];
					}
					if (method.getName().equals("toString")) {
						return "test session";
					}
					throw new AssertionError(method);
				});

		Message<InputStream> message(String name) {
			return MessageBuilder.withPayload(this.stream)
				.setHeader(FileHeaders.REMOTE_DIRECTORY, "/docs")
				.setHeader(FileHeaders.REMOTE_FILE, name)
				.setHeader(IntegrationMessageHeaderAccessor.CLOSEABLE_RESOURCE, this.session)
				.build();
		}

	}

	private static final class TestRemoteSource extends AbstractRemoteFileStreamingMessageSource<String> {

		int clears;

		boolean failClear;

		TestRemoteSource() {
			super(new RemoteFileTemplate<String>(() -> {
				throw new AssertionError("No network");
			}), null);
		}

		@Override
		public void clearFetchedCache() {
			this.clears++;
			if (this.failClear) {
				throw new IllegalStateException("reset");
			}
			super.clearFetchedCache();
		}

		@Override
		protected List<AbstractFileInfo<String>> asFileInfoList(Collection<String> files) {
			return List.of();
		}

		@Override
		protected boolean isDirectory(String file) {
			return false;
		}

		@Override
		public String getComponentType() {
			return "test-stream";
		}

	}

}
