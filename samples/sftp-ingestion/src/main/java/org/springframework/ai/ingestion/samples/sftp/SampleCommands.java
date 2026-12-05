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

package org.springframework.ai.ingestion.samples.sftp;

import java.util.List;

import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.ingestor.IngestionResult;
import org.springframework.ai.ingestion.ingestor.VectorStoreIngestor;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;

/**
 * Runs one command per start: ingest the SFTP folder, delete one source, or search.
 *
 * @author Soby Chacko
 */
@Component
class SampleCommands {

	private final VectorStoreIngestor ingestor;

	private final PgVectorStore store;

	private final IngestionScope scope;

	private final Environment environment;

	SampleCommands(VectorStoreIngestor ingestor, PgVectorStore store, IngestionScope scope, Environment environment) {
		this.ingestor = ingestor;
		this.store = store;
		this.scope = scope;
		this.environment = environment;
	}

	void run() {
		String action = this.environment.getRequiredProperty("sample.action");
		switch (action) {
			case "ingest" -> print(this.ingestor.ingest());
			case "delete" -> {
				String id = this.environment.getRequiredProperty("sample.delete");
				Assert.hasText(id, "Set sample.delete to the exact source id");
				print(this.ingestor.delete(List.of(id)));
			}
			case "search" -> Assert.hasText(this.environment.getProperty("sample.query"), "Set sample.query");
			default -> throw new IllegalArgumentException("sample.action must be ingest, delete or search");
		}
		String query = this.environment.getProperty("sample.query", "");
		if (!query.isBlank()) {
			search(query).forEach(document -> System.out.printf("%s: %s%n", document.getMetadata().get("source_id"),
					document.getText()));
		}
	}

	List<Document> search(String query) {
		return this.store.similaritySearch(SearchRequest.builder()
			.query(query)
			.topK(3)
			.filterExpression(new FilterExpressionBuilder().eq("scope", this.scope.id()).build())
			.build());
	}

	private static void print(IngestionResult result) {
		System.out.printf("seen=%d added=%d updated=%d unchanged=%d deleted=%d chunks=%d failed=%d%n",
				result.sourcesSeen(), result.sourcesAdded(), result.sourcesUpdated(), result.sourcesUnchanged(),
				result.sourcesDeleted(), result.chunksWritten(), result.failed());
	}

}
