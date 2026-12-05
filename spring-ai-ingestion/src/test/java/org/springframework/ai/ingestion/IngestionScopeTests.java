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

package org.springframework.ai.ingestion;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Tests for {@link IngestionScope}.
 *
 * @author Soby Chacko
 */
class IngestionScopeTests {

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { " ", "\t\n" })
	void rejectsBlankId(String id) {
		assertThatIllegalArgumentException().isThrownBy(() -> IngestionScope.of(id))
			.withMessage("id must not be blank");
	}

	@Test
	void anUnpairedSurrogateIsRejectedBecauseItWouldBecomeAQuestionMarkInTheIds() {
		assertThatIllegalArgumentException().isThrownBy(() -> IngestionScope.of("bad\uD800scope"))
			.withMessageContaining("not valid UTF-16")
			.withMessageContaining("index 3");
		// a pair, which is an emoji, is fine
		assertThat(IngestionScope.of("ok\uD83D\uDE00").id()).isEqualTo("ok\uD83D\uDE00");
	}

}
