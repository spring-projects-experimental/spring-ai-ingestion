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
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.sshd.sftp.client.SftpClient.DirEntry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.Embedder;
import org.springframework.ai.ingestion.embed.VectorSpace;
import org.springframework.ai.ingestion.ingestor.CleanupMode;
import org.springframework.ai.ingestion.ingestor.HashingEmbeddingModel;
import org.springframework.ai.ingestion.ingestor.IngestionException;
import org.springframework.ai.ingestion.ingestor.IngestionStage;
import org.springframework.ai.ingestion.ingestor.RecordingStore;
import org.springframework.ai.ingestion.ingestor.StoreCapabilities;
import org.springframework.ai.ingestion.ingestor.VectorStoreIngestor;
import org.springframework.ai.ingestion.parsing.TextDocumentParser;
import org.springframework.ai.ingestion.source.SourceListing;
import org.springframework.ai.ingestion.state.InMemoryIngestionStateRepository;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.integration.config.EnableIntegration;
import org.springframework.integration.file.FileHeaders;
import org.springframework.integration.file.filters.AcceptAllFileListFilter;
import org.springframework.integration.file.remote.FileInfo;
import org.springframework.integration.file.remote.RemoteFileTemplate;
import org.springframework.integration.file.remote.session.CachingSessionFactory;
import org.springframework.integration.sftp.inbound.SftpStreamingMessageSource;
import org.springframework.integration.sftp.session.DefaultSftpSessionFactory;
import org.springframework.integration.sftp.session.SftpSession;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Remote passes against OpenSSH, with real streams and a one-session cache. Needs Docker,
 * and is skipped without it.
 *
 * @author Soby Chacko
 */
@Testcontainers(disabledWithoutDocker = true)
class SftpMessageSourceReaderIT {

	@Container
	@SuppressWarnings("resource")
	static GenericContainer<?> sftp = new GenericContainer<>(
			"atmoz/sftp:debian@sha256:9a561c7779ba254bc218c56be2525e626f6ab29f3dd46a20b5d51a5586189bc1")
		.withExposedPorts(22)
		.withCommand("reader:password:1001::upload");

	private final IngestionScope scope = IngestionScope.of("sftp");

	private final InMemoryIngestionStateRepository state = new InMemoryIngestionStateRepository();

	private final RecordingStore store = new RecordingStore();

	private final AtomicInteger connections = new AtomicInteger();

	private final DefaultSftpSessionFactory factory = new DefaultSftpSessionFactory();

