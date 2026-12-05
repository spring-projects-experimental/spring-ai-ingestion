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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.Embedder;
import org.springframework.ai.ingestion.parsing.TextDocumentParser;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.ai.ingestion.split.TokenSplitter;
import org.springframework.ai.vectorstore.EmbeddedDocument;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.core.io.ByteArrayResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The REPLACE_SOURCE story for a real store that is read back through its search, so it
 * works for any store. A subclass starts the store, and says what that store does that
 * others do not.
 *
 * @author Soby Chacko
 */
abstract class AbstractReplaceSourceStoreTests {

	static final int DIMENSIONS = 8;

	// Two six-token paragraphs do not fit one chunk of ten tokens, so each becomes a
	// chunk
	private static final TokenSplitter ONE_PARAGRAPH_PER_CHUNK = TokenSplitter.builder()
		.chunkSize(10)
		.chunkOverlap(2)
		.build();

	private VectorStore store;

	private CountingVectorStore counting;

	/**
	 * Create an empty store of its own for one test.
	 * @return the store
	 * @throws Exception if it cannot be created
	 */
	protected abstract VectorStore createStore() throws Exception;

	/**
	 * What the ingestor is expected to find out about the store from its class.
	 * @return the capabilities
	 */
	protected abstract StoreCapabilities expectedCapabilities();

	/**
	 * Source ids that make the filter hard to write. A store that cannot match some of
	 * them exactly leaves them out, and says so in a test of its own.
	 * @return the source ids
	 */
	protected List<String> awkwardSourceIds() {
		return List.of("we\"ird \\ id/with spaces & café 日本.txt", "it's.txt", "100%_done.txt", "a.txt", "docs/a.txt",
				"A.txt", "back\\slash\\", "dollar$and[brackets].txt", "comma,separated.txt", "colon:and@at.txt",
				"{braces}.txt", "star*and?question.txt", "emoji😀.txt");
	}

	/**
	 * Whether a row that carries the parent id of the source being replaced but has no
	 * run id at all is deleted. The filter is "parent id is P and run id is not R", and
	 * stores differ on whether a missing run id counts as "not R".
	 * @return {@code true} if such a row is deleted
	 */
	protected abstract boolean aRowWithOurParentIdButNoRunIdIsDeleted();

	@org.junit.jupiter.api.BeforeEach
	void createTheStore() throws Exception {
		this.store = createStore();
		this.counting = new CountingVectorStore(this.store);
	}

	@Test
	void theStoreIsRecognizedByItsClassName() {
		assertThat(StoreCapabilities.detect(this.store)).isEqualTo(expectedCapabilities());
	}

	@Test
	void runningTwiceGivesTheSameRowsAndNoDuplicates() {
		VectorStoreIngestor ingestor = replacing("handbook").build();
		List<DocumentSource> sources = List.of(source("a.txt", paragraphs("a", "b")), source("b.txt", paragraphs("c")));

		ingestor.ingest(sources);
		Set<String> after = ids();
		IngestionResult second = ingestor.ingest(sources);

		assertThat(ids()).hasSize(3).isEqualTo(after);
		assertThat(rows())
			.allSatisfy(row -> assertThat(row.getMetadata()).containsEntry("ingestion_run_id", second.runId()));
	}

