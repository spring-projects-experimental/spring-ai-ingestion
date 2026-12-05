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
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.Embedder;
import org.springframework.ai.ingestion.embed.VectorSpace;
import org.springframework.ai.ingestion.parsing.TextDocumentParser;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.ai.ingestion.source.FileSystemSourceReader;
import org.springframework.ai.ingestion.source.SourceListing;
import org.springframework.ai.ingestion.split.TokenSplitter;
import org.springframework.ai.ingestion.state.IngestionRecord;
import org.springframework.core.io.ByteArrayResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Deletion by absence, its completeness and share guards, and recovery after failures.
 *
 * @author Soby Chacko
 */
class FullCleanupTests {

	private static final IngestionScope SCOPE = IngestionScope.of("handbook");

	private static final VectorSpace SPACE = VectorSpace.of("stub-model", 3);

	private final RecordingStore rows = new RecordingStore();

	private final CountingVectorStore store = new CountingVectorStore(this.rows);

	private final CountingStateRepository state = new CountingStateRepository();

	private final RecordingEmbeddingModel model = new RecordingEmbeddingModel();

	@Test
	void deletesAbsentRecordsButKeepsVersionSkippedHashSkippedAndEmptySourcesAndOtherScopes() {
		VectorStoreIngestor ingestor = full().build();
		DocumentSource keep = source("keep", "alpha");
		DocumentSource hash = new DocumentSource(bytes("beta"), "hash", null, null, Map.of());
		DocumentSource empty = source("empty", "");
		ingestor.ingest(List.of(keep, hash, empty, source("gone", "gamma"), source("empty-gone", "")));
		IngestionScope other = IngestionScope.of("other");
		full().scope(other).build().ingest(List.of(source("gone", "other scope")));
		IngestionRecord otherRecord = this.state.find(other, "gone").orElseThrow();
		List<IngestionRecord> unchanged = List.of(record("keep"), record("hash"), record("empty"));
		this.state.calls.clear();
		this.state.savedRecords.clear();
		this.model.calls.clear();

		IngestionResult result = ingestor.ingest(complete(unopenable("keep"), hash, empty, source("new", "delta")));

		assertThat(result.sourcesSeen()).isEqualTo(4);
		assertThat(result.sourcesUnchanged()).isEqualTo(3);
		assertThat(result.sourcesAdded()).isEqualTo(1);
		assertThat(result.sourcesWritten()).isEqualTo(1);
		assertThat(result.sourcesUpdated()).isZero();
		assertThat(result.chunksWritten()).isEqualTo(1);
		assertRan(result, 2);
		assertThat(this.state.calls).filteredOn("find-vector-space"::equals).hasSize(1);
		assertThat(this.state.savedRecords).hasSize(4)
			.allSatisfy(saved -> assertThat(saved.runId()).isEqualTo(result.runId()));
		assertThat(List.of(record("keep"), record("hash"), record("empty"))).isEqualTo(unchanged);
		assertThat(this.state.findSourceIds(SCOPE)).containsExactlyInAnyOrder("keep", "hash", "empty", "new");
		assertThat(this.state.find(other, "gone")).contains(otherRecord);
		assertThat(this.rows.rows.values()).extracting(Document::getText)
			.containsExactlyInAnyOrder("alpha", "beta", "delta", "other scope");
		assertThat(this.model.calls).hasSize(1);
	}

	@Test
	void skippedFailureIsPresentAndDoesNotBlockDeletionOfOtherAbsentSources() {
		VectorStoreIngestor ingestor = full().skipPolicy(SkipPolicy.always()).build();
		DocumentSource keep = source("keep", "alpha");
		ingestor.ingest(List.of(keep, source("bad", "old"), source("gone", "gamma")));
		IngestionRecord before = record("bad");
		DocumentSource bad = new DocumentSource(new ByteArrayResource(new byte[] { (byte) 0xC3, 0x28 }), "bad", "v2",
				null, Map.of());

		IngestionResult result = ingestor.ingest(complete(keep, bad));

		assertThat(result.failed()).isEqualTo(1);
		assertThat(result.sourcesSeen()).isEqualTo(2);
		assertRan(result, 1);
		assertThat(record("bad")).isEqualTo(before);
		assertThat(this.rows.rows.values()).extracting(Document::getText).containsExactlyInAnyOrder("alpha", "old");
	}

