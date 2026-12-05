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
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.util.MimeType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests for {@link TextDocumentParser}.
 *
 * @author Soby Chacko
 */
class TextDocumentParserTests extends AbstractDocumentParserTests {

	@Override
	protected DocumentParser createParser() {
		return new TextDocumentParser();
	}

	@Override
	protected DocumentSource sourceOf(Resource resource) {
		return DocumentSource.of(resource, "docs/guide.txt");
	}

	@Override
	protected byte[] contentContaining(String text) {
		return text.getBytes(StandardCharsets.UTF_8);
	}

	// Fingerprints are stored with every source, so a change to one re-indexes everything
	@Test
	void fingerprintNamesTheCharset() {
		assertThat(new TextDocumentParser().fingerprint()).isEqualTo("TextDocumentParser/1{charset=UTF-8}");
		assertThat(new TextDocumentParser(StandardCharsets.ISO_8859_1).fingerprint())
			.isEqualTo("TextDocumentParser/1{charset=ISO-8859-1}");
	}

	@Test
	void oneParagraphBlockPerBlankLineSeparatedParagraph() {
		ParsedDocument document = parse("First line\nsecond line\n\nSecond paragraph\n\n\n  \nThird");

		assertThat(document.blocks()).containsExactly(Block.of(BlockType.PARAGRAPH, "First line\nsecond line"),
				Block.of(BlockType.PARAGRAPH, "Second paragraph"), Block.of(BlockType.PARAGRAPH, "Third"));
	}

	@Test
	void lineEndingsAreNormalized() {
		assertThat(parse("One\r\ntwo\r\n\r\nThree").blocks()).extracting(Block::text)
			.containsExactly("One\ntwo", "Three");
	}

	@Test
	void longRunsOfBlankLinesDoNotOverflowTheStack() {
		ParsedDocument document = parse("A" + "\n ".repeat(100_000) + "B");

		assertThat(document.blocks()).extracting(Block::text).containsExactly("A", "B");
	}

	@Test
	void invalidBytesFailTheParseAndCloseTheStream() {
		byte[] truncated = { 'o', 'k', (byte) 0xE6, (byte) 0x97 };
		TrackingResource resource = new TrackingResource(truncated);
		DocumentSource source = sourceOf(resource);

		assertThatThrownBy(() -> createParser().parse(source)).isInstanceOf(UncheckedIOException.class)
			.hasMessageContaining("docs/guide.txt");

		assertThat(resource.closed()).isTrue();
	}

	@Test
	void emptyContentGivesNoBlocks() {
		assertThat(parse("").blocks()).isEmpty();
		assertThat(parse("  \n\n ").blocks()).isEmpty();
	}

	@Test
	void byteOrderMarkIsDropped() {
		assertThat(parse((char) 0xFEFF + "Hello").text()).isEqualTo("Hello");
	}

	@Test
	void charsetOption() {
		byte[] latin1 = "café".getBytes(StandardCharsets.ISO_8859_1);
		DocumentSource source = DocumentSource.of(new ByteArrayResource(latin1), "a.txt");

		ParsedDocument document = new TextDocumentParser(StandardCharsets.ISO_8859_1).parse(source);

		assertThat(document.text()).isEqualTo("café");
		assertThat(document.contentHash()).isEqualTo(ContentHashing.sha256(latin1));
	}

	@Test
	void declaredContentTypeIsKept() {
		DocumentSource source = new DocumentSource(new ByteArrayResource(new byte[0]), "notes.md", null,
				MimeType.valueOf("text/markdown"), Map.of());

		assertThat(createParser().parse(source).metadata()).containsEntry("content_type", "text/markdown");
	}

	@Test
	void readerContentTypeMetadataWins() {
		DocumentSource source = new DocumentSource(new ByteArrayResource(new byte[0]), "a.txt", null, null,
				Map.of("content_type", "text/x-custom"));

		assertThat(createParser().parse(source).metadata()).containsEntry("content_type", "text/x-custom");
	}

	@Test
	void extensionIsOnlyConsultedWhenTheDeclaredTypeIsMissingOrGeneric() {
		DocumentParser parser = createParser();
		Resource empty = new ByteArrayResource(new byte[0]);

		assertThat(parser
			.supports(new DocumentSource(empty, "guide.txt", null, MimeType.valueOf("text/markdown"), Map.of())))
			.isFalse();
		assertThat(parser.supports(
				new DocumentSource(empty, "guide.txt", null, MimeType.valueOf("application/octet-stream"), Map.of())))
			.isTrue();
		assertThat(parser.supports(
				new DocumentSource(empty, "guide.pdf", null, MimeType.valueOf("application/octet-stream"), Map.of())))
			.isFalse();
	}

	@Test
	void supportsByDeclaredTypeThenByExtension() {
		DocumentParser parser = createParser();
		Resource empty = new ByteArrayResource(new byte[0]);

		assertThat(
				parser.supports(new DocumentSource(empty, "data.bin", null, MimeType.valueOf("text/plain"), Map.of())))
			.isTrue();
		assertThat(parser.supports(DocumentSource.of(empty, "notes.TXT"))).isTrue();
		assertThat(parser.supports(DocumentSource.of(empty, "notes.pdf"))).isFalse();
		assertThat(parser.supports(DocumentSource.of(empty, "README"))).isFalse();
		assertThat(parser.supportedMediaTypes()).isEqualTo(List.of(MimeType.valueOf("text/plain")));
	}

	private ParsedDocument parse(String text) {
		return createParser().parse(sourceOf(new ByteArrayResource(text.getBytes(StandardCharsets.UTF_8))));
	}

}
