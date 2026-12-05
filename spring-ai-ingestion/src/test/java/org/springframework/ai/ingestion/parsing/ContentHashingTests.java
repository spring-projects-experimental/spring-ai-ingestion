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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link ContentHashing}.
 *
 * @author Soby Chacko
 */
class ContentHashingTests {

	@Test
	void sha256AsLowercaseHex() {
		// the SHA-256 test vector for "abc" from FIPS 180-2
		assertThat(ContentHashing.sha256("abc".getBytes(StandardCharsets.US_ASCII)))
			.isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
	}

	@Test
	void differentContentGivesADifferentHash() {
		assertThat(ContentHashing.sha256("# Install".getBytes(StandardCharsets.UTF_8)))
			.isNotEqualTo(ContentHashing.sha256("# Install!".getBytes(StandardCharsets.UTF_8)));
	}

	@Test
	void streamHashEqualsTheHashOfTheBytes() throws IOException {
		byte[] content = "café ".repeat(10_000).getBytes(StandardCharsets.UTF_8);

		try (DigestInputStream in = ContentHashing.sha256Stream(new ByteArrayInputStream(content))) {
			assertThat(in.readAllBytes()).isEqualTo(content);
			assertThat(ContentHashing.hexDigest(in)).isEqualTo(ContentHashing.sha256(content));
		}
	}

}
