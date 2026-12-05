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

import java.io.IOException;
import java.net.URISyntaxException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import org.apache.hc.core5.http.HttpHost;
import org.junit.jupiter.api.AfterAll;
import org.testcontainers.elasticsearch.ElasticsearchContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.elasticsearch.ElasticsearchVectorStore;
import org.springframework.ai.vectorstore.elasticsearch.ElasticsearchVectorStoreOptions;

/**
 * {@link CleanupMode#INCREMENTAL} and {@link CleanupMode#FULL} against a real
 * Elasticsearch. Needs Docker, and is skipped without it.
 *
 * @author Soby Chacko
 */
@Testcontainers(disabledWithoutDocker = true)
class IncrementalElasticsearchIT extends AbstractIncrementalStoreTests {

	private static final AtomicInteger INDICES = new AtomicInteger();

	@Container
	static ElasticsearchContainer elasticsearch = new ElasticsearchContainer(
			DockerImageName.parse("elasticsearch:9.2.0"))
		.withEnv("xpack.security.enabled", "false");

	private static Rest5Client client;

	private VectorStore store;

	private String index;

	@Override
	protected VectorStore createStore() throws URISyntaxException {
		if (client == null) {
			client = Rest5Client.builder(HttpHost.create(elasticsearch.getHttpHostAddress())).build();
		}
		this.index = "incremental-" + INDICES.incrementAndGet();
		ElasticsearchVectorStoreOptions options = new ElasticsearchVectorStoreOptions();
		options.setIndexName(this.index);
		options.setDimensions(DIMENSIONS);
		ElasticsearchVectorStore store = ElasticsearchVectorStore.builder(client, new HashingEmbeddingModel(DIMENSIONS))
			.options(options)
			.initializeSchema(true)
			.build();
		store.afterPropertiesSet();
		this.store = store;
		return store;
	}

	// Search sees writes only after a refresh, which the ingestor never needs: it
	// deletes by id. The tests hold a handful of rows.
	@Override
	protected List<Document> rows() {
		try {
			client.performRequest(new Request("POST", "/" + this.index + "/_refresh"));
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
		return this.store
			.similaritySearch(SearchRequest.builder().query("everything").topK(1000).similarityThreshold(0.0).build());
	}

	@AfterAll
	static void closeClient() throws IOException {
		if (client != null) {
			client.close();
			client = null;
		}
	}

}
