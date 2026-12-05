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

package org.springframework.ai.ingestion.samples.safereruns;

import java.util.List;

import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.ingestor.IngestionResult;
import org.springframework.ai.ingestion.ingestor.VectorStoreIngestor;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Ingests the folder once, then prints the result and the number of rows in the store.
 *
 * @author Soby Chacko
 */
@Component
class IngestRunner implements CommandLineRunner {

	private final VectorStoreIngestor ingestor;

	private final JdbcTemplate jdbcTemplate;

	private final VectorStore vectorStore;

	private final String query;

	IngestRunner(VectorStoreIngestor ingestor, JdbcTemplate jdbcTemplate, VectorStore vectorStore,
			@Value("${sample.query:}") String query) {
		this.ingestor = ingestor;
		this.jdbcTemplate = jdbcTemplate;
		this.vectorStore = vectorStore;
		this.query = query;
	}

	@Override
	public void run(String... args) {
		IngestionResult result = this.ingestor.ingest();

		System.out.println();
		System.out.printf("  pages seen: %d, pages written: %d, chunks written: %d%n", result.sourcesSeen(),
				result.sourcesWritten(), result.chunksWritten());
		System.out.printf("  added: %d, updated: %d, unchanged: %d%n", result.sourcesAdded(), result.sourcesUpdated(),
				result.sourcesUnchanged());
		System.out.printf("  absent: %d, deleted: %d, deletion by absence: %s%n", result.sourcesAbsent(),
				result.sourcesDeleted(), result.deletionByAbsence());
		result.failures()
			.forEach(failure -> System.out.println("  FAILED " + failure.sourceId() + " at " + failure.stage() + ": "
					+ failure.exception().getMessage()));

		Integer rows = this.jdbcTemplate.queryForObject("select count(*) from safe_reruns", Integer.class);
		System.out.println("Rows in the store: " + rows);
		System.out.println();
		if (!this.query.isBlank()) {
			System.out.println("Search: " + this.query);
			search(this.query).forEach(document -> System.out.println("  " + document.getMetadata().get("source_id")));
		}
	}

	List<Document> search(String text) {
		return this.vectorStore.similaritySearch(
				SearchRequest.builder().query(text).topK(3).filterExpression("scope == 'handbook'").build());
	}

}
