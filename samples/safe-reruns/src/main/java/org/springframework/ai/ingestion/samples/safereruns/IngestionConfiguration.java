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

import java.nio.file.Path;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.Embedder;
import org.springframework.ai.ingestion.embed.VectorSpace;
import org.springframework.ai.ingestion.ingestor.CleanupMode;
import org.springframework.ai.ingestion.ingestor.VectorStoreIngestor;
import org.springframework.ai.ingestion.parsing.markdown.MarkdownDocumentParser;
import org.springframework.ai.ingestion.source.FileSystemSourceReader;
import org.springframework.ai.ingestion.split.TokenSplitter;
import org.springframework.ai.ingestion.state.jdbc.JdbcIngestionStateRepository;
import org.springframework.ai.transformers.TransformersEmbeddingModel;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/**
 * Everything the sample needs, wired by hand: there is no auto-configuration for the
 * ingestor yet.
 *
 * @author Soby Chacko
 */
@Configuration(proxyBeanMethods = false)
class IngestionConfiguration {

	// The size of the vectors all-MiniLM-L6-v2 produces
	private static final int DIMENSIONS = 384;

	/**
	 * A small embedding model that runs on this machine, so the sample needs no account
	 * and no key. The first run downloads it (about 90 MB) into the cache folder.
	 */
	@Bean
	TransformersEmbeddingModel embeddingModel(@Value("${sample.model-cache}") String modelCache) {
		TransformersEmbeddingModel model = new TransformersEmbeddingModel();
		model.setResourceCacheDirectory(modelCache);
		return model;
	}

	/**
	 * The store, in a table of its own. The ingestor sees that this is a pgvector store,
	 * so it knows it can replace a source's chunks.
	 */
	@Bean
	PgVectorStore vectorStore(JdbcTemplate jdbcTemplate, EmbeddingModel embeddingModel) {
		return PgVectorStore.builder(jdbcTemplate, embeddingModel)
			.vectorTableName("safe_reruns")
			.dimensions(DIMENSIONS)
			.initializeSchema(true)
			.build();
	}

	@Bean
	VectorStoreIngestor ingestor(PgVectorStore vectorStore, EmbeddingModel embeddingModel, JdbcTemplate jdbcTemplate,
			@Value("${sample.docs}") Path docs, @Value("${sample.cleanup-mode}") String cleanupMode,
			@Value("${sample.max-deletion-share:0.5}") double maxDeletionShare) {
		CleanupMode mode = switch (cleanupMode) {
			// Write the page's new chunks, then delete its chunks from older runs.
			case "replace-source" -> CleanupMode.REPLACE_SOURCE;
			case "incremental" -> CleanupMode.INCREMENTAL;
			case "full" -> CleanupMode.FULL;
			default ->
				throw new IllegalArgumentException("sample.cleanup-mode must be replace-source, incremental or full");
		};
		VectorStoreIngestor.Builder builder = VectorStoreIngestor.builder()
			// Other scopes in the same table are left alone.
			.scope(IngestionScope.of("handbook"))
			.reader(FileSystemSourceReader.builder(docs).include("**/*.md").build())
			.parser(new MarkdownDocumentParser())
			// small chunks, so that even these short pages become several chunks
			.splitter(TokenSplitter.builder().chunkSize(120).chunkOverlap(20).build())
			.vectorStore(vectorStore)
			.embedder(Embedder.builder(embeddingModel).build())
			.cleanupMode(mode);
		if (mode == CleanupMode.INCREMENTAL || mode == CleanupMode.FULL) {
			// This sample creates the state tables; the library never creates them.
			new ResourceDatabasePopulator(new ClassPathResource(JdbcIngestionStateRepository.POSTGRESQL_SCHEMA))
				.execute(jdbcTemplate.getDataSource());
			builder.stateRepository(new JdbcIngestionStateRepository(jdbcTemplate))
				.vectorSpace(VectorSpace.of("all-MiniLM-L6-v2", DIMENSIONS));
		}
		if (mode == CleanupMode.FULL) {
			builder.maxDeletionShare(maxDeletionShare);
		}
		return builder.build();
	}

}
