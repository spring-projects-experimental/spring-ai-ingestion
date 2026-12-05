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

package org.springframework.ai.ingestion.integration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.Embedder;
import org.springframework.ai.ingestion.embed.VectorSpace;
import org.springframework.ai.ingestion.ingestor.CleanupMode;
import org.springframework.ai.ingestion.ingestor.HashingEmbeddingModel;
import org.springframework.ai.ingestion.ingestor.IngestionException;
import org.springframework.ai.ingestion.ingestor.IngestionStage;
import org.springframework.ai.ingestion.ingestor.RecordingStore;
import org.springframework.ai.ingestion.ingestor.StoreCapabilities;
import org.springframework.ai.ingestion.ingestor.VectorStoreIngestor;
import org.springframework.ai.ingestion.parsing.TextDocumentParser;
import org.springframework.ai.ingestion.state.InMemoryIngestionStateRepository;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.integration.config.EnableIntegration;
import org.springframework.integration.file.inbound.FileReadingMessageSource;
import org.springframework.integration.file.inbound.FileReadingMessageSource.WatchEventType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * The serial recipe with the real local watch service and incremental ingestor. Waits for
 * observed results because watch delivery can take seconds, especially on macOS.
 *
 * @author Soby Chacko
 */
class WatchIngestionRecipeIT {

	@TempDir
	Path root;