	@Test
	void incompleteListingsAndPlainIterablesNeverEstablishCompleteness() {
		VectorStoreIngestor ingestor = full().maxDeletionShare(1.0).build();
		DocumentSource keep = source("keep", "alpha");
		ingestor.ingest(List.of(keep, source("gone", "gamma")));
		for (Iterable<DocumentSource> input : List.of(SourceListing.of(List.of(keep), false), List.of(keep),
				List.<DocumentSource>of())) {
			this.state.calls.clear();
			this.store.calls().clear();
			IngestionResult result = ingestor.ingest(input);
			assertThat(result.deletionByAbsence()).isEqualTo(DeletionByAbsence.INCOMPLETE_LISTING);
			assertThat(result.sourcesAbsent()).isZero();
			assertThat(result.sourcesDeleted()).isZero();
			assertThat(this.state.calls).doesNotContain("find-source-ids");
			assertThat(this.store.calls()).isEmpty();
		}
		assertThat(this.state.findSourceIds(SCOPE)).containsExactlyInAnyOrder("keep", "gone");
	}

	@Test
	void anUnchangedCompleteRunReportsThatCleanupRanWithoutDeletingAnything() {
		VectorStoreIngestor ingestor = full().build();
		DocumentSource keep = source("keep", "alpha");
		ingestor.ingest(complete(keep));
		this.store.calls().clear();
		assertRan(ingestor.ingest(complete(keep)), 0);
		assertThat(this.store.calls()).isEmpty();
	}

	@Test
	void defaultGuardStopsSevenOfTwelveDeletionsAndRaisingItAllowsThem() {
		List<DocumentSource> sources = java.util.stream.IntStream.range(0, 12)
			.mapToObj(i -> source("file-" + i, "content " + i))
			.toList();
		VectorStoreIngestor ingestor = full().build();
		ingestor.ingest(sources);
		this.store.calls().clear();
		IngestionResult stopped = ingestor.ingest(SourceListing.of(sources.subList(0, 5), true));
		assertGuarded(stopped, 7);
		assertThat(stopped.sourcesUnchanged()).isEqualTo(5);
		assertThat(this.state.findSourceIds(SCOPE)).hasSize(12);
		assertThat(this.store.calls()).isEmpty();
		assertRan(full().maxDeletionShare(0.6).build().ingest(SourceListing.of(sources.subList(0, 5), true)), 7);
		assertThat(this.state.findSourceIds(SCOPE)).hasSize(5);
	}

	@Test
	void exactlyHalfIsAllowedAndTheDenominatorIncludesSourcesJustAdded() {
		VectorStoreIngestor ingestor = full().build();
		ingestor.ingest(List.of(source("gone", "alpha")));
		IngestionResult result = ingestor.ingest(complete(source("new", "beta")));
		assertRan(result, 1);
		assertThat(result.sourcesAdded()).isEqualTo(1);
		assertThat(this.state.findSourceIds(SCOPE)).containsExactly("new");
	}

	@ParameterizedTest
	@CsvSource({ "90, 63, 0.7", "50, 29, 0.58", "100, 29, 0.29" })
	void decimalShareBoundariesAllowEqualityButRejectLargerShares(int known, int absent, double share) {
		List<DocumentSource> sources = java.util.stream.IntStream.range(0, known)
			.mapToObj(i -> source("file-" + i, "content " + i))
			.toList();
		full().build().ingest(sources);
		List<DocumentSource> present = sources.subList(absent, known);
		assertGuarded(full().maxDeletionShare(Math.nextDown(share)).build().ingest(SourceListing.of(present, true)),
				absent);
		VectorStoreIngestor ingestor = full().maxDeletionShare(share).build();
		assertGuarded(ingestor.ingest(SourceListing.of(sources.subList(absent + 1, known), true)), absent + 1);
		assertThat(this.state.findSourceIds(SCOPE)).hasSize(known);
		assertRan(ingestor.ingest(SourceListing.of(present, true)), absent);
		assertThat(this.state.findSourceIds(SCOPE)).hasSize(known - absent);
	}

