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

import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.util.MimeType;

/**
 * Turns the raw content of a {@link DocumentSource} into a {@link ParsedDocument}: the
 * text as a list of blocks, plus a hash of the original bytes.
 * <p>
 * A parser must read the content once, close the stream, and give the same result for the
 * same bytes. The hash is what later tells the ingestor whether a source changed.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public interface DocumentParser {

	/**
	 * Parse one source.
	 * @param source the source to read
	 * @return the parsed document
	 */
	ParsedDocument parse(DocumentSource source);

	/**
	 * The media types this parser can read.
	 * @return the supported media types
	 */
	List<MimeType> supportedMediaTypes();

	/**
	 * Whether this parser can read the given source. The declared content type decides.
	 * Only when no type is declared, or it is the generic
	 * {@code application/octet-stream}, is the file extension of the source id used. Only
	 * {@code .md}, {@code .markdown} and {@code .txt} are known, so a parser for other
	 * files that come without a content type, such as files listed by
	 * {@code FileSystemSourceReader}, must override this method.
	 * @param source the source to check
	 * @return {@code true} if this parser supports the source
	 */
	default boolean supports(DocumentSource source) {
		List<MimeType> supported = supportedMediaTypes();
		MimeType declared = source.contentType();
		if (declared != null && !ExtensionMediaTypes.isGeneric(declared)) {
			return matchesAny(supported, declared);
		}
		MimeType fromExtension = ExtensionMediaTypes.of(source.sourceId());
		return fromExtension != null && matchesAny(supported, fromExtension);
	}

	private static boolean matchesAny(List<MimeType> supported, MimeType type) {
		return supported.stream().anyMatch(candidate -> candidate.includes(type));
	}

}
