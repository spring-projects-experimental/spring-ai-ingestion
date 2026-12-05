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

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;

import org.springframework.ai.ingestion.Fingerprintable;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.util.Assert;
import org.springframework.util.MimeType;
import org.springframework.util.StringUtils;

/**
 * Picks the right parser for each source, so one ingestion can read a folder that mixes
 * file types. The first parser that supports a source is used. An optional fallback
 * handles anything no parser claims.
 * <p>
 * Its fingerprint is made of the fingerprints of its parsers, in order, and the
 * fallback's, each with its length in front, so no two sets of parsers can give the same
 * one. It can only give one if each of them can.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public final class CompositeDocumentParser implements DocumentParser, Fingerprintable {

	// Raise when the same parsers would pick or combine differently
	private static final int VERSION = 1;

	private final List<DocumentParser> parsers;

	private final @Nullable DocumentParser fallback;

	/**
	 * Create a composite without a fallback. Sources no parser supports are rejected.
	 * @param parsers the parsers to try, in order
	 */
	public CompositeDocumentParser(List<DocumentParser> parsers) {
		this(parsers, null);
	}

	/**
	 * Create a composite.
	 * @param parsers the parsers to try, in order
	 * @param fallback the parser for sources no other parser supports, or {@code null}
	 */
	public CompositeDocumentParser(List<DocumentParser> parsers, @Nullable DocumentParser fallback) {
		Assert.notNull(parsers, "parsers must not be null");
		Assert.noNullElements(parsers, "parsers must not contain null elements");
		this.parsers = List.copyOf(parsers);
		this.fallback = fallback;
	}

	/**
	 * The fingerprints of the parsers, in the order they are tried, and of the fallback.
	 * @return the fingerprint
	 * @throws IllegalStateException if one of the parsers has no fingerprint, or a blank
	 * one
	 * @since 0.1.0
	 */
	@Override
	public String fingerprint() {
		String parsers = this.parsers.stream()
			.map(CompositeDocumentParser::fingerprintOf)
			.collect(Collectors.joining(",", "[", "]"));
		String fallback = (this.fallback != null) ? fingerprintOf(this.fallback) : "none";
		return "CompositeDocumentParser/" + VERSION + "{parsers=" + parsers + ",fallback=" + fallback + "}";
	}

	// The length in front keeps a comma or a "none" inside a fingerprint from being read
	// as the boundary between two parsers, or as a missing fallback
	private static String fingerprintOf(DocumentParser parser) {
		if (!(parser instanceof Fingerprintable fingerprintable)) {
			throw new IllegalStateException("Parser " + parser.getClass().getName()
					+ " has no fingerprint, so it can't be told whether its output changed: implement Fingerprintable");
		}
		@Nullable String fingerprint = fingerprintable.fingerprint();
		if (!StringUtils.hasText(fingerprint)) {
			throw new IllegalStateException("Parser " + parser.getClass().getName() + " gave a blank fingerprint");
		}
		return fingerprint.length() + ":" + fingerprint;
	}

	@Override
	public ParsedDocument parse(DocumentSource source) {
		Assert.notNull(source, "source must not be null");
		for (DocumentParser parser : this.parsers) {
			if (parser.supports(source)) {
				return parser.parse(source);
			}
		}
		if (this.fallback != null) {
			return this.fallback.parse(source);
		}
		throw new IllegalArgumentException(
				"No parser supports source '" + source.sourceId() + "' (content type: " + source.contentType() + ")");
	}

	/**
	 * The media types of all parsers, the fallback included. A composite with a fallback
	 * still accepts every source, whatever this list says.
	 * @return the supported media types
	 */
	@Override
	public List<MimeType> supportedMediaTypes() {
		return Stream.concat(this.parsers.stream(), Stream.ofNullable(this.fallback))
			.flatMap(parser -> parser.supportedMediaTypes().stream())
			.distinct()
			.toList();
	}

	@Override
	public boolean supports(DocumentSource source) {
		return this.fallback != null || this.parsers.stream().anyMatch(parser -> parser.supports(source));
	}

}