	@Test
	void guardKeepsTheSuccessfulWritesOfTheRun() {
		VectorStoreIngestor ingestor = full().build();
		ingestor.ingest(List.of(source("a", "alpha"), source("b", "beta"), source("c", "gamma")));
		IngestionResult result = ingestor.ingest(complete(source("new", "delta")));
		assertGuarded(result, 3);
		assertThat(result.sourcesAdded()).isEqualTo(1);
		assertThat(result.sourcesWritten()).isEqualTo(1);
		assertThat(record("new").runId()).isEqualTo(result.runId());
		assertThat(this.rows.rows.values()).extracting(Document::getText)
			.containsExactlyInAnyOrder("alpha", "beta", "gamma", "delta");
	}

	@Test
	void completeEmptyListingTripsByDefaultAndOptingOutRemovesEverythingButVectorSpace() {
		VectorStoreIngestor ingestor = full().build();
		ingestor.ingest(List.of(source("gone", "alpha"), source("empty", "")));
		this.store.calls().clear();
		assertGuarded(ingestor.ingest(complete()), 2);
		assertThat(this.store.calls()).isEmpty();
		assertRan(full().maxDeletionShare(1.0).build().ingest(complete()), 2);
		assertThat(this.state.findSourceIds(SCOPE)).isEmpty();
		assertThat(this.rows.rows).isEmpty();
		assertThat(this.state.findVectorSpace(SCOPE)).contains(SPACE);
	}

	@Test
	void zeroSharePreventsAbsenceDeletionButNotExplicitDeletion() {
		VectorStoreIngestor ingestor = full().maxDeletionShare(0.0).build();
		DocumentSource keep = source("keep", "alpha");
		assertRan(ingestor.ingest(complete(keep)), 0);
		assertGuarded(ingestor.ingest(complete()), 1);
		IngestionResult explicit = ingestor.delete(List.of("keep"));
		assertThat(explicit.sourcesDeleted()).isEqualTo(1);
		assertThat(explicit.sourcesAbsent()).isZero();
		assertThat(explicit.deletionByAbsence()).isEqualTo(DeletionByAbsence.NOT_REQUESTED);
		assertThat(this.rows.rows).isEmpty();
	}

	@Test
	void emptyCompleteFirstRunChecksButDoesNotRememberAnUnconfirmedVectorSpace() {
		assertRan(full().build().ingest(complete()), 0);
		assertThat(this.state.calls).containsExactly("find-vector-space", "find-source-ids");
		assertThat(this.state.findVectorSpace(SCOPE)).isEmpty();
	}

	@Test
	void emptyCompleteRunRefusesAnotherVectorSpaceBeforeCleanup() {
		full().build().ingest(List.of(source("gone", "alpha")));
		this.state.calls.clear();
		this.store.calls().clear();
		assertThatThrownBy(() -> full().maxDeletionShare(1.0)
			.vectorSpace(VectorSpace.of("other-model", 3))
			.build()
			.ingest(complete())).isInstanceOfSatisfying(IngestionException.class, ex -> {
				assertThat(ex.getStage()).isEqualTo(IngestionStage.STATE);
				assertThat(ex.getSourceId()).isEmpty();
			});
		assertThat(this.state.calls).containsExactly("find-vector-space");
		assertThat(this.store.calls()).isEmpty();
		assertThat(record("gone").finished()).isTrue();
	}

	@Test
	void guardSettingMustBeFiniteInRangeAndOnlyUsedUnderFull() {
		for (double invalid : new double[] { -0.01, 1.01, Double.NaN, Double.POSITIVE_INFINITY,
				Double.NEGATIVE_INFINITY }) {
			assertThatIllegalArgumentException().isThrownBy(() -> full().maxDeletionShare(invalid).build())
				.withMessageContaining("between 0.0 and 1.0");
		}
		for (CleanupMode mode : List.of(CleanupMode.NONE, CleanupMode.REPLACE_SOURCE, CleanupMode.INCREMENTAL)) {
			assertThatIllegalArgumentException()
				.isThrownBy(() -> full().cleanupMode(mode).maxDeletionShare(0.5).build())
				.withMessageContaining("only used by CleanupMode.FULL");
		}
	}

