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

import java.util.List;

import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.vectorstore.EmbeddedDocument;
import org.springframework.util.Assert;

/**
 * What the {@link Embedder} produced: every chunk together with its vector, and what the
 * embedding model reported as the cost.
 *
 * @param documents the chunks with their vectors, in the order the chunks were given
 * @param usage the tokens the model reported, summed over all calls; zero if the model
 * reports none. A sum too large for an int is reported as the largest int, so at that
 * size the figure is a lower bound.
 * @author Soby Chacko
 * @since 0.1.0
 */
public record EmbeddingResult(List<EmbeddedDocument> documents, Usage usage) {

	public EmbeddingResult {
		Assert.notNull(documents, "documents must not be null");
		Assert.noNullElements(documents, "documents must not contain null elements");
		Assert.notNull(usage, "usage must not be null");
		documents = List.copyOf(documents);
	}

}
