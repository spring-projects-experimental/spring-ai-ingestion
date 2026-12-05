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

import java.util.Locale;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import org.springframework.util.MimeType;

/**
 * The media types for the file extensions the built-in parsers handle.
 *
 * @author Soby Chacko
 */
final class ExtensionMediaTypes {

	private static final Map<String, MimeType> TYPES = Map.of("md", MimeType.valueOf("text/markdown"), "markdown",
			MimeType.valueOf("text/markdown"), "txt", MimeType.valueOf("text/plain"));

	private static final MimeType GENERIC = MimeType.valueOf("application/octet-stream");

	private ExtensionMediaTypes() {
	}

	/**
	 * Whether a declared type says nothing about the content, so the extension should be
	 * consulted instead.
	 * @param type the declared media type
	 * @return {@code true} for {@code application/octet-stream}
	 */
	static boolean isGeneric(MimeType type) {
		return GENERIC.equalsTypeAndSubtype(type);
	}

	/**
	 * Look up the media type from the extension of a source id.
	 * @param sourceId the source id, such as {@code install/linux.md}
	 * @return the media type, or {@code null} if the extension is unknown
	 */
	static @Nullable MimeType of(String sourceId) {
		int dot = sourceId.lastIndexOf('.');
		return (dot < 0) ? null : TYPES.get(sourceId.substring(dot + 1).toLowerCase(Locale.ROOT));
	}

}
