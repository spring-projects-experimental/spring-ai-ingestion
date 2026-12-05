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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.Embedder;
import org.springframework.ai.ingestion.parsing.DocumentParser;
import org.springframework.ai.ingestion.parsing.ParsedDocument;
import org.springframework.ai.ingestion.parsing.TextDocumentParser;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.ai.ingestion.source.FileSystemSourceReader;
import org.springframework.ai.ingestion.split.DocumentSplitter;
import org.springframework.ai.ingestion.split.TokenSplitter;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.util.MimeType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests for {@link VectorStoreIngestor}.
 *
 * @author Soby Chacko
 */
class VectorStoreIngestorTests {

	private static final IngestionScope SCOPE = IngestionScope.of("handbook");

	private static final StoreCapabilities CAN_UPSERT = new StoreCapabilities(true, false);

	// Two six-token paragraphs do not fit one chunk of ten tokens, so each becomes a
	// chunk
	private static final DocumentSplitter ONE_PARAGRAPH_PER_CHUNK = TokenSplitter.builder()
		.chunkSize(10)
		.chunkOverlap(2)
		.build();

	private final RecordingStore store = new RecordingStore();

	private final RecordingEmbeddingModel model = new RecordingEmbeddingModel();

	@Test
	void theUpsertPathEmbedsThenUpsertsChunksWithStableIds() {
		VectorStoreIngestor ingestor = upsertIngestor().build();
		List<DocumentSource> sources = List.of(source("a.txt", "alpha text"), source("b.txt", "beta text"));

		IngestionResult first = ingestor.ingest(sources);
		Set<String> idsAfterFirstRun = Set.copyOf(this.store.rows.keySet());
		IngestionResult second = ingestor.ingest(sources);

		assertThat(first.sourcesSeen()).isEqualTo(2);
		assertThat(first.sourcesWritten()).isEqualTo(2);
		assertThat(first.chunksWritten()).isEqualTo(2);
		assertThat(first.failed()).isZero();
		assertThat(second.runId()).isNotEqualTo(first.runId());
		// same text, same ids: nothing is duplicated
		assertThat(this.store.rows.keySet()).isEqualTo(idsAfterFirstRun).hasSize(2);
		assertThat(this.store.calls).containsOnly("upsert");
		this.store.rows.forEach((id, chunk) -> assertThat(this.store.vectors.get(id))
			.isEqualTo(RecordingEmbeddingModel.vectorOf(chunk.getText())));
		// the second run overwrote the rows, so they now carry its run id
		assertThat(this.store.rows.values())
			.allSatisfy(chunk -> assertThat(chunk.getMetadata()).containsEntry("ingestion_run_id", second.runId()));
	}

	@Test
	void tokenUsageIsSummedOverTheRun() {
		this.model.usagePerInput = 7;

		IngestionResult result = upsertIngestor().build()
			.ingest(List.of(source("a.txt", "alpha"), source("b.txt", "beta"), source("c.txt", "gamma")));

		assertThat(result.tokenUsage().getTotalTokens()).isEqualTo(21);
	}

	@Test
	void anEditedSourceOverwritesItsUnchangedChunksAndNoneLeavesTheOldOnesBehind() {
		VectorStoreIngestor ingestor = upsertIngestor().splitter(ONE_PARAGRAPH_PER_CHUNK).build();
		String keep = "k k k k k k";

		ingestor.ingest(List.of(source("a.txt", keep + "\n\nold old old old old old")));
		Set<String> afterFirst = Set.copyOf(this.store.rows.keySet());
		ingestor.ingest(List.of(source("a.txt", keep + "\n\nnew new new new new new")));

		assertThat(afterFirst).hasSize(2);
		// the unchanged chunk was overwritten, the new one added, the old one stays: NONE
		// cleans nothing
		assertThat(this.store.rows).hasSize(3);
		assertThat(this.store.rows.values()).extracting(Document::getText)
			.contains(keep, "old old old old old old", "new new new new new new");
	}

