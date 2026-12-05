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

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Tests for {@link SkipPolicy}.
 *
 * @author Soby Chacko
 */
class SkipPolicyTests {

	private static final IngestionFailure FAILURE = new IngestionFailure("a.md", IngestionStage.PARSE,
			new IllegalStateException("broken"));

	@Test
	void neverStopsAtTheFirstFailure() {
		assertThat(SkipPolicy.never().shouldSkip(FAILURE, 0)).isFalse();
	}

	@Test
	void alwaysSkipsEveryFailure() {
		assertThat(SkipPolicy.always().shouldSkip(FAILURE, 0)).isTrue();
		assertThat(SkipPolicy.always().shouldSkip(FAILURE, 1_000)).isTrue();
	}

	@Test
	void limitSkipsUntilThatManyHaveBeenSkipped() {
		SkipPolicy policy = SkipPolicy.limit(2);

		assertThat(policy.shouldSkip(FAILURE, 0)).isTrue();
		assertThat(policy.shouldSkip(FAILURE, 1)).isTrue();
		assertThat(policy.shouldSkip(FAILURE, 2)).isFalse();
	}

	@Test
	void limitZeroNeverSkipsAndNegativeIsRejected() {
		assertThat(SkipPolicy.limit(0).shouldSkip(FAILURE, 0)).isFalse();
		assertThatIllegalArgumentException().isThrownBy(() -> SkipPolicy.limit(-1));
	}

}
