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

package org.springframework.ai.ingestion.parsing;

import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.core.io.ByteArrayResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests for {@link SourceText}.
 *
 * @author Soby Chacko
 */
class SourceTextTests {

	@Test
	void theByteOrderMarkIsDroppedFromTheTextButHashedWithTheBytes() {
		byte[] bytes = ((char) 0xFEFF + "Hello").getBytes(StandardCharsets.UTF_8);

		SourceText read = SourceText.read(source(bytes), StandardCharsets.UTF_8);

		assertThat(read.text()).isEqualTo("Hello");
		assertThat(read.contentHash()).isEqualTo(ContentHashing.sha256(bytes));
	}

	@Test
	void bytesThatAreNotValidInTheCharsetFailAndNameTheSource() {
		byte[] bytes = { 'a', (byte) 0xC3 };

		assertThatThrownBy(() -> SourceText.read(source(bytes), StandardCharsets.UTF_8))
			.isInstanceOf(UncheckedIOException.class)
			.hasMessageContaining("docs/a.txt");
	}

	private static DocumentSource source(byte[] bytes) {
		return DocumentSource.of(new ByteArrayResource(bytes), "docs/a.txt");
	}

}
