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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.integration.sftp.session.DefaultSftpSessionFactory;
import org.springframework.integration.sftp.session.SftpSession;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The README walkthrough with the sample's local model, OpenSSH and PostgreSQL. Requires
 * Docker and the first-run model download, without API keys.
 *
 * @author Soby Chacko
 */
@Testcontainers
class SampleSmokeIT {

	@Container
	@SuppressWarnings("resource")
	static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
			DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"));

	@Container
	@SuppressWarnings("resource")
	static GenericContainer<?> sftp = new GenericContainer<>(
			"atmoz/sftp:debian@sha256:9a561c7779ba254bc218c56be2525e626f6ab29f3dd46a20b5d51a5586189bc1")
		.withExposedPorts(22)
		.withCommand("reader:password:1001::upload");

	@Test
	void ingestsEditsAndDeletesSftpFiles() throws Exception {
		var factory = new DefaultSftpSessionFactory();
		factory.setHost(sftp.getHost());
		factory.setPort(sftp.getMappedPort(22));
		factory.setUser("reader");
		factory.setPassword("password");
		factory.setAllowUnknownKeys(true);
		String directory = "/upload/" + UUID.randomUUID();
		String scope = UUID.randomUUID().toString();
		try (SftpSession admin = factory.getSession()) {
			admin.mkdir(directory);
			for (String name : List.of("leave.txt", "travel.txt", "security.txt")) {
				write(admin, directory + "/" + name, Files.readString(Path.of("fixtures", name)));
			}
			try (var context = start(scope, "--sample.sftp.directory=" + directory)) {
				context.getBean(SampleCommands.class).run();
				assertThat(ids(context, scope)).hasSize(3);
				assertThat(context.getBean(SampleCommands.class)
					.search("How do I request vacation?")
					.get(0)
					.getMetadata()
					.get("source_id")).isEqualTo(directory + "/leave.txt");
			}
			// A new application context: only the JDBC state remembers the first run
			try (var context = start(scope, "--sample.sftp.directory=" + directory)) {
				SampleCommands commands = context.getBean(SampleCommands.class);
				write(admin, directory + "/leave.txt", "Annual leave now includes thirty paid vacation days.");
				commands.run();
				assertThat(texts(context, scope)).contains("Annual leave now includes thirty paid vacation days.");

				// A remote listing is never complete, so a removed file stays indexed
				assertThat(admin.remove(directory + "/travel.txt")).isTrue();
				commands.run();
				assertThat(ids(context, scope)).contains(directory + "/travel.txt");
				assertThat(indexedIds(context, scope)).contains(directory + "/travel.txt");
			}
			try (var context = start(scope, "--sample.sftp.directory=" + directory, "--sample.action=delete",
					"--sample.delete=" + directory + "/travel.txt")) {
				context.getBean(SampleCommands.class).run();
				assertThat(ids(context, scope)).containsExactly(directory + "/leave.txt", directory + "/security.txt");
				assertThat(indexedIds(context, scope)).containsExactly(directory + "/leave.txt",
						directory + "/security.txt");
			}
		}
		finally {
			factory.destroy();
		}
	}

	private static ConfigurableApplicationContext start(String scope, String... overrides) {
		List<String> args = new ArrayList<>(List.of("--spring.datasource.url=" + postgres.getJdbcUrl(),
				"--spring.datasource.username=" + postgres.getUsername(),
				"--spring.datasource.password=" + postgres.getPassword(), "--sample.scope=" + scope,
				"--sample.sftp.host=" + sftp.getHost(), "--sample.sftp.port=" + sftp.getMappedPort(22),
				"--spring.main.banner-mode=off"));
		args.addAll(List.of(overrides));
		return new SpringApplicationBuilder(SftpIngestionApplication.class).run(args.toArray(String[]::new));
	}

	private static void write(SftpSession session, String path, String text) throws IOException {
		session.write(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), path);
	}

	private static List<String> ids(ConfigurableApplicationContext context, String scope) {
		return context.getBean(JdbcTemplate.class)
			.queryForList("select source_id from ai_ingestion_record where scope = ? order by source_id", String.class,
					scope);
	}

	// The sources that still have chunks in the vector table, not just a state record
	private static List<String> indexedIds(ConfigurableApplicationContext context, String scope) {
		return context.getBean(JdbcTemplate.class)
			.queryForList(
					"select distinct metadata->>'source_id' as id from sftp_ingestion where metadata->>'scope' = ? "
							+ "order by id",
					String.class, scope);
	}

	private static List<String> texts(ConfigurableApplicationContext context, String scope) {
		return context.getBean(JdbcTemplate.class)
			.queryForList("select content from sftp_ingestion where metadata->>'scope' = ?", String.class, scope);
	}

}