	private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
			IntegrationConfiguration.class);

	private CachingSessionFactory<DirEntry> cache;

	private SftpSession admin;

	private SftpStreamingMessageSource adapter;

	private String directory;

	@BeforeEach
	void setUp() throws IOException {
		this.factory.setHost(sftp.getHost());
		this.factory.setPort(sftp.getMappedPort(22));
		this.factory.setUser("reader");
		this.factory.setPassword("password");
		this.factory.setAllowUnknownKeys(true);
		this.factory.setTimeout(10_000);
		this.admin = this.factory.getSession();
		this.directory = "/upload/" + UUID.randomUUID();
		this.admin.mkdir(this.directory);
		this.cache = new CachingSessionFactory<>(() -> {
			this.connections.incrementAndGet();
			return this.factory.getSession();
		}, 1);
		this.cache.setSessionWaitTimeout(2_000);
		this.adapter = new SftpStreamingMessageSource(new RemoteFileTemplate<>(this.cache),
				Comparator.comparing(DirEntry::getFilename));
		this.adapter.setRemoteDirectory(this.directory);
		this.adapter.setFilter(new AcceptAllFileListFilter<>());
		this.adapter.setMaxFetchSize(-1);
		this.adapter.setFileInfoJson(false);
		this.adapter.setBeanFactory(this.context);
		this.adapter.afterPropertiesSet();
		this.adapter.start();
	}

	@AfterEach
	void tearDown() {
		if (this.adapter != null) {
			this.adapter.stop();
		}
		if (this.cache != null) {
			this.cache.destroy();
		}
		if (this.admin != null) {
			this.admin.close();
		}
		this.factory.destroy();
		this.context.close();
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void addsSkipsAndUpdatesFilesWithoutReconnecting(boolean trailingSlash) throws IOException {
		this.adapter.setRemoteDirectory(this.directory + (trailingSlash ? "/" : ""));
		write("a.txt", "Alpha");
		write("b.txt", "Bravo");
		var ingestor = ingestor(reader().build());

		assertThat(ingestor.ingest().sourcesAdded()).isEqualTo(2);
		assertThat(this.state.find(this.scope, this.directory + "/a.txt")).isPresent();
		assertThat(this.state.find(this.scope, this.directory + "/b.txt")).isPresent();
		assertThat(ingestor.ingest().sourcesUnchanged()).isEqualTo(2);
		assertThat(this.store.upsertCalls).isEqualTo(2);
		assertThat(this.connections).hasValue(1);

		// Change size so the test does not depend on the server's timestamp precision.
		write("a.txt", "Alpha revised");
		var edited = ingestor.ingest();
		assertThat(edited.sourcesUpdated()).isEqualTo(1);
		assertThat(edited.sourcesUnchanged()).isEqualTo(1);
		assertThat(this.store.rows.values()).extracting(Document::getText)
			.containsExactlyInAnyOrder("Alpha revised", "Bravo");
		assertThat(this.store.upsertCalls).isEqualTo(3);
		assertThat(ingestor.ingest().sourcesUnchanged()).isEqualTo(2);
		assertThat(this.connections).hasValue(1);
	}

	@Test
	void retriesTheSameRemoteVersionAfterAnIngestionFailure() throws IOException {
		write("a.txt", "Alpha");
		write("b.txt", "Bravo");
		var ingestor = ingestor(reader().build());
		this.store.failOnUpsertCall = this.store.upsertCalls + 1;

		assertThatExceptionOfType(IngestionException.class).isThrownBy(ingestor::ingest).satisfies(ex -> {
			assertThat(ex.getStage()).isEqualTo(IngestionStage.WRITE);
			assertThat(ex.getSourceId()).isEqualTo(this.directory + "/a.txt");
		});
		var interrupted = this.state.find(this.scope, this.directory + "/a.txt").orElseThrow();
		assertThat(interrupted.finished()).isFalse();

		var retry = ingestor.ingest();
		assertThat(retry.sourcesSeen()).isEqualTo(2);
		assertThat(retry.sourcesWritten()).isEqualTo(2);
		assertThat(retry.sourcesUnchanged()).isZero();
		var recovered = this.state.find(this.scope, this.directory + "/a.txt").orElseThrow();
		assertThat(recovered.version()).isEqualTo(interrupted.version());
		assertThat(recovered.finished()).isTrue();
		assertThat(this.store.rows.values()).extracting(Document::getText).containsExactlyInAnyOrder("Alpha", "Bravo");
		assertThat(this.connections).hasValue(1);
	}

	@Test
	void aParseFailureReleasesTheSessionForTheNextRun() throws IOException {
		this.admin.write(new ByteArrayInputStream(new byte[] { (byte) 0xc3, 0x28 }), this.directory + "/a.txt");
		write("b.txt", "Bravo");
		var ingestor = ingestor(reader().build());

		assertThatExceptionOfType(IngestionException.class).isThrownBy(ingestor::ingest)
			.satisfies(ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.PARSE));
		assertThat(this.store.rows).isEmpty();

		write("a.txt", "Alpha");
		assertThat(ingestor.ingest().sourcesAdded()).isEqualTo(2);
		assertThat(this.store.rows.values()).extracting(Document::getText).containsExactlyInAnyOrder("Alpha", "Bravo");
		assertThat(this.connections).hasValue(1);
	}

	@Test
	void refreshesAnUnfinishedListingAfterAFileIsDeletedBetweenPasses() throws IOException {
		write("a.txt", "Alpha");
		write("b.txt", "Bravo");
		var reader = reader().build();
		// Closed after the first file, while the second is still queued in the adapter
		try (SourceListing listing = reader.read()) {
			assertThat(listing.iterator().next().sourceId()).isEqualTo(this.directory + "/a.txt");
			assertThat(listing.isComplete()).isFalse();
		}
		// b.txt is still queued inside the adapter, but no longer exists on the server.
		assertThat(this.admin.remove(this.directory + "/b.txt")).isTrue();

		try (SourceListing listing = reader.read()) {
			var iterator = listing.iterator();
			assertThat(iterator.next().sourceId()).isEqualTo(this.directory + "/a.txt");
			assertThat(iterator.hasNext()).isFalse();
		}
		assertThat(this.connections).hasValue(1);
	}

	@Test
	void aFileDisappearingDuringAPassFailsVisiblyAndTheNextPassRecovers() throws IOException {
		write("a.txt", "Alpha");
		write("b.txt", "Bravo");
		var reader = reader().build();
		try (SourceListing listing = reader.read()) {
			var iterator = listing.iterator();
			assertThat(iterator.next().sourceId()).isEqualTo(this.directory + "/a.txt");
			assertThat(this.admin.remove(this.directory + "/b.txt")).isTrue();
			assertThatThrownBy(iterator::hasNext).isInstanceOf(UncheckedIOException.class)
				.hasMessageContaining(this.directory + "/b.txt");
			assertThat(iterator.hasNext()).isFalse();
		}

		try (SourceListing listing = reader.read()) {
			var iterator = listing.iterator();
			var source = iterator.next();
			assertThat(source.sourceId()).isEqualTo(this.directory + "/a.txt");
			assertThat(source.resource().getFilename()).isEqualTo("a.txt");
			try (var stream = source.resource().getInputStream()) {
				assertThat(new String(stream.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("Alpha");
			}
			assertThat(iterator.hasNext()).isFalse();
			assertThat(listing.isComplete()).isFalse();
		}
		assertThat(this.connections).hasValue(1);
	}

	private void write(String filename, String text) throws IOException {
		this.admin.write(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)),
				this.directory + "/" + filename);
	}

	private MessageSourceReader.Builder reader() {
		return MessageSourceReader.builder(this.adapter).sourceId(message -> {
			String remoteDirectory = message.getHeaders().get(FileHeaders.REMOTE_DIRECTORY, String.class);
			String separator = remoteDirectory.endsWith("/") ? "" : "/";
			return remoteDirectory + separator + message.getHeaders().get(FileHeaders.REMOTE_FILE, String.class);
		}).version(message -> {
			FileInfo<?> info = message.getHeaders().get(FileHeaders.REMOTE_FILE_INFO, FileInfo.class);
			return info.getModified() + ":" + info.getSize();
		});
	}

	private VectorStoreIngestor ingestor(MessageSourceReader reader) {
		return VectorStoreIngestor.builder()
			.scope(this.scope)
			.reader(reader)
			.parser(new TextDocumentParser())
			.vectorStore(this.store)
			.storeCapabilities(new StoreCapabilities(true, true))
			.embedder(Embedder.builder(new HashingEmbeddingModel(3)).build())
			.vectorSpace(VectorSpace.of("fixed", 3))
			.stateRepository(this.state)
			.cleanupMode(CleanupMode.INCREMENTAL)
			.build();
	}

	@Configuration(proxyBeanMethods = false)
	@EnableIntegration
	static class IntegrationConfiguration {

	}

}
