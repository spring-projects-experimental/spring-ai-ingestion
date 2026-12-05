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

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.ai.ingestion.IngestionMetadata;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.util.Assert;
import org.springframework.util.MimeType;

/**
 * A whole source after parsing: its content as an ordered list of blocks.
 * <p>
 * This is what a parser hands to a splitter. It keeps the structure the parser found, so
 * headings and code blocks aren't lost before the splitter sees them, and carries the
 * file's content hash, so the ingestor can tell when the content changed.
 *
 * @param sourceId the stable id of the source this came from
 * @param contentHash the SHA-256 of the source's bytes, as lowercase hex; it changes
 * exactly when the content changes
 * @param blocks the content, in reading order
 * @param metadata metadata about the whole source, such as its content type, copied onto
 * every chunk
 * @author Soby Chacko
 * @since 0.1.0
 * @see ContentHashing
 */
public record ParsedDocument(String sourceId, String contentHash, List<Block> blocks, Map<String, Object> metadata) {

	public ParsedDocument {
		Assert.hasText(sourceId, "sourceId must not be blank");
		Assert.hasText(contentHash, "contentHash must not be blank");
		Assert.notNull(blocks, "blocks must not be null");
		Assert.noNullElements(blocks, "blocks must not contain null elements");
		Assert.notNull(metadata, "metadata must not be null");
		blocks = List.copyOf(blocks);
		metadata = Map.copyOf(metadata);
	}

	/**
	 * Create the parsed form of a source. The metadata is the source's own, with
	 * {@code content_type} set to the source's declared content type, or else to the
	 * parser's, unless the source's metadata already has one. The ingestor adds
	 * {@code source} and {@code source_id} to every chunk itself.
	 * @param source the source that was parsed
	 * @param contentHash the SHA-256 of the source's bytes, as lowercase hex
	 * @param blocks the content, in reading order
	 * @param contentType the parser's content type, used when the source declares none
	 * @return the parsed document
	 * @since 0.1.0
	 */
	public static ParsedDocument of(DocumentSource source, String contentHash, List<Block> blocks,
			MimeType contentType) {
		Assert.notNull(source, "source must not be null");
		Assert.notNull(contentType, "contentType must not be null");
		Map<String, Object> metadata = new HashMap<>(source.metadata());
		MimeType declared = source.contentType();
		metadata.putIfAbsent(IngestionMetadata.CONTENT_TYPE.value(),
				((declared != null) ? declared : contentType).toString());
		return new ParsedDocument(source.sourceId(), contentHash, blocks, metadata);
	}

	/**
	 * The text of all blocks, in order, separated by a blank line. This is what a
	 * splitter that doesn't look at structure works on.
	 * @return the text
	 */
	public String text() {
		return this.blocks.stream().map(Block::text).collect(Collectors.joining("\n\n"));
	}

}
