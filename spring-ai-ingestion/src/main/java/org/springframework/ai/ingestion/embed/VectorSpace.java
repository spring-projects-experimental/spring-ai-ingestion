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

import org.springframework.ai.ingestion.token.TokenCounter;
import org.springframework.util.Assert;

/**
 * Names the embedding model that made the vectors in a store, and their size.
 * <p>
 * Vectors from two different models cannot be compared, even when they have the same
 * number of dimensions, so a store must hold vectors from one model only. When the
 * ingestor skips unchanged sources, it remembers the vector space they were embedded in
 * and refuses to mix in vectors from another one.
 * <p>
 * Spring AI's {@code EmbeddingModel} does not say which model it calls, so the name is
 * given by you. Change it whenever the vectors would change: another model, another
 * version of it, or other options that affect the output.
 *
 * @param model the name of the embedding model, such as {@code text-embedding-3-small}
 * @param dimensions the number of dimensions of each vector
 * @author Soby Chacko
 * @since 0.1.0
 */
public record VectorSpace(String model, int dimensions) {

	public VectorSpace {
		Assert.hasText(model, "model must not be blank");
		// The name is stored and compared as text, and half of a surrogate pair would not
		// survive being stored
		int badCharacter = TokenCounter.unpairedSurrogateIndex(model);
		Assert.isTrue(badCharacter < 0, () -> "model is not valid UTF-16: unpaired surrogate at index " + badCharacter);
		Assert.isTrue(dimensions > 0, "dimensions must be at least 1");
	}

	/**
	 * Create a vector space.
	 * @param model the name of the embedding model, never blank
	 * @param dimensions the number of dimensions, at least 1
	 * @return the vector space
	 * @since 0.1.0
	 */
	public static VectorSpace of(String model, int dimensions) {
		return new VectorSpace(model, dimensions);
	}

}
