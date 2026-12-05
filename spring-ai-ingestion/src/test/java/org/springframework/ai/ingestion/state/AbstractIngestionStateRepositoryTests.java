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

package org.springframework.ai.ingestion.state;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.VectorSpace;
import org.springframework.ai.ingestion.parsing.ContentHashing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Tests every {@link IngestionStateRepository} should pass. Extend it and say how to
 * create an empty repository.
 * <p>
 * The tests check what skipping unchanged sources depends on: a saved record comes back
 * exactly as it was saved, a second save replaces the first, and scopes never see each
 * other's records or vector spaces. Deleting a record is idempotent and leaves other
 * records and vector spaces alone. Listing source ids includes every record in the
 * requested scope, even an unfinished one or one with no chunks.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public abstract class AbstractIngestionStateRepositoryTests {

	private static final IngestionScope HANDBOOK = IngestionScope.of("handbook");

	private static final IngestionScope OTHER = IngestionScope.of("other");

	// Stores keep time at different precisions; microseconds survive all of them
	private static final Instant SAVED_AT = Instant.parse("2026-10-26T10:15:30.123456Z");

	private IngestionStateRepository repository;

	/**
	 * Create the repository under test, empty.
	 * @return the repository
	 * @throws Exception if it cannot be created
	 */
	protected abstract IngestionStateRepository createRepository() throws Exception;

	@BeforeEach
	void createTheRepository() throws Exception {
		this.repository = createRepository();
	}

	@Test
	void aSourceWithoutARecordIsNotFound() {
		assertThat(this.repository.find(HANDBOOK, "docs/a.md")).isEmpty();
	}

	@Test
	void aScopeWithoutRecordsHasNoSourceIds() {
		assertThat(this.repository.findSourceIds(HANDBOOK)).isEmpty();
		this.repository.saveVectorSpace(HANDBOOK, VectorSpace.of("model-a", 384));
		assertThat(this.repository.findSourceIds(HANDBOOK)).isEmpty();
	}

	@Test
	void sourceIdsIncludeUnfinishedRecordsAndRecordsWithoutChunks() {
		IngestionRecord finished = record(HANDBOOK, "docs/a.md", "v1", ids(2), List.of());
		IngestionRecord unfinished = record(HANDBOOK, "docs/b.md", "v1", ids(1), ids(2));
		IngestionRecord empty = record(HANDBOOK, "docs/empty.md", "v1", List.of(), List.of());
		IngestionRecord emptied = record(HANDBOOK, "docs/emptied.md", "v1", ids(1), List.of(), false);
		for (IngestionRecord record : List.of(finished, unfinished, empty, emptied)) {
			this.repository.save(record);
		}

		assertThat(this.repository.findSourceIds(HANDBOOK)).containsExactlyInAnyOrder("docs/a.md", "docs/b.md",
				"docs/empty.md", "docs/emptied.md");
		for (IngestionRecord record : List.of(finished, unfinished, empty, emptied)) {
			assertThat(this.repository.find(HANDBOOK, record.sourceId())).contains(record);
		}
	}

	@Test
	void sourceIdsBelongOnlyToTheRequestedScope() {
		IngestionScope upper = IngestionScope.of("Handbook");
		this.repository.save(record(HANDBOOK, "docs/shared.md", "v1", ids(1), List.of()));
		this.repository.save(record(HANDBOOK, "docs/only-here.md", "v1", ids(1), List.of()));
		this.repository.save(record(OTHER, "docs/shared.md", "v1", ids(1), List.of()));
		this.repository.save(record(OTHER, "docs/other.md", "v1", ids(1), List.of()));
		this.repository.save(record(upper, "docs/upper.md", "v1", ids(1), List.of()));

		assertThat(this.repository.findSourceIds(HANDBOOK)).containsExactlyInAnyOrder("docs/shared.md",
				"docs/only-here.md");
		assertThat(this.repository.findSourceIds(OTHER)).containsExactlyInAnyOrder("docs/shared.md", "docs/other.md");
		assertThat(this.repository.findSourceIds(upper)).containsExactly("docs/upper.md");
	}

	@Test
	void sourceIdsReflectSavesAndDeletesWithoutChangingEarlierResults() {
		this.repository.save(record(HANDBOOK, "docs/a.md", "v1", ids(1), List.of()));
		this.repository.save(record(HANDBOOK, "docs/a.md", "v2", ids(2), List.of()));
		List<String> before = this.repository.findSourceIds(HANDBOOK);
		assertThat(before).containsExactly("docs/a.md");

		this.repository.save(record(HANDBOOK, "docs/b.md", "v1", ids(1), List.of()));
		this.repository.delete(HANDBOOK, "docs/a.md");

		assertThat(this.repository.findSourceIds(HANDBOOK)).containsExactly("docs/b.md");
		assertThat(before).containsExactly("docs/a.md");
		this.repository.delete(HANDBOOK, "docs/b.md");
		assertThat(this.repository.findSourceIds(HANDBOOK)).isEmpty();
	}

	@Test
	void sourceIdsCannotBeModified() {
		List<String> empty = this.repository.findSourceIds(HANDBOOK);
		assertThatExceptionOfType(UnsupportedOperationException.class).isThrownBy(() -> empty.add("docs/a.md"));
		this.repository.save(record(HANDBOOK, "docs/a.md", "v1", ids(1), List.of()));
		List<String> sourceIds = this.repository.findSourceIds(HANDBOOK);

		assertThatExceptionOfType(UnsupportedOperationException.class).isThrownBy(() -> sourceIds.add("docs/b.md"));
		assertThatExceptionOfType(UnsupportedOperationException.class).isThrownBy(() -> sourceIds.set(0, "docs/b.md"));
		assertThatExceptionOfType(UnsupportedOperationException.class)
			.isThrownBy(() -> sourceIds.removeAll(List.of("docs/a.md")));
	}

	@Test
	void findingSourceIdsRefusesANullScope() {
		assertThatIllegalArgumentException().isThrownBy(() -> this.repository.findSourceIds(null));
	}

	@Test
	void aSavedRecordComesBackEqual() {
		IngestionRecord record = record(HANDBOOK, "docs/a.md", "v1", ids(3), List.of());

		this.repository.save(record);

		assertThat(this.repository.find(HANDBOOK, "docs/a.md")).contains(record);
	}

	@Test
	void aRecordWithoutAVersionAndWithPendingChunksComesBackEqual() {
		IngestionRecord record = record(HANDBOOK, "docs/a.md", null, ids(2), ids(4));

		this.repository.save(record);

		assertThat(this.repository.find(HANDBOOK, "docs/a.md")).contains(record);
	}

	// A source being emptied: the run deleted its chunks and stopped before saving it as
	// finished. Only the flag tells this record from a finished one.
	@Test
	void anUnfinishedRecordWithNoPendingChunksComesBackUnfinished() {
		IngestionRecord record = record(HANDBOOK, "docs/a.md", "v1", ids(3), List.of(), false);

		this.repository.save(record);

		IngestionRecord found = this.repository.find(HANDBOOK, "docs/a.md").orElseThrow();
		assertThat(found).isEqualTo(record);
		assertThat(found.finished()).isFalse();
	}

	@Test
	void aRecordWithNoChunksComesBackEqual() {
		IngestionRecord record = record(HANDBOOK, "docs/empty.md", "v1", List.of(), List.of());

		this.repository.save(record);

		assertThat(this.repository.find(HANDBOOK, "docs/empty.md")).contains(record);
	}

	@Test
	void savingAgainReplacesTheRecord() {
		this.repository.save(record(HANDBOOK, "docs/a.md", "v1", ids(3), ids(2)));
		IngestionRecord second = record(HANDBOOK, "docs/a.md", "v2", ids(1), List.of());

		this.repository.save(second);

		assertThat(this.repository.find(HANDBOOK, "docs/a.md")).contains(second);
	}

	@Test
	void chunkIdsKeepTheirOrder() {
		List<String> ids = ids(200);
		List<String> reversed = new ArrayList<>(ids);
		Collections.reverse(reversed);
		this.repository.save(record(HANDBOOK, "docs/a.md", "v1", ids, reversed));

		IngestionRecord found = this.repository.find(HANDBOOK, "docs/a.md").orElseThrow();

		assertThat(found.chunkIds()).containsExactlyElementsOf(ids);
		assertThat(found.pendingChunkIds()).containsExactlyElementsOf(reversed);
	}

	@Test
	void twoScopesNeverSeeEachOthersRecords() {
		IngestionRecord inHandbook = record(HANDBOOK, "docs/a.md", "v1", ids(1), List.of());
		IngestionRecord inOther = record(OTHER, "docs/a.md", "v2", ids(2), List.of());

		this.repository.save(inHandbook);
		this.repository.save(inOther);

		assertThat(this.repository.find(HANDBOOK, "docs/a.md")).contains(inHandbook);
		assertThat(this.repository.find(OTHER, "docs/a.md")).contains(inOther);
	}

	@Test
	void sourceIdsThatDifferOnlyInCaseAreTwoSources() {
		IngestionRecord lower = record(HANDBOOK, "docs/a.md", "v1", ids(1), List.of());
		IngestionRecord upper = record(HANDBOOK, "docs/A.md", "v2", ids(2), List.of());

		this.repository.save(lower);
		this.repository.save(upper);

		assertThat(this.repository.find(HANDBOOK, "docs/a.md")).contains(lower);
		assertThat(this.repository.find(HANDBOOK, "docs/A.md")).contains(upper);
		assertThat(this.repository.findSourceIds(HANDBOOK)).containsExactlyInAnyOrder("docs/a.md", "docs/A.md");
	}

	@Test
	void deletingARecordLeavesOtherSourcesScopesAndVectorSpacesAlone() {
		IngestionRecord deleted = record(HANDBOOK, "docs/a.md", "v1", ids(2), ids(1));
		IngestionRecord upper = record(HANDBOOK, "docs/A.md", "v1", ids(1), List.of());
		IngestionRecord otherSource = record(HANDBOOK, "docs/b.md", "v1", ids(1), List.of());
		IngestionRecord otherScope = record(OTHER, "docs/a.md", "v1", ids(1), List.of());
		this.repository.save(deleted);
		this.repository.save(upper);
		this.repository.save(otherSource);
		this.repository.save(otherScope);
		this.repository.saveVectorSpace(HANDBOOK, VectorSpace.of("model-a", 384));
		this.repository.saveVectorSpace(OTHER, VectorSpace.of("model-b", 8));

		this.repository.delete(HANDBOOK, "docs/a.md");

		assertThat(this.repository.find(HANDBOOK, "docs/a.md")).isEmpty();
		assertThat(this.repository.find(HANDBOOK, "docs/A.md")).contains(upper);
		assertThat(this.repository.find(HANDBOOK, "docs/b.md")).contains(otherSource);
		assertThat(this.repository.find(OTHER, "docs/a.md")).contains(otherScope);
		assertThat(this.repository.findVectorSpace(HANDBOOK)).contains(VectorSpace.of("model-a", 384));
		assertThat(this.repository.findVectorSpace(OTHER)).contains(VectorSpace.of("model-b", 8));
	}

	@Test
	void deletingAnUnknownOrAlreadyDeletedSourceIsHarmless() {
		this.repository.delete(HANDBOOK, "docs/a.md");
		assertThat(this.repository.findVectorSpace(HANDBOOK)).isEmpty();
		this.repository.save(record(HANDBOOK, "docs/a.md", "v1", List.of(), List.of()));

		this.repository.delete(HANDBOOK, "docs/a.md");
		this.repository.delete(HANDBOOK, "docs/a.md");

		assertThat(this.repository.find(HANDBOOK, "docs/a.md")).isEmpty();
		IngestionRecord recreated = record(HANDBOOK, "docs/a.md", "v2", ids(1), List.of());
		this.repository.save(recreated);
		assertThat(this.repository.find(HANDBOOK, "docs/a.md")).contains(recreated);
		assertThat(this.repository.findVectorSpace(HANDBOOK)).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "docs/with space.md", "docs/quote'and\"double.md", "docs/back\\slash.md",
			"docs/100%_done.md", "docs/a,b;c.md", "docs/日本語.md", "docs/emoji😀.md", "docs/trailing " })
	void awkwardSourceIdsComeBackExactlyAndCanBeDeleted(String sourceId) {
		IngestionRecord record = record(HANDBOOK, sourceId, "v1", ids(1), List.of());

		this.repository.save(record);

		assertThat(this.repository.find(HANDBOOK, sourceId)).contains(record);
		assertThat(this.repository.findSourceIds(HANDBOOK)).containsExactly(sourceId);
		assertThat(this.repository.find(HANDBOOK, "docs/a.md")).isEmpty();
		this.repository.delete(HANDBOOK, sourceId);
		assertThat(this.repository.find(HANDBOOK, sourceId)).isEmpty();
	}

	// Deep folder paths can be long, and a scope can name a tenant and an index
	@Test
	void veryLongSourceIdsAndScopesComeBackExactlyAndCanBeDeleted() {
		IngestionScope longScope = IngestionScope.of("tenant/" + varied("scope", 5_000));
		String longSourceId = "docs/" + varied("source", 5_000) + ".md";
		IngestionRecord record = record(longScope, longSourceId, "v1", ids(2), List.of());

		this.repository.save(record);
		this.repository.saveVectorSpace(longScope, VectorSpace.of("model-a", 384));

		assertThat(this.repository.find(longScope, longSourceId)).contains(record);
		assertThat(this.repository.findSourceIds(longScope)).containsExactly(longSourceId);
		assertThat(this.repository.findSourceIds(IngestionScope.of(longScope.id() + "x"))).isEmpty();
		assertThat(this.repository.find(longScope, longSourceId + "x")).isEmpty();
		this.repository.delete(longScope, longSourceId);
		assertThat(this.repository.find(longScope, longSourceId)).isEmpty();
		assertThat(this.repository.findSourceIds(longScope)).isEmpty();
		assertThat(this.repository.findVectorSpace(longScope)).contains(VectorSpace.of("model-a", 384));
	}

	@Test
	void aScopeWithoutAVectorSpaceHasNone() {
		assertThat(this.repository.findVectorSpace(HANDBOOK)).isEmpty();
	}

	@Test
	void aSavedVectorSpaceComesBackAndASecondSaveReplacesIt() {
		this.repository.saveVectorSpace(HANDBOOK, VectorSpace.of("model-a", 384));
		assertThat(this.repository.findVectorSpace(HANDBOOK)).contains(VectorSpace.of("model-a", 384));

		this.repository.saveVectorSpace(HANDBOOK, VectorSpace.of("model-b", 768));

		assertThat(this.repository.findVectorSpace(HANDBOOK)).contains(VectorSpace.of("model-b", 768));
	}

	@Test
	void twoScopesNeverSeeEachOthersVectorSpace() {
		this.repository.saveVectorSpace(HANDBOOK, VectorSpace.of("model-a", 384));

		assertThat(this.repository.findVectorSpace(OTHER)).isEmpty();
	}

	// Finished exactly when nothing is pending, which is what most tests need
	private static IngestionRecord record(IngestionScope scope, String sourceId, @Nullable String version,
			List<String> chunkIds, List<String> pendingChunkIds) {
		return record(scope, sourceId, version, chunkIds, pendingChunkIds, pendingChunkIds.isEmpty());
	}

	private static IngestionRecord record(IngestionScope scope, String sourceId, @Nullable String version,
			List<String> chunkIds, List<String> pendingChunkIds, boolean finished) {
		return new IngestionRecord(scope, sourceId, version, "content-" + sourceId, "metadata-" + sourceId,
				"TokenSplitter/1{chunkSize=512,chunkOverlap=64}", chunkIds, pendingChunkIds, finished,
				UUID.randomUUID().toString(), SAVED_AT.truncatedTo(ChronoUnit.MICROS));
	}

	/**
	 * Text of the given length that hardly compresses, unlike a repeated character, which
	 * PostgreSQL squeezes into a small index entry. Always the same for the same seed.
	 * @param seed what makes the text differ from other text of the same length
	 * @param length the length in characters
	 * @return the text
	 */
	protected static String varied(String seed, int length) {
		StringBuilder text = new StringBuilder();
		String link = seed;
		while (text.length() < length) {
			link = ContentHashing.sha256(link.getBytes(StandardCharsets.UTF_8));
			text.append(link);
		}
		return text.substring(0, length);
	}

	private static List<String> ids(int count) {
		return IntStream.range(0, count).mapToObj(i -> UUID.randomUUID().toString()).toList();
	}

}
