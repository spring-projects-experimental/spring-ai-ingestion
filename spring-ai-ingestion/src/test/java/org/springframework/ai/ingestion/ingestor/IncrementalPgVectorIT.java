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

package org.springframework.ai.ingestion.ingestor;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.containers.wait.strategy.WaitAllStrategy;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * {@link CleanupMode#INCREMENTAL} and {@link CleanupMode#FULL} against a real pgvector
 * database. Needs Docker, and is skipped without it.
 *
 * @author Soby Chacko
 */
@Testcontainers(disabledWithoutDocker = true)
class IncrementalPgVectorIT extends AbstractIncrementalStoreTests {

	private static final AtomicInteger TABLES = new AtomicInteger();

	@Container
	@SuppressWarnings("resource")
	static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
			DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
		.withUsername("postgres")
		.withPassword("postgres")
		.waitingFor(new WaitAllStrategy()
			.withStrategy(Wait.forLogMessage(".*database system is ready to accept connections.*\\s", 2))
			.withStrategy(Wait.forListeningPort()));

	private JdbcTemplate jdbc;

	private String table;

	@Override
	protected VectorStore createStore() throws Exception {
		this.jdbc = new JdbcTemplate(
				new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
		this.table = "incremental_" + TABLES.incrementAndGet();
		PgVectorStore store = PgVectorStore.builder(this.jdbc, new HashingEmbeddingModel(DIMENSIONS))
			.vectorTableName(this.table)
			.dimensions(DIMENSIONS)
			.initializeSchema(true)
			.removeExistingVectorStoreTable(true)
			.build();
		store.afterPropertiesSet();
		return store;
	}

	// Read straight from the table
	@Override
	protected List<Document> rows() {
		return this.jdbc.query("select id::text, content, metadata::jsonb ->> 'source_id' from " + this.table,
				(row, i) -> Document.builder()
					.id(row.getString(1))
					.text(row.getString(2))
					.metadata("source_id", row.getString(3))
					.build());
	}

}
