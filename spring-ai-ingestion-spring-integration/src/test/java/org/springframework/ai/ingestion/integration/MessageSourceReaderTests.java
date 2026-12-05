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
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.ai.ingestion.source.AbstractSourceReaderTests;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.ai.ingestion.source.SourceListing;
import org.springframework.ai.ingestion.source.SourceReader;
import org.springframework.integration.core.MessageSource;
import org.springframework.integration.file.FileHeaders;
import org.springframework.integration.file.filters.AcceptAllFileListFilter;
import org.springframework.integration.file.inbound.FileReadingMessageSource;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.GenericMessage;
import org.springframework.messaging.support.MessageBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The shared reader contract on a real file adapter, plus pass boundaries and mapping.
 *
 * @author Soby Chacko
 */
class MessageSourceReaderTests extends AbstractSourceReaderTests {

	@TempDir
	Path root;

	private final List<FileReadingMessageSource> adapters = new ArrayList<>();

	@BeforeEach
	void createFiles() throws IOException {
		Files.writeString(this.root.resolve("a.txt"), "alpha");
		Files.writeString(this.root.resolve("b.txt"), "beta");
	}

	@AfterEach
	void stopAdapters() {
		this.adapters.forEach(FileReadingMessageSource::stop);
	}

	@Override
	protected SourceReader createReader() {
		FileReadingMessageSource adapter = new FileReadingMessageSource();
		adapter.setDirectory(this.root.toFile());
		adapter.setFilter(new AcceptAllFileListFilter<>());
		adapter.afterPropertiesSet();
		adapter.start();
		this.adapters.add(adapter);
		return builder(adapter).build();
	}

	@Override
	protected boolean expectsCompleteListing() {
		return false;
	}

	@Override
	protected SourceReader createReaderWithSkippedEntry() {
		return createReader();
	}

	@Test
	void fileResourcesKeepTheirFilenameAndAreNotOpenedWhileListing() {
		Message<File> message = MessageBuilder.withPayload(this.root.resolve("missing.txt").toFile())
			.setHeader("version", "v1")
			.build();
		MessageSourceReader reader = builder(queue(message)).version(m -> m.getHeaders().get("version", String.class))
			.build();
		try (SourceListing listing = reader.read()) {
			DocumentSource source = listing.iterator().next();
			assertThat(source.sourceId()).isEqualTo("missing.txt");
			assertThat(source.resource().getFilename()).isEqualTo("missing.txt");
			assertThat(source.resource().exists()).isFalse();
			assertThat(source.version()).isEqualTo("v1");
			assertThat(source.contentType()).isNull();
			assertThat(source.metadata()).isEmpty();
		}
	}