	@Test
	void anEditedSourceKeepsOnlyItsNewChunks() {
		VectorStoreIngestor ingestor = replacing("handbook").build();

		ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "old"))));
		ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "new"))));

		assertThat(texts()).containsExactlyInAnyOrder(paragraph("keep"), paragraph("new"));
	}

	@Test
	void aShortenedSourceLosesItsTailChunks() {
		VectorStoreIngestor ingestor = replacing("handbook").build();

		ingestor.ingest(List.of(source("a.txt", paragraphs("a", "b", "c", "d"))));
		ingestor.ingest(List.of(source("a.txt", paragraphs("a", "b"))));

		assertThat(texts()).containsExactlyInAnyOrder(paragraph("a"), paragraph("b"));
	}

	@Test
	void anEmptiedSourceLosesAllItsChunksButOtherSourcesKeepTheirs() {
		VectorStoreIngestor ingestor = replacing("handbook").build();

		ingestor.ingest(List.of(source("a.txt", paragraphs("a", "b")), source("other.txt", paragraphs("z"))));
		ingestor.ingest(List.of(source("a.txt", "  \n\n  ")));

		assertThat(texts()).containsExactly(paragraph("z"));
	}

	@Test
	void twoScopesInOneStoreNeverTouchEachOther() {
		replacing("A").build().ingest(List.of(source("a.txt", paragraphs("one"))));
		replacing("B").build().ingest(List.of(source("a.txt", paragraphs("one"))));

		replacing("A").build().ingest(List.of(source("a.txt", paragraphs("two"))));

		assertThat(textsOfScope("A")).containsExactly(paragraph("two"));
		assertThat(textsOfScope("B")).containsExactly(paragraph("one"));
	}

	@Test
	void awkwardSourceIdsAreMatchedExactly() {
		List<String> ids = awkwardSourceIds();
		for (String edited : ids) {
			// a scope of its own per round, so earlier rounds do not get in the way
			String scope = "odd-" + UUID.randomUUID();
			VectorStoreIngestor ingestor = replacing(scope).build();
			ingestor.ingest(ids.stream().map(id -> source(id, paragraph("old"))).toList());

			ingestor.ingest(List.of(source(edited, paragraph("new"))));

			// only the edited source changed: its old chunk is gone, and no other source
			// lost its own
			Map<String, String> byId = rows().stream()
				.filter(row -> scope.equals(row.getMetadata().get("scope")))
				.collect(Collectors.toMap(row -> (String) row.getMetadata().get("source_id"), Document::getText));
			assertThat(byId).as("after editing '%s'", edited).hasSize(ids.size());
			ids.forEach(id -> assertThat(byId.get(id)).as("content of '%s'", id)
				.isEqualTo(id.equals(edited) ? paragraph("new") : paragraph("old")));
		}
	}

	@Test
	void rowsThatDoNotCarryOurKeysAreNeverTouched() {
		// written before the ingestor, or by another tool: same scope and source, but no
		// parent document id and no run id. The delete filters on those two, so it cannot
		// match such a row on any store.
		this.store.upsert(List.of(new EmbeddedDocument(Document.builder()
			.id(UUID.randomUUID().toString())
			.text("legacy row")
			.metadata(Map.of("scope", "handbook", "source_id", "a.txt"))
			.build(), new HashingEmbeddingModel(DIMENSIONS).embed(new Document("legacy row")))));

		replacing("handbook").build().ingest(List.of(source("a.txt", paragraphs("new"))));

		assertThat(texts()).containsExactlyInAnyOrder("legacy row", paragraph("new"));
	}

	@Test
	void aRowThatCarriesOurParentIdButNoRunIdIsHandledAsTheStoreDoes() {
		String parentId = ChunkIdentity.parentId(IngestionScope.of("handbook"), "a.txt");
		this.store.upsert(List.of(new EmbeddedDocument(Document.builder()
			.id(UUID.randomUUID().toString())
			.text("no run id")
			.metadata(Map.of("parent_document_id", parentId))
			.build(), new HashingEmbeddingModel(DIMENSIONS).embed(new Document("no run id")))));

		replacing("handbook").build().ingest(List.of(source("a.txt", paragraphs("new"))));

		if (aRowWithOurParentIdButNoRunIdIsDeleted()) {
			assertThat(texts()).containsExactly(paragraph("new"));
		}
		else {
			assertThat(texts()).containsExactlyInAnyOrder("no run id", paragraph("new"));
		}
	}

	@Test
	void aCrashBetweenTheUpsertAndTheDeleteLeavesExtraRowsAndTheNextRunClearsThem() {
		VectorStoreIngestor ingestor = replacingThroughTheCountingStore("handbook").build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "old"))));
		this.counting.failOnNextDeleteNumber(1);

		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "new")))))
			.isInstanceOfSatisfying(IngestionException.class,
					ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.CLEANUP));
		assertThat(texts()).containsExactlyInAnyOrder(paragraph("keep"), paragraph("old"), paragraph("new"));

		ingestor.ingest(List.of(source("a.txt", paragraphs("keep", "new"))));

		assertThat(texts()).containsExactlyInAnyOrder(paragraph("keep"), paragraph("new"));
	}

	@Test
	void aCrashInTheMiddleOfARunIsCompletedByTheNextRun() {
		VectorStoreIngestor ingestor = replacingThroughTheCountingStore("handbook").build();
		ingestor.ingest(List.of(source("a.txt", paragraphs("a")), source("b.txt", paragraphs("b")),
				source("c.txt", paragraphs("c"))));
		this.counting.failOnNextUpsertNumber(2);
		List<DocumentSource> edited = List.of(source("a.txt", paragraphs("p")), source("b.txt", paragraphs("q")),
				source("c.txt", paragraphs("r")));

		assertThatThrownBy(() -> ingestor.ingest(edited)).isInstanceOfSatisfying(IngestionException.class,
				ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.WRITE));
		assertThat(texts()).containsExactlyInAnyOrder(paragraph("p"), paragraph("b"), paragraph("c"));

		ingestor.ingest(edited);

		assertThat(texts()).containsExactlyInAnyOrder(paragraph("p"), paragraph("q"), paragraph("r"));
	}

	@Test
	void aLargerFolderEndsUpExactlyAsItShould() {
		VectorStoreIngestor ingestor = replacing("handbook").build();
		ingestor.ingest(
				IntStream.range(0, 60).mapToObj(i -> source("file-" + i + ".txt", paragraphs("a", "b", "c"))).toList());
		assertThat(ids()).hasSize(180);

		// edit 20 (all three paragraphs change), shorten 10 to one paragraph, empty 5,
		// leave 25
		List<DocumentSource> second = new ArrayList<>();
		Map<String, List<String>> expected = new TreeMap<>();
		for (int i = 0; i < 60; i++) {
			String id = "file-" + i + ".txt";
			if (i < 20) {
				second.add(source(id, paragraphs("x", "y", "z")));
				expected.put(id, List.of(paragraph("x"), paragraph("y"), paragraph("z")));
			}
			else if (i < 30) {
				second.add(source(id, paragraphs("a")));
				expected.put(id, List.of(paragraph("a")));
			}
			else if (i < 35) {
				second.add(source(id, ""));
			}
			else {
				second.add(source(id, paragraphs("a", "b", "c")));
				expected.put(id, List.of(paragraph("a"), paragraph("b"), paragraph("c")));
			}
		}
		ingestor.ingest(second);

		Map<String, List<String>> actual = new TreeMap<>();
		rows().stream()
			.sorted(java.util.Comparator.comparing(Document::getText))
			.forEach(row -> actual.computeIfAbsent((String) row.getMetadata().get("source_id"), id -> new ArrayList<>())
				.add(row.getText()));
		assertThat(actual).isEqualTo(expected);
		assertThat(rows().stream().map(row -> row.getMetadata().get("ingestion_run_id")).collect(Collectors.toSet()))
			.hasSize(1);
	}

	// Subclasses build on these

	VectorStoreIngestor.Builder replacing(String scope) {
		return VectorStoreIngestor.builder()
			.scope(IngestionScope.of(scope))
			.parser(new TextDocumentParser())
			.splitter(ONE_PARAGRAPH_PER_CHUNK)
			.vectorStore(this.store)
			.embedder(Embedder.builder(new HashingEmbeddingModel(DIMENSIONS)).build())
			.cleanupMode(CleanupMode.REPLACE_SOURCE);
	}

	// The wrapper hides the class from the allow-list, so the capabilities are stated
	VectorStoreIngestor.Builder replacingThroughTheCountingStore(String scope) {
		return replacing(scope).vectorStore(this.counting).storeCapabilities(new StoreCapabilities(true, true));
	}

	VectorStore store() {
		return this.store;
	}

	// Every row the store holds, read back through its search
	List<Document> rows() {
		return this.store
			.similaritySearch(SearchRequest.builder().query("everything").topK(1000).similarityThreshold(0.0).build());
	}

	Set<String> ids() {
		return rows().stream().map(Document::getId).collect(Collectors.toSet());
	}

	List<String> texts() {
		return rows().stream().map(Document::getText).toList();
	}

	List<String> textsOfScope(String scope) {
		return rows().stream()
			.filter(row -> scope.equals(row.getMetadata().get("scope")))
			.map(Document::getText)
			.toList();
	}

	// A paragraph of six one-token words, the same for the same letter
	static String paragraph(String letter) {
		return (letter + " ").repeat(6).strip();
	}

	static String paragraphs(String... letters) {
		return java.util.Arrays.stream(letters)
			.map(AbstractReplaceSourceStoreTests::paragraph)
			.collect(Collectors.joining("\n\n"));
	}

	static DocumentSource source(String sourceId, String text) {
		return new DocumentSource(new ByteArrayResource(text.getBytes(StandardCharsets.UTF_8)), sourceId, null, null,
				Map.of());
	}

}
