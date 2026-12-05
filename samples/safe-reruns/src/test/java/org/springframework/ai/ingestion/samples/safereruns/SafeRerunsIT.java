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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import org.springframework.ai.ingestion.ingestor.IngestionResult;
import org.springframework.ai.ingestion.ingestor.VectorStoreIngestor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The README walkthrough in FULL mode: first run, an unchanged restart, a deleted page.
 * Requires Docker and the first-run model download, without API keys.
 *
 * @author Soby Chacko
 */
@Testcontainers
class SafeRerunsIT {

	@Container
	@SuppressWarnings("resource")
	static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
			DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"));

	@TempDir
	Path docs;

	@Test
	void skipsUnchangedPagesAndRemovesDeletedOnes() throws Exception {
		try (var pages = Files.list(Path.of("docs"))) {
			for (Path page : pages.toList()) {
				Files.copy(page, this.docs.resolve(page.getFileName()));
			}
		}

		IngestionResult first = ingest();
		assertThat(first.sourcesAdded()).isEqualTo(12);
		assertThat(rows()).isEqualTo(26);

		// A new application context: only the JDBC state remembers the first run
		IngestionResult unchanged = ingest();
		assertThat(unchanged.sourcesUnchanged()).isEqualTo(12);
		assertThat(unchanged.chunksWritten()).isZero();

		Files.delete(this.docs.resolve("limits.md"));
		IngestionResult deleted = ingest();
		assertThat(deleted.sourcesDeleted()).isEqualTo(1);
		assertThat(rows()).isEqualTo(24);
	}

	private IngestionResult ingest() {
		try (var context = new AnnotationConfigApplicationContext()) {
			context.getEnvironment()
				.getPropertySources()
				.addFirst(new MapPropertySource("sample",
						Map.of("sample.docs", this.docs.toString(), "sample.cleanup-mode", "full", "sample.model-cache",
								System.getProperty("user.home") + "/.cache/spring-ai-ingestion-samples/onnx")));
			context.registerBean(JdbcTemplate.class, SafeRerunsIT::jdbcTemplate);
			context.register(IngestionConfiguration.class);
			context.refresh();
			return context.getBean(VectorStoreIngestor.class).ingest();
		}
	}

	private static int rows() {
		Integer count = jdbcTemplate().queryForObject("select count(*) from safe_reruns", Integer.class);
		return (count != null) ? count : 0;
	}

	private static JdbcTemplate jdbcTemplate() {
		return new JdbcTemplate(
				new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
	}

}
