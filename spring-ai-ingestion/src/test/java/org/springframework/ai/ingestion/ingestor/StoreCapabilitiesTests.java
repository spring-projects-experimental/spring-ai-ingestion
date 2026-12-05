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

import org.junit.jupiter.api.Test;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link StoreCapabilities}.
 *
 * @author Soby Chacko
 */
class StoreCapabilitiesTests {

	@Test
	void aStoreThatIsNotInTheListSupportsNeither() {
		VectorStore unknown = new NamedStore();

		assertThat(StoreCapabilities.detect(unknown)).isEqualTo(new StoreCapabilities(false, false));
	}

	@Test
	void simpleVectorStoreSupportsNeither() {
		EmbeddingModel model = new EmbeddingModel() {

			@Override
			public EmbeddingResponse call(EmbeddingRequest request) {
				throw new UnsupportedOperationException();
			}

			@Override
			public float[] embed(Document document) {
				return new float[] { 1 };
			}

		};

		assertThat(StoreCapabilities.detect(SimpleVectorStore.builder(model).build()))
			.isEqualTo(new StoreCapabilities(false, false));
	}

	@Test
	void theListNamesTheStoresThatSupportUpsert() {
		assertThat(StoreCapabilities.detect("org.springframework.ai.vectorstore.pgvector.PgVectorStore"))
			.isEqualTo(new StoreCapabilities(true, true));
		assertThat(StoreCapabilities.detect("org.springframework.ai.vectorstore.qdrant.QdrantVectorStore"))
			.isEqualTo(new StoreCapabilities(true, true));
		assertThat(StoreCapabilities.detect("org.springframework.ai.vectorstore.redis.RedisVectorStore"))
			.isEqualTo(new StoreCapabilities(true, true));
		// Elasticsearch upserts but cannot safely delete by filter
		assertThat(
				StoreCapabilities.detect("org.springframework.ai.vectorstore.elasticsearch.ElasticsearchVectorStore"))
			.isEqualTo(new StoreCapabilities(true, false));
		// OpenSearch upserts only with manageDocumentIds(true), and its delete is
		// unchecked
		assertThat(StoreCapabilities.detect("org.springframework.ai.vectorstore.opensearch.OpenSearchVectorStore"))
			.isEqualTo(new StoreCapabilities(false, false));
	}

	private static final class NamedStore implements VectorStore {

		@Override
		public void add(List<Document> documents) {
		}

		@Override
		public void delete(List<String> idList) {
		}

		@Override
		public void delete(Filter.Expression filterExpression) {
		}

		@Override
		public List<Document> similaritySearch(SearchRequest request) {
			return List.of();
		}

	}

}
