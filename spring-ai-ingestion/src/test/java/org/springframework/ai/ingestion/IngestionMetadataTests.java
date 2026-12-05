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
import java.util.Map;

import org.junit.jupiter.api.Test;

import org.springframework.ai.document.Document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Tests for {@link IngestionMetadata}.
 *
 * @author Soby Chacko
 */
class IngestionMetadataTests {

	@Test
	void keys() {
		assertThat(IngestionMetadata.values()).extracting(IngestionMetadata::value)
			.containsExactly("source", "source_id", "scope", "content_type", "parent_document_id", "chunk_index",
					"total_chunks", "ingestion_run_id");
	}

	@Test
	void toStringIsTheKey() {
		assertThat(IngestionMetadata.INGESTION_RUN_ID).hasToString("ingestion_run_id");
	}

	@Test
	void sourceId() {
		assertThat(IngestionMetadata.sourceId(chunk(Map.of("source_id", "docs/a.md")))).isEqualTo("docs/a.md");
	}

	@Test
	void sourceIdMissing() {
		assertThat(IngestionMetadata.sourceId(chunk(Map.of()))).isNull();
	}

	@Test
	void chunkIndexInEveryShapeAStoreReturns() {
		assertThat(IngestionMetadata.chunkIndex(chunk(Map.of("chunk_index", 3)))).isEqualTo(3);
		assertThat(IngestionMetadata.chunkIndex(chunk(Map.of("chunk_index", 3L)))).isEqualTo(3);
		assertThat(IngestionMetadata.chunkIndex(chunk(Map.of("chunk_index", 3.0)))).isEqualTo(3);
		assertThat(IngestionMetadata.chunkIndex(chunk(Map.of("chunk_index", "3")))).isEqualTo(3);
	}

	@Test
	void chunkIndexMissing() {
		assertThat(IngestionMetadata.chunkIndex(chunk(Map.of()))).isNull();
	}

	@Test
	void chunkIndexRejectsWhatIsNotAWholeNumber() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> IngestionMetadata.chunkIndex(chunk(Map.of("chunk_index", 3.5))))
			.withMessage("Metadata 'chunk_index' is not a whole number: '3.5'");
		assertThatIllegalArgumentException()
			.isThrownBy(() -> IngestionMetadata.chunkIndex(chunk(Map.of("chunk_index", "three"))));
		assertThatIllegalArgumentException()
			.isThrownBy(() -> IngestionMetadata.chunkIndex(chunk(Map.of("chunk_index", 5_000_000_000L))));
		assertThatIllegalArgumentException().isThrownBy(() -> IngestionMetadata
			.chunkIndex(chunk(Map.of("chunk_index", new BigDecimal("1.0000000000000000001")))));
	}

	private static Document chunk(Map<String, Object> metadata) {
		return Document.builder().text("text").metadata(metadata).build();
	}

}
