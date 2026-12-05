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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Tests for {@link ParsedDocument} and {@link Block}.
 *
 * @author Soby Chacko
 */
class ParsedDocumentTests {

	@Test
	void textJoinsBlocksWithABlankLine() {
		ParsedDocument document = new ParsedDocument("install.md", "abc123",
				List.of(Block.of(BlockType.HEADING, "Install"),
						new Block(BlockType.PARAGRAPH, "Run the installer.", List.of("Install"))),
				Map.of());

		assertThat(document.text()).isEqualTo("Install\n\nRun the installer.");
	}

	@Test
	void textOfAnEmptyDocumentIsEmpty() {
		assertThat(new ParsedDocument("empty.md", "abc123", List.of(), Map.of()).text()).isEmpty();
	}

	@Test
	void copiesBlocks() {
		List<Block> blocks = new ArrayList<>(List.of(Block.of(BlockType.PARAGRAPH, "one")));
		ParsedDocument document = new ParsedDocument("a.md", "abc123", blocks, Map.of());

		blocks.add(Block.of(BlockType.PARAGRAPH, "two"));

		assertThat(document.blocks()).hasSize(1);
	}

	@Test
	void rejectsBlankContentHash() {
		assertThatIllegalArgumentException().isThrownBy(() -> new ParsedDocument("a.md", "", List.of(), Map.of()))
			.withMessage("contentHash must not be blank");
	}

	@Test
	void blockCopiesTheHeadingPath() {
		List<String> headingPath = new ArrayList<>(List.of("Install"));
		Block block = new Block(BlockType.PARAGRAPH, "text", headingPath);

		headingPath.add("Linux");

		assertThat(block.headingPath()).containsExactly("Install");
	}

	@Test
	void blockOfSitsUnderNoHeading() {
		assertThat(Block.of(BlockType.CODE, "ls -la").headingPath()).isEmpty();
	}

}