	@Test
	void identicalChunksOfOneSourceGetTwoRows() {
		VectorStoreIngestor ingestor = upsertIngestor().splitter(ONE_PARAGRAPH_PER_CHUNK).build();

		ingestor.ingest(List.of(source("a.txt", "r r r r r r\n\nr r r r r r")));

		assertThat(this.store.rows).hasSize(2);
	}

	@Test
	void twoScopesWritingTheSameSourceDoNotOverwriteEachOther() {
		upsertIngestor().build().ingest(List.of(source("a.txt", "alpha")));
		upsertIngestor().scope(IngestionScope.of("other")).build().ingest(List.of(source("a.txt", "alpha")));

		assertThat(this.store.rows).hasSize(2);
	}

	@Test
	void chunksCarryTheirLineageAndTheCallersMetadata() {
		DocumentSource source = new DocumentSource(new ByteArrayResource("alpha".getBytes(StandardCharsets.UTF_8)),
				"docs/a.txt", null, MimeType.valueOf("text/plain"), Map.of("team", "docs"));

		IngestionResult result = upsertIngestor().build().ingest(List.of(source));

		Document chunk = this.store.rows.values().iterator().next();
		assertThat(chunk.getMetadata()).containsEntry("scope", "handbook")
			.containsEntry("source_id", "docs/a.txt")
			.containsEntry("chunk_index", 0)
			.containsEntry("total_chunks", 1)
			.containsEntry("ingestion_run_id", result.runId())
			.containsEntry("team", "docs")
			.containsEntry("content_type", "text/plain")
			.containsKey("parent_document_id");
	}

	// A parser of your own may build its ParsedDocument without the caller's metadata
	@Test
	void callerMetadataReachesTheChunksEvenIfTheParserLeavesItOutAndWinsOverTheParsers() {
		DocumentSource source = new DocumentSource(new ByteArrayResource("alpha".getBytes(StandardCharsets.UTF_8)),
				"a.txt", null, null, Map.of("team", "docs", "author", "caller"));
		DocumentParser ownMetadataOnly = new FailingParser(Set.of()) {

			@Override
			public ParsedDocument parse(DocumentSource source) {
				ParsedDocument parsed = super.parse(source);
				return new ParsedDocument(parsed.sourceId(), parsed.contentHash(), parsed.blocks(),
						Map.of("author", "parser", "pages", 3));
			}

		};

		upsertIngestor().parser(ownMetadataOnly).build().ingest(List.of(source));

		assertThat(this.store.rows.values().iterator().next().getMetadata()).containsEntry("team", "docs")
			.containsEntry("author", "caller")
			.containsEntry("pages", 3);
	}

	@Test
	void sourcesAreHandledInTheOrderGiven() {
		List<String> parsed = new ArrayList<>();
		DocumentParser recording = new FailingParser(Set.of()) {

			@Override
			public ParsedDocument parse(DocumentSource source) {
				parsed.add(source.sourceId());
				return super.parse(source);
			}

		};

		upsertIngestor().parser(recording)
			.build()
			.ingest(List.of(source("z.txt", "z"), source("a.txt", "a"), source("m.txt", "m")));

		assertThat(parsed).containsExactly("z.txt", "a.txt", "m.txt");
	}

	@Test
	void aSourceWithNoChunksWritesNothingButIsSeen() {
		IngestionResult result = upsertIngestor().build().ingest(List.of(source("empty.txt", "   \n\n  ")));

		assertThat(result.sourcesSeen()).isEqualTo(1);
		assertThat(result.sourcesWritten()).isZero();
		assertThat(result.chunksWritten()).isZero();
		assertThat(this.store.calls).isEmpty();
		assertThat(this.model.calls).isEmpty();
	}

	@Test
	void aParseFailureStopsTheRunByDefaultAndNamesTheRunSourceAndStage() {
		VectorStoreIngestor ingestor = upsertIngestor().parser(new FailingParser(Set.of("bad.txt"))).build();

		assertThatThrownBy(() -> ingestor
			.ingest(List.of(source("ok.txt", "fine"), source("bad.txt", "x"), source("later.txt", "never reached"))))
			.isInstanceOfSatisfying(IngestionException.class, ex -> {
				assertThat(ex.getSourceId()).isEqualTo("bad.txt");
				assertThat(ex.getStage()).isEqualTo(IngestionStage.PARSE);
				assertThat(ex.getRunId()).isNotBlank();
				assertThat(ex.getCause()).hasMessage("cannot parse bad.txt");
			});

		// what was written before the failure stays, and nothing after it was touched
		assertThat(this.store.rows.values()).extracting(Document::getText).containsExactly("fine");
	}

