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

package org.springframework.ai.ingestion.state.jdbc;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.Embedder;
import org.springframework.ai.ingestion.embed.VectorSpace;
import org.springframework.ai.ingestion.ingestor.CleanupMode;
import org.springframework.ai.ingestion.ingestor.CountingVectorStore;
import org.springframework.ai.ingestion.ingestor.HashingEmbeddingModel;
import org.springframework.ai.ingestion.ingestor.IngestionException;
import org.springframework.ai.ingestion.ingestor.IngestionStage;
import org.springframework.ai.ingestion.ingestor.StoreCapabilities;
import org.springframework.ai.ingestion.ingestor.VectorStoreIngestor;
import org.springframework.ai.ingestion.parsing.TextDocumentParser;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.ai.ingestion.state.AbstractIngestionStateRepositoryTests;
import org.springframework.ai.ingestion.state.IngestionRecord;
import org.springframework.ai.ingestion.state.IngestionStateRepository;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link JdbcIngestionStateRepository} against a real PostgreSQL. Needs Docker, and is
 * skipped without it.
 *
 * @author Soby Chacko
 */
@Testcontainers(disabledWithoutDocker = true)
class JdbcIngestionStateRepositoryIT extends AbstractIngestionStateRepositoryTests {

	@Container
	@SuppressWarnings("resource")
	static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(DockerImageName.parse("postgres:17"));

	private static final IngestionScope SCOPE = IngestionScope.of("handbook");

	private JdbcTemplate jdbc;

	@Override
	protected IngestionStateRepository createRepository() {
		this.jdbc = new JdbcTemplate(
				new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
		// The script only creates what is missing, so it runs before every test
		new ResourceDatabasePopulator(new ClassPathResource(JdbcIngestionStateRepository.POSTGRESQL_SCHEMA))
			.execute(this.jdbc.getDataSource());
		this.jdbc.execute("TRUNCATE AI_INGESTION_RECORD, AI_INGESTION_VECTOR_SPACE");
		return new JdbcIngestionStateRepository(this.jdbc);
	}

	// The store is never written in these tests: they stop at the first save, which
	// comes before the store is touched
	private static VectorStoreIngestor ingestor(JdbcIngestionStateRepository repository, CountingVectorStore store) {
		return VectorStoreIngestor.builder()
			.scope(SCOPE)
			.parser(new TextDocumentParser())
			.vectorStore(store)
			.storeCapabilities(new StoreCapabilities(true, true))
			.embedder(Embedder.builder(new HashingEmbeddingModel(8)).build())
			.stateRepository(repository)
			.vectorSpace(VectorSpace.of("fixed", 8))
			.cleanupMode(CleanupMode.INCREMENTAL)
			.build();
	}

	private static DocumentSource textSource(String sourceId) {
		return DocumentSource.of(new ByteArrayResource("hello".getBytes(StandardCharsets.UTF_8)), sourceId);
	}

	private static IngestionRecord record(IngestionScope scope, String sourceId) {
		return new IngestionRecord(scope, sourceId, "v1", "hash", "meta", "fp", List.of("id-1"), List.of(), true, "run",
				Instant.parse("2026-10-27T10:00:00Z"));
	}

	private TransactionTemplate transaction() {
		return new TransactionTemplate(new DataSourceTransactionManager(this.jdbc.getDataSource()));
	}

	@Test
	void changingStateInsideATransactionIsRefusedAndReadingIsNot() {
		JdbcIngestionStateRepository repository = new JdbcIngestionStateRepository(this.jdbc);
		IngestionRecord record = new IngestionRecord(SCOPE, "docs/a.md", "v1", "hash", "meta", "fp", List.of("id-1"),
				List.of(), true, "run", Instant.parse("2026-10-27T10:00:00Z"));
		repository.save(record);

		transaction().executeWithoutResult(status -> {
			assertThat(repository.find(SCOPE, "docs/a.md")).contains(record);
			assertThat(repository.findSourceIds(SCOPE)).containsExactly("docs/a.md");
			assertThatIllegalStateException().isThrownBy(() -> repository.save(record))
				.withMessageContaining("inside a transaction");
			assertThatIllegalStateException()
				.isThrownBy(() -> repository.saveVectorSpace(SCOPE, VectorSpace.of("model-a", 384)))
				.withMessageContaining("inside a transaction");
			assertThatIllegalStateException().isThrownBy(() -> repository.delete(SCOPE, "docs/a.md"))
				.withMessageContaining("inside a transaction");
			assertThat(repository.find(SCOPE, "docs/a.md")).contains(record);
		});
	}

	// A rollback would bring back the old record while the store keeps the new chunks,
	// and a later run would skip the source: the run stops before the store is touched
	@Test
	void anIngestionInsideATransactionStopsBeforeTheStoreIsWritten() {
		JdbcIngestionStateRepository repository = new JdbcIngestionStateRepository(this.jdbc);
		repository.saveVectorSpace(SCOPE, VectorSpace.of("fixed", 8));
		CountingVectorStore store = new CountingVectorStore(
				SimpleVectorStore.builder(new HashingEmbeddingModel(8)).build());

		transaction().executeWithoutResult(status -> assertThatThrownBy(
				() -> ingestor(repository, store).ingest(List.of(textSource("docs/a.txt"))))
			.isInstanceOfSatisfying(IngestionException.class,
					ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.STATE))
			.hasRootCauseMessage("The ingestion state can't be changed inside a transaction: the vector store writes "
					+ "outside it, so a rollback would leave the state out of step with the store. Run the "
					+ "ingestion outside any transaction"));

		assertThat(store.calls()).isEmpty();
		assertThat(repository.find(SCOPE, "docs/a.txt")).isEmpty();
	}

