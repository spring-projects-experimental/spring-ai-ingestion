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

package org.springframework.ai.ingestion.source;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.util.MimeType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Tests for {@link DocumentSource}.
 *
 * @author Soby Chacko
 */
class DocumentSourceTests {

	private final Resource resource = new ByteArrayResource("# Install".getBytes());

	@Test
	void ofSetsOnlyResourceAndSourceId() {
		DocumentSource source = DocumentSource.of(this.resource, "docs/install.md");

		assertThat(source.resource()).isSameAs(this.resource);
		assertThat(source.sourceId()).isEqualTo("docs/install.md");
		assertThat(source.version()).isNull();
		assertThat(source.contentType()).isNull();
		assertThat(source.metadata()).isEmpty();
	}

	@Test
	void keepsVersionContentTypeAndMetadata() {
		DocumentSource source = new DocumentSource(this.resource, "docs/install.md", "1700000000000-9",
				MimeType.valueOf("text/markdown"), Map.of("team", "docs"));

		assertThat(source.version()).isEqualTo("1700000000000-9");
		assertThat(source.contentType()).isEqualTo(MimeType.valueOf("text/markdown"));
		assertThat(source.metadata()).containsExactly(Map.entry("team", "docs"));
	}

	@Test
	void copiesMetadata() {
		Map<String, Object> metadata = new HashMap<>(Map.of("team", "docs"));
		DocumentSource source = new DocumentSource(this.resource, "docs/install.md", null, null, metadata);

		metadata.put("team", "changed");

		assertThat(source.metadata()).containsExactly(Map.entry("team", "docs"));
	}

	@Test
	void rejectsBlankSourceId() {
		assertThatIllegalArgumentException().isThrownBy(() -> DocumentSource.of(this.resource, " "))
			.withMessage("sourceId must not be blank");
	}

	@Test
	void anUnpairedSurrogateInTheSourceIdIsRejectedBecauseItWouldBecomeAQuestionMarkInTheIds() {
		assertThatIllegalArgumentException()
			.isThrownBy(
					() -> DocumentSource.of(new org.springframework.core.io.ByteArrayResource(new byte[0]), "a\uD800b"))
			.withMessageContaining("not valid UTF-16")
			.withMessageContaining("index 1");
		assertThat(
				DocumentSource.of(new org.springframework.core.io.ByteArrayResource(new byte[0]), "😀.txt").sourceId())
			.isEqualTo("😀.txt");
	}

}