	@Test
	void aSkipPolicyLetsTheRunGoOnAndRecordsTheFailure() {
		VectorStoreIngestor ingestor = upsertIngestor().parser(new FailingParser(Set.of("bad.txt")))
			.skipPolicy(SkipPolicy.always())
			.build();

		IngestionResult result = ingestor
			.ingest(List.of(source("ok.txt", "fine"), source("bad.txt", "x"), source("later.txt", "also fine")));

		assertThat(result.sourcesSeen()).isEqualTo(3);
		assertThat(result.sourcesWritten()).isEqualTo(2);
		assertThat(result.failed()).isEqualTo(1);
		assertThat(result.failures().get(0).sourceId()).isEqualTo("bad.txt");
		assertThat(result.failures().get(0).stage()).isEqualTo(IngestionStage.PARSE);
	}

	@Test
	void aLimitedSkipPolicyStopsAfterThatManyFailures() {
		VectorStoreIngestor ingestor = upsertIngestor().parser(new FailingParser(Set.of("bad1.txt", "bad2.txt")))
			.skipPolicy(SkipPolicy.limit(1))
			.build();

		assertThatThrownBy(
				() -> ingestor.ingest(List.of(source("bad1.txt", "x"), source("bad2.txt", "y"), source("ok.txt", "z"))))
			.isInstanceOfSatisfying(IngestionException.class, ex -> assertThat(ex.getSourceId()).isEqualTo("bad2.txt"));
	}

	@Test
	void aSplitFailureIsAStageOfItsOwnAndCanBeSkipped() {
		DocumentSplitter failing = document -> {
			if (document.sourceId().equals("bad.txt")) {
				throw new IllegalStateException("cannot split");
			}
			return List.of(new Document(document.text()));
		};
		VectorStoreIngestor ingestor = upsertIngestor().splitter(failing).skipPolicy(SkipPolicy.always()).build();

		IngestionResult result = ingestor.ingest(List.of(source("ok.txt", "fine"), source("bad.txt", "x")));

		assertThat(result.failures()).singleElement()
			.satisfies(failure -> assertThat(failure.stage()).isEqualTo(IngestionStage.SPLIT));
		assertThat(result.sourcesWritten()).isEqualTo(1);
	}

	@Test
	void aChunkTheModelCannotTakeIsAProblemOfThatSourceAndCanBeSkipped() {
		Embedder small = Embedder.builder(this.model).maxTokensPerBatch(20).build();
		VectorStoreIngestor ingestor = upsertIngestor().embedder(small).skipPolicy(SkipPolicy.always()).build();

		IngestionResult result = ingestor.ingest(List.of(source("ok.txt", "short"),
				source("huge.txt", "word ".repeat(200)), source("also-ok.txt", "short too")));

		assertThat(result.failures()).singleElement().satisfies(failure -> {
			assertThat(failure.sourceId()).isEqualTo("huge.txt");
			assertThat(failure.stage()).isEqualTo(IngestionStage.EMBED);
		});
		assertThat(result.sourcesWritten()).isEqualTo(2);
	}

	@Test
	void aFailingEmbeddingModelStopsTheRunWhateverTheSkipPolicySays() {
		this.model.failInCall = 1;
		this.model.failureToThrow = new IllegalStateException("model is down");
		VectorStoreIngestor ingestor = upsertIngestor().skipPolicy(SkipPolicy.always()).build();

		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", "alpha"), source("b.txt", "beta"))))
			.isInstanceOfSatisfying(IngestionException.class, ex -> {
				assertThat(ex.getStage()).isEqualTo(IngestionStage.EMBED);
				assertThat(ex.getSourceId()).isEqualTo("a.txt");
				assertThat(ex).hasRootCauseMessage("model is down");
			});
		assertThat(this.store.rows).isEmpty();
	}