	@Test
	void receivesLazilyAndRepeatedHasNextDoesNotAdvance() throws IOException {
		AtomicInteger calls = new AtomicInteger();
		MessageSourceReader reader = builder(() -> {
			calls.incrementAndGet();
			return file("a.txt");
		}).build();
		try (SourceListing listing = reader.read()) {
			assertThat(calls).hasValue(0);
			var iterator = listing.iterator();
			assertThat(iterator.hasNext()).isTrue();
			assertThat(iterator.hasNext()).isTrue();
			assertThat(calls).hasValue(1);
			DocumentSource source = iterator.next();
			assertThat(source.version()).isNull();
			try (var stream = source.resource().getInputStream()) {
				assertThat(new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8))
					.isEqualTo("alpha");
			}
			assertThat(iterator.hasNext()).isFalse();
			assertThat(calls).hasValue(2);
			assertThat(listing.isComplete()).isFalse();
			assertThatThrownBy(iterator::next).isInstanceOf(NoSuchElementException.class);
		}
	}

	@Test
	void normalizedLocalIdentityEndsThePassEvenIfTheMapperWouldReturnDifferentIds() {
		AtomicInteger mapped = new AtomicInteger();
		MessageSourceReader reader = builder(queue(file("a.txt"), file("./a.txt"), file("b.txt")))
			.sourceId(m -> "id-" + mapped.incrementAndGet())
			.build();
		assertThat(ids(reader)).containsExactly("id-1");
		assertThat(mapped).hasValue(1);
	}

	@Test
	void remoteHeadersAppearingOnACachedFileDoNotChangeItsIdentity() {
		Message<File> cached = file("a.txt");
		Message<File> synced = MessageBuilder.fromMessage(cached)
			.setHeader(FileHeaders.REMOTE_DIRECTORY, "/handbook")
			.setHeader(FileHeaders.REMOTE_FILE, "a.txt")
			.build();
		assertThat(ids(builder(queue(cached, synced, file("b.txt"))).build())).containsExactly("a.txt");
	}

	@Test
	void differentFilesWithTheSameMappedIdFailVisibly() {
		MessageSourceReader reader = builder(queue(file("a.txt"), file("b.txt"))).sourceId(m -> "same").build();
		try (SourceListing listing = reader.read()) {
			var iterator = listing.iterator();
			iterator.next();
			assertThatIllegalArgumentException().isThrownBy(iterator::hasNext)
				.withMessageContaining("same source id: same");
			assertThat(listing.isComplete()).isFalse();
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "/handbook", "/handbook/" })
	void remoteRecipePinsTheExactIdWithEitherDirectorySpelling(String directory) {
		MessageSourceReader reader = builder(queue(remote(directory, "a.txt")))
			.sourceId(MessageSourceReaderTests::remoteId)
			.build();
		assertThat(ids(reader)).containsExactly("/handbook/a.txt");
	}

	@Test
	void streamIdentityIncludesTheDirectory() {
		MessageSourceReader reader = builder(
				queue(remote("/one", "a.txt"), remote("/two", "a.txt"), remote("/one", "a.txt")))
			.sourceId(MessageSourceReaderTests::remoteId)
			.build();
		assertThat(ids(reader)).containsExactly("/one/a.txt", "/two/a.txt");
	}

	@Test
	void remoteIdentityKeepsTheDirectoryAndFilenameAsSeparateParts() {
		MessageSourceReader reader = builder(queue(remote("/a", "b/c.txt"), remote("/a/b", "c.txt")))
			.sourceId(MessageSourceReaderTests::remoteId)
			.build();
		assertThatIllegalArgumentException().isThrownBy(() -> ids(reader))
			.withMessageContaining("same source id: /a/b/c.txt");
	}

	@Test
	void aNullEndsOnlyTheCurrentPassAndDoesNotProveCompleteness() {
		AtomicInteger calls = new AtomicInteger();
		MessageSourceReader reader = builder(() -> calls.getAndIncrement() == 0 ? null : file("a.txt")).build();
		assertThat(ids(reader)).isEmpty();
		assertThat(ids(reader)).containsExactly("a.txt");
	}

	@Test
	void noDefaultLimitTruncatesLargePasses() {
		AtomicInteger calls = new AtomicInteger();
		MessageSourceReader reader = builder(() -> calls.getAndIncrement() < 10_001 ? file(calls.get() + ".txt") : null)
			.build();
		assertThat(ids(reader)).hasSize(10_001);
	}

	@Test
	void closingEarlyStopsPollingAndAllowsTheNextPassWithoutAnOldCloseReleasingIt() {
		AtomicInteger calls = new AtomicInteger();
		MessageSourceReader reader = builder(() -> {
			calls.incrementAndGet();
			return file("a.txt");
		}).build();
		SourceListing first = reader.read();
		var iterator = first.iterator();
		assertThat(iterator.hasNext()).isTrue();
		assertThatIllegalStateException().isThrownBy(reader::read);
		first.close();
		assertThat(iterator.hasNext()).isFalse();
		assertThat(calls).hasValue(1);
		try (SourceListing second = reader.read()) {
			first.close();
			assertThatIllegalStateException().isThrownBy(reader::read);
			assertThat(second.iterator().next().sourceId()).isEqualTo("a.txt");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "receive", "sourceId", "version" })
	void receiveAndMappingErrorsStopThePassAndReleaseIt(String stage) {
		IllegalStateException failure = new IllegalStateException("failed " + stage);
		AtomicInteger calls = new AtomicInteger();
		MessageSourceReader reader = builder(() -> {
			int call = calls.incrementAndGet();
			if (call == 2 && stage.equals("receive")) {
				throw failure;
			}
			return file(call == 1 ? "a.txt" : "b.txt");
		}).sourceId(m -> {
			if (calls.get() == 2 && stage.equals("sourceId")) {
				throw failure;
			}
			return ((File) m.getPayload()).getName();
		}).version(m -> {
			if (calls.get() == 2 && stage.equals("version")) {
				throw failure;
			}
			return null;
		}).build();
		try (SourceListing listing = reader.read()) {
			var iterator = listing.iterator();
			iterator.next();
			assertThatThrownBy(iterator::hasNext).isSameAs(failure);
			assertThat(iterator.hasNext()).isFalse();
			assertThat(listing.isComplete()).isFalse();
			try (SourceListing next = reader.read()) {
				assertThat(next.isComplete()).isFalse();
			}
		}
	}

	@Test
	void invalidConfigurationAndMappedIdsAreRejected() {
		assertThatIllegalArgumentException().isThrownBy(() -> MessageSourceReader.builder(null));
		assertThatIllegalStateException().isThrownBy(() -> MessageSourceReader.builder(() -> null).build());
		assertThatIllegalArgumentException().isThrownBy(() -> builder(() -> null).sourceId(null));
		assertThatIllegalArgumentException().isThrownBy(() -> builder(() -> null).version(null));
		for (String invalid : java.util.Arrays.asList(null, " ", "bad\uD800")) {
			assertThatIllegalArgumentException()
				.isThrownBy(() -> ids(builder(() -> file("a.txt")).sourceId(m -> invalid).build()));
		}
	}

	private Message<File> file(String name) {
		return new GenericMessage<>(this.root.resolve(name).toFile());
	}

	private Message<InputStream> remote(String directory, String filename) {
		return MessageBuilder.<InputStream>withPayload(new ByteArrayInputStream(new byte[0]))
			.setHeader(FileHeaders.REMOTE_DIRECTORY, directory)
			.setHeader(FileHeaders.REMOTE_FILE, filename)
			.build();
	}

	private static String remoteId(Message<?> message) {
		String directory = message.getHeaders().get(FileHeaders.REMOTE_DIRECTORY, String.class);
		return directory + (directory.endsWith("/") ? "" : "/") + message.getHeaders().get(FileHeaders.REMOTE_FILE);
	}

	private static <T> MessageSourceReader.Builder builder(MessageSource<T> source) {
		return MessageSourceReader.builder(source).sourceId(m -> ((File) m.getPayload()).getName());
	}

	@SafeVarargs
	private static <T> MessageSource<T> queue(Message<T>... messages) {
		var queue = new ArrayDeque<>(List.of(messages));
		return queue::poll;
	}

	private static List<String> ids(SourceReader reader) {
		try (SourceListing listing = reader.read()) {
			List<String> ids = StreamSupport.stream(listing.spliterator(), false)
				.map(DocumentSource::sourceId)
				.toList();
			assertThat(listing.isComplete()).isFalse();
			return ids;
		}
	}

}
