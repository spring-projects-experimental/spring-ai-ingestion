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

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

import io.awspring.cloud.s3.integration.S3FileInfo;
import io.awspring.cloud.s3.integration.S3SessionFactory;
import io.awspring.cloud.s3.integration.S3StreamingMessageSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Object;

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
import org.springframework.integration.file.remote.RemoteFileTemplate;
import org.springframework.messaging.Message;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * S3 streaming against MinIO, with one HTTP connection to expose unclosed responses.
 * Needs Docker, and is skipped without it.
 *
 * @author Soby Chacko
 */
@Testcontainers(disabledWithoutDocker = true)
class S3MessageSourceReaderIT {

	// Pin the MinIO release mirrored under Thanos.
	@Container
	@SuppressWarnings("resource")
	static GenericContainer<?> minio = new GenericContainer<>(
			"quay.io/thanos/minio:RELEASE.2025-09-07T16-13-09Z@sha256:14cea493d9a34af32f524e538b8346cf79f3321eff8e708c1e2960462bd8936e")
		.withExposedPorts(9000)
		.withEnv("MINIO_ROOT_USER", "minioadmin")
		.withEnv("MINIO_ROOT_PASSWORD", "minioadmin")
		.withCommand("server", "/data")
		.waitingFor(Wait.forHttp("/minio/health/ready").forPort(9000));

