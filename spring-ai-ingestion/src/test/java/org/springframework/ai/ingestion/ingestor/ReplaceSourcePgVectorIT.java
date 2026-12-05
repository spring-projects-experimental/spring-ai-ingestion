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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.containers.wait.strategy.WaitAllStrategy;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * {@link CleanupMode#REPLACE_SOURCE} against a real pgvector database. Needs Docker, and
 * is skipped without it.
 *
 * @author Soby Chacko
 */
@Testcontainers(disabledWithoutDocker = true)
class ReplaceSourcePgVectorIT extends AbstractReplaceSourceStoreTests {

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

	// No vector index, so the suite's search is exact and returns every row
	@Override
	protected VectorStore createStore() throws Exception {
		JdbcTemplate jdbc = new JdbcTemplate(
				new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
		PgVectorStore store = PgVectorStore.builder(jdbc, new HashingEmbeddingModel(DIMENSIONS))
			.vectorTableName("replace_" + TABLES.incrementAndGet())
			.dimensions(DIMENSIONS)
			.indexType(PgVectorStore.PgIndexType.NONE)
			.initializeSchema(true)
			.removeExistingVectorStoreTable(true)
			.build();
		store.afterPropertiesSet();
		return store;
	}

	// The shared ids plus a newline, which pgvector's jsonpath filter must match exactly
	@Override
	protected List<String> awkwardSourceIds() {
		List<String> ids = new ArrayList<>(super.awkwardSourceIds());
		ids.add("new\nline.txt");
		return ids;
	}

	@Override
	protected StoreCapabilities expectedCapabilities() {
		return new StoreCapabilities(true, true);
	}

	@Override
	protected boolean aRowWithOurParentIdButNoRunIdIsDeleted() {
		// jsonpath "!=" does not match a row that has no run id
		return false;
	}

}
