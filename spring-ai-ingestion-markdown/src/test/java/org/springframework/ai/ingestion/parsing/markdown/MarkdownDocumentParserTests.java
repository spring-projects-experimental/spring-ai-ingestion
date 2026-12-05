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

package org.springframework.ai.ingestion.parsing.markdown;

import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import org.springframework.ai.ingestion.parsing.AbstractDocumentParserTests;
import org.springframework.ai.ingestion.parsing.Block;
import org.springframework.ai.ingestion.parsing.BlockType;
import org.springframework.ai.ingestion.parsing.DocumentParser;
import org.springframework.ai.ingestion.parsing.ParsedDocument;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.util.MimeType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Tests for {@link MarkdownDocumentParser}.
 *
 * @author Soby Chacko
 */
class MarkdownDocumentParserTests extends AbstractDocumentParserTests {

	@Override
	protected DocumentParser createParser() {
		return new MarkdownDocumentParser();
	}

	@Override
	protected DocumentSource sourceOf(Resource resource) {
		return DocumentSource.of(resource, "docs/guide.md");
	}

	@Override
	protected byte[] contentContaining(String text) {
		return ("# Guide\n\n" + text + "\n").getBytes(StandardCharsets.UTF_8);
	}

	// Fingerprints are stored with every source, so a change to one re-indexes everything
	@Test
	void fingerprintIsPinned() {
		assertThat(new MarkdownDocumentParser().fingerprint()).isEqualTo("MarkdownDocumentParser/1{}");
	}

	@Test
	void headingsAreBlocksAndBlocksCarryTheHeadingsAboveThem() {
		ParsedDocument document = parse("""
				Intro text.

				# Install

				Pick a platform.

				## Linux

				Run the script.

				## macOS

				Use brew.

				# Usage

				Call it.
				""");

		assertThat(document.blocks()).containsExactly(Block.of(BlockType.PARAGRAPH, "Intro text."),
				block(BlockType.HEADING, "Install", "Install"),
				block(BlockType.PARAGRAPH, "Pick a platform.", "Install"),
				block(BlockType.HEADING, "Linux", "Install", "Linux"),
				block(BlockType.PARAGRAPH, "Run the script.", "Install", "Linux"),
				block(BlockType.HEADING, "macOS", "Install", "macOS"),
				block(BlockType.PARAGRAPH, "Use brew.", "Install", "macOS"), block(BlockType.HEADING, "Usage", "Usage"),
				block(BlockType.PARAGRAPH, "Call it.", "Usage"));
	}

	@Test
	void skippedHeadingLevelsDoNotLeaveGaps() {
		ParsedDocument document = parse("# One\n\n### Three\n\ntext\n");

		assertThat(document.blocks()).last().isEqualTo(block(BlockType.PARAGRAPH, "text", "One", "Three"));
	}

	@Test
	void aNewHeadingClosesEveryHeadingAtItsLevelOrDeeper() {
		assertThat(parse("# A\n\n### B\n\n### C\n\ntext\n").blocks()).last()
			.isEqualTo(block(BlockType.PARAGRAPH, "text", "A", "C"));
		assertThat(parse("### A\n\n## B\n\ntext\n").blocks()).last().isEqualTo(block(BlockType.PARAGRAPH, "text", "B"));
	}

	@Test
	void headingInsideAQuoteOnlyAppliesInsideIt() {
		ParsedDocument document = parse("# A\n\n> ## Q\n>\n> inside\n\noutside\n");

		assertThat(document.blocks()).extracting(Block::text, Block::headingPath)
			.containsExactly(tuple("A", List.of("A")), tuple("Q", List.of("A", "Q")),
					tuple("inside", List.of("A", "Q")), tuple("outside", List.of("A")));
	}

	@Test
	void headingInsideAListItemOnlyAppliesInsideIt() {
		ParsedDocument document = parse("# Top\n\n- item\n\n  ## Inner\n\n  body\n\nafter\n");

		assertThat(document.blocks()).extracting(Block::text, Block::headingPath)
			.containsExactly(tuple("Top", List.of("Top")), tuple("item", List.of("Top")),
					tuple("Inner", List.of("Top", "Inner")), tuple("body", List.of("Top", "Inner")),
					tuple("after", List.of("Top")));
	}

	@Test
	void listItemContentStaysInSourceOrder() {
		ParsedDocument document = parse("- before\n\n  ```\n  command\n  ```\n\n  after\n");

		assertThat(document.blocks()).extracting(Block::type, Block::text)
			.containsExactly(tuple(BlockType.LIST_ITEM, "before"), tuple(BlockType.CODE, "command"),
					tuple(BlockType.LIST_ITEM, "after"));
	}

	@Test
	void adjacentParagraphsOfOneListItemAreOneBlock() {
		ParsedDocument document = parse("- first\n\n  second\n");

		assertThat(document.blocks()).containsExactly(Block.of(BlockType.LIST_ITEM, "first\nsecond"));
	}

	@Test
	void deeplyNestedListsDoNotOverflowTheStack() {
		assertThat(parse("- ".repeat(5_000) + "word").blocks()).containsExactly(Block.of(BlockType.LIST_ITEM, "word"));
	}

	@Test
	void deeplyNestedQuotesDoNotOverflowTheStack() {
		assertThat(parse("> ".repeat(50_000) + "word").blocks()).containsExactly(Block.of(BlockType.PARAGRAPH, "word"));
	}

