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

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.EmptyUsage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests for {@link IngestionResult}, {@link IngestionFailure} and
 * {@link IngestionException}.
 *
 * @author Soby Chacko
 */
class IngestionResultTests {

	private static final IngestionFailure FAILURE = new IngestionFailure("a.md", IngestionStage.SPLIT,
			new IllegalStateException("broken"));

	@Test
	void failedIsTheNumberOfFailures() {
		IngestionResult result = new IngestionResult("run", 5, 3, 1, 2, 0, 0, 0, DeletionByAbsence.NOT_REQUESTED, 12,
				List.of(FAILURE, FAILURE), new EmptyUsage());

		assertThat(result.failed()).isEqualTo(2);
	}

	@Test
	void failuresAreCopied() {
		List<IngestionFailure> failures = new ArrayList<>(List.of(FAILURE));
		IngestionResult result = new IngestionResult("run", 1, 0, 0, 0, 0, 0, 0, DeletionByAbsence.NOT_REQUESTED, 0,
				failures, new DefaultUsage(1, 0, 1));

		failures.clear();

		assertThat(result.failures()).containsExactly(FAILURE);
		assertThatThrownBy(() -> result.failures().add(FAILURE)).isInstanceOf(UnsupportedOperationException.class);
	}

	@Test
	void invalidValuesAreRejected() {
		assertThatIllegalArgumentException().isThrownBy(() -> result(" ", 0, 0, 0, 0, 0, 0, 0));
		assertThatIllegalArgumentException().isThrownBy(() -> result("run", -1, 0, 0, 0, 0, 0, 0))
			.withMessage("sourcesSeen must not be negative");
		assertThatIllegalArgumentException().isThrownBy(() -> result("run", 0, -1, 0, 0, 0, 0, 0))
			.withMessage("sourcesWritten must not be negative");
		assertThatIllegalArgumentException().isThrownBy(() -> result("run", 0, 0, -1, 0, 0, 0, 0))
			.withMessage("sourcesAdded must not be negative");
		assertThatIllegalArgumentException().isThrownBy(() -> result("run", 0, 0, 0, -1, 0, 0, 0))
			.withMessage("sourcesUpdated must not be negative");
		assertThatIllegalArgumentException().isThrownBy(() -> result("run", 0, 0, 0, 0, -1, 0, 0))
			.withMessage("sourcesUnchanged must not be negative");
		assertThatIllegalArgumentException().isThrownBy(() -> result("run", 0, 0, 0, 0, 0, 0, -1))
			.withMessage("chunksWritten must not be negative");
		assertThatIllegalArgumentException().isThrownBy(() -> result("run", 0, 0, 0, 0, 0, -1, 0))
			.withMessage("sourcesDeleted must not be negative");
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new IngestionFailure(" ", IngestionStage.PARSE, new IllegalStateException()));
	}

	@Test
	void invalidAbsenceCountsAndMissingStatusAreRejected() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new IngestionResult("run", 0, 0, 0, 0, 0, 0, -1, DeletionByAbsence.RAN, 0, List.of(),
					new EmptyUsage()))
			.withMessage("sourcesAbsent must not be negative");
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new IngestionResult("run", 0, 0, 0, 0, 0, 0, 0, null, 0, List.of(), new EmptyUsage()))
			.withMessage("deletionByAbsence must not be null");
	}

	@Test
	void scopeWideFailureHasNoSourceToName() {
		IngestionException exception = new IngestionException("run-9", "", IngestionStage.STATE,
				new IllegalStateException("state is down"));
		assertThat(exception.getSourceId()).isEmpty();
		assertThat(exception).hasMessage("Ingestion run run-9 stopped during STATE: state is down");
	}

	@Test
	void theExceptionNamesTheRunTheSourceAndTheStageAndKeepsTheCause() {
		IllegalStateException cause = new IllegalStateException("model is down");

		IngestionException exception = new IngestionException("run-9", "docs/a.md", IngestionStage.EMBED, cause);

		assertThat(exception).hasMessageContaining("run-9")
			.hasMessageContaining("docs/a.md")
			.hasMessageContaining("EMBED")
			.hasMessageContaining("model is down")
			.hasCause(cause);
		assertThat(exception.getRunId()).isEqualTo("run-9");
		assertThat(exception.getSourceId()).isEqualTo("docs/a.md");
		assertThat(exception.getStage()).isEqualTo(IngestionStage.EMBED);
	}

	private static IngestionResult result(String runId, int seen, int written, int added, int updated, int unchanged,
			int deleted, int chunks) {
		return new IngestionResult(runId, seen, written, added, updated, unchanged, deleted, 0,
				DeletionByAbsence.NOT_REQUESTED, chunks, List.of(), new EmptyUsage());
	}

}