	private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
			IntegrationConfiguration.class);

	private final Requests requests = new Requests();

	private final IngestionScope scope = IngestionScope.of("s3");

	private final InMemoryIngestionStateRepository state = new InMemoryIngestionStateRepository();

	private final RecordingStore store = new RecordingStore();

	private final String bucket = "ingestion-" + UUID.randomUUID();

	private S3Client client;

	private S3StreamingMessageSource adapter;

	@BeforeEach
	void setUp() {
		URI endpoint = URI.create("http://" + minio.getHost() + ":" + minio.getMappedPort(9000));
		this.client = S3Client.builder()
			.endpointOverride(endpoint)
			.region(Region.US_EAST_1)
			.credentialsProvider(
					StaticCredentialsProvider.create(AwsBasicCredentials.create("minioadmin", "minioadmin")))
			.forcePathStyle(true)
			.httpClientBuilder(ApacheHttpClient.builder()
				.maxConnections(1)
				.connectionAcquisitionTimeout(Duration.ofSeconds(2))
				.connectionTimeout(Duration.ofSeconds(10))
				.socketTimeout(Duration.ofSeconds(10)))
			.overrideConfiguration(c -> c.addExecutionInterceptor(this.requests).apiCallTimeout(Duration.ofSeconds(15)))
			.build();
		this.client.createBucket(r -> r.bucket(this.bucket));
		S3SessionFactory sessions = new S3SessionFactory(this.client);
		sessions.setEndpoint(endpoint.toString());
		this.adapter = new S3StreamingMessageSource(new RemoteFileTemplate<>(sessions),
				Comparator.comparing(S3Object::key));
		this.adapter.setRemoteDirectory(this.bucket + "/docs/");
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
		if (this.client != null) {
			this.client.close();
		}
		this.context.close();
	}

	@Test
	void readsMoreThanOnePageAndClosesEveryResponseIncludingTheRepeatedObject() throws IOException {
		List<String> keys = IntStream.range(0, 1001).mapToObj(i -> "docs/file-%04d.txt".formatted(i)).toList();
		keys.forEach(key -> put(key, "content"));
		put("elsewhere/excluded.txt", "excluded");
		List<String> ids = new ArrayList<>();

		try (SourceListing listing = reader().build().read()) {
			for (var source : listing) {
				ids.add(source.sourceId());
				if (source.sourceId().endsWith("file-1000.txt")) {
					assertThat(source.resource().getFilename()).isEqualTo("file-1000.txt");
					try (var stream = source.resource().getInputStream()) {
						assertThat(new String(stream.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("content");
					}
				}
			}
			assertThat(listing.isComplete()).isFalse();
		}

		assertThat(ids).containsExactlyElementsOf(keys.stream().map(this::id).toList());
		List<String> gets = new ArrayList<>(keys);
		gets.add(keys.get(0));
		assertThat(this.requests.gets).containsExactlyElementsOf(gets);
		assertThat(this.requests.lists).extracting(ListObjectsRequest::marker)
			.containsExactly(null, "docs/file-0999.txt", null, "docs/file-0999.txt");
		assertThat(this.requests.lists).allSatisfy(request -> {
			assertThat(request.bucket()).isEqualTo(this.bucket);
			assertThat(request.prefix()).isEqualTo("docs/");
		});
		assertResponsesClosed(1002);
	}

	@Test
	void unchangedPassesStillGetEveryObjectAndEtagChangesTriggerUpdates() {
		String originalEtag = put("docs/one/a.txt", "Alpha");
		put("docs/two/a.txt", "Bravo");
		put("elsewhere/a.txt", "excluded");
		var ingestor = ingestor(reader().build());
		assertThat(ingestor.ingest().sourcesAdded()).isEqualTo(2);
		assertThat(this.state.find(this.scope, id("docs/one/a.txt")).orElseThrow().version())
			.startsWith(originalEtag + ":");
		assertThat(this.state.find(this.scope, id("docs/two/a.txt"))).isPresent();
		assertResponsesClosed(3);
		this.requests.clear();

		var unchanged = ingestor.ingest();
		assertThat(unchanged.sourcesUnchanged()).isEqualTo(2);
		assertThat(unchanged.sourcesWritten()).isZero();
		assertThat(this.store.upserted).extracting(Document::getText).containsExactly("Alpha", "Bravo");
		assertThat(this.requests.gets).containsExactly("docs/one/a.txt", "docs/two/a.txt", "docs/one/a.txt");
		assertThat(this.requests.lists).hasSize(2);
		assertResponsesClosed(3);
		assertThat(this.requests.responses).allSatisfy(response -> assertThat(response.read).isFalse());

		// A same-size edit still changes the ETag carried in the listing metadata.
		String editedEtag = put("docs/one/a.txt", "Omega");
		assertThat(editedEtag).isNotEqualTo(originalEtag);
		var edited = ingestor.ingest();
		assertThat(edited.sourcesUpdated()).isEqualTo(1);
		assertThat(edited.sourcesUnchanged()).isEqualTo(1);
		assertThat(this.store.upserted).extracting(Document::getText).containsExactly("Alpha", "Bravo", "Omega");
		assertThat(this.state.find(this.scope, id("docs/one/a.txt")).orElseThrow().version())
			.startsWith(editedEtag + ":");
		assertResponsesClosed(6);
	}

	@Test
	void refreshesAQueuedObjectDeletedBetweenPasses() {
		put("docs/a.txt", "Alpha");
		put("docs/b.txt", "Bravo");
		var reader = reader().build();
		// Closed after the first object, while the second is still queued in the adapter
		try (SourceListing listing = reader.read()) {
			assertThat(listing.iterator().next().sourceId()).isEqualTo(id("docs/a.txt"));
		}
		this.client.deleteObject(r -> r.bucket(this.bucket).key("docs/b.txt"));

		try (SourceListing listing = reader.read()) {
			var iterator = listing.iterator();
			assertThat(iterator.next().sourceId()).isEqualTo(id("docs/a.txt"));
			assertThat(iterator.hasNext()).isFalse();
		}
		// The second pass ends when the adapter lists again and offers a.txt once more
		assertThat(this.requests.gets).containsExactly("docs/a.txt", "docs/a.txt", "docs/a.txt");
		assertThat(this.requests.lists).hasSize(3);
		assertResponsesClosed(3);
	}

	@Test
	void aDeletedObjectFailsDuringThePassAndTheNextPassRecovers() throws IOException {
		put("docs/a.txt", "Alpha");
		put("docs/b.txt", "Bravo");
		var reader = reader().build();
		try (SourceListing listing = reader.read()) {
			var iterator = listing.iterator();
			iterator.next().resource().getInputStream().close();
			this.client.deleteObject(r -> r.bucket(this.bucket).key("docs/b.txt"));
			assertThatThrownBy(iterator::hasNext).isInstanceOf(NoSuchKeyException.class);
			assertThat(iterator.hasNext()).isFalse();
		}

		assertThat(ingestor(reader).ingest().sourcesAdded()).isEqualTo(1);
		assertThat(this.store.upserted).extracting(Document::getText).containsExactly("Alpha");
		assertResponsesClosed(3);
	}

	@ParameterizedTest
	@ValueSource(strings = { "early", "mapping", "parsing" })
	void releasesTheResponseOnEarlyAndFailedExits(String exit) throws IOException {
		byte[] invalid = { (byte) 0xc3, 0x28 };
		this.client.putObject(r -> r.bucket(this.bucket).key("docs/a.txt"), RequestBody.fromBytes(invalid));
		put("docs/b.txt", "Bravo");
		AtomicBoolean failMapping = new AtomicBoolean(exit.equals("mapping"));
		var builder = reader().sourceId(message -> {
			if (failMapping.getAndSet(false)) {
				throw new IllegalArgumentException("mapping failed");
			}
			return sourceId(message);
		});
		var reader = builder.build();
		if (exit.equals("parsing")) {
			assertThatExceptionOfType(IngestionException.class).isThrownBy(() -> ingestor(reader).ingest())
				.satisfies(ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.PARSE));
		}
		else {
			try (SourceListing listing = reader.read()) {
				var iterator = listing.iterator();
				if (exit.equals("mapping")) {
					assertThatIllegalArgumentException().isThrownBy(iterator::hasNext).withMessage("mapping failed");
				}
				else {
					assertThat(iterator.next().sourceId()).isEqualTo(id("docs/a.txt"));
				}
			}
		}
		assertResponsesClosed(1);

		// A new listing needs the same single HTTP connection, as well as the reader
		// guard.
		try (SourceListing listing = reader.read();
				var stream = listing.iterator().next().resource().getInputStream()) {
			assertThat(stream.readAllBytes()).containsExactly(invalid);
		}
		assertResponsesClosed(2);
	}

	private String put(String key, String text) {
		return this.client.putObject(r -> r.bucket(this.bucket).key(key), RequestBody.fromString(text)).eTag();
	}

	private String id(String key) {
		return "s3://" + this.bucket + "/" + key;
	}

	private static String sourceId(Message<?> message) {
		return "s3://" + message.getHeaders().get(FileHeaders.REMOTE_DIRECTORY) + "/"
				+ message.getHeaders().get(FileHeaders.REMOTE_FILE);
	}

	private MessageSourceReader.Builder reader() {
		return MessageSourceReader.builder(this.adapter)
			.sourceId(S3MessageSourceReaderIT::sourceId)
			.version(message -> {
				S3Object object = message.getHeaders()
					.get(FileHeaders.REMOTE_FILE_INFO, S3FileInfo.class)
					.getFileInfo();
				return object.eTag() + ":" + object.lastModified() + ":" + object.size();
			});
	}

	private void assertResponsesClosed(int count) {
		assertThat(this.requests.responses).hasSize(count).allSatisfy(response -> assertThat(response.closed).isTrue());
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

	private static final class Requests implements ExecutionInterceptor {

		final List<String> gets = new ArrayList<>();

		final List<ListObjectsRequest> lists = new ArrayList<>();

		final List<TrackedResponse> responses = new ArrayList<>();

		@Override
		public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes attributes) {
			if (context.request() instanceof GetObjectRequest request) {
				this.gets.add(request.key());
			}
			else if (context.request() instanceof ListObjectsRequest request) {
				this.lists.add(request);
			}
		}

		@Override
		public Optional<InputStream> modifyHttpResponseContent(Context.ModifyHttpResponse context,
				ExecutionAttributes attributes) {
			if (context.request() instanceof GetObjectRequest && context.httpResponse().isSuccessful()) {
				return context.responseBody().map(body -> {
					TrackedResponse response = new TrackedResponse(body);
					this.responses.add(response);
					return response;
				});
			}
			return context.responseBody();
		}

		void clear() {
			this.gets.clear();
			this.lists.clear();
			this.responses.clear();
		}

	}

	private static final class TrackedResponse extends FilterInputStream {

		boolean read;

		boolean closed;

		TrackedResponse(InputStream stream) {
			super(stream);
		}

		@Override
		public int read() throws IOException {
			this.read = true;
			return super.read();
		}

		@Override
		public int read(byte[] bytes, int offset, int length) throws IOException {
			this.read = true;
			return super.read(bytes, offset, length);
		}

		@Override
		public void close() throws IOException {
			super.close();
			this.closed = true;
		}

	}

}
