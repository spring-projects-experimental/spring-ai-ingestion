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

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.Fingerprintable;
import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.Embedder;
import org.springframework.ai.ingestion.embed.VectorSpace;
import org.springframework.ai.ingestion.parsing.CompositeDocumentParser;
import org.springframework.ai.ingestion.parsing.DocumentParser;
import org.springframework.ai.ingestion.parsing.ParsedDocument;
import org.springframework.ai.ingestion.parsing.TextDocumentParser;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.ai.ingestion.source.SourceListing;
import org.springframework.ai.ingestion.split.TokenSplitter;
import org.springframework.ai.ingestion.state.IngestionRecord;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.util.MimeType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests for {@link CleanupMode#INCREMENTAL}, against a store that really removes the rows
 * it is told to, and a state repository in memory. {@link FullIncrementalTests} runs the
 * same cases under {@link CleanupMode#FULL}.
 *
 * @author Soby Chacko
 */
class IncrementalTests {

	private static final IngestionScope SCOPE = IngestionScope.of("handbook");

	private static final VectorSpace SPACE = VectorSpace.of("stub-model", 3);

	// The incremental mode deletes by id, but is enabled only on the stores that also
	// delete by a filter until other stores have their integration tests
	private static final StoreCapabilities CAN_UPSERT_AND_DELETE = new StoreCapabilities(true, true);

	// Two six-token paragraphs do not fit one chunk of ten tokens, so each becomes a
	// chunk
	private static final TokenSplitter ONE_PARAGRAPH_PER_CHUNK = TokenSplitter.builder()
		.chunkSize(10)
		.chunkOverlap(2)
		.build();

	private final RecordingStore rows = new RecordingStore();

	private final CountingVectorStore store = new CountingVectorStore(this.rows);

	private final CountingStateRepository state = new CountingStateRepository();

	private final RecordingEmbeddingModel model = new RecordingEmbeddingModel();

	@Test
	void aSecondRunOverUnchangedSourcesEmbedsAndWritesNothing() {
		VectorStoreIngestor ingestor = incremental().build();
		List<DocumentSource> sources = List.of(source("a.txt", paragraphs("a", "b")), source("b.txt", paragraphs("c")));
		IngestionResult first = ingestor.ingest(sources);
		this.model.calls.clear();
		this.store.calls().clear();

		IngestionResult second = ingestor.ingest(sources);

		assertThat(first.sourcesAdded()).isEqualTo(2);
		assertThat(second.sourcesUnchanged()).isEqualTo(2);
		assertThat(second.sourcesAdded() + second.sourcesUpdated() + second.sourcesWritten() + second.chunksWritten())
			.isZero();
		assertThat(this.model.calls).isEmpty();
		assertThat(this.store.calls()).isEmpty();
		assertThat(texts()).containsExactlyInAnyOrder(paragraph("a"), paragraph("b"), paragraph("c"));
	}

	@Test
	void aSourceWhoseVersionIsTheSameIsSkippedWithoutBeingOpened() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("a"), "v1")));

		IngestionResult second = ingestor.ingest(List.of(unopenable("a.txt", "v1")));

		assertThat(second.sourcesUnchanged()).isEqualTo(1);
		assertThat(texts()).containsExactly(paragraph("a"));
	}

	@Test
	void aNewVersionWithTheSameContentIsSkippedAndRememberedSoTheNextRunNeedNotOpenIt() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("a"), "v1")));
		this.model.calls.clear();
		this.store.calls().clear();

		IngestionResult second = ingestor.ingest(List.of(source("a.txt", paragraphs("a"), "v2")));
		IngestionResult third = ingestor.ingest(List.of(unopenable("a.txt", "v2")));

		assertThat(second.sourcesUnchanged()).isEqualTo(1);
		assertThat(third.sourcesUnchanged()).isEqualTo(1);
		assertThat(this.model.calls).isEmpty();
		assertThat(this.store.calls()).isEmpty();
		assertThat(record("a.txt").version()).isEqualTo("v2");
	}

	@Test
	void anEditedSourceIsWrittenAgainAndKeepsOnlyItsNewChunks() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "old")), source("b.txt", paragraphs("b"))));

		IngestionResult second = ingestor
			.ingest(List.of(source("a.txt", paragraphs("keep", "new")), source("b.txt", paragraphs("b"))));

		assertThat(second.sourcesUpdated()).isEqualTo(1);
		assertThat(second.sourcesUnchanged()).isEqualTo(1);
		assertThat(second.sourcesWritten()).isEqualTo(1);
		assertThat(second.chunksWritten()).isEqualTo(2);
		assertThat(texts()).containsExactlyInAnyOrder(paragraph("keep"), paragraph("new"), paragraph("b"));
		assertThat(record("a.txt").chunkIds()).containsExactlyElementsOf(idsOf("a.txt"));
	}

	@Test
	void anEmptiedSourceLosesAllItsChunksAndCountsAsUpdated() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("a", "b")), source("other.txt", paragraphs("z"))));

		IngestionResult second = ingestor.ingest(List.of(source("a.txt", "  \n\n  ")));

		assertThat(second.sourcesUpdated()).isEqualTo(1);
		assertThat(second.sourcesWritten()).isZero();
		assertThat(texts()).containsExactly(paragraph("z"));
		assertThat(record("a.txt").chunkIds()).isEmpty();
		assertThat(record("a.txt").finished()).isTrue();
	}

	@Test
	void aSourceThatIsNotInTheRunIsLeftAlone() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("a")), source("b.txt", paragraphs("b"))));

		ingestor.ingest(List.of(source("a.txt", paragraphs("p"))));

		assertThat(texts()).containsExactlyInAnyOrder(paragraph("p"), paragraph("b"));
	}

	@Test
	void completeListingsDeleteAbsentSourcesOnlyUnderFull() {
		DocumentSource present = source("a.txt", paragraphs("a"), "v1");
		VectorStoreIngestor ingestor = incremental().reader(() -> SourceListing.of(List.of(), true)).build();
		ingestor.ingest(List.of(present, source("b.txt", paragraphs("b"), "v1")));
		Map<String, Document> before = Map.copyOf(this.rows.rows);
		this.store.calls().clear();
		this.state.calls.clear();
		boolean full = cleanupMode() == CleanupMode.FULL;

		try (SourceListing listing = SourceListing.of(List.of(present), true)) {
			IngestionResult result = ingestor.ingest(listing);
			assertThat(result.sourcesUnchanged()).isEqualTo(1);
			assertThat(result.sourcesDeleted()).isEqualTo(full ? 1 : 0);
			assertThat(result.deletionByAbsence())
				.isEqualTo(full ? DeletionByAbsence.RAN : DeletionByAbsence.NOT_REQUESTED);
		}
		IngestionResult empty = ingestor.ingest();

		assertThat(empty.sourcesSeen()).isZero();
		assertThat(empty.sourcesDeleted()).isZero();
		if (full) {
			assertThat(empty.deletionByAbsence()).isEqualTo(DeletionByAbsence.GUARD_TRIPPED);
			assertThat(this.rows.rows.values()).extracting(Document::getText).containsExactly(paragraph("a"));
		}
		else {
			assertThat(empty.deletionByAbsence()).isEqualTo(DeletionByAbsence.NOT_REQUESTED);
			assertThat(this.rows.rows).isEqualTo(before);
			assertThat(this.store.calls()).isEmpty();
			assertThat(this.state.calls).containsExactly("find-vector-space", "find");
		}
	}

	@Test
	void changedMetadataWritesTheSourceAgainWithTheNewMetadata() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("a"), null, Map.of("access", "staff"))));

		IngestionResult second = ingestor
			.ingest(List.of(source("a.txt", paragraphs("a"), null, Map.of("access", "public"))));

		assertThat(second.sourcesUpdated()).isEqualTo(1);
		assertThat(this.rows.rows.values()).singleElement()
			.satisfies(row -> assertThat(row.getMetadata()).containsEntry("access", "public"));
	}

	@Test
	void aChangedContentTypeWritesTheSourceAgain() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List
			.of(new DocumentSource(bytes(paragraphs("a")), "a.txt", null, MimeType.valueOf("text/plain"), Map.of())));

		IngestionResult second = ingestor.ingest(List.of(new DocumentSource(bytes(paragraphs("a")), "a.txt", null,
				MimeType.valueOf("text/plain;charset=UTF-8"), Map.of())));

		assertThat(second.sourcesUpdated()).isEqualTo(1);
	}

	@Test
	void changedSplitterSettingsWriteEverySourceAgain() {
		List<DocumentSource> sources = List.of(source("a.txt", paragraphs("a")), source("b.txt", paragraphs("b")));
		incremental().build().ingest(sources);

		IngestionResult second = incremental().splitter(TokenSplitter.builder().chunkSize(10).chunkOverlap(3).build())
			.build()
			.ingest(sources);

		assertThat(second.sourcesUpdated()).isEqualTo(2);
		assertThat(second.sourcesUnchanged()).isZero();
	}

	@Test
	void aChangedParserWritesEverySourceAgainEvenWhenTheVersionIsTheSame() {
		incremental().build().ingest(List.of(source("a.txt", paragraphs("a"), "v1")));

		IngestionResult second = incremental().parser(new TextDocumentParser(StandardCharsets.ISO_8859_1))
			.build()
			.ingest(List.of(source("a.txt", paragraphs("a"), "v1")));

		assertThat(second.sourcesUpdated()).isEqualTo(1);
	}

	@Test
	void aSourceThatFailsKeepsItsChunksAndRecordAndIsTriedAgainNextRun() {
		incremental().build().ingest(List.of(source("a.txt", paragraphs("a"))));
		IngestionRecord before = record("a.txt");

		IngestionResult second = incremental().parser(fingerprinted(new FailingParser(Set.of("a.txt"))))
			.skipPolicy(SkipPolicy.always())
			.build()
			.ingest(List.of(source("a.txt", paragraphs("b"))));
		IngestionRecord afterFailure = record("a.txt");
		IngestionResult third = incremental().build().ingest(List.of(source("a.txt", paragraphs("b"))));

		assertThat(second.failed()).isEqualTo(1);
		assertThat(afterFailure).isEqualTo(before);
		assertThat(third.sourcesUpdated()).isEqualTo(1);
		assertThat(record("a.txt").contentHash()).isNotEqualTo(before.contentHash());
		assertThat(texts()).containsExactly(paragraph("b"));
	}

	// A chunk too big for one batch is a problem in the source's own data, and is
	// skipped before anything is saved or written
	@Test
	void aChunkTheEmbedderRejectsLeavesTheRecordAsItWas() {
		incremental().build().ingest(List.of(source("a.txt", paragraphs("a"))));
		IngestionRecord before = record("a.txt");

		IngestionResult second = incremental().embedder(Embedder.builder(this.model).maxTokensPerBatch(3).build())
			.skipPolicy(SkipPolicy.always())
			.build()
			.ingest(List.of(source("a.txt", paragraphs("b"))));

		assertThat(second.failures()).singleElement()
			.satisfies(failure -> assertThat(failure.stage()).isEqualTo(IngestionStage.EMBED));
		assertThat(record("a.txt")).isEqualTo(before);
		assertThat(texts()).containsExactly(paragraph("a"));
	}

	@Test
	void theRecordIsSavedAsUnfinishedBeforeTheStoreChangesAndAsFinishedAfter() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "old"))));
		this.state.calls.clear();
		this.store.calls().clear();

		ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "new"))));

		assertThat(this.state.calls).containsExactly("find-vector-space", "find", "save-unfinished", "save-finished");
		assertThat(this.store.calls()).containsExactly("upsert", "delete-ids");
	}

	@Test
	void twoScopesInOneStoreAndOneRepositoryNeverTouchEachOther() {
		incremental().scope(IngestionScope.of("A")).build().ingest(List.of(source("a.txt", paragraphs("one"))));
		incremental().scope(IngestionScope.of("B")).build().ingest(List.of(source("a.txt", paragraphs("one"))));

		IngestionResult second = incremental().scope(IngestionScope.of("A"))
			.build()
			.ingest(List.of(source("a.txt", paragraphs("two"))));

		assertThat(second.sourcesUpdated()).isEqualTo(1);
		assertThat(this.rows.rows.values()
			.stream()
			.collect(Collectors.groupingBy(row -> (String) row.getMetadata().get("scope"),
					Collectors.mapping(Document::getText, Collectors.toList()))))
			.containsEntry("A", List.of(paragraph("two")))
			.containsEntry("B", List.of(paragraph("one")));
	}

	@Test
	void aSourceWithMetadataThatCannotBeComparedFailsAndTheNextSourceIsStillWritten() {
		IngestionResult result = incremental().skipPolicy(SkipPolicy.always())
			.build()
			.ingest(List.of(source("a.txt", paragraphs("a"), null, Map.of("owner", new Object())),
					source("b.txt", paragraphs("b"))));

		assertThat(result.failures()).singleElement().satisfies(failure -> {
			assertThat(failure.sourceId()).isEqualTo("a.txt");
			assertThat(failure.stage()).isEqualTo(IngestionStage.PARSE);
			assertThat(failure.exception()).hasMessageContaining("Metadata 'owner'");
		});
		assertThat(result.sourcesAdded()).isEqualTo(1);
		assertThat(texts()).containsExactly(paragraph("b"));
		assertThat(this.state.find(SCOPE, "a.txt")).isEmpty();
	}

	// Stores write a byte[] as base64 and a list as numbers, so the change must be seen
	@Test
	void changingAValueFromAnArrayToAListWritesTheSourceAgain() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("a"), null, Map.of("bytes", new byte[] { 1, 2 }))));

		IngestionResult second = ingestor
			.ingest(List.of(source("a.txt", paragraphs("a"), null, Map.of("bytes", List.of((byte) 1, (byte) 2)))));

		assertThat(second.sourcesUpdated()).isEqualTo(1);
	}

	@Test
	void sourcesWithANullKeyOrAMapThatContainsItselfFailAndTheNextSourceIsStillWritten() {
		Map<String, Object> nullKey = new HashMap<>();
		nullKey.put(null, "x");
		Map<String, Object> cyclic = new HashMap<>();
		cyclic.put("self", cyclic);

		IngestionResult result = incremental().skipPolicy(SkipPolicy.always())
			.build()
			.ingest(List.of(source("a.txt", paragraphs("a"), null, Map.of("owner", nullKey)),
					source("b.txt", paragraphs("b"), null, Map.of("owner", cyclic)), source("c.txt", paragraphs("c"))));

		assertThat(result.failures()).extracting(IngestionFailure::sourceId).containsExactly("a.txt", "b.txt");
		assertThat(result.failures()).extracting(IngestionFailure::stage).containsOnly(IngestionStage.PARSE);
		assertThat(result.failures().get(0).exception()).hasMessageContaining("Metadata 'owner' has a null key");
		assertThat(result.failures().get(1).exception()).hasMessageContaining("Metadata 'owner.self' contains itself");
		assertThat(texts()).containsExactly(paragraph("c"));
	}

	@Test
	void aRepeatedSourceIdIsRefused() {
		VectorStoreIngestor ingestor = incremental().build();

		assertThatIllegalArgumentException()
			.isThrownBy(() -> ingestor
				.ingest(List.of(source("a.txt", paragraphs("first")), source("a.txt", paragraphs("second")))))
			.withMessageContaining("Source id 'a.txt' appears twice in one run")
			.withMessageContaining("CleanupMode." + cleanupMode());
	}

	@Test
	void aFailingStateRepositoryStopsTheRunEvenWithSkipAlways() {
		this.state.failFinds = true;

		assertThatThrownBy(() -> incremental().skipPolicy(SkipPolicy.always())
			.build()
			.ingest(List.of(source("a.txt", paragraphs("a"))))).isInstanceOfSatisfying(IngestionException.class, ex -> {
				assertThat(ex.getStage()).isEqualTo(IngestionStage.STATE);
				assertThat(ex.getSourceId()).isEqualTo("a.txt");
			});
		assertThat(this.rows.rows).isEmpty();
	}

	// A run can stop at any of the five steps of an edit. Whichever it is, the store
	// holds
	// the new chunks or the old ones, maybe both, and the next run leaves only the new.
	@Test
	void aRunThatStopsWhenSavingTheUnfinishedRecordChangesNothingAndTheNextRunFinishes() {
		assertTheNextRunFinishesAfter(() -> this.state.failOnNextSaveNumber(1), IngestionStage.STATE,
				Set.of(paragraph("keep"), paragraph("old")));
	}

	@Test
	void aRunThatStopsWhenUpsertingIsFinishedByTheNextRun() {
		assertTheNextRunFinishesAfter(() -> this.store.failOnNextUpsertNumber(1), IngestionStage.WRITE,
				Set.of(paragraph("keep"), paragraph("old")));
	}

	@Test
	void aRunThatStopsWhenDeletingTheOldChunksIsFinishedByTheNextRun() {
		assertTheNextRunFinishesAfter(() -> this.store.failOnNextIdDeleteNumber(1), IngestionStage.CLEANUP,
				Set.of(paragraph("keep"), paragraph("old"), paragraph("new")));
	}

	@Test
	void aRunThatStopsWhenSavingTheFinishedRecordIsFinishedByTheNextRun() {
		assertTheNextRunFinishesAfter(() -> this.state.failOnNextSaveNumber(2), IngestionStage.STATE,
				Set.of(paragraph("keep"), paragraph("new")));
	}

	// The case only the finished flag can catch: the old chunks are gone, the record
	// still has the old hashes and nothing pending, and the old content comes back
	@Test
	void aSourceEmptiedByARunThatStoppedIsWrittenAgainWhenItsOldContentComesBack() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("a", "b"))));
		this.state.failOnNextSaveNumber(2);
		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", "  "))))
			.isInstanceOf(IngestionException.class);
		assertThat(this.rows.rows).isEmpty();

		IngestionResult third = ingestor.ingest(List.of(source("a.txt", paragraphs("a", "b"))));

		assertThat(third.sourcesUpdated()).isEqualTo(1);
		assertThat(texts()).containsExactlyInAnyOrder(paragraph("a"), paragraph("b"));
	}

	// Pending ids are added to, never replaced: the chunks of the first stopped run must
	// still be found when the second stopped run has moved on to other content
	@Test
	void twoStoppedRunsInARowWithAnEditInBetweenLeaveOnlyTheCurrentChunksAfterAGoodRun() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("a"))));
		this.store.failOnNextIdDeleteNumber(1);
		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", paragraphs("b")))))
			.isInstanceOf(IngestionException.class);
		this.store.failOnNextIdDeleteNumber(1);
		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", paragraphs("c")))))
			.isInstanceOf(IngestionException.class);
		assertThat(texts()).containsExactlyInAnyOrder(paragraph("a"), paragraph("b"), paragraph("c"));

		ingestor.ingest(List.of(source("a.txt", paragraphs("c"))));

		assertThat(texts()).containsExactly(paragraph("c"));
		assertThat(record("a.txt").pendingChunkIds()).isEmpty();
		assertThat(record("a.txt").finished()).isTrue();
	}

	@Test
	void aSourceWhoseFirstWriteStoppedIsWrittenInFullByTheNextRun() {
		VectorStoreIngestor ingestor = incremental().build();
		this.store.failOnNextUpsertNumber(1);
		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", paragraphs("a"), "v1"))))
			.isInstanceOf(IngestionException.class);

		IngestionResult second = ingestor.ingest(List.of(source("a.txt", paragraphs("a"), "v1")));

		assertThat(second.sourcesUnchanged()).isZero();
		assertThat(texts()).containsExactly(paragraph("a"));
	}

	@Test
	void buildRefusesCleanupWithoutAStateRepository() {
		assertThatIllegalArgumentException().isThrownBy(() -> base().cleanupMode(cleanupMode()).build())
			.withMessageContaining("CleanupMode." + cleanupMode())
			.withMessageContaining("stateRepository(...)");
	}

	@Test
	void buildRefusesCleanupWithoutAVectorSpace() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> base().stateRepository(this.state).cleanupMode(cleanupMode()).build())
			.withMessageContaining("CleanupMode." + cleanupMode())
			.withMessageContaining("vectorSpace(...)");
	}

	@Test
	void buildRefusesAVectorSpaceWithAnotherMode() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> base().vectorSpace(SPACE).cleanupMode(CleanupMode.NONE).build())
			.withMessageContaining("A vector space is only used by CleanupMode.INCREMENTAL");
	}

	@Test
	void vectorsOfAnotherSizeThanDeclaredStopTheFirstRunAndAreNotRemembered() {
		assertThatThrownBy(() -> incremental().vectorSpace(VectorSpace.of("stub-model", 4))
			.skipPolicy(SkipPolicy.always())
			.build()
			.ingest(List.of(source("a.txt", paragraphs("a"))))).isInstanceOfSatisfying(IngestionException.class, ex -> {
				assertThat(ex.getStage()).isEqualTo(IngestionStage.EMBED);
				assertThat(ex.getSourceId()).isEqualTo("a.txt");
			}).hasMessageContaining("The vectors have 3 dimensions");
		assertThat(this.rows.rows).isEmpty();
		assertThat(this.state.find(SCOPE, "a.txt")).isEmpty();
		assertThat(this.state.findVectorSpace(SCOPE)).isEmpty();

		incremental().build().ingest(List.of(source("a.txt", paragraphs("a"))));

		assertThat(this.state.findVectorSpace(SCOPE)).contains(SPACE);
	}

	@Test
	void theFirstRunRemembersTheVectorSpaceAndLaterRunsCheckItOnce() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("a"))));
		this.state.calls.clear();

		ingestor.ingest(List.of(source("a.txt", paragraphs("a")), source("b.txt", paragraphs("b"))));

		assertThat(this.state.findVectorSpace(SCOPE)).contains(SPACE);
		assertThat(this.state.calls).filteredOn(call -> call.contains("vector-space"))
			.containsExactly("find-vector-space", "find-vector-space");
	}

	// Sources a run skips keep the old model's vectors, so nothing may be written
	@Test
	void aRunWithAnotherModelOrSizeStopsBeforeWritingAnything() {
		incremental().build().ingest(List.of(source("a.txt", paragraphs("a"))));
		Map<String, Document> before = Map.copyOf(this.rows.rows);

		for (VectorSpace other : List.of(VectorSpace.of("other-model", 3), VectorSpace.of("stub-model", 4))) {
			assertThatThrownBy(() -> incremental().vectorSpace(other)
				.skipPolicy(SkipPolicy.always())
				.build()
				.ingest(List.of(source("a.txt", paragraphs("new")), source("b.txt", paragraphs("b")))))
				.isInstanceOfSatisfying(IngestionException.class, ex -> {
					assertThat(ex.getStage()).isEqualTo(IngestionStage.STATE);
					assertThat(ex.getSourceId()).isEqualTo("a.txt");
				})
				.hasMessageContaining("holds vectors of " + SPACE)
				.hasMessageContaining("makes vectors of " + other)
				.hasMessageContaining("new scope");
		}
		assertThat(this.rows.rows).isEqualTo(before);
		assertThat(this.state.findVectorSpace(SCOPE)).contains(SPACE);
	}

	@Test
	void aFailingVectorSpaceLookupStopsTheRunAtTheStateStage() {
		this.state.failVectorSpaces = true;

		assertThatThrownBy(() -> incremental().skipPolicy(SkipPolicy.always())
			.build()
			.ingest(List.of(source("a.txt", paragraphs("a"))))).isInstanceOfSatisfying(IngestionException.class,
					ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.STATE));
		assertThat(this.rows.rows).isEmpty();
	}

	@Test
	void buildRefusesAStateRepositoryWithAnotherMode() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> base().stateRepository(this.state).cleanupMode(CleanupMode.NONE).build())
			.withMessageContaining("only used by CleanupMode.INCREMENTAL")
			.withMessageContaining("NONE");
		assertThatIllegalArgumentException()
			.isThrownBy(() -> base().stateRepository(this.state)
				.storeCapabilities(new StoreCapabilities(true, true))
				.cleanupMode(CleanupMode.REPLACE_SOURCE)
				.build())
			.withMessageContaining("REPLACE_SOURCE");
	}

	// Old chunks are deleted by id, never by a filter
	@Test
	void buildAcceptsAStoreThatCannotDeleteByAFilter() {
		incremental().storeCapabilities(new StoreCapabilities(true, false)).build();
	}

	@Test
	void buildRefusesAParserOrSplitterWithoutAFingerprint() {
		assertThatIllegalArgumentException().isThrownBy(() -> incremental().parser(new FailingParser(Set.of())).build())
			.withMessageContaining("the parser " + FailingParser.class.getName())
			.withMessageContaining("Fingerprintable");
		assertThatIllegalArgumentException()
			.isThrownBy(() -> incremental().splitter(document -> List.of(new Document(document.text()))).build())
			.withMessageContaining("the splitter")
			.withMessageContaining("Fingerprintable");
	}

	@Test
	void buildRefusesACompositeParserWithAStageThatHasNoFingerprint() {
		DocumentParser composite = new CompositeDocumentParser(
				List.of(new TextDocumentParser(), new FailingParser(Set.of())));

		assertThatIllegalArgumentException().isThrownBy(() -> incremental().parser(composite).build())
			.withMessageContaining("The parser cannot give a fingerprint")
			.withMessageContaining(FailingParser.class.getName());
	}

	@Test
	void replaceSourceCountsNoAddedUpdatedOrUnchangedSources() {
		IngestionResult result = base().storeCapabilities(new StoreCapabilities(true, true))
			.cleanupMode(CleanupMode.REPLACE_SOURCE)
			.build()
			.ingest(List.of(source("a.txt", paragraphs("a"))));

		assertThat(result.sourcesWritten()).isEqualTo(1);
		assertThat(result.sourcesAdded() + result.sourcesUpdated() + result.sourcesUnchanged()).isZero();
	}

	// Runs one good edit as the baseline, stops the next run at one step, checks what the
	// store holds, then checks that a run with the same input finishes it
	private void assertTheNextRunFinishesAfter(Runnable stopAt, IngestionStage stage, Set<String> textsAfterStop) {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "old"))));
		stopAt.run();

		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "new")))))
			.isInstanceOfSatisfying(IngestionException.class, ex -> assertThat(ex.getStage()).isEqualTo(stage));
		assertThat(texts()).containsExactlyInAnyOrderElementsOf(textsAfterStop);

		IngestionResult next = ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "new"))));

		assertThat(next.sourcesUpdated()).isEqualTo(1);
		assertThat(texts()).containsExactlyInAnyOrder(paragraph("keep"), paragraph("new"));
		assertThat(record("a.txt").finished()).isTrue();
		assertThat(record("a.txt").chunkIds()).containsExactlyElementsOf(idsOf("a.txt"));
	}

	CleanupMode cleanupMode() {
		return CleanupMode.INCREMENTAL;
	}

	private VectorStoreIngestor.Builder incremental() {
		return base().stateRepository(this.state).vectorSpace(SPACE).cleanupMode(cleanupMode());
	}

	private VectorStoreIngestor.Builder base() {
		return VectorStoreIngestor.builder()
			.scope(SCOPE)
			.parser(new TextDocumentParser())
			.splitter(ONE_PARAGRAPH_PER_CHUNK)
			.vectorStore(this.store)
			.storeCapabilities(CAN_UPSERT_AND_DELETE)
			.embedder(Embedder.builder(this.model).build());
	}

	private IngestionRecord record(String sourceId) {
		return this.state.find(SCOPE, sourceId).orElseThrow();
	}

	// The ids of the source's rows in the store, in chunk order
	private List<String> idsOf(String sourceId) {
		return this.rows.rows.values()
			.stream()
			.filter(row -> sourceId.equals(row.getMetadata().get("source_id")))
			.sorted((a, b) -> Integer.compare((Integer) a.getMetadata().get("chunk_index"),
					(Integer) b.getMetadata().get("chunk_index")))
			.map(Document::getId)
			.toList();
	}

	private List<String> texts() {
		return this.rows.rows.values().stream().map(Document::getText).toList();
	}

	// A paragraph of six one-token words, the same for the same letter
	private static String paragraph(String letter) {
		return (letter + " ").repeat(6).strip();
	}

	private static String paragraphs(String... letters) {
		return Arrays.stream(letters).map(IncrementalTests::paragraph).collect(Collectors.joining("\n\n"));
	}

	private static DocumentSource source(String sourceId, String text) {
		return source(sourceId, text, null);
	}

	private static DocumentSource source(String sourceId, String text, @Nullable String version) {
		return source(sourceId, text, version, Map.of());
	}

	private static DocumentSource source(String sourceId, String text, @Nullable String version,
			Map<String, Object> metadata) {
		return new DocumentSource(bytes(text), sourceId, version, null, metadata);
	}

	private static DocumentSource unopenable(String sourceId, String version) {
		return new DocumentSource(new UnopenableResource(), sourceId, version, null, Map.of());
	}

	private static Resource bytes(String text) {
		return new ByteArrayResource(text.getBytes(StandardCharsets.UTF_8));
	}

	// A parser that gives a fingerprint, so a test can fail parsing under INCREMENTAL
	private static DocumentParser fingerprinted(FailingParser parser) {
		return new FingerprintedParser(parser);
	}

	private static final class FingerprintedParser implements DocumentParser, Fingerprintable {

		private final DocumentParser delegate;

		FingerprintedParser(DocumentParser delegate) {
			this.delegate = delegate;
		}

		@Override
		public String fingerprint() {
			return new TextDocumentParser().fingerprint();
		}

		@Override
		public ParsedDocument parse(DocumentSource source) {
			return this.delegate.parse(source);
		}

		@Override
		public List<MimeType> supportedMediaTypes() {
			return this.delegate.supportedMediaTypes();
		}

	}

	// Fails the test if anything opens it: a source skipped by its version must not be
	// read
	private static final class UnopenableResource extends AbstractResource {

		@Override
		public String getDescription() {
			return "a resource that must not be opened";
		}

		@Override
		public InputStream getInputStream() {
			throw new AssertionError("the source was opened, although its version had not changed");
		}

	}

}
