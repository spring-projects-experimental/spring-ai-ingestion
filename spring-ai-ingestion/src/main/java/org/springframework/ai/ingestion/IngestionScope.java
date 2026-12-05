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

import org.springframework.ai.ingestion.token.TokenCounter;
import org.springframework.util.Assert;

/**
 * The name of one body of content that is ingested together, such as "handbook".
 * <p>
 * Every chunk the ingestor writes is tagged with its scope, and the scope is part of each
 * chunk's id. That keeps separate bodies of content apart even when they share one vector
 * store: ingesting the same file under two scopes gives two separate sets of rows, and
 * re-running one scope never deletes another scope's rows.
 * <p>
 * The id is an opaque string. Pick one that stays the same from run to run; changing it
 * makes the ingestor treat the content as new. Callers that need a tenant or a target
 * index in the scope can put it in the string, for example {@code "acme/handbook"}.
 *
 * @param id the scope's id, never blank
 * @author Soby Chacko
 * @since 0.1.0
 */
public record IngestionScope(String id) {

	public IngestionScope {
		Assert.hasText(id, "id must not be blank");
		// Ids are turned into bytes to make chunk ids, and an unpaired surrogate would be
		// turned into "?" and collide with a scope that really contains one
		int badCharacter = TokenCounter.unpairedSurrogateIndex(id);
		Assert.isTrue(badCharacter < 0, () -> "id is not valid UTF-16: unpaired surrogate at index " + badCharacter);
	}

	/**
	 * Create a scope with the given id.
	 * @param id the scope's id, never blank
	 * @return the scope
	 */
	public static IngestionScope of(String id) {
		return new IngestionScope(id);
	}

}
