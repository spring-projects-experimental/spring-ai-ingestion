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

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.ai.ingestion.Fingerprintable;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.util.MimeType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * Tests for {@link CompositeDocumentParser}.
 *
 * @author Soby Chacko
 */
class CompositeDocumentParserTests {

	private static final MimeType MARKDOWN = MimeType.valueOf("text/markdown");

	@Test
	void firstSupportingParserWins() {
		CompositeDocumentParser parser = new CompositeDocumentParser(
				List.of(new StubParser("markdown", MARKDOWN), new TextDocumentParser()));

		assertThat(parser.parse(source("a.md")).metadata()).containsEntry("parsed_by", "markdown");
		assertThat(parser.parse(source("a.txt")).blocks()).extracting(Block::text).containsExactly("hello");
	}

	@Test
	void fallbackHandlesWhatNoParserClaims() {
		CompositeDocumentParser parser = new CompositeDocumentParser(List.of(new TextDocumentParser()),
				new StubParser("fallback", MimeType.valueOf("*/*")));

		assertThat(parser.parse(source("a.pdf")).metadata()).containsEntry("parsed_by", "fallback");
		assertThat(parser.supports(source("a.pdf"))).isTrue();
	}

	@Test
	void unsupportedSourceNamesTheSource() {
		CompositeDocumentParser parser = new CompositeDocumentParser(List.of(new TextDocumentParser()));

		assertThat(parser.supports(source("docs/a.pdf"))).isFalse();
		assertThatIllegalArgumentException().isThrownBy(() -> parser.parse(source("docs/a.pdf")))
			.withMessageContaining("docs/a.pdf");
	}

	@Test
	void supportedMediaTypesAreTheUnionWithoutDuplicates() {
		CompositeDocumentParser parser = new CompositeDocumentParser(
				List.of(new StubParser("markdown", MARKDOWN), new TextDocumentParser(), new TextDocumentParser()));

		assertThat(parser.supportedMediaTypes()).containsExactly(MARKDOWN, MimeType.valueOf("text/plain"));
	}

	@Test
	void fallbackTypesAreAdvertised() {
		CompositeDocumentParser parser = new CompositeDocumentParser(List.of(), new TextDocumentParser());

		assertThat(parser.supportedMediaTypes()).containsExactly(MimeType.valueOf("text/plain"));
	}

	@Test
	void fingerprintListsTheParsersInOrderAndTheFallback() {
		TextDocumentParser utf8 = new TextDocumentParser();
		TextDocumentParser latin1 = new TextDocumentParser(StandardCharsets.ISO_8859_1);

		assertThat(new CompositeDocumentParser(List.of(utf8, latin1)).fingerprint())
			.isEqualTo("CompositeDocumentParser/1{parsers=[35:TextDocumentParser/1{charset=UTF-8},"
					+ "40:TextDocumentParser/1{charset=ISO-8859-1}],fallback=none}");
		assertThat(new CompositeDocumentParser(List.of(latin1, utf8)).fingerprint())
			.isNotEqualTo(new CompositeDocumentParser(List.of(utf8, latin1)).fingerprint());
		assertThat(new CompositeDocumentParser(List.of(), utf8).fingerprint())
			.isEqualTo("CompositeDocumentParser/1{parsers=[],fallback=35:TextDocumentParser/1{charset=UTF-8}}");
	}

	@Test
	void aCommaInsideAFingerprintCannotPassForTwoParsers() {
		CompositeDocumentParser two = new CompositeDocumentParser(
				List.of(new FingerprintedStub("A/1{}"), new FingerprintedStub("B/1{}")));
		CompositeDocumentParser one = new CompositeDocumentParser(List.of(new FingerprintedStub("A/1{},B/1{}")));

		assertThat(two.fingerprint()).isNotEqualTo(one.fingerprint());
	}

	@Test
	void aFallbackWhoseFingerprintIsNoneDiffersFromNoFallback() {
		CompositeDocumentParser withFallback = new CompositeDocumentParser(List.of(), new FingerprintedStub("none"));
		CompositeDocumentParser withoutFallback = new CompositeDocumentParser(List.of());

		assertThat(withFallback.fingerprint()).isNotEqualTo(withoutFallback.fingerprint());
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { " " })
	void aBlankFingerprintOfAParserIsRejected(String fingerprint) {
		CompositeDocumentParser parser = new CompositeDocumentParser(List.of(new FingerprintedStub(fingerprint)));

		assertThatIllegalStateException().isThrownBy(parser::fingerprint)
			.withMessageContaining(FingerprintedStub.class.getName())
			.withMessageContaining("blank fingerprint");
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { " " })
	void aBlankFingerprintOfTheFallbackIsRejected(String fingerprint) {
		CompositeDocumentParser parser = new CompositeDocumentParser(List.of(new TextDocumentParser()),
				new FingerprintedStub(fingerprint));

		assertThatIllegalStateException().isThrownBy(parser::fingerprint)
			.withMessageContaining(FingerprintedStub.class.getName())
			.withMessageContaining("blank fingerprint");
	}

	@Test
	void fingerprintFailsWhenAParserHasNone() {
		CompositeDocumentParser parser = new CompositeDocumentParser(
				List.of(new TextDocumentParser(), new StubParser("markdown", MARKDOWN)));

		assertThatIllegalStateException().isThrownBy(parser::fingerprint)
			.withMessageContaining(StubParser.class.getName());
	}

	private static DocumentSource source(String sourceId) {
		return DocumentSource.of(new ByteArrayResource("hello".getBytes()), sourceId);
	}

	// Its fingerprint is whatever the test gives it, null included
	private static final class FingerprintedStub implements DocumentParser, Fingerprintable {

		private final @Nullable String fingerprint;

		FingerprintedStub(@Nullable String fingerprint) {
			this.fingerprint = fingerprint;
		}

		@Override
		@SuppressWarnings("NullAway")
		public String fingerprint() {
			return this.fingerprint;
		}

		@Override
		public ParsedDocument parse(DocumentSource source) {
			throw new UnsupportedOperationException();
		}

		@Override
		public List<MimeType> supportedMediaTypes() {
			return List.of(MARKDOWN);
		}

	}

	private record StubParser(String name, MimeType type) implements DocumentParser {

		@Override
		public ParsedDocument parse(DocumentSource source) {
			return new ParsedDocument(source.sourceId(), "hash", List.of(), Map.of("parsed_by", this.name));
		}

		@Override
		public List<MimeType> supportedMediaTypes() {
			return List.of(this.type);
		}

	}

}
