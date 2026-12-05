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

import java.util.Comparator;
import java.util.Objects;

import org.apache.sshd.sftp.client.SftpClient.DirEntry;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.Embedder;
import org.springframework.ai.ingestion.embed.VectorSpace;
import org.springframework.ai.ingestion.ingestor.CleanupMode;
import org.springframework.ai.ingestion.ingestor.VectorStoreIngestor;
import org.springframework.ai.ingestion.integration.MessageSourceReader;
import org.springframework.ai.ingestion.parsing.TextDocumentParser;
import org.springframework.ai.ingestion.state.jdbc.JdbcIngestionStateRepository;
import org.springframework.ai.transformers.TransformersEmbeddingModel;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.integration.config.EnableIntegration;
import org.springframework.integration.file.FileHeaders;
import org.springframework.integration.file.filters.AcceptAllFileListFilter;
import org.springframework.integration.file.remote.RemoteFileTemplate;
import org.springframework.integration.file.remote.session.CachingSessionFactory;
import org.springframework.integration.sftp.inbound.SftpStreamingMessageSource;
import org.springframework.integration.sftp.session.DefaultSftpSessionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/**
 * Application wiring with persistent state and real, local embeddings.
 *
 * @author Soby Chacko
 */
@Configuration(proxyBeanMethods = false)
@EnableIntegration
class IngestionConfiguration {

	@Bean
	TransformersEmbeddingModel embeddingModel(@Value("${sample.model-cache}") String cache) {
		var model = new TransformersEmbeddingModel();
		model.setResourceCacheDirectory(cache);
		return model;
	}

	@Bean
	PgVectorStore vectorStore(JdbcTemplate jdbc, EmbeddingModel model) {
		return PgVectorStore.builder(jdbc, model)
			.vectorTableName("sftp_ingestion")
			.dimensions(384)
			.initializeSchema(true)
			.build();
	}

	@Bean
	IngestionScope scope(@Value("${sample.scope}") String scope) {
		return IngestionScope.of(scope);
	}

	@Bean
	JdbcIngestionStateRepository stateRepository(JdbcTemplate jdbc) {
		new ResourceDatabasePopulator(new ClassPathResource(JdbcIngestionStateRepository.POSTGRESQL_SCHEMA))
			.execute(jdbc.getDataSource());
		return new JdbcIngestionStateRepository(jdbc);
	}

	@Bean
	VectorStoreIngestor ingestor(IngestionScope scope, PgVectorStore store, EmbeddingModel model,
			JdbcIngestionStateRepository state, MessageSourceReader reader) {
		return VectorStoreIngestor.builder()
			.scope(scope)
			.reader(reader)
			.parser(new TextDocumentParser())
			.vectorStore(store)
			.embedder(Embedder.builder(model).build())
			.cleanupMode(CleanupMode.INCREMENTAL)
			.stateRepository(state)
			.vectorSpace(VectorSpace.of("all-MiniLM-L6-v2", 384))
			.build();
	}

	@Configuration(proxyBeanMethods = false)
	static class SftpConfiguration {

		@Bean(destroyMethod = "destroy")
		DefaultSftpSessionFactory sessionFactory(@Value("${sample.sftp.host}") String host,
				@Value("${sample.sftp.port}") int port, @Value("${sample.sftp.user}") String user,
				@Value("${sample.sftp.password}") String password) {
			var factory = new DefaultSftpSessionFactory();
			factory.setHost(host);
			factory.setPort(port);
			factory.setUser(user);
			factory.setPassword(password);
			// Local demonstration only; real servers should use verified host keys.
			factory.setAllowUnknownKeys(true);
			factory.setTimeout(10_000);
			return factory;
		}

		@Bean(destroyMethod = "destroy")
		CachingSessionFactory<DirEntry> sessions(DefaultSftpSessionFactory factory) {
			var sessions = new CachingSessionFactory<>(factory, 1);
			sessions.setSessionWaitTimeout(2_000);
			return sessions;
		}

		@Bean(initMethod = "start", destroyMethod = "stop")
		SftpStreamingMessageSource sftpMessages(CachingSessionFactory<DirEntry> sessions,
				@Value("${sample.sftp.directory}") String directory) {
			var messages = new SftpStreamingMessageSource(new RemoteFileTemplate<>(sessions),
					Comparator.comparing(DirEntry::getFilename));
			messages.setRemoteDirectory(directory);
			// State belongs to the ingestor; failed files must be offered again.
			messages.setFilter(new AcceptAllFileListFilter<>());
			messages.setMaxFetchSize(-1);
			return messages;
		}

		@Bean
		MessageSourceReader reader(SftpStreamingMessageSource messages) {
			return MessageSourceReader.builder(messages).sourceId(message -> {
				String directory = Objects
					.requireNonNull(message.getHeaders().get(FileHeaders.REMOTE_DIRECTORY, String.class));
				String filename = Objects
					.requireNonNull(message.getHeaders().get(FileHeaders.REMOTE_FILE, String.class));
				return directory + (directory.endsWith("/") ? "" : "/") + filename;
			})
				// No version, so the content hash decides: it catches an edit that
				// keeps the modified time and size
				.build();
		}

	}

}
