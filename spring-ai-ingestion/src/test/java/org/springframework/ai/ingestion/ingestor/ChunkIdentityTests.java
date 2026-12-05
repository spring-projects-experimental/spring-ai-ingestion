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

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import org.springframework.ai.document.Document;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.ingestion.IngestionMetadata;
import org.springframework.ai.ingestion.IngestionScope;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Tests for {@link ChunkIdentity}.
 *
 * @author Soby Chacko
 */
class ChunkIdentityTests {

	private static final IngestionScope SCOPE = IngestionScope.of("handbook");

	@Test
	void sameInputsGiveTheSameIdsOnEveryRun() {
		Map<String, Object> source = Map.of();

		List<String> first = ids(
				ChunkIdentity.assign(SCOPE, "run-1", "install.md", source, chunks("one", "two", "three")));
		List<String> second = ids(
				ChunkIdentity.assign(SCOPE, "run-2", "install.md", source, chunks("one", "two", "three")));

		assertThat(first).isEqualTo(second).doesNotHaveDuplicates();
	}

	// Stored rows are found again by these ids: if this test fails, every existing index
	// would be orphaned, so raise ChunkIdentity.VERSION instead of updating the values
	@Test
	void idsNeverChangeForTheSameInput() {
		List<Document> assigned = ChunkIdentity.assign(SCOPE, "run", "docs/a.md", Map.of(),
				chunks("Install the tool.", "Install the tool."));

		assertThat(ids(assigned)).containsExactly("7e86c3ed-e08a-3f72-a158-5853e38a116f",
				"8656f55e-c7a3-3e91-b2a2-925f5b0360a9");
		assertThat(ChunkIdentity.parentId(SCOPE, "docs/a.md")).isEqualTo("3ce5194e-2fa2-3382-a2c1-93b9385493e4");
	}

	@Test
	void repeatedTextInOneSourceGetsDistinctIds() {
		List<Document> assigned = ChunkIdentity.assign(SCOPE, "run", "a.md", Map.of(),
				chunks("same", "same", "same", "other"));

		assertThat(ids(assigned)).doesNotHaveDuplicates();
	}

	@Test
	void theIdOfAChunkDoesNotDependOnItsPosition() {
		List<Document> before = ChunkIdentity.assign(SCOPE, "run", "a.md", Map.of(), chunks("keep", "x"));
		List<Document> after = ChunkIdentity.assign(SCOPE, "run", "a.md", Map.of(), chunks("new", "keep"));

		assertThat(before.get(0).getId()).isEqualTo(after.get(1).getId());
	}

	@Test
	void idsDifferAcrossScopesSourcesAndTexts() {
		String base = ChunkIdentity.assign(SCOPE, "run", "a.md", Map.of(), chunks("text")).get(0).getId();

		assertThat(ChunkIdentity.assign(IngestionScope.of("other"), "run", "a.md", Map.of(), chunks("text"))
			.get(0)
			.getId()).isNotEqualTo(base);
		assertThat(ChunkIdentity.assign(SCOPE, "run", "b.md", Map.of(), chunks("text")).get(0).getId())
			.isNotEqualTo(base);
		assertThat(ChunkIdentity.assign(SCOPE, "run", "a.md", Map.of(), chunks("text!")).get(0).getId())
			.isNotEqualTo(base);
	}

	@Test
	void partsOfTheIdCannotRunIntoEachOther() {
		// scope "ab" + source "c" and scope "a" + source "bc" would join to the same
		// string
		String first = ChunkIdentity.assign(IngestionScope.of("ab"), "run", "c", Map.of(), chunks("text"))
			.get(0)
			.getId();
		String second = ChunkIdentity.assign(IngestionScope.of("a"), "run", "bc", Map.of(), chunks("text"))
			.get(0)
			.getId();

		assertThat(first).isNotEqualTo(second);
	}

	@Test
	void lineageKeysAreSetOnEveryChunk() {
		List<Document> assigned = ChunkIdentity.assign(SCOPE, "run-7", "docs/a.md", Map.of("team", "docs"),
				chunks("one", "two", "three"));

		for (int i = 0; i < assigned.size(); i++) {
			Map<String, Object> metadata = assigned.get(i).getMetadata();
			assertThat(metadata).containsEntry("scope", "handbook")
				.containsEntry("source_id", "docs/a.md")
				.containsEntry("chunk_index", i)
				.containsEntry("total_chunks", 3)
				.containsEntry("ingestion_run_id", "run-7")
				.containsEntry("team", "docs")
				.containsEntry("source", "docs/a.md")
				.containsKey("parent_document_id");
		}
	}

