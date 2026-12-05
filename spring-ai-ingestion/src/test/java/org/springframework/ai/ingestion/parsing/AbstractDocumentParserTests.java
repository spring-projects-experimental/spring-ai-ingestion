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
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import org.springframework.ai.ingestion.Fingerprintable;
import org.springframework.ai.ingestion.IngestionMetadata;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.Resource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests every {@link DocumentParser} should pass. Extend it and say how to create the
 * parser, a source it supports, and content in the parser's format.
 * <p>
 * The tests check what safe re-runs depend on: the same bytes always give the same
 * result, the content hash is the SHA-256 of the raw bytes, and the stream is closed.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public abstract class AbstractDocumentParserTests {

	private static final String NON_ASCII = "café 日本語 ñ";

	/**
	 * Create the parser under test.
	 * @return the parser
	 */
	protected abstract DocumentParser createParser();

	/**
	 * Create a source the parser supports, reading from the given resource.
	 * @param resource where the content comes from
	 * @return the source
	 */
	protected abstract DocumentSource sourceOf(Resource resource);

	/**
	 * Create content in the parser's format that contains the given text.
	 * @param text text to include, possibly with non-ASCII characters
	 * @return the content bytes
	 */
	protected abstract byte[] contentContaining(String text);

	@Test
	void sameInputGivesAnEqualResult() {
		DocumentParser parser = createParser();
		byte[] content = contentContaining("Install the tool.");

		ParsedDocument first = parser.parse(sourceOf(new TrackingResource(content)));
		ParsedDocument second = parser.parse(sourceOf(new TrackingResource(content)));

		assertThat(second).isEqualTo(first);
	}

	@Test
	void streamIsClosed() {
		TrackingResource resource = new TrackingResource(contentContaining("Install the tool."));

		createParser().parse(sourceOf(resource));

		assertThat(resource.closed()).isTrue();
	}

	@Test
	void streamIsClosedWhenReadingFails() {
		TrackingResource resource = TrackingResource.failingAfterFirstRead(contentContaining("Install the tool."));
		DocumentParser parser = createParser();
		DocumentSource source = sourceOf(resource);

		assertThatThrownBy(() -> parser.parse(source)).rootCause().isSameAs(resource.failure());

		assertThat(resource.closed()).isTrue();
	}

	@Test
	void metadataIsAlwaysSet() {
		DocumentSource source = sourceOf(new TrackingResource(contentContaining("Install the tool.")));

		ParsedDocument document = createParser().parse(source);

		assertThat(document.sourceId()).isEqualTo(source.sourceId());
		assertThat(document.metadata()).containsKey(IngestionMetadata.CONTENT_TYPE.value());
	}

	@Test
	void nonAsciiTextRoundTrips() {
		assertThat(parse(contentContaining(NON_ASCII)).text()).contains(NON_ASCII);
	}

	@Test
	void hashIsTheSha256OfTheBytes() {
		byte[] content = contentContaining(NON_ASCII);

		assertThat(parse(content).contentHash()).isEqualTo(ContentHashing.sha256(content));
	}

	@Test
	void supportsItsOwnSource() {
		assertThat(createParser().supports(sourceOf(new TrackingResource(contentContaining("x"))))).isTrue();
	}

	@Test
	void twoParsersMadeAlikeHaveTheSameFingerprint() {
		DocumentParser parser = createParser();
		Assumptions.assumeTrue(parser instanceof Fingerprintable, "the parser has no fingerprint");

		String fingerprint = ((Fingerprintable) parser).fingerprint();

		assertThat(fingerprint).isNotBlank().isEqualTo(((Fingerprintable) createParser()).fingerprint());
	}

	private ParsedDocument parse(byte[] content) {
		return createParser().parse(sourceOf(new TrackingResource(content)));
	}

	/**
	 * A resource that can be opened only once and remembers whether its stream was
	 * closed. It can also be told to fail on the second read.
	 */
	protected static final class TrackingResource extends AbstractResource {

		private final byte[] content;

		private final boolean failAfterFirstRead;

		private final IOException failure = new IOException("disk failure");

		private final AtomicBoolean closed = new AtomicBoolean();

		private final AtomicBoolean opened = new AtomicBoolean();

		public TrackingResource(byte[] content) {
			this(content, false);
		}

		private TrackingResource(byte[] content, boolean failAfterFirstRead) {
			this.content = content;
			this.failAfterFirstRead = failAfterFirstRead;
		}

		static TrackingResource failingAfterFirstRead(byte[] content) {
			return new TrackingResource(content, true);
		}

		public boolean closed() {
			return this.closed.get();
		}

		IOException failure() {
			return this.failure;
		}

		@Override
		public String getDescription() {
			return "tracking resource";
		}

		@Override
		public InputStream getInputStream() {
			if (!this.opened.compareAndSet(false, true)) {
				throw new IllegalStateException("resource was already opened");
			}
			return new FilterInputStream(new ByteArrayInputStream(this.content)) {

				private int reads;

				@Override
				public int read() throws IOException {
					failIfDue();
					return super.read();
				}

				@Override
				public int read(byte[] buffer, int offset, int length) throws IOException {
					failIfDue();
					return super.read(buffer, offset, Math.min(length, 4));
				}

				// Fails on every read after the first, so some bytes were already
				// delivered
				private void failIfDue() throws IOException {
					if (TrackingResource.this.failAfterFirstRead && this.reads++ > 0) {
						throw TrackingResource.this.failure;
					}
				}

				@Override
				public void close() throws IOException {
					TrackingResource.this.closed.set(true);
					super.close();
				}

			};
		}

		@Override
		public String toString() {
			return new String(this.content, StandardCharsets.UTF_8);
		}

	}

}
