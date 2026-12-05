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

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.util.MimeType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Tests for {@link MetadataHash}.
 *
 * @author Soby Chacko
 */
class MetadataHashTests {

	@Test
	void theOrderOfTheKeysDoesNotMatter() {
		Map<String, Object> ab = new LinkedHashMap<>();
		ab.put("a", "1");
		ab.put("b", Map.of("x", 1, "y", 2));
		Map<String, Object> ba = new LinkedHashMap<>();
		ba.put("b", Map.of("y", 2, "x", 1));
		ba.put("a", "1");

		assertThat(hash(ab)).isEqualTo(hash(ba));
	}

	// The ingestor overwrites these on every chunk, so a caller's value never reaches one
	@Test
	void keysTheIngestorOverwritesAreLeftOut() {
		String plain = hash(Map.of("team", "docs"));

		assertThat(hash(Map.of("team", "docs", "ingestion_run_id", "r1", "chunk_index", 3, "source_id", "x")))
			.isEqualTo(plain);
		assertThat(hash(Map.of("team", "docs", "source", "https://example.com/a"))).isNotEqualTo(plain);
	}

	@Test
	void theTypeOfAValueMatters() {
		assertThat(hash(Map.of("a", 1))).isNotEqualTo(hash(Map.of("a", "1")))
			.isNotEqualTo(hash(Map.of("a", 1L)))
			.isNotEqualTo(hash(Map.of("a", 1.0)));
	}

	@Test
	void valuesCannotRunIntoEachOther() {
		assertThat(hash(Map.of("a", List.of("x,y")))).isNotEqualTo(hash(Map.of("a", List.of("x", "y"))));
		assertThat(hash(Map.of("ab", "c"))).isNotEqualTo(hash(Map.of("a", "bc")));
	}

	@Test
	void theOrderOfAListMattersAndTheOrderOfASetDoesNot() {
		assertThat(hash(Map.of("a", List.of("x", "y")))).isNotEqualTo(hash(Map.of("a", List.of("y", "x"))));
		assertThat(hash(Map.of("a", new LinkedHashMap<>(Map.of("k", Set.of("x", "y", "z"))))))
			.isEqualTo(hash(Map.of("a", Map.of("k", Set.of("z", "y", "x")))));
	}

	@Test
	void anArrayDiffersFromAListAndByTheTypeOfItsMembers() {
		assertThat(hash(Map.of("a", new byte[] { 1, 2 }))).isNotEqualTo(hash(Map.of("a", List.of((byte) 1, (byte) 2))))
			.isNotEqualTo(hash(Map.of("a", new Byte[] { 1, 2 })));
		assertThat(hash(Map.of("a", new int[] { 1, 2 }))).isNotEqualTo(hash(Map.of("a", new long[] { 1, 2 })));
	}

	@Test
	void aListThatContainsItselfIsRefused() {
		List<Object> cyclic = new ArrayList<>();
		cyclic.add(cyclic);

		assertThatIllegalArgumentException().isThrownBy(() -> hash(Map.of("a", cyclic)))
			.withMessageContaining("Metadata 'a[0]' contains itself");
	}

	// The same list twice, side by side, is not a cycle
	@Test
	void aContainerUsedTwiceIsNotACycle() {
		List<String> shared = List.of("x");

		assertThat(hash(Map.of("a", shared, "b", shared)))
			.isEqualTo(hash(Map.of("a", List.of("x"), "b", List.of("x"))));
	}

	@Test
	void twoEqualArraysGiveTheSameHash() {
		assertThat(hash(Map.of("a", new int[] { 1, 2 }))).isEqualTo(hash(Map.of("a", new int[] { 1, 2 })))
			.isNotEqualTo(hash(Map.of("a", new int[] { 2, 1 })));
	}

	@Test
	void theContentTypeIsPartOfTheHash() {
		assertThat(hash(Map.of(), MimeType.valueOf("text/plain"))).isNotEqualTo(hash(Map.of(), null))
			.isNotEqualTo(hash(Map.of(), MimeType.valueOf("text/markdown")));
	}

	// Date's toString shows whole seconds only, so it can't tell these apart
	@Test
	void datesThatDifferByAMillisecondDiffer() {
		assertThat(hash(Map.of("at", new Date(0)))).isNotEqualTo(hash(Map.of("at", new Date(1))));
		assertThat(hash(Map.of("at", Instant.ofEpochMilli(0))))
			.isNotEqualTo(hash(Map.of("at", Instant.ofEpochMilli(1))));
	}

	@Test
	void numbersThatDifferInTheirLastBitDiffer() {
		assertThat(hash(Map.of("x", 0.1))).isNotEqualTo(hash(Map.of("x", Math.nextUp(0.1))));
		assertThat(hash(Map.of("x", 0.1f))).isNotEqualTo(hash(Map.of("x", Math.nextUp(0.1f))));
		assertThat(hash(Map.of("x", 0.0))).isNotEqualTo(hash(Map.of("x", -0.0)));
	}

	@Test
	void enumsUuidsAndJavaTimeValuesAreAccepted() {
		UUID id = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
		Map<String, Object> metadata = Map.of("kind", Thread.State.NEW, "id", id, "on", LocalDate.of(2026, 10, 27));

		assertThat(hash(metadata))
			.isEqualTo(hash(Map.of("kind", Thread.State.NEW, "id", id, "on", LocalDate.of(2026, 10, 27))))
			.isNotEqualTo(hash(Map.of("kind", Thread.State.RUNNABLE, "id", id, "on", LocalDate.of(2026, 10, 27))));
	}

	@Test
	void aValueOfAnotherTypeIsRefusedNamingWhereItSits() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> hash(Map.of("owner", Map.of("tags", List.of("a", new StringBuilder("b"))))))
			.withMessageContaining("Metadata 'owner.tags[1]'")
			.withMessageContaining("java.lang.StringBuilder");
		assertThatIllegalArgumentException().isThrownBy(() -> hash(Map.of("at", new Timestamp(0))))
			.withMessageContaining("java.sql.Timestamp");
	}

	@Test
	void aKeyThatIsNotTextIsRefused() {
		assertThatIllegalArgumentException().isThrownBy(() -> hash(Map.of("owner", Map.of(1, "a"))))
			.withMessageContaining("Metadata 'owner' has a key of type java.lang.Integer");
	}

	// Half of a surrogate pair turns into "?" as UTF-8, and would hash like a real one
	@Test
	void textWithAnUnpairedSurrogateIsRefused() {
		assertThatIllegalArgumentException().isThrownBy(() -> hash(Map.of("a", "x\uD800")))
			.withMessageContaining("Metadata 'a' is not valid UTF-16");
		assertThatIllegalArgumentException().isThrownBy(() -> hash(Map.of("x\uD800", "a")))
			.withMessageContaining("not valid UTF-16");
	}

	// The hash is stored with every source, so a change to it writes every source again
	@Test
	void theHashOfNoMetadataIsPinned() {
		assertThat(hash(Map.of())).isEqualTo("96b57e0bf91824ddc0d72e33bd00129cafe4bf361cf2ddabf7eb77aad8fbec89");
	}

	private static String hash(Map<String, Object> metadata) {
		return hash(metadata, null);
	}

	private static String hash(Map<String, Object> metadata, @Nullable MimeType contentType) {
		return MetadataHash
			.of(new DocumentSource(new ByteArrayResource(new byte[0]), "a.txt", null, contentType, metadata));
	}

}
