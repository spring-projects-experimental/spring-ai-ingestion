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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.Embedder;
import org.springframework.ai.ingestion.embed.VectorSpace;
import org.springframework.ai.ingestion.parsing.TextDocumentParser;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.ai.ingestion.source.SourceListing;
import org.springframework.ai.ingestion.split.TokenSplitter;
import org.springframework.ai.ingestion.state.IngestionRecord;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.core.io.ByteArrayResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link CleanupMode#INCREMENTAL} and {@link CleanupMode#FULL} against a real
 * store. Extend it and say how to create an empty store and how to read every row it
 * holds.
 * <p>
 * The state is kept in memory. What these tests check is the store's side: that skipped
 * sources are not touched, that deleting chunks by id removes exactly the ones that are
 * gone, and that deleting ids that are already gone, as a run that finishes another's
 * work does, is harmless.
 *
 * @author Soby Chacko
 */
abstract class AbstractIncrementalStoreTests {

	static final int DIMENSIONS = 8;

	private static final IngestionScope SCOPE = IngestionScope.of("handbook");

	// Two six-token paragraphs do not fit one chunk of ten tokens, so each becomes a
	// chunk
	private static final TokenSplitter ONE_PARAGRAPH_PER_CHUNK = TokenSplitter.builder()
		.chunkSize(10)
		.chunkOverlap(2)
		.build();

	private VectorStore store;

	private CountingVectorStore counting;

	private CountingStateRepository state;

	/**
	 * Create an empty store of its own for one test.
	 * @return the store
	 * @throws Exception if it cannot be created
	 */
	protected abstract VectorStore createStore() throws Exception;

	/**
	 * Every row the store holds, with at least its text and its {@code source_id}, read
	 * so that none is missed.
	 * @return the rows
	 */
	protected abstract List<Document> rows();

	@BeforeEach
	void createTheStore() throws Exception {
		this.store = createStore();
		this.counting = new CountingVectorStore(this.store);
		this.state = new CountingStateRepository();
	}

	@Test
	void aSecondRunOverUnchangedSourcesLeavesTheStoreAsItWasAndEmbedsNothing() {
		VectorStoreIngestor ingestor = incremental().build();
		List<DocumentSource> sources = List.of(source("a.txt", paragraphs("a", "b")), source("b.txt", paragraphs("c")));
		ingestor.ingest(sources);
		Set<String> ids = ids();
		this.counting.calls().clear();

		IngestionResult second = ingestor.ingest(sources);

		assertThat(second.sourcesUnchanged()).isEqualTo(2);
		assertThat(second.tokenUsage().getTotalTokens()).isZero();
		assertThat(this.counting.calls()).isEmpty();
		assertThat(ids()).isEqualTo(ids).hasSize(3);
	}

