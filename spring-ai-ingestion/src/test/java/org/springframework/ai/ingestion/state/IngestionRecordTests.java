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

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import org.springframework.ai.ingestion.IngestionScope;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Tests for {@link IngestionRecord}.
 *
 * @author Soby Chacko
 */
class IngestionRecordTests {

	private static final IngestionScope SCOPE = IngestionScope.of("handbook");

	private static final Instant NOW = Instant.parse("2026-10-26T10:15:30Z");

	@Test
	void theChunkIdListsAreCopied() {
		List<String> chunkIds = new ArrayList<>(List.of("a", "b"));
		List<String> pending = new ArrayList<>(List.of("c"));

		IngestionRecord record = new IngestionRecord(SCOPE, "docs/a.md", null, "hash", "meta", "fp", chunkIds, pending,
				false, "run", NOW);
		chunkIds.add("x");
		pending.clear();

		assertThat(record.chunkIds()).containsExactly("a", "b");
		assertThat(record.pendingChunkIds()).containsExactly("c");
	}

	@Test
	void blankValuesAreRejectedByName() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new IngestionRecord(SCOPE, " ", null, "hash", "meta", "fp", List.of(), List.of(), true,
					"run", NOW))
			.withMessage("sourceId must not be blank");
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new IngestionRecord(SCOPE, "docs/a.md", null, "", "meta", "fp", List.of(), List.of(),
					true, "run", NOW))
			.withMessage("contentHash must not be blank");
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new IngestionRecord(SCOPE, "docs/a.md", null, "hash", "", "fp", List.of(), List.of(),
					true, "run", NOW))
			.withMessage("metadataHash must not be blank");
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new IngestionRecord(SCOPE, "docs/a.md", null, "hash", "meta", "", List.of(), List.of(),
					true, "run", NOW))
			.withMessage("pipelineFingerprint must not be blank");
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new IngestionRecord(SCOPE, "docs/a.md", null, "hash", "meta", "fp", List.of(), List.of(),
					true, "", NOW))
			.withMessage("runId must not be blank");
	}

	@Test
	void aFinishedRecordWithPendingChunksIsRejected() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new IngestionRecord(SCOPE, "docs/a.md", null, "hash", "meta", "fp", List.of("a"),
					List.of("b"), true, "run", NOW))
			.withMessage("a finished record must not have pending chunk ids");
	}

	@Test
	void nullChunkIdsAreRejected() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new IngestionRecord(SCOPE, "docs/a.md", null, "hash", "meta", "fp",
					Arrays.asList("a", null), List.of(), true, "run", NOW))
			.withMessage("chunkIds must not contain null elements");
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new IngestionRecord(SCOPE, "docs/a.md", null, "hash", "meta", "fp", List.of(),
					Arrays.asList((String) null), false, "run", NOW))
			.withMessage("pendingChunkIds must not contain null elements");
	}

}