	@Test
	void savingOnAConnectionWithoutAutoCommitIsRefused() {
		JdbcIngestionStateRepository repository = new JdbcIngestionStateRepository(
				new JdbcTemplate(new ManualCommitDataSource()));

		assertThatIllegalStateException().isThrownBy(() -> repository.save(record(SCOPE, "docs/a.md")))
			.withMessageContaining("auto-commit off");
		assertThatIllegalStateException()
			.isThrownBy(() -> repository.saveVectorSpace(SCOPE, VectorSpace.of("model-a", 384)))
			.withMessageContaining("auto-commit off");
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM AI_INGESTION_RECORD", Integer.class)).isZero();
	}

	@Test
	void deletingOnAConnectionWithoutAutoCommitIsRefused() {
		JdbcIngestionStateRepository repository = new JdbcIngestionStateRepository(this.jdbc);
		IngestionRecord record = record(SCOPE, "docs/a.md");
		repository.save(record);
		JdbcIngestionStateRepository manualCommit = new JdbcIngestionStateRepository(
				new JdbcTemplate(new ManualCommitDataSource()));

		assertThatIllegalStateException().isThrownBy(() -> manualCommit.delete(SCOPE, "docs/a.md"))
			.withMessageContaining("auto-commit off");
		assertThat(repository.find(SCOPE, "docs/a.md")).contains(record);
	}