	@Test
	void anEditedSourceKeepsOnlyItsNewChunksAndTheOthersAreUntouched() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "old")), source("b.txt", paragraphs("b"))));

		IngestionResult second = ingestor
			.ingest(List.of(source("a.txt", paragraphs("keep", "new")), source("b.txt", paragraphs("b"))));

		assertThat(second.sourcesUpdated()).isEqualTo(1);
		assertThat(second.sourcesUnchanged()).isEqualTo(1);
		assertThat(textsBySource())
			.isEqualTo(Map.of("a.txt", List.of(paragraph("keep"), paragraph("new")), "b.txt", List.of(paragraph("b"))));
	}

	@Test
	void anEmptiedSourceLosesAllItsChunksAndTheOthersKeepTheirs() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("a", "b")), source("b.txt", paragraphs("z"))));

		ingestor.ingest(List.of(source("a.txt", "  "), source("b.txt", paragraphs("z"))));

		assertThat(textsBySource()).isEqualTo(Map.of("b.txt", List.of(paragraph("z"))));
	}

	@Test
	void aRunThatStopsWhileDeletingTheOldChunksIsFinishedByTheNextRun() {
		assertTheNextRunFinishesAfter(() -> this.counting.failOnNextIdDeleteNumber(1), IngestionStage.CLEANUP);
	}

	// The next run deletes the old chunks again although they are gone: the store must
	// take ids it no longer has
	@Test
	void aRunThatStopsWhileSavingTheFinishedRecordIsFinishedByTheNextRun() {
		assertTheNextRunFinishesAfter(() -> this.state.failOnNextSaveNumber(2), IngestionStage.STATE);
	}

	@Test
	void explicitDeletionRemovesNamedSourcesIncludingEmptyOnesAndKeepsOtherScopes() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("a", "b")), source("empty.txt", ""),
				source("keep.txt", paragraphs("keep"))));
		IngestionScope other = IngestionScope.of("other");
		incremental().scope(other).build().ingest(List.of(source("a.txt", paragraphs("other"))));
		IngestionRecord otherRecord = this.state.find(other, "a.txt").orElseThrow();
		List<String> retained = new ArrayList<>(record("keep.txt").chunkIds());
		retained.addAll(otherRecord.chunkIds());

		IngestionResult result = ingestor.delete(List.of("a.txt", "empty.txt", "a.txt", "missing.txt"));

		assertThat(result.sourcesSeen()).isEqualTo(3);
		assertThat(result.sourcesDeleted()).isEqualTo(2);
		assertThat(ids()).containsExactlyInAnyOrderElementsOf(retained);
		assertThat(this.state.find(SCOPE, "a.txt")).isEmpty();
		assertThat(this.state.find(SCOPE, "empty.txt")).isEmpty();
		assertThat(this.state.find(other, "a.txt")).contains(otherRecord);
		assertThat(this.state.findVectorSpace(SCOPE)).contains(VectorSpace.of("fixed", DIMENSIONS));
		assertThat(ingestor.delete(List.of("a.txt", "empty.txt")).sourcesDeleted()).isZero();
		assertThat(ids()).containsExactlyInAnyOrderElementsOf(retained);
	}

	@Test
	void explicitDeletionRemovesBothCommittedAndPendingChunksAfterAnInterruptedEdit() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "old")), source("b.txt", paragraphs("b"))));
		this.counting.failOnNextIdDeleteNumber(1);
		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "new")))))
			.isInstanceOfSatisfying(IngestionException.class,
					ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.CLEANUP));
		IngestionRecord unfinished = record("a.txt");
		assertThat(unfinished.finished()).isFalse();
		assertThat(unfinished.pendingChunkIds()).hasSize(2).isNotEqualTo(unfinished.chunkIds());
		assertThat(ids()).hasSize(4).containsAll(unfinished.chunkIds()).containsAll(unfinished.pendingChunkIds());

		assertThat(ingestor.delete(List.of("a.txt")).sourcesDeleted()).isEqualTo(1);

		assertThat(ids()).containsExactlyInAnyOrderElementsOf(record("b.txt").chunkIds());
		assertThat(textsBySource()).isEqualTo(Map.of("b.txt", List.of(paragraph("b"))));
		assertThat(this.state.find(SCOPE, "a.txt")).isEmpty();
	}

	@Test
	void retryFinishesAnExplicitDeleteAfterTheStoreRemovesOnlySomeChunks() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("a", "b")), source("keep.txt", paragraphs("keep"))));
		List<String> original = record("a.txt").chunkIds();
		this.counting.failAfterDeletingIds(1);

		assertThatThrownBy(() -> ingestor.delete(List.of("a.txt"))).isInstanceOfSatisfying(IngestionException.class,
				ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.CLEANUP));

		assertThat(record("a.txt").finished()).isFalse();
		assertThat(record("a.txt").chunkIds()).isEqualTo(original);
		assertThat(ids()).hasSize(2).doesNotContain(original.get(0)).contains(original.get(1));
		assertThat(ingestor.delete(List.of("a.txt")).sourcesDeleted()).isEqualTo(1);
		assertThat(ids()).containsExactlyInAnyOrderElementsOf(record("keep.txt").chunkIds());
		assertThat(this.state.find(SCOPE, "a.txt")).isEmpty();
	}

	@Test
	void retryFinishesAnExplicitDeleteAfterRecordRemovalFailsWithAllChunksGone() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("a", "b")), source("keep.txt", paragraphs("keep"))));
		List<String> original = record("a.txt").chunkIds();
		this.state.failDeletes = true;

		assertThatThrownBy(() -> ingestor.delete(List.of("a.txt"))).isInstanceOfSatisfying(IngestionException.class,
				ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.STATE));

		assertThat(ids()).containsExactlyInAnyOrderElementsOf(record("keep.txt").chunkIds());
		assertThat(record("a.txt").finished()).isFalse();
		assertThat(record("a.txt").chunkIds()).isEqualTo(original);
		this.state.failDeletes = false;
		assertThat(ingestor.delete(List.of("a.txt")).sourcesDeleted()).isEqualTo(1);
		assertThat(this.state.find(SCOPE, "a.txt")).isEmpty();
		assertThat(ids()).containsExactlyInAnyOrderElementsOf(record("keep.txt").chunkIds());
	}

	@Test
	void aSameVersionSourceReturningAfterPartialDeletionIsWrittenAgain() {
		VectorStoreIngestor ingestor = incremental().build();
		DocumentSource source = new DocumentSource(
				new ByteArrayResource(paragraphs("a", "b").getBytes(StandardCharsets.UTF_8)), "a.txt", "v1", null,
				Map.of());
		ingestor.ingest(List.of(source));
		Set<String> original = ids();
		this.counting.failAfterDeletingIds(1);
		assertThatThrownBy(() -> ingestor.delete(List.of("a.txt"))).isInstanceOf(IngestionException.class);
		assertThat(ids()).hasSize(1);

		IngestionResult result = ingestor.ingest(List.of(source));

		assertThat(result.sourcesUnchanged()).isZero();
		assertThat(result.sourcesUpdated()).isEqualTo(1);
		assertThat(ids()).isEqualTo(original).hasSize(2);
		assertThat(textsBySource()).isEqualTo(Map.of("a.txt", List.of(paragraph("a"), paragraph("b"))));
		assertThat(record("a.txt").finished()).isTrue();
		assertThat(record("a.txt").pendingChunkIds()).isEmpty();
	}

	@Test
	void fullDeletesAbsentSourcesOnlyAfterACompleteListingWithinTheGuard() {
		VectorStoreIngestor ingestor = incremental().cleanupMode(CleanupMode.FULL).build();
		DocumentSource keep = source("keep.txt", paragraphs("keep"));
		DocumentSource stay = source("stay.txt", paragraphs("stay"));
		ingestor.ingest(SourceListing
			.of(List.of(source("a.txt", paragraphs("a", "b")), source("empty.txt", ""), keep, stay), true));
		IngestionScope other = IngestionScope.of("other");
		incremental().scope(other).build().ingest(List.of(source("a.txt", paragraphs("other"))));
		IngestionRecord otherRecord = this.state.find(other, "a.txt").orElseThrow();
		IngestionRecord kept = record("keep.txt");
		IngestionRecord stayed = record("stay.txt");
		Set<String> original = ids();
		assertThat(original).hasSize(5);
		this.counting.calls().clear();

		IngestionResult incomplete = ingestor.ingest(SourceListing.of(List.of(keep), false));
		assertThat(incomplete.deletionByAbsence()).isEqualTo(DeletionByAbsence.INCOMPLETE_LISTING);
		assertThat(incomplete.sourcesDeleted()).isZero();
		assertThat(ids()).isEqualTo(original);
		IngestionResult guarded = ingestor.ingest(SourceListing.of(List.of(keep), true));
		assertThat(guarded.deletionByAbsence()).isEqualTo(DeletionByAbsence.GUARD_TRIPPED);
		assertThat(guarded.sourcesAbsent()).isEqualTo(3);
		assertThat(guarded.sourcesDeleted()).isZero();
		assertThat(ids()).isEqualTo(original);
		assertThat(this.counting.calls()).isEmpty();

		IngestionResult result = ingestor.ingest(SourceListing.of(List.of(keep, stay), true));

		assertThat(result.deletionByAbsence()).isEqualTo(DeletionByAbsence.RAN);
		assertThat(result.sourcesSeen()).isEqualTo(2);
		assertThat(result.sourcesUnchanged()).isEqualTo(2);
		assertThat(result.sourcesAbsent()).isEqualTo(2);
		assertThat(result.sourcesDeleted()).isEqualTo(2);
		assertThat(result.tokenUsage().getTotalTokens()).isZero();
		List<String> retained = new ArrayList<>(kept.chunkIds());
		retained.addAll(stayed.chunkIds());
		retained.addAll(otherRecord.chunkIds());
		assertThat(ids()).containsExactlyInAnyOrderElementsOf(retained);
		assertThat(this.counting.calls()).containsExactly("delete-ids");
		assertThat(this.state.findSourceIds(SCOPE)).containsExactlyInAnyOrder("keep.txt", "stay.txt");
		assertThat(record("keep.txt")).isEqualTo(kept);
		assertThat(record("stay.txt")).isEqualTo(stayed);
		assertThat(this.state.find(other, "a.txt")).contains(otherRecord);
	}

	@Test
	void fullRetryRemovesCommittedAndPendingChunksAfterPartialAbsenceDeletion() {
		VectorStoreIngestor ingestor = incremental().cleanupMode(CleanupMode.FULL).build();
		DocumentSource keep = source("keep.txt", paragraphs("sibling"));
		ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "old")), keep));
		this.counting.failOnNextIdDeleteNumber(1);
		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "new")))))
			.isInstanceOfSatisfying(IngestionException.class,
					ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.CLEANUP));
		IngestionRecord unfinished = record("a.txt");
		assertThat(unfinished.pendingChunkIds()).hasSize(2).isNotEqualTo(unfinished.chunkIds());
		Set<String> before = ids();
		assertThat(before).hasSize(4).containsAll(unfinished.chunkIds()).containsAll(unfinished.pendingChunkIds());
		this.counting.failAfterDeletingIds(1);

		assertThatThrownBy(() -> ingestor.ingest(SourceListing.of(List.of(keep), true)))
			.isInstanceOfSatisfying(IngestionException.class, ex -> {
				assertThat(ex.getStage()).isEqualTo(IngestionStage.CLEANUP);
				assertThat(ex.getSourceId()).isEqualTo("a.txt");
				assertThat(record("a.txt").runId()).isEqualTo(ex.getRunId());
			});

		assertThat(record("a.txt").finished()).isFalse();
		assertThat(record("a.txt").chunkIds()).isEqualTo(unfinished.chunkIds());
		assertThat(record("a.txt").pendingChunkIds()).isEqualTo(unfinished.pendingChunkIds());
		List<String> remaining = new ArrayList<>(before);
		remaining.remove(unfinished.chunkIds().get(0));
		assertThat(ids()).containsExactlyInAnyOrderElementsOf(remaining);
		this.counting.calls().clear();
		IngestionResult retry = incremental().cleanupMode(CleanupMode.FULL)
			.build()
			.ingest(SourceListing.of(List.of(keep), true));
		assertThat(retry.deletionByAbsence()).isEqualTo(DeletionByAbsence.RAN);
		assertThat(retry.sourcesUnchanged()).isEqualTo(1);
		assertThat(retry.sourcesAbsent()).isEqualTo(1);
		assertThat(retry.sourcesDeleted()).isEqualTo(1);
		assertThat(this.counting.calls()).containsExactly("delete-ids");
		assertThat(ids()).containsExactlyInAnyOrderElementsOf(record("keep.txt").chunkIds());
		assertThat(this.state.find(SCOPE, "a.txt")).isEmpty();
	}

	@Test
	void fullRecreatesTheSameVersionAfterPartialAbsenceDeletion() {
		VectorStoreIngestor ingestor = incremental().cleanupMode(CleanupMode.FULL).build();
		DocumentSource source = new DocumentSource(
				new ByteArrayResource(paragraphs("a", "b").getBytes(StandardCharsets.UTF_8)), "a.txt", "v1", null,
				Map.of());
		DocumentSource keep = source("keep.txt", paragraphs("keep"));
		ingestor.ingest(SourceListing.of(List.of(source, keep), true));
		Set<String> original = ids();
		assertThat(original).hasSize(3);
		this.counting.failAfterDeletingIds(1);
		assertThatThrownBy(() -> ingestor.ingest(SourceListing.of(List.of(keep), true))).isInstanceOfSatisfying(
				IngestionException.class, ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.CLEANUP));
		assertThat(ids()).hasSize(2).containsAll(record("keep.txt").chunkIds());

		IngestionResult result = ingestor.ingest(SourceListing.of(List.of(source, keep), true));

		assertThat(result.deletionByAbsence()).isEqualTo(DeletionByAbsence.RAN);
		assertThat(result.sourcesUnchanged()).isEqualTo(1);
		assertThat(result.sourcesUpdated()).isEqualTo(1);
		assertThat(result.sourcesDeleted()).isZero();
		assertThat(result.sourcesAbsent()).isZero();
		assertThat(ids()).isEqualTo(original);
		assertThat(record("a.txt").finished()).isTrue();
		assertThat(record("a.txt").pendingChunkIds()).isEmpty();
	}

	private IngestionRecord record(String sourceId) {
		return this.state.find(SCOPE, sourceId).orElseThrow();
	}

	private void assertTheNextRunFinishesAfter(Runnable stopAt, IngestionStage stage) {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "old")), source("b.txt", paragraphs("b"))));
		stopAt.run();
		List<DocumentSource> edited = List.of(source("a.txt", paragraphs("keep", "new")),
				source("b.txt", paragraphs("b")));
		assertThatThrownBy(() -> ingestor.ingest(edited)).isInstanceOfSatisfying(IngestionException.class,
				ex -> assertThat(ex.getStage()).isEqualTo(stage));

		IngestionResult next = ingestor.ingest(edited);

		assertThat(next.sourcesUpdated()).isEqualTo(1);
		assertThat(textsBySource())
			.isEqualTo(Map.of("a.txt", List.of(paragraph("keep"), paragraph("new")), "b.txt", List.of(paragraph("b"))));
	}

	// Through the counting store, which hides the store's class, so the capabilities are
	// stated
	private VectorStoreIngestor.Builder incremental() {
		return VectorStoreIngestor.builder()
			.scope(SCOPE)
			.parser(new TextDocumentParser())
			.splitter(ONE_PARAGRAPH_PER_CHUNK)
			.vectorStore(this.counting)
			.storeCapabilities(StoreCapabilities.detect(this.store))
			.embedder(Embedder.builder(new HashingEmbeddingModel(DIMENSIONS)).build())
			.stateRepository(this.state)
			.vectorSpace(VectorSpace.of("fixed", DIMENSIONS))
			.cleanupMode(CleanupMode.INCREMENTAL);
	}

	private Set<String> ids() {
		return rows().stream().map(Document::getId).collect(Collectors.toSet());
	}

	// The texts of each source, sorted, so the order a store returns rows in does not
	// matter
	private Map<String, List<String>> textsBySource() {
		Map<String, List<String>> texts = new TreeMap<>();
		for (Document row : rows()) {
			texts.computeIfAbsent((String) row.getMetadata().get("source_id"), id -> new ArrayList<>())
				.add(row.getText());
		}
		texts.values().forEach(list -> list.sort(null));
		return texts;
	}

	// A paragraph of six one-token words, the same for the same letter
	static String paragraph(String letter) {
		return (letter + " ").repeat(6).strip();
	}

	static String paragraphs(String... letters) {
		return Arrays.stream(letters).map(AbstractIncrementalStoreTests::paragraph).collect(Collectors.joining("\n\n"));
	}

	static DocumentSource source(String sourceId, String text) {
		return new DocumentSource(new ByteArrayResource(text.getBytes(StandardCharsets.UTF_8)), sourceId, null, null,
				Map.of());
	}

}