	@Test
	void aSourceTheCallerGaveIsKept() {
		Document chunk = ChunkIdentity
			.assign(SCOPE, "run", "a.md", Map.of("source", "https://example.com/a"), chunks("text"))
			.get(0);

		assertThat(chunk.getMetadata()).containsEntry("source", "https://example.com/a")
			.containsEntry("source_id", "a.md");
	}

	@Test
	void theParentIdIsTheSameForEveryChunkOfASourceAndDiffersBetweenSources() {
		List<Document> first = ChunkIdentity.assign(SCOPE, "run", "a.md", Map.of(), chunks("x", "y"));
		List<Document> second = ChunkIdentity.assign(SCOPE, "run", "b.md", Map.of(), chunks("x", "y"));

		assertThat(first.get(0).getMetadata().get("parent_document_id"))
			.isEqualTo(first.get(1).getMetadata().get("parent_document_id"))
			.isNotEqualTo(second.get(0).getMetadata().get("parent_document_id"));
	}

	@Test
	void callerMetadataUsingAReservedKeyIsReplaced() {
		Map<String, Object> source = Map.of("scope", "mine", "chunk_index", 99, "ingestion_run_id", "x");

		Document chunk = ChunkIdentity.assign(SCOPE, "run", "a.md", source, chunks("text")).get(0);

		assertThat(chunk.getMetadata()).containsEntry("scope", "handbook")
			.containsEntry("chunk_index", 0)
			.containsEntry("ingestion_run_id", "run");
	}

	@Test
	void ourKeysAreKeptOutOfTheEmbeddedTextButCallerMetadataIsNot() {
		Document chunk = ChunkIdentity.assign(SCOPE, "run", "a.md", Map.of("team", "docs"), chunks("hello")).get(0);

		String embedded = chunk.getFormattedContent(MetadataMode.EMBED);

		assertThat(embedded).contains("hello").contains("team");
		for (IngestionMetadata key : IngestionMetadata.values()) {
			assertThat(embedded).as("embedded text has %s", key.value()).doesNotContain(key.value() + ":");
		}
		// and they are still there for a model that is shown the chunk
		assertThat(chunk.getFormattedContent(MetadataMode.INFERENCE)).contains("source_id");
	}

	@Test
	void aChunkWithoutTextIsRejected() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> ChunkIdentity.assign(SCOPE, "run", "a.md", Map.of(),
					List.of(new Document("fine"), new Document("   "))))
			.withMessageContaining("Chunk 1 of source 'a.md'");
	}

	@Test
	void idsKeepTheirOrderAndAreValidUuids() {
		List<Document> assigned = ChunkIdentity.assign(SCOPE, "run", "a.md", Map.of(),
				IntStream.range(0, 20).mapToObj(i -> new Document("chunk " + i)).toList());

		assertThat(assigned).extracting(Document::getText)
			.containsExactlyElementsOf(IntStream.range(0, 20).mapToObj(i -> "chunk " + i).toList());
		assertThat(ids(assigned)).allSatisfy(id -> assertThat(java.util.UUID.fromString(id).version()).isEqualTo(3));
	}

	private static List<Document> chunks(String... texts) {
		return java.util.Arrays.stream(texts).map(Document::new).toList();
	}

	private static List<String> ids(List<Document> documents) {
		return documents.stream().map(Document::getId).toList();
	}

	@Test
	void aSourceIdThatIsNotValidUtf16CannotMakeAnId() {
		// "\uD800" would be encoded as "?" and give the same ids as a source called "?"
		assertThatIllegalArgumentException()
			.isThrownBy(() -> ChunkIdentity.assign(SCOPE, "run", "a\uD800", Map.of(), chunks("text")))
			.withMessageContaining("not valid UTF-16");
		assertThatIllegalArgumentException().isThrownBy(() -> ChunkIdentity.parentId(SCOPE, "a\uD800"))
			.withMessageContaining("not valid UTF-16");
	}

	@Test
	void aChunkThatIsNotValidUtf16CannotBeHashed() {
		// "\uD800" and "?" would otherwise get the same id and overwrite each other
		assertThatIllegalArgumentException()
			.isThrownBy(() -> ChunkIdentity.assign(SCOPE, "run", "a.md", Map.of(),
					List.of(new Document("fine"), new Document("bad \uD800 text"))))
			.withMessageContaining("Chunk 1 of source 'a.md' is not valid UTF-16");
	}

}
