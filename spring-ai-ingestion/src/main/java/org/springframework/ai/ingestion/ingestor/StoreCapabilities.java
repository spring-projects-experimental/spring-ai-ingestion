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

import java.util.Map;

import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.util.Assert;

/**
 * What a vector store can do that the ingestor relies on.
 * <p>
 * Core Spring AI has no way to ask a store whether it supports {@code upsert}: the
 * default method throws, and trying it would make a wrong setup show up only when a job
 * runs. So {@link #detect(VectorStore)} looks the store's class up in a short list. It
 * goes by class name, so this project does not depend on any store module. A store that
 * is not listed, or is wrapped in another class, is taken to support neither, and the
 * ingestor refuses it, since every write is an {@code upsert}. The caller can state the
 * capabilities when building the ingestor.
 *
 * @param upsert whether the store writes chunks together with vectors that are already
 * computed, replacing a chunk with the same id
 * @param filteredDelete whether the store can delete the chunks matching a filter on
 * their metadata, which cleaning up a source's old chunks needs
 * @author Soby Chacko
 * @since 0.1.0
 */
public record StoreCapabilities(boolean upsert, boolean filteredDelete) {

	private static final StoreCapabilities BOTH = new StoreCapabilities(true, true);

	private static final StoreCapabilities NEITHER = new StoreCapabilities(false, false);

	// Elasticsearch maps metadata as analyzed text, so a filter on a source id can match
	// other sources too, and nothing refreshes between a write and a delete: it supports
	// upsert only, which is enough for every mode but REPLACE_SOURCE. OpenSearch is left
	// off until it has been checked.
	private static final Map<String, StoreCapabilities> KNOWN = Map.of(
			"org.springframework.ai.vectorstore.pgvector.PgVectorStore", BOTH,
			"org.springframework.ai.vectorstore.qdrant.QdrantVectorStore", BOTH,
			"org.springframework.ai.vectorstore.redis.RedisVectorStore", BOTH,
			"org.springframework.ai.vectorstore.elasticsearch.ElasticsearchVectorStore",
			new StoreCapabilities(true, false));

	/**
	 * Work out what a store can do from its class.
	 * @param vectorStore the store
	 * @return its capabilities, or neither if the store is not known
	 * @since 0.1.0
	 */
	public static StoreCapabilities detect(VectorStore vectorStore) {
		Assert.notNull(vectorStore, "vectorStore must not be null");
		return detect(vectorStore.getClass().getName());
	}

	// Separate so the list can be tested without the store modules on the classpath
	static StoreCapabilities detect(String className) {
		return KNOWN.getOrDefault(className, NEITHER);
	}

}
