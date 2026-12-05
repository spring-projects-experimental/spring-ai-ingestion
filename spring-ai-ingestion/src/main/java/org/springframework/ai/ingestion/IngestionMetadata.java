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

import java.math.BigDecimal;

import org.jspecify.annotations.Nullable;

import org.springframework.ai.document.Document;

/**
 * The metadata keys this project writes on every chunk.
 * <p>
 * They record where a chunk came from and which run wrote it. The ingestor uses them to
 * find and delete a source's outdated chunks, and applications can read them to show
 * where an answer came from.
 * <p>
 * These keys are stored with each chunk but never embedded: the ingestor keeps them out
 * of the text sent to the embedding model, so they don't change the vectors from run to
 * run.
 * <p>
 * On stores that only filter on metadata fields declared up front, such as Redis, the two
 * keys used to delete outdated chunks ({@link #PARENT_DOCUMENT_ID} and
 * {@link #INGESTION_RUN_ID}) must be declared, as tags, when the index is created.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public enum IngestionMetadata {

// @formatter:off

	/**
	 * Where the content came from, in a form a person can read, such as a file path or a
	 * URL.
	 */
	SOURCE("source"),

	/**
	 * The stable id of the source the chunk came from. It stays the same from run to run.
	 */
	SOURCE_ID("source_id"),

	/**
	 * The id of the {@link IngestionScope} the chunk was written under.
	 */
	SCOPE("scope"),

	/**
	 * The media type of the source, such as {@code text/markdown}.
	 */
	CONTENT_TYPE("content_type"),

	/**
	 * An id for the source the chunk was split from: the same for every chunk of one
	 * source, and different between sources and between scopes. It is not the source's own
	 * id, which is {@link #SOURCE_ID}. The ingestor uses it to find a source's earlier
	 * chunks. Kept under the name core's text splitters use, so existing code that reads
	 * the key keeps working.
	 */
	PARENT_DOCUMENT_ID("parent_document_id"),

	/**
	 * The chunk's position within its source, starting at 0, as of the run that wrote it.
	 */
	CHUNK_INDEX("chunk_index"),

	/**
	 * How many chunks the source had in the run that wrote the chunk.
	 */
	TOTAL_CHUNKS("total_chunks"),

	/**
	 * The id of the run that wrote the chunk. After writing a source's new chunks, the
	 * ingestor deletes that source's chunks with an older run id.
	 */
	INGESTION_RUN_ID("ingestion_run_id");

	private final String value;

	IngestionMetadata(String value) {
		this.value = value;
	}

	public String value() {
		return this.value;
	}

// @formatter:on

	@Override
	public String toString() {
		return this.value;
	}

	/**
	 * Read the {@link #SOURCE_ID} of a chunk.
	 * @param document the chunk
	 * @return the source id, or {@code null} if the chunk has none
	 */
	public static @Nullable String sourceId(Document document) {
		Object value = document.getMetadata().get(SOURCE_ID.value);
		return (value != null) ? value.toString() : null;
	}

	/**
	 * Read the {@link #CHUNK_INDEX} of a chunk.
	 * <p>
	 * Stores hand numbers back in different shapes (an {@code Integer}, a {@code Long}, a
	 * {@code Double} from JSON, or a string), so this accepts any of them.
	 * @param document the chunk
	 * @return the chunk index, or {@code null} if the chunk has none
	 * @throws IllegalArgumentException if the value is not a whole number
	 */
	public static @Nullable Integer chunkIndex(Document document) {
		Object value = document.getMetadata().get(CHUNK_INDEX.value);
		if (value == null) {
			return null;
		}
		if (value instanceof Number || value instanceof String) {
			try {
				return new BigDecimal(value.toString().trim()).intValueExact();
			}
			catch (ArithmeticException | NumberFormatException ex) {
				// fall through to the error below
			}
		}
		throw new IllegalArgumentException(
				"Metadata '" + CHUNK_INDEX.value + "' is not a whole number: '" + value + "'");
	}

}
