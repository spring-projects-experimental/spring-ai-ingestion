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

package org.springframework.ai.ingestion.embed;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Tests for {@link VectorSpace}.
 *
 * @author Soby Chacko
 */
class VectorSpaceTests {

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { " ", "\t\n" })
	void rejectsBlankModel(String model) {
		assertThatIllegalArgumentException().isThrownBy(() -> VectorSpace.of(model, 384))
			.withMessage("model must not be blank");
	}

	@ParameterizedTest
	@ValueSource(ints = { 0, -1 })
	void rejectsDimensionsBelowOne(int dimensions) {
		assertThatIllegalArgumentException().isThrownBy(() -> VectorSpace.of("model-a", dimensions))
			.withMessage("dimensions must be at least 1");
	}

	@Test
	void anUnpairedSurrogateIsRejectedBecauseItWouldNotSurviveBeingStored() {
		assertThatIllegalArgumentException().isThrownBy(() -> VectorSpace.of("bad\uD800model", 384))
			.withMessageContaining("not valid UTF-16")
			.withMessageContaining("index 3");
	}

}