	// Whether the markdown library overflows depends on the JVM's stack size, so both
	// outcomes are fine: it parses, or it fails with a clear error naming the source
	@Test
	void veryDeepInlineNestingEitherParsesOrFailsWithTheSourceName() {
		DocumentSource source = sourceOf(new ByteArrayResource(
				("*a ".repeat(20_000) + "x" + "*".repeat(20_000)).getBytes(StandardCharsets.UTF_8)));

		Throwable failure = catchThrowable(() -> {
			ParsedDocument document = createParser().parse(source);
			assertThat(document.blocks()).extracting(Block::type).containsExactly(BlockType.PARAGRAPH);
		});

		if (failure != null) {
			assertThat(failure).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("docs/guide.md")
				.hasMessageContaining("nested too deeply")
				.hasCauseInstanceOf(StackOverflowError.class);
		}
	}

	@Test
	void fencedCodeBlocksStayWhole() {
		ParsedDocument document = parse("""
				# Run

				```sh
				mvn clean install

				# not a heading
				```
				""");

		assertThat(document.blocks()).contains(block(BlockType.CODE, "mvn clean install\n\n# not a heading", "Run"));
		assertThat(document.blocks()).hasSize(2);
	}

	@Test
	void indentedCodeBlocksAreCode() {
		ParsedDocument document = parse("Example:\n\n    int x = 1;\n");

		assertThat(document.blocks()).extracting(Block::type).containsExactly(BlockType.PARAGRAPH, BlockType.CODE);
		assertThat(document.blocks().get(1).text()).isEqualTo("int x = 1;");
	}

	@Test
	void listItemsAreBlocksAndNestedItemsFollowTheirParent() {
		// built with explicit line breaks: the nested item needs two leading spaces
		ParsedDocument document = parse("# Steps\n\n- first\n  - nested\n- second\n\n1. one\n2. two\n");

		assertThat(document.blocks()).extracting(Block::type, Block::text)
			.containsExactly(tuple(BlockType.HEADING, "Steps"), tuple(BlockType.LIST_ITEM, "first"),
					tuple(BlockType.LIST_ITEM, "nested"), tuple(BlockType.LIST_ITEM, "second"),
					tuple(BlockType.LIST_ITEM, "one"), tuple(BlockType.LIST_ITEM, "two"));
		assertThat(document.blocks()).allSatisfy(b -> assertThat(b.headingPath()).containsExactly("Steps"));
	}

	@Test
	void markupIsStrippedFromText() {
		ParsedDocument document = parse(
				"Use **bold**, *italic*, `code` and [a link](https://example.com).\nSecond line wraps.\n");

		assertThat(document.text()).isEqualTo("Use bold, italic, code and a link. Second line wraps.");
	}

	@Test
	void hardLineBreakBecomesANewline() {
		assertThat(parse("first  \nsecond\n").text()).isEqualTo("first\nsecond");
	}

	@Test
	void textInsideBlockQuotesIsKept() {
		assertThat(parse("> quoted words\n").blocks()).containsExactly(Block.of(BlockType.PARAGRAPH, "quoted words"));
	}

	@Test
	void frontMatterIsOrdinaryMarkdownSoItBecomesAHeading() {
		ParsedDocument document = parse("---\ntitle: Guide\n---\n\n# Hello\n");

		assertThat(document.blocks()).extracting(Block::type, Block::text)
			.containsExactly(tuple(BlockType.HEADING, "title: Guide"), tuple(BlockType.HEADING, "Hello"));
	}

	@Test
	void htmlBlocksAreLeftOut() {
		assertThat(parse("<div>hidden</div>\n\nshown\n").text()).isEqualTo("shown");
	}

	@Test
	void windowsLineEndingsGiveTheSameBlocks() {
		assertThat(parse("# A\r\n\r\ntext\r\n").blocks()).isEqualTo(parse("# A\n\ntext\n").blocks());
	}

	@Test
	void emptyContentGivesNoBlocks() {
		assertThat(parse("").blocks()).isEmpty();
		assertThat(parse("  \n\n").blocks()).isEmpty();
	}

	@Test
	void byteOrderMarkIsDropped() {
		assertThat(parse((char) 0xFEFF + "# Title\n").blocks().get(0).text()).isEqualTo("Title");
	}

	@Test
	void invalidBytesFailTheParse() {
		DocumentSource source = sourceOf(new ByteArrayResource(new byte[] { '#', ' ', (byte) 0xE6, (byte) 0x97 }));

		assertThatThrownBy(() -> createParser().parse(source)).isInstanceOf(UncheckedIOException.class)
			.hasMessageContaining("docs/guide.md");
	}

	@Test
	void supportsMarkdownByTypeOrExtension() {
		DocumentParser parser = createParser();
		Resource empty = new ByteArrayResource(new byte[0]);

		assertThat(parser.supports(DocumentSource.of(empty, "README.md"))).isTrue();
		assertThat(parser.supports(DocumentSource.of(empty, "notes.markdown"))).isTrue();
		assertThat(parser.supports(new DocumentSource(empty, "x", null, MimeType.valueOf("text/markdown"), Map.of())))
			.isTrue();
		assertThat(parser.supports(DocumentSource.of(empty, "notes.txt"))).isFalse();
	}

	@Test
	void metadataKeepsTheDeclaredContentType() {
		DocumentSource source = new DocumentSource(new ByteArrayResource(new byte[0]), "a.md", null,
				MimeType.valueOf("text/markdown"), Map.of());

		assertThat(createParser().parse(source).metadata()).containsEntry("content_type", "text/markdown");
	}

	private ParsedDocument parse(String markdown) {
		return createParser().parse(sourceOf(new ByteArrayResource(markdown.getBytes(StandardCharsets.UTF_8))));
	}

	private static Block block(BlockType type, String text, String... headingPath) {
		return new Block(type, text, List.of(headingPath));
	}

}
