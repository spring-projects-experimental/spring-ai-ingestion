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
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import com.redis.testcontainers.RedisStackContainer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import redis.clients.jedis.RedisClient;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.redis.RedisVectorStore;
import org.springframework.ai.vectorstore.redis.RedisVectorStore.MetadataField;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link CleanupMode#REPLACE_SOURCE} against a real Redis. Needs Docker, and is skipped
 * without it.
 *
 * @author Soby Chacko
 */
@Testcontainers(disabledWithoutDocker = true)
class ReplaceSourceRedisIT extends AbstractReplaceSourceStoreTests {

	private static final AtomicInteger INDEXES = new AtomicInteger();

	@Container
	static RedisStackContainer redis = new RedisStackContainer(
			RedisStackContainer.DEFAULT_IMAGE_NAME.withTag(RedisStackContainer.DEFAULT_TAG));

	private static RedisClient client;

	private String prefix;

	@Override
	protected VectorStore createStore() throws Exception {
		if (client == null) {
			client = RedisClient.builder().hostAndPort(redis.getHost(), redis.getFirstMappedPort()).build();
		}
		String name = "replace-" + INDEXES.incrementAndGet();
		this.prefix = name + ":";
		// The two keys the delete filters on must be declared, as tags, up front. Redis
		// only returns the metadata keys that are declared, so the test also declares the
		// two it reads back; nothing filters on them.
		RedisVectorStore store = RedisVectorStore.builder(client, new HashingEmbeddingModel(DIMENSIONS))
			.indexName(name)
			.prefix(this.prefix)
			.metadataFields(MetadataField.tag("parent_document_id"), MetadataField.tag("ingestion_run_id"),
					MetadataField.tag("scope"), MetadataField.tag("source_id"))
			.dimensions(DIMENSIONS)
			.initializeSchema(true)
			.build();
		store.afterPropertiesSet();
		return store;
	}

	@Override
	protected StoreCapabilities expectedCapabilities() {
		return new StoreCapabilities(true, true);
	}

	@Override
	protected boolean aRowWithOurParentIdButNoRunIdIsDeleted() {
		// "-@run_id:{R}" also matches a row that has no run id
		return true;
	}

	@Test
	void searchFindsEveryRowWhenTheVectorsAreDistinct() {
		// One paragraph per source, each made of a different pattern of two words, so no
		// two chunks share a vector: the nearest-neighbour search is then reliable even
		// after rows have been overwritten and deleted.
		VectorStoreIngestor ingestor = replacing("handbook").build();
		for (int round = 0; round < 3; round++) {
			int flip = round;
			ingestor.ingest(IntStream.range(0, 60)
				.mapToObj(i -> source("file-" + i + ".txt", pattern(i ^ (flip * 5))))
				.toList());
		}

		assertThat(rows()).hasSize(60);
		assertThat(store()
			.similaritySearch(SearchRequest.builder().query("everything").topK(1000).similarityThreshold(0.0).build()))
			.hasSize(60);
	}

	// Six one-token words, each "a" or "b" by the bits of the number: 64 different
	// paragraphs
	private static String pattern(int bits) {
		return IntStream.range(0, 6)
			.mapToObj(bit -> ((bits >> bit) & 1) == 0 ? "a" : "b")
			.collect(Collectors.joining(" "));
	}

	// Read straight from Redis, since its search does not return every row here
	@Override
	List<Document> rows() {
		return RedisRows.read(client, this.prefix);
	}

	@AfterAll
	static void closeClient() {
		if (client != null) {
			client.close();
			client = null;
		}
	}

}