	@Test
	void failedEnumerationStopsAtStateAndKeepsThisRunsWrites() {
		VectorStoreIngestor ingestor = full().maxDeletionShare(1.0).build();
		ingestor.ingest(List.of(source("gone", "alpha")));
		this.state.failSourceIds = true;
		assertThatThrownBy(() -> ingestor.ingest(complete(source("new", "beta"))))
			.isInstanceOfSatisfying(IngestionException.class, ex -> {
				assertThat(ex.getStage()).isEqualTo(IngestionStage.STATE);
				assertThat(ex.getSourceId()).isEmpty();
				assertThat(ex.getRunId()).isEqualTo(record("new").runId());
			});
		assertThat(record("gone").finished()).isTrue();
		assertThat(this.rows.rows).hasSize(2);
		this.state.failSourceIds = false;
		assertRan(ingestor.ingest(complete(source("new", "beta"))), 1);
	}

	@Test
	void failedLookupCanBeRetried() {
		assertCleanupRetry(() -> this.state.failFinds = true, IngestionStage.STATE, true, true);
	}

	@Test
	void failedUnfinishedSaveCanBeRetriedWithoutDeletingVectorsFirst() {
		assertCleanupRetry(() -> this.state.failOnNextSaveNumber(1), IngestionStage.STATE, true, true);
	}

	@Test
	void failedVectorDeleteLeavesAnUnfinishedRecordForRetry() {
		assertCleanupRetry(() -> this.store.failOnNextIdDeleteNumber(1), IngestionStage.CLEANUP, false, true);
	}

	@Test
	void failedRecordRemovalLeavesAnUnfinishedRecordForRetry() {
		assertCleanupRetry(() -> this.state.failDeletes = true, IngestionStage.STATE, false, false);
	}

