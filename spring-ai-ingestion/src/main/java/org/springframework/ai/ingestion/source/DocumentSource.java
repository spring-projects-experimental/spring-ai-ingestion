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

package org.springframework.ai.ingestion.source;

import java.util.Map;

import org.jspecify.annotations.Nullable;

import org.springframework.ai.ingestion.token.TokenCounter;
import org.springframework.core.io.Resource;
import org.springframework.util.Assert;
import org.springframework.util.MimeType;

/**
 * One thing to ingest, such as a file, together with a stable name for it.
 * <p>
 * The source id is what lets the ingestor recognize the same source on the next run:
 * every chunk made from this source carries it, and on a re-run the ingestor uses it,
 * together with the scope, to find and replace the source's earlier chunks. It must
 * therefore stay the same from run to run for the same source, and differ between
 * sources. A file reader uses the file's path relative to the folder it reads, such as
 * {@code docs/install.md}.
 * <p>
 * A source is not yet parsed. Its resource may wrap a stream already opened by an
 * adapter; consume it within the lifetime described by its {@link SourceListing}.
 *
 * @param resource where the content is read from
 * @param sourceId the stable id of the source, never blank
 * @param version a value that changes whenever the content changes (for a file, its
 * last-modified time and size), or {@code null} if unknown
 * @param contentType the media type of the content, such as {@code text/markdown}, or
 * {@code null} if unknown
 * @param metadata extra metadata to copy onto every chunk made from this source
 * @author Soby Chacko
 * @since 0.1.0
 */
public record DocumentSource(Resource resource, String sourceId, @Nullable String version,
		@Nullable MimeType contentType, Map<String, Object> metadata) {

	public DocumentSource {
		Assert.notNull(resource, "resource must not be null");
		Assert.hasText(sourceId, "sourceId must not be blank");
		// Source ids are turned into bytes to make chunk ids, and an unpaired surrogate
		// would be turned into "?" and collide with a source that really has a "?" there
		int badCharacter = TokenCounter.unpairedSurrogateIndex(sourceId);
		Assert.isTrue(badCharacter < 0,
				() -> "sourceId is not valid UTF-16: unpaired surrogate at index " + badCharacter);
		Assert.notNull(metadata, "metadata must not be null");
		metadata = Map.copyOf(metadata);
	}

	/**
	 * Create a source with no known version, content type or extra metadata.
	 * @param resource where the content is read from
	 * @param sourceId the stable id of the source, never blank
	 * @return the source
	 */
	public static DocumentSource of(Resource resource, String sourceId) {
		return new DocumentSource(resource, sourceId, null, null, Map.of());
	}

}
