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

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.ingestion.ingestor.DeletionByAbsence;
import org.springframework.ai.ingestion.ingestor.DocumentIngestor;
import org.springframework.ai.ingestion.ingestor.IngestionFailure;
import org.springframework.ai.ingestion.ingestor.IngestionResult;
import org.springframework.ai.ingestion.ingestor.IngestionStage;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.GenericMessage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class WatchIngestionRecipeTests {

	@TempDir
	Path root;

	private final AtomicLong time = new AtomicLong();

	private final Queue<Message<File>> messages = new ArrayDeque<>();

	private final RecordingIngestor ingestor = new RecordingIngestor();

	private WatchIngestionRecipe recipe;

	@BeforeEach
	void setUp() throws IOException {
		this.root = this.root.toRealPath();
		this.recipe = new WatchIngestionRecipe(this.root, this.messages::poll, this.ingestor, this.time::get);
	}

	@Test
	void usesTheSameRelativeIdForIngestionAndDeletionAndSetsNoVersion() throws IOException {
		Path directory = Files.createDirectory(this.root.resolve("nested"));
		File file = Files.writeString(directory.resolve("a.txt"), "Alpha").toFile();
		this.messages.add(new GenericMessage<>(file));
		this.recipe.poll();
		DocumentSource first = this.ingestor.sources.get(0);
		assertThat(first.sourceId()).isEqualTo("nested/a.txt");
		assertThat(first.resource().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("Alpha");
		Files.writeString(file.toPath(), "Alpha revised");
		this.recipe.submit(file);
		this.recipe.poll();
		assertThat(this.ingestor.sources).extracting(DocumentSource::version).containsOnlyNulls();
		Files.delete(file.toPath());
		this.recipe.submit(file);
		this.recipe.poll();
		assertThat(this.ingestor.attempts).containsExactly("ingest:nested/a.txt", "ingest:nested/a.txt",
				"delete:nested/a.txt");
	}

	@Test
	void handlesDeletionHintsEvenWhenReceiveReturnsNull() throws IOException {
		AtomicReference<DeletionAwareFileListFilter> filter = new AtomicReference<>();
		var recipe = new WatchIngestionRecipe(this.root, () -> {
			filter.get().remove(this.root.resolve("gone.txt").toFile());
			return null;
		}, this.ingestor, this.time::get);
		filter.set(new DeletionAwareFileListFilter(recipe::submit));

		recipe.poll();
		assertThat(this.ingestor.attempts).containsExactly("delete:gone.txt");
	}

	@Test
	void aQueuedFileThatDisappearsIsDeleted() throws IOException {
		File file = Files.writeString(this.root.resolve("a.txt"), "Alpha").toFile();
		this.messages.add(new GenericMessage<>(file));
		Files.delete(file.toPath());
		this.recipe.poll();
		assertThat(this.ingestor.attempts).containsExactly("delete:a.txt");
	}

	@Test
	void retriesWithCappedBackoffAndBlocksLaterCommandsUntilSuccess() throws IOException {
		AtomicBoolean fail = new AtomicBoolean(true);
		this.ingestor.before = attempt -> {
			if (fail.get()) {
				throw new IllegalStateException("store unavailable");
			}
		};
		this.recipe.submit(this.root.resolve("gone.txt").toFile());
		assertThatIllegalStateException().isThrownBy(this.recipe::poll).withMessage("store unavailable");
		this.messages.add(new GenericMessage<>(Files.writeString(this.root.resolve("later.txt"), "later").toFile()));
		int attempts = 1;
		for (int seconds : new int[] { 1, 2, 4, 8, 16, 30, 30 }) {
			this.time.addAndGet(TimeUnit.SECONDS.toNanos(seconds) - 1);
			this.recipe.poll();
			assertThat(this.ingestor.attempts).hasSize(attempts).containsOnly("delete:gone.txt");
			this.time.incrementAndGet();
			assertThatIllegalStateException().isThrownBy(this.recipe::poll);
			attempts++;
		}
		fail.set(false);
		this.time.addAndGet(TimeUnit.SECONDS.toNanos(30));
		this.recipe.poll();
		this.recipe.poll();
		assertThat(this.ingestor.attempts.get(attempts)).isEqualTo("delete:gone.txt");
		assertThat(this.ingestor.attempts.get(attempts + 1)).isEqualTo("ingest:later.txt");

		// A successful command resets the next failure's delay to one second.
		fail.set(true);
		this.recipe.submit(this.root.resolve("another.txt").toFile());
		assertThatIllegalStateException().isThrownBy(this.recipe::poll);
		fail.set(false);
		this.time.addAndGet(TimeUnit.SECONDS.toNanos(1));
		this.recipe.poll();
		assertThat(this.ingestor.attempts.subList(attempts + 2, this.ingestor.attempts.size()))
			.containsExactly("delete:another.txt", "delete:another.txt");
	}

	@Test
	void aRecreatedFileIsIngestedInsteadOfRetryingItsDelete() throws IOException {
		this.ingestor.before = attempt -> {
			if (attempt.startsWith("delete:")) {
				throw new IllegalStateException("delete failed");
			}
		};
		File file = this.root.resolve("a.txt").toFile();
		this.recipe.submit(file);
		assertThatIllegalStateException().isThrownBy(this.recipe::poll);
		Files.writeString(file.toPath(), "recreated");
		this.time.addAndGet(TimeUnit.SECONDS.toNanos(1));
		this.recipe.poll();
		assertThat(this.ingestor.attempts).containsExactly("delete:a.txt", "ingest:a.txt");
	}

	@Test
	void aSkippedFailureIsRetainedInsteadOfAcknowledged() throws IOException {
		this.ingestor.result = new IngestionResult("test", 1, 0, 0, 0, 0, 0, 0, DeletionByAbsence.NOT_REQUESTED, 0,
				List.of(new IngestionFailure("a.txt", IngestionStage.PARSE, new IOException("bad file"))),
				new EmptyUsage());
		this.recipe.submit(Files.writeString(this.root.resolve("a.txt"), "Alpha").toFile());
		assertThatIllegalStateException().isThrownBy(this.recipe::poll).withMessageContaining("skipped failures");
		this.ingestor.result = RecordingIngestor.SUCCESS;
		this.time.addAndGet(TimeUnit.SECONDS.toNanos(1));
		this.recipe.poll();
		assertThat(this.ingestor.attempts).containsExactly("ingest:a.txt", "ingest:a.txt");
	}

	@Test
	void deletesNonFilesAndSymbolicLinkParentsAndRejectsPathsOutsideTheRoot() throws IOException {
		Path directory = Files.createDirectory(this.root.resolve("directory"));
		Path target = Files.writeString(directory.resolve("a.txt"), "Alpha");
		Path link = Files.createSymbolicLink(this.root.resolve("link"), directory);
		Path fileLink = Files.createSymbolicLink(this.root.resolve("file-link"), target);
		for (Path path : List.of(directory, fileLink, link.resolve("a.txt"))) {
			this.recipe.submit(path.toFile());
			this.recipe.poll();
		}
		assertThat(this.ingestor.attempts).containsExactly("delete:directory", "delete:file-link", "delete:link/a.txt");
		assertThatIllegalArgumentException().isThrownBy(() -> this.recipe.submit(this.root.toFile()));
		assertThatIllegalArgumentException()
			.isThrownBy(() -> this.recipe.submit(this.root.resolve("../outside.txt").toFile()));
	}

	// The child of a folder replaced by a file can't even be inspected ("Not a
	// directory"); it must count as gone, not be retried forever ahead of later work
	@Test
	void aFileUnderAFolderReplacedByAFileIsDeletedAndDoesNotBlockTheQueue() throws IOException {
		Path folder = Files.createDirectories(this.root.resolve("manual/sub"));
		File old = Files.writeString(folder.resolve("old.txt"), "Alpha").toFile();
		File later = Files.writeString(this.root.resolve("later.txt"), "Beta").toFile();
		Files.delete(old.toPath());
		Files.delete(folder);
		Files.delete(this.root.resolve("manual"));
		Files.writeString(this.root.resolve("manual"), "now a file");

		this.recipe.submit(old);
		this.recipe.submit(later);
		this.recipe.poll();

		assertThat(this.ingestor.attempts).containsExactly("delete:manual/sub/old.txt", "ingest:later.txt");
	}

	@Test
	void processesBurstsInBoundedBatchesWithoutAnIntervalBetweenEveryFile() throws IOException {
		for (int i = 0; i < 125; i++) {
			this.messages.add(new GenericMessage<>(Files.writeString(this.root.resolve(i + ".txt"), "Alpha").toFile()));
		}
		this.recipe.poll();
		assertThat(this.ingestor.attempts).hasSize(100);
		assertThat(this.messages).hasSize(25);
		this.recipe.poll();
		assertThat(this.ingestor.attempts).hasSize(125).doesNotHaveDuplicates();
		for (int i = 0; i < 125; i++) {
			this.recipe.submit(this.root.resolve("gone-" + i).toFile());
		}
		this.recipe.poll();
		assertThat(this.ingestor.attempts).hasSize(225);
		this.recipe.poll();
		assertThat(this.ingestor.attempts).hasSize(250);
	}

	@Test
	void concurrentProducersAndPollersCannotOverlapIngestionAndDeletion() throws Exception {
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		CountDownLatch secondStarted = new CountDownLatch(1);
		CountDownLatch deleted = new CountDownLatch(1);
		AtomicInteger active = new AtomicInteger();
		AtomicInteger maximum = new AtomicInteger();
		this.ingestor.before = attempt -> {
			maximum.accumulateAndGet(active.incrementAndGet(), Math::max);
			try {
				if (attempt.startsWith("ingest:")) {
					entered.countDown();
					assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
				}
				else {
					deleted.countDown();
				}
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(ex);
			}
			finally {
				active.decrementAndGet();
			}
		};
		File file = Files.writeString(this.root.resolve("a.txt"), "Alpha").toFile();
		var workers = Executors.newFixedThreadPool(2);
		try {
			var first = workers.submit(() -> {
				this.recipe.submit(file);
				this.recipe.poll();
			});
			assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
			var second = workers.submit(() -> {
				this.recipe.submit(this.root.resolve("gone.txt").toFile());
				secondStarted.countDown();
				this.recipe.poll();
			});
			assertThat(secondStarted.await(5, TimeUnit.SECONDS)).isTrue();
			assertThat(deleted.await(100, TimeUnit.MILLISECONDS)).isFalse();
			release.countDown();
			first.get(5, TimeUnit.SECONDS);
			second.get(5, TimeUnit.SECONDS);
			assertThat(maximum).hasValue(1);
			assertThat(this.ingestor.attempts).containsExactly("ingest:a.txt", "delete:gone.txt");
		}
		finally {
			release.countDown();
			workers.shutdownNow();
		}
	}

	private static final class RecordingIngestor implements DocumentIngestor {

		static final IngestionResult SUCCESS = new IngestionResult("test", 0, 0, 0, 0, 0, 0, 0,
				DeletionByAbsence.NOT_REQUESTED, 0, List.of(), new EmptyUsage());

		final List<String> attempts = new ArrayList<>();

		final List<DocumentSource> sources = new ArrayList<>();

		Consumer<String> before = attempt -> {
		};

		IngestionResult result = SUCCESS;

		@Override
		public IngestionResult ingest() {
			throw new AssertionError("The recipe must supply explicit sources");
		}

		@Override
		public IngestionResult ingest(Iterable<DocumentSource> sources) {
			DocumentSource source = sources.iterator().next();
			this.sources.add(source);
			record("ingest:" + source.sourceId());
			return this.result;
		}

		@Override
		public IngestionResult delete(Iterable<String> ids) {
			record("delete:" + ids.iterator().next());
			return SUCCESS;
		}

		private void record(String attempt) {
			this.attempts.add(attempt);
			this.before.accept(attempt);
		}

	}

}