	// Without a Spring transaction the saves would seem to work, and be rolled back
	// when the connection closes, while the store keeps the new chunks
	@Test
	void anIngestionOnConnectionsWithoutAutoCommitStopsBeforeTheStoreIsWritten() {
		new JdbcIngestionStateRepository(this.jdbc).saveVectorSpace(SCOPE, VectorSpace.of("fixed", 8));
		JdbcIngestionStateRepository repository = new JdbcIngestionStateRepository(
				new JdbcTemplate(new ManualCommitDataSource()));
		CountingVectorStore store = new CountingVectorStore(
				SimpleVectorStore.builder(new HashingEmbeddingModel(8)).build());

		assertThatThrownBy(() -> ingestor(repository, store).ingest(List.of(textSource("docs/a.txt"))))
			.isInstanceOfSatisfying(IngestionException.class,
					ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.STATE))
			.hasRootCauseMessage(
					"The ingestion state can't be changed on a connection with auto-commit off: the change "
							+ "could be rolled back after the vector store was written, leaving the state out of step with "
							+ "the store. Use connections that commit each statement");
		assertThat(store.calls()).isEmpty();
	}

	// The key is stored: a change to how it is made would lose every existing row. The
	// values were worked out apart from this code, from the length-prefixed UTF-8 parts.
	@Test
	void theStoredKeysArePinned() {
		JdbcIngestionStateRepository repository = new JdbcIngestionStateRepository(this.jdbc);
		repository.save(record(SCOPE, "docs/a.md"));
		repository.save(record(IngestionScope.of("ハンドブック"), "docs/日本\uD83D\uDE00.md"));
		repository.save(record(IngestionScope.of("ab"), "c"));
		repository.save(record(IngestionScope.of("a"), "bc"));
		repository.saveVectorSpace(SCOPE, VectorSpace.of("model-a", 384));

		assertThat(this.jdbc.queryForList("SELECT id FROM AI_INGESTION_RECORD", String.class))
			.containsExactlyInAnyOrder("a0258cbf24e6c028036f9d9afc96b0f15de3b6128e0febff6b283bd9ad9dd3e3",
					"aa48d28ded6dccbacf702221409f50e44d635216d649d2f05ad08b2d84858394",
					"f2939f903016e5bb29b1e4a61cdbd376220ca03a24180b39995f2d50f2e0a647",
					"b534ce16ac9c8b36823f39a395ce8e0e3c7ad9605b82b5444f18cadacd217a5d");
		assertThat(this.jdbc.queryForObject("SELECT id FROM AI_INGESTION_VECTOR_SPACE", String.class))
			.isEqualTo("105975ae2e6a8c62d858162cbb4c89dd651a683c38a56a1200029bb54f9fe475");
		assertThat(this.jdbc.queryForObject("SELECT scope_key FROM AI_INGESTION_RECORD WHERE scope = ?", String.class,
				SCOPE.id()))
			.isEqualTo("105975ae2e6a8c62d858162cbb4c89dd651a683c38a56a1200029bb54f9fe475");
	}

	@Test
	void sourceIdLookupChecksBothTheScopeDigestAndTheFullScope() {
		JdbcIngestionStateRepository repository = new JdbcIngestionStateRepository(this.jdbc);
		IngestionScope other = IngestionScope.of("other");
		repository.save(record(SCOPE, "docs/a.md"));
		repository.save(record(other, "docs/other.md"));
		// Make another scope share the digest, without needing a real hash collision.
		this.jdbc.update("""
				UPDATE AI_INGESTION_RECORD SET scope_key =
				(SELECT scope_key FROM AI_INGESTION_RECORD WHERE scope = ?) WHERE scope = ?""", SCOPE.id(), other.id());

		assertThat(repository.findSourceIds(SCOPE)).containsExactly("docs/a.md");
		// A matching scope name alone must not bypass the indexed digest lookup.
		assertThat(repository.findSourceIds(other)).isEmpty();
		assertThat(repository.find(other, "docs/other.md")).contains(record(other, "docs/other.md"));
	}

	@Test
	void sourceIdLookupHasAnIndexOnTheScopeDigest() {
		assertThat(this.jdbc.queryForList("""
				SELECT indexdef FROM pg_indexes
				WHERE schemaname = current_schema() AND indexname = 'ai_ingestion_record_scope_idx'""", String.class))
			.singleElement()
			.asString()
			.contains("USING btree (scope_key)");
	}

	// A row found by its key, but holding another scope or source, is never returned
	@Test
	void aRowWhoseStoredIdentityDiffersFromItsKeyIsRefused() {
		JdbcIngestionStateRepository repository = new JdbcIngestionStateRepository(this.jdbc);
		repository.save(record(SCOPE, "docs/a.md"));
		repository.saveVectorSpace(SCOPE, VectorSpace.of("model-a", 384));

		this.jdbc.update("UPDATE AI_INGESTION_RECORD SET source_id = 'docs/b.md'");
		assertThatIllegalStateException().isThrownBy(() -> repository.find(SCOPE, "docs/a.md"))
			.withMessageContaining("belongs to another one");
		assertThatIllegalStateException().isThrownBy(() -> repository.delete(SCOPE, "docs/a.md"))
			.withMessageContaining("belongs to another one");
		assertThat(this.jdbc.queryForObject("SELECT source_id FROM AI_INGESTION_RECORD", String.class))
			.isEqualTo("docs/b.md");
		this.jdbc.update("UPDATE AI_INGESTION_RECORD SET source_id = 'docs/a.md', scope = 'other'");
		assertThatIllegalStateException().isThrownBy(() -> repository.find(SCOPE, "docs/a.md"))
			.withMessageContaining("belongs to another one");
		assertThatIllegalStateException().isThrownBy(() -> repository.delete(SCOPE, "docs/a.md"))
			.withMessageContaining("belongs to another one");
		assertThat(this.jdbc.queryForObject("SELECT scope FROM AI_INGESTION_RECORD", String.class)).isEqualTo("other");
		this.jdbc.update("UPDATE AI_INGESTION_VECTOR_SPACE SET scope = 'other'");
		assertThatIllegalStateException().isThrownBy(() -> repository.findVectorSpace(SCOPE))
			.withMessageContaining("belongs to another one");
	}

	// Keeps the long-id fixture honest: PostgreSQL can't index it as plain text, which is
	// why the tables are keyed by a digest
	@Test
	void theLongIdsOfTheContractTestsDoNotFitATextPrimaryKey() {
		this.jdbc.execute("DROP TABLE IF EXISTS plain_text_key");
		this.jdbc.execute("CREATE TABLE plain_text_key (k TEXT PRIMARY KEY)");
		try {
			assertThatThrownBy(() -> this.jdbc.update("INSERT INTO plain_text_key VALUES (?)",
					"docs/" + varied("source", 5_000) + ".md"))
				.hasMessageContaining("index row size");
		}
		finally {
			this.jdbc.execute("DROP TABLE plain_text_key");
		}
	}

	@Test
	void theRecordIsInOneRowOfTheTable() {
		IngestionRecord record = new IngestionRecord(SCOPE, "docs/a.md", "v1", "hash", "meta", "fp",
				List.of("id-1", "id-2"), List.of(), true, "run", Instant.parse("2026-10-27T10:00:00Z"));

		new JdbcIngestionStateRepository(this.jdbc).save(record);

		assertThat(this.jdbc.queryForObject(
				"SELECT array_to_string(chunk_ids, ' ') FROM AI_INGESTION_RECORD WHERE scope = 'handbook'",
				String.class))
			.isEqualTo("id-1 id-2");
	}

	// Hands out connections that leave the commit to the caller, as some pools can be
	// set to do
	private static final class ManualCommitDataSource extends DriverManagerDataSource {

		ManualCommitDataSource() {
			super(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		}

		@Override
		public Connection getConnection() throws SQLException {
			Connection connection = super.getConnection();
			connection.setAutoCommit(false);
			return connection;
		}

	}

}
