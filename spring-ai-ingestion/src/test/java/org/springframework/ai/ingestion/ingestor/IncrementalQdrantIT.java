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

import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import org.junit.jupiter.api.AfterAll;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.qdrant.QdrantContainer;
import org.testcontainers.utility.DockerImageName;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;

/**
 * {@link CleanupMode#INCREMENTAL} and {@link CleanupMode#FULL} against a real Qdrant.
 * Needs Docker, and is skipped without it.
 *
 * @author Soby Chacko
 */
@Testcontainers(disabledWithoutDocker = true)
class IncrementalQdrantIT extends AbstractIncrementalStoreTests {

	private static final AtomicInteger COLLECTIONS = new AtomicInteger();

	@Container
	static QdrantContainer qdrant = new QdrantContainer(DockerImageName.parse("qdrant/qdrant:v1.18.0"));

	private static QdrantClient client;

	private VectorStore store;

	@Override
	protected VectorStore createStore() throws Exception {
		if (client == null) {
			client = new QdrantClient(
					QdrantGrpcClient.newBuilder(qdrant.getHost(), qdrant.getGrpcPort(), false).build());
		}
		QdrantVectorStore store = QdrantVectorStore.builder(client, new HashingEmbeddingModel(DIMENSIONS))
			.collectionName("incremental_" + COLLECTIONS.incrementAndGet())
			.initializeSchema(true)
			.build();
		store.afterPropertiesSet();
		this.store = store;
		return store;
	}

	// Through search, which on Qdrant returns every row when asked for more than there
	// are: the tests hold a handful
	@Override
	protected List<Document> rows() {
		return this.store
			.similaritySearch(SearchRequest.builder().query("everything").topK(1000).similarityThreshold(0.0).build());
	}

	@AfterAll
	static void closeClient() {
		if (client != null) {
			client.close();
			client = null;
		}
	}

}
