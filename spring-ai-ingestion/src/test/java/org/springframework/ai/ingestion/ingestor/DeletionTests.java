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
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.Fingerprintable;
import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.Embedder;
import org.springframework.ai.ingestion.embed.VectorSpace;
import org.springframework.ai.ingestion.parsing.DocumentParser;
import org.springframework.ai.ingestion.parsing.ParsedDocument;
import org.springframework.ai.ingestion.parsing.TextDocumentParser;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.ai.ingestion.split.TokenSplitter;
import org.springframework.ai.ingestion.state.IngestionRecord;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.util.MimeType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Explicit deletion, including interrupted writes and same-version recreation.
 * {@link FullDeletionTests} runs the same cases under {@link CleanupMode#FULL}.
 *
 * @author Soby Chacko
 */
class DeletionTests {

	private static final IngestionScope SCOPE = IngestionScope.of("handbook");

	private static final VectorSpace SPACE = VectorSpace.of("stub-model", 3);

	private final RecordingStore rows = new RecordingStore();

	private final CountingVectorStore store = new CountingVectorStore(this.rows);

	private final CountingStateRepository state = new CountingStateRepository();

	private final RecordingEmbeddingModel model = new RecordingEmbeddingModel();

	@Test
	void deletesKnownRecordsOnceIncludingEmptyOnesAndLeavesOtherSourcesAndScopesAlone() {
		VectorStoreIngestor ingestor = incremental().build();
		IngestionResult first = ingestor
			.ingest(List.of(source("a", "alpha"), source("empty", ""), source("b", "beta")));
		IngestionScope other = IngestionScope.of("other");
		incremental().scope(other).build().ingest(List.of(source("a", "other")));
		List<String> retained = this.rows.rows.keySet()
			.stream()
			.filter(id -> !record("a").chunkIds().contains(id))
			.toList();
		this.state.calls.clear();
		this.store.calls().clear();
		this.model.calls.clear();

		IngestionResult result = ingestor.delete(List.of("a", "missing", "a", "empty"));

		assertThat(first.sourcesDeleted()).isZero();
		assertThat(result.sourcesSeen()).isEqualTo(3);
		assertThat(result.sourcesDeleted()).isEqualTo(2);
		assertThat(result.sourcesAbsent()).isZero();
		assertThat(result.deletionByAbsence()).isEqualTo(DeletionByAbsence.NOT_REQUESTED);
		assertThat(result.sourcesWritten() + result.sourcesAdded() + result.sourcesUpdated() + result.sourcesUnchanged()
				+ result.chunksWritten())
			.isZero();
		assertThat(result.failures()).isEmpty();
		assertThat(result.tokenUsage().getTotalTokens()).isZero();
		assertThat(this.model.calls).isEmpty();
		assertThat(this.store.calls()).containsExactly("delete-ids");
		assertThat(this.state.calls).containsExactly("find", "save-unfinished", "delete", "find", "find",
				"save-unfinished", "delete");
		assertThat(this.rows.rows.keySet()).containsExactlyInAnyOrderElementsOf(retained);
		assertThat(this.state.find(SCOPE, "a")).isEmpty();
		assertThat(this.state.find(SCOPE, "empty")).isEmpty();
		assertThat(this.state.find(other, "a")).isPresent();
		assertThat(ingestor.delete(List.of("a", "empty")).sourcesDeleted()).isZero();
	}

	@Test
	void neitherReadsNorWritesVectorSpaceEvenWhenConfiguredSpaceDiffers() {
		incremental().build().ingest(List.of(source("a", "alpha")));
		this.state.failVectorSpaces = true;
		this.state.calls.clear();

		assertThat(incremental().vectorSpace(VectorSpace.of("new-model", 99))
			.build()
			.delete(List.of("a"))
			.sourcesDeleted()).isEqualTo(1);

		assertThat(this.state.calls).containsExactly("find", "save-unfinished", "delete");
		this.state.failVectorSpaces = false;
		assertThat(this.state.findVectorSpace(SCOPE)).contains(SPACE);
	}

	@Test
	void emptyAndUnknownRequestsDoNotCreateVectorSpaceState() {
		VectorStoreIngestor ingestor = incremental().build();
		assertThat(ingestor.delete(List.of()).sourcesSeen()).isZero();
		assertThat(this.state.calls).isEmpty();
		assertThat(ingestor.delete(List.of("missing", "missing")).sourcesSeen()).isEqualTo(1);
		assertThat(this.state.calls).containsExactly("find");
		assertThat(this.state.findVectorSpace(SCOPE)).isEmpty();
		assertThat(this.store.calls()).isEmpty();
	}

	@Test
	void validatesAllIdsBeforeDeletingAnything() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a", "alpha")));
		this.state.calls.clear();
		this.store.calls().clear();
		assertThatIllegalArgumentException().isThrownBy(() -> ingestor.delete(null));
		for (String invalid : Arrays.asList(null, "", "  ", "bad\uD800")) {
			assertThatIllegalArgumentException().isThrownBy(() -> ingestor.delete(Arrays.asList("a", invalid)));
		}
		assertThat(this.state.calls).isEmpty();
		assertThat(this.store.calls()).isEmpty();
	}

	@Test
	void unsupportedModesAndCustomIngestorsRefuseDeletion() {
		for (CleanupMode mode : List.of(CleanupMode.NONE, CleanupMode.REPLACE_SOURCE)) {
			assertThatThrownBy(() -> base().cleanupMode(mode).build().delete(List.of("a")))
				.isInstanceOf(UnsupportedOperationException.class)
				.hasMessageContaining("INCREMENTAL");
		}
		DocumentIngestor custom = new DocumentIngestor() {
			@Override
			public IngestionResult ingest() {
				throw new AssertionError();
			}

			@Override
			public IngestionResult ingest(Iterable<DocumentSource> sources) {
				throw new AssertionError();
			}
		};
		assertThatThrownBy(() -> custom.delete(List.of("a"))).isInstanceOf(UnsupportedOperationException.class);
		assertThat(this.store.calls()).isEmpty();
		assertThat(this.state.calls).isEmpty();
	}

	@Test
	void failedLookupLeavesEverythingIntact() {
		assertRetryAfterFailure(() -> this.state.failFinds = true, IngestionStage.STATE, true, true);
	}

	@Test
	void failedWriteAheadSaveLeavesEverythingIntact() {
		assertRetryAfterFailure(() -> this.state.failOnNextSaveNumber(1), IngestionStage.STATE, true, true);
	}

	@Test
	void failedVectorDeleteLeavesAnUnfinishedRecord() {
		assertRetryAfterFailure(() -> this.store.failOnNextIdDeleteNumber(1), IngestionStage.CLEANUP, false, true);
	}

	@Test
	void failedRecordRemovalLeavesAnUnfinishedRecordAfterDeletingVectors() {
		assertRetryAfterFailure(() -> this.state.failDeletes = true, IngestionStage.STATE, false, false);
	}

	@Test
	void aPartialDeleteRetainsBothIdListsAndRetryDeletesTheirUnion() {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a", "alpha alpha alpha alpha alpha alpha\n\nbeta beta beta beta beta beta")));
		IngestionRecord previous = record("a");
		List<String> pending = List.of(previous.chunkIds().get(1), "pending");
		this.state.save(new IngestionRecord(SCOPE, "a", previous.version(), previous.contentHash(),
				previous.metadataHash(), previous.pipelineFingerprint(), previous.chunkIds(), pending, false,
				previous.runId(), previous.updatedAt()));
		this.rows.add(List.of(new Document("pending", "pending", Map.of())));
		this.rows.deleteThisManyThenFail = 1;

		assertThatThrownBy(() -> ingestor.delete(List.of("a"))).isInstanceOf(IngestionException.class);

		assertThat(this.rows.rows).hasSize(2);
		assertThat(record("a").chunkIds()).isEqualTo(previous.chunkIds());
		assertThat(record("a").pendingChunkIds()).isEqualTo(pending);
		assertThat(record("a").finished()).isFalse();
		this.rows.deleteThisManyThenFail = -1;
		assertThat(ingestor.delete(List.of("a")).sourcesDeleted()).isEqualTo(1);
		assertThat(this.rows.idDeletes).allSatisfy(ids -> assertThat(ids).containsExactly(previous.chunkIds().get(0),
				previous.chunkIds().get(1), "pending"));
		assertThat(this.rows.rows).isEmpty();
		assertThat(this.state.find(SCOPE, "a")).isEmpty();
	}

	@Test
	void sameVersionRecreationAfterAnInterruptedDeleteIsWrittenAgain() {
		VectorStoreIngestor ingestor = incremental().build();
		DocumentSource source = source("a", "alpha");
		ingestor.ingest(List.of(source));
		this.state.failDeletes = true;
		assertThatThrownBy(() -> ingestor.delete(List.of("a"))).isInstanceOf(IngestionException.class);
		assertThat(this.rows.rows).isEmpty();
		this.state.failDeletes = false;

		IngestionResult result = ingestor.ingest(List.of(source));

		assertThat(result.sourcesUnchanged()).isZero();
		assertThat(result.sourcesUpdated()).isEqualTo(1);
		assertThat(this.rows.rows.keySet()).containsExactlyElementsOf(record("a").chunkIds());
		assertThat(record("a").finished()).isTrue();
	}

	@Test
	void aFailureStopsLaterDeletesAndKeepsEarlierOnesAppliedDespiteSkipPolicy() {
		VectorStoreIngestor ingestor = incremental().skipPolicy(SkipPolicy.limit(10)).build();
		ingestor.ingest(List.of(source("a", "alpha"), source("b", "beta"), source("c", "gamma")));
		this.store.failOnNextIdDeleteNumber(2);

		assertThatThrownBy(() -> ingestor.delete(List.of("a", "b", "c"))).isInstanceOf(IngestionException.class);

		assertThat(this.state.find(SCOPE, "a")).isEmpty();
		assertThat(record("b").finished()).isFalse();
		assertThat(record("c").finished()).isTrue();
		assertThat(this.rows.rows).hasSize(2);
	}

	private void assertRetryAfterFailure(Runnable fail, IngestionStage stage, boolean finished, boolean vectorsRemain) {
		VectorStoreIngestor ingestor = incremental().build();
		ingestor.ingest(List.of(source("a", "alpha")));
		IngestionRecord previous = record("a");
		fail.run();
		assertThatThrownBy(() -> ingestor.delete(List.of("a"))).isInstanceOfSatisfying(IngestionException.class, ex -> {
			assertThat(ex.getStage()).isEqualTo(stage);
			assertThat(ex.getSourceId()).isEqualTo("a");
			assertThat(ex.getRunId()).isNotBlank().isNotEqualTo(previous.runId());
			assertThat(ex.getCause()).isInstanceOf(IllegalStateException.class);
		});
		this.state.failFinds = false;
		this.state.failDeletes = false;
		assertThat(record("a").finished()).isEqualTo(finished);
		assertThat(record("a")).usingRecursiveComparison()
			.ignoringFields("finished", "runId", "updatedAt")
			.isEqualTo(previous);
		assertThat(this.rows.rows).hasSize(vectorsRemain ? 1 : 0);
		assertThat(ingestor.delete(List.of("a")).sourcesDeleted()).isEqualTo(1);
		assertThat(this.rows.rows).isEmpty();
		assertThat(this.state.find(SCOPE, "a")).isEmpty();
	}

	CleanupMode cleanupMode() {
		return CleanupMode.INCREMENTAL;
	}

	// A parser's copy of the source id must not decide chunk ids, or two sources could
	// share chunks and deleting one would erase the other
	@Test
	void aParserThatReportsAnotherSourceIdCannotMakeTwoSourcesShareChunks() {
		VectorStoreIngestor ingestor = incremental().parser(new SameIdParser()).build();
		ingestor.ingest(List.of(source("a", "alpha"), source("b", "alpha")));
		assertThat(record("a").chunkIds()).doesNotContainAnyElementsOf(record("b").chunkIds());
		assertThat(this.rows.rows).hasSize(2);

		ingestor.delete(List.of("a"));

		assertThat(this.rows.rows.keySet()).containsExactlyElementsOf(record("b").chunkIds());
	}

	private VectorStoreIngestor.Builder incremental() {
		return base().stateRepository(this.state).vectorSpace(SPACE).cleanupMode(cleanupMode());
	}

	private VectorStoreIngestor.Builder base() {
		return VectorStoreIngestor.builder()
			.scope(SCOPE)
			.parser(new TextDocumentParser())
			.splitter(TokenSplitter.builder().chunkSize(10).chunkOverlap(2).build())
			.vectorStore(this.store)
			.storeCapabilities(new StoreCapabilities(true, true))
			.embedder(Embedder.builder(this.model).build());
	}

	private IngestionRecord record(String sourceId) {
		return this.state.find(SCOPE, sourceId).orElseThrow();
	}

	private static DocumentSource source(String id, String text) {
		return new DocumentSource(new ByteArrayResource(text.getBytes(StandardCharsets.UTF_8)), id, "v1", null,
				Map.of());
	}

	private static final class SameIdParser implements DocumentParser, Fingerprintable {

		private final TextDocumentParser text = new TextDocumentParser();

		@Override
		public ParsedDocument parse(DocumentSource source) {
			ParsedDocument parsed = this.text.parse(source);
			return new ParsedDocument("same", parsed.contentHash(), parsed.blocks(), parsed.metadata());
		}

		@Override
		public List<MimeType> supportedMediaTypes() {
			return this.text.supportedMediaTypes();
		}

		@Override
		public String fingerprint() {
			return "SameIdParser/1{}";
		}

	}

}