	@Test
	void partialVectorDeletionRetainsCommittedAndPendingIdsAndRetryDeletesTheirUnion() {
		VectorStoreIngestor ingestor = full().maxDeletionShare(1.0).build();
		ingestor
			.ingest(List.of(source("gone", "alpha alpha alpha alpha alpha alpha\n\nbeta beta beta beta beta beta")));
		IngestionRecord before = record("gone");
		List<String> pending = List.of(before.chunkIds().get(1), "pending");
		this.state.save(new IngestionRecord(SCOPE, "gone", before.version(), before.contentHash(),
				before.metadataHash(), before.pipelineFingerprint(), before.chunkIds(), pending, false, before.runId(),
				before.updatedAt()));
		this.rows.add(List.of(new Document("pending", "pending", Map.of())));
		this.rows.deleteThisManyThenFail = 1;
		assertThatThrownBy(() -> ingestor.ingest(complete())).isInstanceOfSatisfying(IngestionException.class,
				ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.CLEANUP));
		assertThat(record("gone").finished()).isFalse();
		assertThat(record("gone").chunkIds()).isEqualTo(before.chunkIds());
		assertThat(record("gone").pendingChunkIds()).isEqualTo(pending);
		assertThat(this.rows.rows).hasSize(2);
		this.rows.deleteThisManyThenFail = -1;
		assertRan(ingestor.ingest(complete()), 1);
		assertThat(this.rows.idDeletes).allSatisfy(
				ids -> assertThat(ids).containsExactly(before.chunkIds().get(0), before.chunkIds().get(1), "pending"));
		assertThat(this.rows.rows).isEmpty();
		assertThat(this.state.find(SCOPE, "gone")).isEmpty();
	}

	@Test
	void sameVersionSourceReturningAfterPartialCleanupIsRewrittenInFull() {
		VectorStoreIngestor ingestor = full().maxDeletionShare(1.0).build();
		DocumentSource source = source("back", "alpha alpha alpha alpha alpha alpha\n\nbeta beta beta beta beta beta");
		ingestor.ingest(List.of(source));
		List<String> ids = record("back").chunkIds();
		this.rows.deleteThisManyThenFail = 1;
		assertThatThrownBy(() -> ingestor.ingest(complete())).isInstanceOf(IngestionException.class);
		assertThat(this.rows.rows).hasSize(1);
		this.rows.deleteThisManyThenFail = -1;
		IngestionResult result = ingestor.ingest(complete(source));
		assertRan(result, 0);
		assertThat(result.sourcesUnchanged()).isZero();
		assertThat(result.sourcesUpdated()).isEqualTo(1);
		assertThat(this.rows.rows.keySet()).containsExactlyInAnyOrderElementsOf(ids);
		assertThat(record("back").finished()).isTrue();
	}

	@Test
	void cleanupStopsAtTheFirstFailureKeepsEarlierDeletesAndRetriesWithinTheDefaultGuard() {
		VectorStoreIngestor ingestor = full().skipPolicy((failure, count) -> {
			throw new AssertionError("cleanup must not consult the skip policy");
		}).build();
		DocumentSource keep = source("keep", "alpha");
		DocumentSource stay = source("stay", "beta");
		DocumentSource added = source("new", "delta");
		ingestor.ingest(List.of(keep, stay, source("a", "first"), source("b", "second"), source("c", "third")));
		this.store.failOnNextIdDeleteNumber(2);
		assertThatThrownBy(() -> ingestor.ingest(complete(keep, stay, added)))
			.isInstanceOfSatisfying(IngestionException.class, ex -> {
				assertThat(ex.getStage()).isEqualTo(IngestionStage.CLEANUP);
				assertThat(record(ex.getSourceId()).finished()).isFalse();
				assertThat(record(ex.getSourceId()).runId()).isEqualTo(ex.getRunId());
				assertThat(record("new").runId()).isEqualTo(ex.getRunId());
			});
		assertThat(this.state.findSourceIds(SCOPE)).hasSize(5);
		List<IngestionRecord> remaining = this.state.findSourceIds(SCOPE)
			.stream()
			.filter(id -> List.of("a", "b", "c").contains(id))
			.map(this::record)
			.toList();
		assertThat(remaining).hasSize(2);
		assertThat(remaining).filteredOn(IngestionRecord::finished).hasSize(1);
		assertThat(this.rows.rows).hasSize(5);
		IngestionResult retried = ingestor.ingest(complete(keep, stay, added));
		assertRan(retried, 2);
		assertThat(retried.sourcesUnchanged()).isEqualTo(3);
		assertThat(this.state.findSourceIds(SCOPE)).containsExactlyInAnyOrder("keep", "stay", "new");
	}

	@ParameterizedTest
	@EnumSource(value = ListingFailure.class, names = { "ITERATOR", "HAS_NEXT", "NEXT", "COMPLETENESS", "CLOSE" })
	void listingFailuresStopBeforeAbsenceCleanupForBothEntryPoints(ListingFailure failure) {
		full().build().ingest(List.of(source("gone", "alpha")));
		IngestionRecord before = record("gone");
		for (boolean readerBased : List.of(false, true)) {
			TestListing listing = new TestListing(List.of(source("new", "beta")), failure, true);
			VectorStoreIngestor ingestor = full().maxDeletionShare(1.0).reader(() -> listing).build();
			this.state.calls.clear();
			assertThatThrownBy(() -> {
				if (readerBased) {
					ingestor.ingest();
				}
				else {
					ingestor.ingest(listing);
				}
			}).isSameAs(listing.problem);
			assertThat(listing.closes).isEqualTo(1);
			assertThat(this.state.calls).doesNotContain("find-source-ids", "delete");
			assertThat(record("gone")).isEqualTo(before);
			assertThat(this.rows.rows.keySet()).containsAll(before.chunkIds());
			if (failure != ListingFailure.ITERATOR && failure != ListingFailure.NEXT) {
				assertThat(record("new").finished()).isTrue();
			}
		}
	}

	@Test
	void completenessIsReadAfterExhaustionAndListingsAreClosedOnce() {
		for (boolean readerBased : List.of(false, true)) {
			full().build().ingest(List.of(source("gone", "alpha")));
			TestListing listing = new TestListing(List.of(), ListingFailure.NONE, true);
			VectorStoreIngestor ingestor = full().maxDeletionShare(1.0).reader(() -> listing).build();
			assertRan(readerBased ? ingestor.ingest() : ingestor.ingest(listing), 1);
			assertThat(listing.closes).isEqualTo(1);
		}
	}

	@Test
	void aListingThatFinishesButIsNotCompleteDeletesNothing() {
		full().build().ingest(List.of(source("blocked/page.txt", "alpha")));
		TestListing listing = new TestListing(List.of(source("readable.txt", "beta")), ListingFailure.NONE, false);
		IngestionResult result = full().maxDeletionShare(1.0).reader(() -> listing).build().ingest();
		assertThat(result.deletionByAbsence()).isEqualTo(DeletionByAbsence.INCOMPLETE_LISTING);
		assertThat(result.sourcesDeleted()).isZero();
		assertThat(listing.closes).isEqualTo(1);
		assertThat(record("blocked/page.txt").finished()).isTrue();
		assertThat(result.sourcesAdded()).isEqualTo(1);
	}

	@Test
	void failingOrNullReadersAndNullInputsCannotStartCleanup() {
		full().build().ingest(List.of(source("gone", "alpha")));
		UncheckedIOException denied = new UncheckedIOException(new AccessDeniedException("root"));
		assertThatThrownBy(() -> full().reader(() -> {
			throw denied;
		}).build().ingest()).isSameAs(denied);
		assertThatIllegalArgumentException().isThrownBy(() -> full().reader(() -> null).build().ingest());
		assertThatIllegalArgumentException().isThrownBy(() -> full().build().ingest(null));
		assertThat(record("gone").finished()).isTrue();
		assertThat(this.rows.rows).hasSize(1);
	}

	@Test
	void anUnskippedSourceFailureClosesTheListingWithoutCleanup() {
		full().build().ingest(List.of(source("gone", "alpha")));
		DocumentSource bad = new DocumentSource(new ByteArrayResource(new byte[] { (byte) 0xC3, 0x28 }), "bad", "v1",
				null, Map.of());
		TestListing listing = new TestListing(List.of(bad), ListingFailure.NONE, true);
		assertThatThrownBy(() -> full().maxDeletionShare(1.0).build().ingest(listing)).isInstanceOfSatisfying(
				IngestionException.class, ex -> assertThat(ex.getStage()).isEqualTo(IngestionStage.PARSE));
		assertThat(listing.closes).isEqualTo(1);
		assertThat(record("gone").finished()).isTrue();
		assertThat(this.rows.rows).hasSize(1);
	}

	@Test
	void incrementalKeepsCallerOwnershipAndDoesNotRequestCompleteness() {
		TestListing listing = new TestListing(List.of(), ListingFailure.COMPLETENESS, true);
		IngestionResult result = full().cleanupMode(CleanupMode.INCREMENTAL).build().ingest(listing);
		assertThat(listing.closes).isZero();
		assertThat(result.deletionByAbsence()).isEqualTo(DeletionByAbsence.NOT_REQUESTED);
		listing.close();
	}

	@Test
	void filesystemDeletionMissingRootAndEmptyRootRespectTheBoundary(@TempDir Path root) throws Exception {
		Path a = Files.writeString(root.resolve("a.txt"), "alpha");
		Path b = Files.writeString(root.resolve("b.txt"), "beta");
		FileSystemSourceReader reader = FileSystemSourceReader.builder(root).build();
		VectorStoreIngestor ingestor = full().reader(reader).build();
		assertRan(ingestor.ingest(), 0);
		Files.delete(a);
		assertRan(ingestor.ingest(), 1);
		assertThatThrownBy(() -> full().reader(FileSystemSourceReader.builder(a).build()).build().ingest())
			.isInstanceOf(UncheckedIOException.class);
		assertThatThrownBy(() -> full().reader(FileSystemSourceReader.builder(b).build()).build().ingest())
			.isInstanceOf(UncheckedIOException.class);
		assertThat(this.state.findSourceIds(SCOPE)).containsExactly("b.txt");
		Files.delete(b);
		assertGuarded(ingestor.ingest(), 1);
		assertRan(full().reader(reader).maxDeletionShare(1.0).build().ingest(), 1);
	}

	private void assertCleanupRetry(Runnable fail, IngestionStage stage, boolean finished, boolean vectorsRemain) {
		VectorStoreIngestor ingestor = full().maxDeletionShare(1.0).skipPolicy((failure, count) -> {
			throw new AssertionError("cleanup must not consult the skip policy");
		}).build();
		ingestor.ingest(List.of(source("gone", "alpha")));
		IngestionRecord before = record("gone");
		fail.run();
		assertThatThrownBy(() -> ingestor.ingest(complete())).isInstanceOfSatisfying(IngestionException.class, ex -> {
			assertThat(ex.getStage()).isEqualTo(stage);
			assertThat(ex.getSourceId()).isEqualTo("gone");
			assertThat(ex.getRunId()).isNotBlank().isNotEqualTo(before.runId());
		});
		this.state.failFinds = false;
		this.state.failDeletes = false;
		assertThat(record("gone").finished()).isEqualTo(finished);
		assertThat(record("gone")).usingRecursiveComparison()
			.ignoringFields("finished", "runId", "updatedAt")
			.isEqualTo(before);
		assertThat(this.rows.rows).hasSize(vectorsRemain ? 1 : 0);
		IngestionResult retry = ingestor.ingest(complete());
		assertRan(retry, 1);
		assertThat(retry.sourcesSeen()).isZero();
		assertThat(this.state.find(SCOPE, "gone")).isEmpty();
		assertThat(this.rows.rows).isEmpty();
	}

	private VectorStoreIngestor.Builder full() {
		return VectorStoreIngestor.builder()
			.scope(SCOPE)
			.parser(new TextDocumentParser())
			.splitter(TokenSplitter.builder().chunkSize(10).chunkOverlap(2).build())
			.embedder(Embedder.builder(this.model).build())
			.vectorStore(this.store)
			.storeCapabilities(new StoreCapabilities(true, true))
			.stateRepository(this.state)
			.vectorSpace(SPACE)
			.cleanupMode(CleanupMode.FULL);
	}

	private IngestionRecord record(String id) {
		return this.state.find(SCOPE, id).orElseThrow();
	}

	private static void assertRan(IngestionResult result, int absent) {
		assertThat(result.deletionByAbsence()).isEqualTo(DeletionByAbsence.RAN);
		assertThat(result.sourcesAbsent()).isEqualTo(absent);
		assertThat(result.sourcesDeleted()).isEqualTo(absent);
	}

	private static void assertGuarded(IngestionResult result, int absent) {
		assertThat(result.deletionByAbsence()).isEqualTo(DeletionByAbsence.GUARD_TRIPPED);
		assertThat(result.sourcesAbsent()).isEqualTo(absent);
		assertThat(result.sourcesDeleted()).isZero();
	}

	private static SourceListing complete(DocumentSource... sources) {
		return SourceListing.of(List.of(sources), true);
	}

	private static DocumentSource source(String id, String text) {
		return new DocumentSource(bytes(text), id, "v1", null, Map.of());
	}

	private static ByteArrayResource bytes(String text) {
		return new ByteArrayResource(text.getBytes(StandardCharsets.UTF_8));
	}

	private static DocumentSource unopenable(String id) {
		return new DocumentSource(new ByteArrayResource(new byte[0]) {
			@Override
			public InputStream getInputStream() {
				throw new AssertionError("an unchanged source was opened");
			}
		}, id, "v1", null, Map.of());
	}

	private enum ListingFailure {

		NONE, ITERATOR, HAS_NEXT, NEXT, COMPLETENESS, CLOSE

	}

	// A deterministic permission failure, without relying on chmod or the current user.
	private static final class TestListing implements SourceListing {

		private final List<DocumentSource> sources;

		private final ListingFailure failure;

		private final boolean complete;

		private final UncheckedIOException problem = new UncheckedIOException(new AccessDeniedException("blocked"));

		private boolean exhausted;

		private int closes;

		TestListing(List<DocumentSource> sources, ListingFailure failure, boolean complete) {
			this.sources = sources;
			this.failure = failure;
			this.complete = complete;
		}

		@Override
		public Iterator<DocumentSource> iterator() {
			failAt(ListingFailure.ITERATOR);
			Iterator<DocumentSource> delegate = this.sources.iterator();
			return new Iterator<>() {
				@Override
				public boolean hasNext() {
					if (!delegate.hasNext()) {
						failAt(ListingFailure.HAS_NEXT);
						TestListing.this.exhausted = true;
						return false;
					}
					return true;
				}

				@Override
				public DocumentSource next() {
					failAt(ListingFailure.NEXT);
					return delegate.next();
				}
			};
		}

		@Override
		public boolean isComplete() {
			assertThat(this.exhausted).as("completeness is only known after iteration").isTrue();
			failAt(ListingFailure.COMPLETENESS);
			return this.complete;
		}

		@Override
		public void close() {
			this.closes++;
			failAt(ListingFailure.CLOSE);
		}

		private void failAt(ListingFailure point) {
			if (this.failure == point) {
				throw this.problem;
			}
		}

	}

}
