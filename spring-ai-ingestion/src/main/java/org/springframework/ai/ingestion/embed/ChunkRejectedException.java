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

/**
 * Thrown by the {@link Embedder} when a chunk can't be embedded because of its own
 * content: it has no text, it is not valid UTF-16, or it is too big for a batch. This is
 * the only embedding failure an ingestor's skip policy may skip; a failing model, a
 * failing lookup or an unusable supplied vector stops the run.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public class ChunkRejectedException extends IllegalArgumentException {

	private static final long serialVersionUID = 1L;

	/**
	 * Create the exception.
	 * @param message what is wrong with the chunk, and its position
	 * @since 0.1.0
	 */
	public ChunkRejectedException(String message) {
		super(message);
	}

}