	private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
			IntegrationConfiguration.class);

	private final IngestionScope scope = IngestionScope.of("watch");

	private final InMemoryIngestionStateRepository state = new InMemoryIngestionStateRepository();

	private final RecordingStore store = new RecordingStore();

	private final AtomicLong time = new AtomicLong();

	private final FileReadingMessageSource adapter = new FileReadingMessageSource();

	private int deleteHints;

	private int emptyPollsWithDeletes;

	private WatchIngestionRecipe recipe;

	@BeforeEach
	void setUp() throws IOException {
		this.root = this.root.toRealPath();
		this.recipe = new WatchIngestionRecipe(this.root, () -> {
			int before = this.deleteHints;
			var message = this.adapter.receive();
			if (message == null && this.deleteHints > before) {
				this.emptyPollsWithDeletes++;
			}
			return message;
		}, ingestor(), this.time::get);
		this.adapter.setDirectory(this.root.toFile());
		this.adapter.setUseWatchService(true);
		this.adapter.setWatchEvents(WatchEventType.CREATE, WatchEventType.MODIFY, WatchEventType.DELETE);
		this.adapter.setWatchDirPredicate(path -> !Files.isSymbolicLink(path));
		this.adapter.setScanEachPoll(true);
		this.adapter.setFilter(new DeletionAwareFileListFilter(file -> {
			this.deleteHints++;
			this.recipe.submit(file);
		}));
		this.adapter.setBeanFactory(this.context);
		this.adapter.afterPropertiesSet();
		this.adapter.start();
	}

	@AfterEach
	void tearDown() {
		this.adapter.stop();
		this.context.close();
	}

	@Test
	void nestedCreatesEditsAndDeleteOnlyPollsUpdateChunksAndState() throws Exception {
		Path directory = Files.createDirectories(this.root.resolve("nested/deep"));
		Path file = Files.writeString(directory.resolve("a.txt"), "Alpha");
		await(() -> this.state.find(this.scope, "nested/deep/a.txt").isPresent());
		assertThat(this.store.rows.values()).extracting(Document::getText).containsExactly("Alpha");

		Files.writeString(file, "Alpha revised");
		await(() -> this.store.rows.values().stream().anyMatch(document -> "Alpha revised".equals(document.getText())));
		assertThat(this.store.rows.values()).extracting(Document::getText).containsExactly("Alpha revised");

		Files.delete(file);
		await(() -> this.state.find(this.scope, "nested/deep/a.txt").isEmpty());
		assertThat(this.store.rows).isEmpty();
		assertThat(this.emptyPollsWithDeletes).isPositive();
	}

	@Test
	void removingADirectoryDeletesItsKnownFilesAndPreservesASibling() throws Exception {
		Path directory = Files.createDirectory(this.root.resolve("docs"));
		Path first = Files.writeString(directory.resolve("a.txt"), "Alpha");
		Path second = Files.writeString(directory.resolve("b.txt"), "Bravo");
		Files.writeString(this.root.resolve("keep.txt"), "Keep");
		await(() -> this.store.rows.size() == 3);
		Files.delete(first);
		Files.delete(second);
		Files.delete(directory);

		await(() -> this.state.find(this.scope, "docs/a.txt").isEmpty()
				&& this.state.find(this.scope, "docs/b.txt").isEmpty());
		assertThat(this.state.find(this.scope, "keep.txt")).isPresent();
		assertThat(this.store.rows.values()).extracting(Document::getText).containsExactly("Keep");
	}

	@Test
	void aFileRecreatedWithTheSameContentDuringDeleteBackoffIsWrittenAgain() throws Exception {
		Path file = Files.writeString(this.root.resolve("a.txt"), "Alpha");
		await(() -> this.state.find(this.scope, "a.txt").isPresent());
		this.store.failNextDelete = true;
		Files.delete(file);
		assertThatExceptionOfType(IngestionException.class)
			.isThrownBy(() -> await(() -> this.state.find(this.scope, "a.txt").isEmpty()))
			.satisfies(ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.CLEANUP));
		assertThat(this.state.find(this.scope, "a.txt").orElseThrow().finished()).isFalse();

		Files.writeString(file, "Alpha");
		this.time.addAndGet(TimeUnit.SECONDS.toNanos(1));
		await(() -> this.state.find(this.scope, "a.txt").orElseThrow().finished());
		assertThat(this.store.upsertCalls).isEqualTo(2);
		assertThat(this.store.idDeletes).hasSize(1);
		assertThat(this.store.rows.values()).extracting(Document::getText).containsExactly("Alpha");
	}

	@Test
	void replacedPathsRemoveOldChunksWithoutReadingSymbolicLinkTargets(@TempDir Path outside) throws Exception {
		Path directoryReplacement = Files.writeString(this.root.resolve("directory.txt"), "old directory");
		Path linkReplacement = Files.writeString(this.root.resolve("link.txt"), "old link");
		Path parent = Files.createDirectory(this.root.resolve("parent"));
		Path child = Files.writeString(parent.resolve("child.txt"), "old child");
		Files.writeString(this.root.resolve("keep.txt"), "Keep");
		await(() -> this.store.rows.size() == 4);
		Path target = Files.writeString(outside.resolve("child.txt"), "Never ingest this target");
		Files.delete(directoryReplacement);
		Files.createDirectory(directoryReplacement);
		Files.delete(linkReplacement);
		Files.createSymbolicLink(linkReplacement, target);
		Files.delete(child);
		Files.delete(parent);
		Files.createSymbolicLink(parent, outside);
		// Replay the known paths deterministically; watch services may coalesce
		// replacements.
		for (Path path : List.of(directoryReplacement, linkReplacement, child)) {
			this.recipe.submit(path.toFile());
		}
		await(() -> this.store.rows.size() == 1);
		for (String id : List.of("directory.txt", "link.txt", "parent/child.txt")) {
			assertThat(this.state.find(this.scope, id)).isEmpty();
		}
		assertThat(this.store.rows.values()).extracting(Document::getText).containsExactly("Keep");
		assertThat(Files.readString(target)).isEqualTo("Never ingest this target");
	}

	private void await(BooleanSupplier condition) throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
		while (!condition.getAsBoolean() && System.nanoTime() - deadline < 0) {
			this.recipe.poll();
			Thread.sleep(50);
		}
		assertThat(condition.getAsBoolean()).as("watch change processed before the deadline").isTrue();
	}

	private VectorStoreIngestor ingestor() {
		return VectorStoreIngestor.builder()
			.scope(this.scope)
			.parser(new TextDocumentParser())
			.vectorStore(this.store)
			.storeCapabilities(new StoreCapabilities(true, true))
			.embedder(Embedder.builder(new HashingEmbeddingModel(3)).build())
			.vectorSpace(VectorSpace.of("fixed", 3))
			.stateRepository(this.state)
			.cleanupMode(CleanupMode.INCREMENTAL)
			.build();
	}

	@Configuration(proxyBeanMethods = false)
	@EnableIntegration
	static class IntegrationConfiguration {

	}

}