	@Test
	void aWrongNumberOfVectorsStopsTheRun() {
		this.model.dropResultsInCall = 1;
		VectorStoreIngestor ingestor = upsertIngestor().skipPolicy(SkipPolicy.always()).build();

		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", "alpha")))).isInstanceOfSatisfying(
				IngestionException.class, ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.EMBED));
	}

	@Test
	void aFailingStoreStopsTheRunWhateverTheSkipPolicySaysAndEarlierSourcesStayWritten() {
		this.store.failOnUpsertCall = 2;
		VectorStoreIngestor ingestor = upsertIngestor().skipPolicy(SkipPolicy.always()).build();

		assertThatThrownBy(() -> ingestor
			.ingest(List.of(source("a.txt", "alpha"), source("b.txt", "beta"), source("c.txt", "gamma"))))
			.isInstanceOfSatisfying(IngestionException.class, ex -> {
				assertThat(ex.getStage()).isEqualTo(IngestionStage.WRITE);
				assertThat(ex.getSourceId()).isEqualTo("b.txt");
			});
		assertThat(this.store.rows.values()).extracting(Document::getText).containsExactly("alpha");
	}

	@Test
	void suppliedVectorsReachTheEmbedder() {
		float[] mine = { 9, 9, 9 };
		Embedder embedder = Embedder.builder(this.model).suppliedVectors(chunk -> mine).build();

		upsertIngestor().embedder(embedder).build().ingest(List.of(source("a.txt", "alpha")));

		assertThat(this.model.calls).isEmpty();
		assertThat(this.store.vectors.values()).containsExactly(mine);
	}

	@Test
	void ingestWithoutAReaderAsksForOne() {
		assertThatIllegalStateException().isThrownBy(() -> upsertIngestor().build().ingest())
			.withMessageContaining("No reader");
	}

	@Test
	void aFolderIsIngestedTwiceWithTheSameIdsAndNoDuplicates(@TempDir Path folder) throws Exception {
		Files.writeString(folder.resolve("a.txt"), "alpha text");
		Files.createDirectories(folder.resolve("sub"));
		Files.writeString(folder.resolve("sub/b.txt"), "beta text");
		VectorStoreIngestor ingestor = upsertIngestor().reader(FileSystemSourceReader.builder(folder).build()).build();

		IngestionResult first = ingestor.ingest();
		Set<String> ids = Set.copyOf(this.store.rows.keySet());
		IngestionResult second = ingestor.ingest();

		assertThat(first.sourcesWritten()).isEqualTo(2);
		assertThat(second.sourcesWritten()).isEqualTo(2);
		assertThat(this.store.rows.keySet()).isEqualTo(ids).hasSize(2);
		assertThat(this.store.rows.values()).extracting(chunk -> chunk.getMetadata().get("source_id"))
			.containsExactlyInAnyOrder("a.txt", "sub/b.txt");
	}

	@Test
	void buildRejectsMissingSettings() {
		assertThatIllegalArgumentException().isThrownBy(
				() -> VectorStoreIngestor.builder().parser(new TextDocumentParser()).vectorStore(this.store).build())
			.withMessageContaining("scope");
		assertThatIllegalArgumentException()
			.isThrownBy(() -> VectorStoreIngestor.builder().scope(SCOPE).vectorStore(this.store).build())
			.withMessageContaining("parser");
		assertThatIllegalArgumentException()
			.isThrownBy(() -> VectorStoreIngestor.builder().scope(SCOPE).parser(new TextDocumentParser()).build())
			.withMessageContaining("vectorStore");
	}

	@Test
	void buildRequiresAnEmbedder() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> VectorStoreIngestor.builder()
				.scope(SCOPE)
				.parser(new TextDocumentParser())
				.vectorStore(this.store)
				.storeCapabilities(CAN_UPSERT)
				.build())
			.withMessageContaining("embedder");
	}

	@Test
	void aStoreThatIsNotKnownToUpsertIsRefused() {
		// no capabilities stated, and the class is not in the list
		assertThatIllegalArgumentException()
			.isThrownBy(() -> VectorStoreIngestor.builder()
				.scope(SCOPE)
				.parser(new TextDocumentParser())
				.vectorStore(this.store)
				.embedder(Embedder.builder(this.model).build())
				.build())
			.withMessageContaining("RecordingStore is not known to support upsert")
			.withMessageContaining("storeCapabilities(...)");
	}

	private VectorStoreIngestor.Builder upsertIngestor() {
		return VectorStoreIngestor.builder()
			.scope(SCOPE)
			.parser(new TextDocumentParser())
			.vectorStore(this.store)
			.storeCapabilities(CAN_UPSERT)
			.embedder(Embedder.builder(this.model).build());
	}

	private static DocumentSource source(String sourceId, String text) {
		return new DocumentSource(new ByteArrayResource(text.getBytes(StandardCharsets.UTF_8)), sourceId, null, null,
				Map.of());
	}

	@Test
	void aModelThatThrowsIllegalArgumentExceptionStopsTheRunEvenWithSkipAlways() {
		this.model.failInCall = 1;
		this.model.failureToThrow = new IllegalArgumentException("model rejects this request");
		VectorStoreIngestor ingestor = upsertIngestor().skipPolicy(SkipPolicy.always()).build();

		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", "alpha"), source("b.txt", "beta"))))
			.isInstanceOfSatisfying(IngestionException.class, ex -> {
				assertThat(ex.getStage()).isEqualTo(IngestionStage.EMBED);
				assertThat(ex.getSourceId()).isEqualTo("a.txt");
			});
		assertThat(this.store.rows).isEmpty();
	}

	@Test
	void aSuppliedVectorsLookupThatFailsStopsTheRunEvenWithSkipAlways() {
		Embedder embedder = Embedder.builder(this.model).suppliedVectors(chunk -> {
			throw new IllegalArgumentException("cache is broken");
		}).build();
		VectorStoreIngestor ingestor = upsertIngestor().embedder(embedder).skipPolicy(SkipPolicy.always()).build();

		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", "alpha")))).isInstanceOfSatisfying(
				IngestionException.class, ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.EMBED));
	}

	@Test
	void anUnusableSuppliedVectorStopsTheRunEvenWithSkipAlways() {
		Embedder embedder = Embedder.builder(this.model).suppliedVectors(chunk -> new float[] { Float.NaN }).build();
		VectorStoreIngestor ingestor = upsertIngestor().embedder(embedder).skipPolicy(SkipPolicy.always()).build();

		assertThatThrownBy(() -> ingestor.ingest(List.of(source("a.txt", "alpha"), source("b.txt", "beta"))))
			.isInstanceOfSatisfying(IngestionException.class, ex -> {
				assertThat(ex.getStage()).isEqualTo(IngestionStage.EMBED);
				assertThat(ex.getSourceId()).isEqualTo("a.txt");
			});
		assertThat(this.store.rows).isEmpty();
	}

	@Test
	void aSkipPolicyThatThrowsStillGivesTheRunTheSourceAndTheOriginalFailure() {
		IllegalStateException policyFailure = new IllegalStateException("policy is broken");
		SkipPolicy broken = (failure, failuresSoFar) -> {
			throw policyFailure;
		};
		VectorStoreIngestor ingestor = upsertIngestor().parser(new FailingParser(Set.of("bad.txt")))
			.skipPolicy(broken)
			.build();

		assertThatThrownBy(() -> ingestor.ingest(List.of(source("ok.txt", "fine"), source("bad.txt", "x"))))
			.isInstanceOfSatisfying(IngestionException.class, ex -> {
				assertThat(ex.getSourceId()).isEqualTo("bad.txt");
				assertThat(ex.getStage()).isEqualTo(IngestionStage.PARSE);
				assertThat(ex.getRunId()).isNotBlank();
				assertThat(ex).hasCause(policyFailure);
				assertThat(ex.getSuppressed()).singleElement()
					.satisfies(original -> assertThat(original).hasMessage("cannot parse bad.txt"));
			});
	}

}
