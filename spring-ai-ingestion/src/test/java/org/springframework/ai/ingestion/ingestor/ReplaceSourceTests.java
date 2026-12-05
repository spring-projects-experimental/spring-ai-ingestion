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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.Embedder;
import org.springframework.ai.ingestion.parsing.TextDocumentParser;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.ai.ingestion.split.TokenSplitter;
import org.springframework.core.io.ByteArrayResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests for {@link CleanupMode#REPLACE_SOURCE}, against a store that really removes the
 * rows a filter matches.
 *
 * @author Soby Chacko
 */
class ReplaceSourceTests {

	private static final IngestionScope SCOPE = IngestionScope.of("handbook");

	private static final StoreCapabilities CAN_UPSERT_AND_DELETE = new StoreCapabilities(true, true);

	// Two six-token paragraphs do not fit one chunk of ten tokens, so each becomes a
	// chunk
	private static final TokenSplitter ONE_PARAGRAPH_PER_CHUNK = TokenSplitter.builder()
		.chunkSize(10)
		.chunkOverlap(2)
		.build();

	private final RecordingStore rows = new RecordingStore();

	private final CountingVectorStore store = new CountingVectorStore(this.rows);

	private final RecordingEmbeddingModel model = new RecordingEmbeddingModel();

	@Test
	void runningTwiceGivesTheSameRowsAndNoDuplicates() {
		VectorStoreIngestor ingestor = replacing(SCOPE).build();
		List<DocumentSource> sources = List.of(source("a.txt", paragraphs("a", "b")), source("b.txt", paragraphs("c")));

		ingestor.ingest(sources);
		Set<String> after = Set.copyOf(this.rows.rows.keySet());
		IngestionResult second = ingestor.ingest(sources);

		assertThat(this.rows.rows.keySet()).isEqualTo(after).hasSize(3);
		assertThat(this.rows.rows.values())
			.allSatisfy(row -> assertThat(row.getMetadata()).containsEntry("ingestion_run_id", second.runId()));
	}

	@Test
	void anEditedSourceKeepsOnlyItsNewChunks() {
		VectorStoreIngestor ingestor = replacing(SCOPE).build();

		ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "old"))));
		IngestionResult second = ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "new"))));

		assertThat(texts()).containsExactlyInAnyOrder(paragraph("keep"), paragraph("new"));
		assertThat(this.rows.rows.values())
			.allSatisfy(row -> assertThat(row.getMetadata()).containsEntry("ingestion_run_id", second.runId()));
	}

	@Test
	void aShortenedSourceLosesItsTailChunks() {
		VectorStoreIngestor ingestor = replacing(SCOPE).build();

		ingestor.ingest(List.of(source("a.txt", paragraphs("a", "b", "c", "d"))));
		ingestor.ingest(List.of(source("a.txt", paragraphs("a", "b"))));

		assertThat(texts()).containsExactlyInAnyOrder(paragraph("a"), paragraph("b"));
	}

	@Test
	void anEmptiedSourceLosesAllItsChunks() {
		VectorStoreIngestor ingestor = replacing(SCOPE).build();

		ingestor.ingest(List.of(source("a.txt", paragraphs("a", "b")), source("other.txt", paragraphs("z"))));
		IngestionResult second = ingestor.ingest(List.of(source("a.txt", "  \n\n  ")));

		assertThat(second.sourcesWritten()).isZero();
		assertThat(texts()).containsExactly(paragraph("z"));
	}

	@Test
	void aSourceThatFailsKeepsItsOldChunks() {
		ingestorWith(new TextDocumentParser()).build().ingest(List.of(source("a.txt", paragraphs("a", "b"))));
		this.store.calls().clear();

		IngestionResult second = replacing(SCOPE).parser(new FailingParser(Set.of("a.txt")))
			.skipPolicy(SkipPolicy.always())
			.build()
			.ingest(List.of(source("a.txt", paragraphs("c"))));

		assertThat(second.failed()).isEqualTo(1);
		assertThat(texts()).containsExactlyInAnyOrder(paragraph("a"), paragraph("b"));
		assertThat(this.store.calls()).doesNotContain("delete");
	}

	@Test
	void sourcesThatAreNotInTheRunAreLeftAlone() {
		VectorStoreIngestor ingestor = replacing(SCOPE).build();

		ingestor.ingest(List.of(source("a.txt", paragraphs("a")), source("b.txt", paragraphs("b"))));
		ingestor.ingest(List.of(source("a.txt", paragraphs("p"))));

		assertThat(texts()).containsExactlyInAnyOrder(paragraph("p"), paragraph("b"));
	}

	@Test
	void twoScopesInOneStoreNeverTouchEachOther() {
		replacing(IngestionScope.of("A")).build().ingest(List.of(source("a.txt", paragraphs("one"))));
		replacing(IngestionScope.of("B")).build().ingest(List.of(source("a.txt", paragraphs("one"))));

		replacing(IngestionScope.of("A")).build().ingest(List.of(source("a.txt", paragraphs("two"))));

		assertThat(this.rows.rows.values()
			.stream()
			.collect(Collectors.groupingBy(row -> (String) row.getMetadata().get("scope"),
					Collectors.mapping(Document::getText, Collectors.toList()))))
			.containsEntry("A", List.of(paragraph("two")))
			.containsEntry("B", List.of(paragraph("one")));
	}

	@Test
	void theNewChunksAreWrittenBeforeTheOldOnesAreDeleted() {
		replacing(SCOPE).build().ingest(List.of(source("a.txt", paragraphs("a")), source("b.txt", paragraphs("b"))));

		assertThat(this.store.calls()).containsExactly("upsert", "delete", "upsert", "delete");
	}

	@Test
	void withNoneNothingIsEverDeleted() {
		ingestorWith(new TextDocumentParser()).cleanupMode(CleanupMode.NONE)
			.build()
			.ingest(List.of(source("a.txt", paragraphs("a"))));

		assertThat(this.store.calls()).containsExactly("upsert");
	}

	@Test
	void aFailingDeleteStopsTheRunAtTheCleanupStageWithTheNewChunksAlreadyWritten() {
		VectorStoreIngestor ingestor = replacing(SCOPE).build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "old"))));
		this.store.failOnNextDeleteNumber(1);

		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "new")))))
			.isInstanceOfSatisfying(IngestionException.class, ex -> {
				assertThat(ex.getStage()).isEqualTo(IngestionStage.CLEANUP);
				assertThat(ex.getSourceId()).isEqualTo("a.txt");
			});

		assertThat(texts()).containsExactlyInAnyOrder(paragraph("keep"), paragraph("old"), paragraph("new"));
	}

	@Test
	void aFailingDeleteIsNotSkippedEvenWithSkipAlways() {
		VectorStoreIngestor ingestor = replacing(SCOPE).skipPolicy(SkipPolicy.always()).build();
		this.store.failOnNextDeleteNumber(1);

		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", paragraphs("a"))))).isInstanceOfSatisfying(
				IngestionException.class, ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.CLEANUP));
	}

	@Test
	void aCrashBetweenTheUpsertAndTheDeleteIsCleanedUpByTheNextRun() {
		VectorStoreIngestor ingestor = replacing(SCOPE).build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "old"))));
		this.store.failOnNextDeleteNumber(1);
		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "new")))))
			.isInstanceOf(IngestionException.class);
		assertThat(this.rows.rows).hasSize(3);

		ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "new"))));

		assertThat(texts()).containsExactlyInAnyOrder(paragraph("keep"), paragraph("new"));
	}

	@Test
	void aCrashInTheMiddleOfTheRunIsCompletedByTheNextRun() {
		VectorStoreIngestor ingestor = replacing(SCOPE).build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("a")), source("b.txt", paragraphs("b")),
				source("c.txt", paragraphs("c"))));
		this.store.failOnNextUpsertNumber(2);

		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", paragraphs("p")),
				source("b.txt", paragraphs("q")), source("c.txt", paragraphs("r")))))
			.isInstanceOfSatisfying(IngestionException.class, ex -> {
				assertThat(ex.getStage()).isEqualTo(IngestionStage.WRITE);
				assertThat(ex.getSourceId()).isEqualTo("b.txt");
			});
		// the first source was replaced, the others still hold what they held
		assertThat(texts()).containsExactlyInAnyOrder(paragraph("p"), paragraph("b"), paragraph("c"));

		ingestor.ingest(List.of(source("a.txt", paragraphs("p")), source("b.txt", paragraphs("q")),
				source("c.txt", paragraphs("r"))));

		assertThat(texts()).containsExactlyInAnyOrder(paragraph("p"), paragraph("q"), paragraph("r"));
	}

	@Test
	void sourceIdsWithQuotesBackslashesSpacesAndNonAsciiTextAreMatchedExactly() {
		VectorStoreIngestor ingestor = replacing(SCOPE).build();
		String odd = "we\"ird \\ id/with spaces & café 日本.txt";

		ingestor.ingest(List.of(source(odd, paragraphs("old")), source("plain.txt", paragraphs("other"))));
		ingestor.ingest(List.of(source(odd, paragraphs("new"))));

		assertThat(texts()).containsExactlyInAnyOrder(paragraph("new"), paragraph("other"));
	}

	@Test
	void buildRefusesAStoreThatCannotDeleteByFilter() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> replacing(SCOPE).storeCapabilities(new StoreCapabilities(true, false)).build())
			.withMessageContaining("REPLACE_SOURCE")
			.withMessageContaining("supports deleting by a filter")
			.withMessageContaining("pgvector, Qdrant and Redis");
	}

	private VectorStoreIngestor.Builder replacing(IngestionScope scope) {
		return ingestorWith(new TextDocumentParser()).scope(scope).cleanupMode(CleanupMode.REPLACE_SOURCE);
	}

	private VectorStoreIngestor.Builder ingestorWith(org.springframework.ai.ingestion.parsing.DocumentParser parser) {
		return VectorStoreIngestor.builder()
			.scope(SCOPE)
			.parser(parser)
			.splitter(ONE_PARAGRAPH_PER_CHUNK)
			.vectorStore(this.store)
			.storeCapabilities(CAN_UPSERT_AND_DELETE)
			.embedder(Embedder.builder(this.model).build());
	}

	private List<String> texts() {
		return this.rows.rows.values().stream().map(Document::getText).toList();
	}

	// A paragraph of six one-token words, the same for the same letter
	private static String paragraph(String letter) {
		return (letter + " ").repeat(6).strip();
	}

	private static String paragraphs(String... letters) {
		return java.util.Arrays.stream(letters).map(ReplaceSourceTests::paragraph).collect(Collectors.joining("\n\n"));
	}

	private static DocumentSource source(String sourceId, String text) {
		return new DocumentSource(new ByteArrayResource(text.getBytes(StandardCharsets.UTF_8)), sourceId, null, null,
				Map.of());
	}

	@Test
	void aRepeatedSourceIdIsRefusedBeforeItsSecondOccurrenceIsProcessed() {
		VectorStoreIngestor ingestor = replacing(SCOPE).build();

		assertThatIllegalArgumentException()
			.isThrownBy(() -> ingestor
				.ingest(List.of(source("a.txt", paragraphs("first")), source("a.txt", paragraphs("second")))))
			.withMessageContaining("Source id 'a.txt' appears twice in one run")
			.withMessageContaining("CleanupMode.NONE");

		// the first occurrence was written, the second never touched the store
		assertThat(texts()).containsExactly(paragraph("first"));
	}

	@Test
	void aRepeatedSourceIdIsRefusedEvenWhenTheSecondOccurrenceIsEmpty() {
		VectorStoreIngestor ingestor = replacing(SCOPE).build();

		assertThatIllegalArgumentException()
			.isThrownBy(() -> ingestor.ingest(List.of(source("a.txt", paragraphs("first")), source("a.txt", "  "))))
			.withMessageContaining("appears twice");
		assertThat(texts()).containsExactly(paragraph("first"));
	}

	@Test
	void aRepeatedSourceIdIsAllowedWhenNothingIsDeleted() {
		IngestionResult result = ingestorWith(new TextDocumentParser()).cleanupMode(CleanupMode.NONE)
			.build()
			.ingest(List.of(source("a.txt", paragraphs("first")), source("a.txt", paragraphs("second"))));

		assertThat(result.sourcesSeen()).isEqualTo(2);
		assertThat(texts()).containsExactlyInAnyOrder(paragraph("first"), paragraph("second"));
	}

	@Test
	void theSameIdInSeparateRunsIsFine() {
		VectorStoreIngestor ingestor = replacing(SCOPE).build();

		ingestor.ingest(List.of(source("a.txt", paragraphs("first"))));
		ingestor.ingest(List.of(source("a.txt", paragraphs("second"))));

		assertThat(texts()).containsExactly(paragraph("second"));
	}

	@Test
	void aStoreThatFailsHalfwayThroughASourceLeavesNewChunksNextToTheOldOnesUntilTheNextRun() {
		VectorStoreIngestor ingestor = replacing(SCOPE).build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("old"))));
		this.store.calls().clear();
		this.rows.writeThisManyThenFail = 1;

		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", paragraphs("x", "y")))))
			.isInstanceOfSatisfying(IngestionException.class,
					ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.WRITE));

		// one new chunk is next to the old one, and nothing was cleaned up
		assertThat(texts()).containsExactlyInAnyOrder(paragraph("old"), paragraph("x"));
		assertThat(this.store.calls()).doesNotContain("delete");

		this.rows.writeThisManyThenFail = -1;
		ingestor.ingest(List.of(source("a.txt", paragraphs("x", "y"))));

		assertThat(texts()).containsExactlyInAnyOrder(paragraph("x"), paragraph("y"));
	}

}
