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

package org.springframework.ai.ingestion.ingestor;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import org.springframework.ai.document.ContentFormatter;
import org.springframework.ai.document.DefaultContentFormatter;
import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.IngestionMetadata;
import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.parsing.ContentHashing;
import org.springframework.ai.ingestion.token.TokenCounter;

/**
 * Gives the chunks of one source their ids and their metadata.
 * <p>
 * The splitter returns plain text chunks. This is where they get what safe re-runs need:
 * an id that is the same on every run for the same text, and the metadata that says which
 * source, run and position a chunk came from.
 * <p>
 * A chunk's id comes from the scope, the source id, the SHA-256 of the chunk's text, and
 * how many chunks with identical text came before it in the same source, so a repeated
 * paragraph gets its own id. Each part is written with its length in front, so a scope
 * {@code ab} with source {@code c} can never give the same id as scope {@code a} with
 * source {@code bc}.
 * <p>
 * This project's own keys are kept out of the text that is embedded, so a new run id
 * never changes a vector. Caller metadata is embedded, as core does.
 *
 * @author Soby Chacko
 */
final class ChunkIdentity {

	// Part of the pipeline fingerprint: raise it when the same text would get other ids
	// or other metadata, so sources skipped as unchanged are written again
	static final int VERSION = 1;

	private static final Log logger = LogFactory.getLog(ChunkIdentity.class);

	private static final ContentFormatter FORMATTER = DefaultContentFormatter.builder()
		.withExcludedEmbedMetadataKeys(Arrays.stream(IngestionMetadata.values()).map(IngestionMetadata::value).toList())
		.build();

	// Keys the ingestor always sets itself; a caller value under one of these names is
	// replaced
	static final List<String> LINEAGE_KEYS = List.of(IngestionMetadata.SCOPE.value(),
			IngestionMetadata.PARENT_DOCUMENT_ID.value(), IngestionMetadata.CHUNK_INDEX.value(),
			IngestionMetadata.TOTAL_CHUNKS.value(), IngestionMetadata.INGESTION_RUN_ID.value());

	private ChunkIdentity() {
	}

	/**
	 * Give the chunks of a source their ids and metadata.
	 * @param scope the scope the ingestor writes to
	 * @param runId the id of this run
	 * @param sourceId the id of the source as given to the ingestor, which its state is
	 * kept under; the parser's copy is not trusted, so a parser can't make two sources
	 * share chunk ids
	 * @param sourceMetadata the metadata of the source, copied onto every chunk
	 * @param chunks the chunks, text only, in reading order
	 * @return new chunks, in the same order
	 */
	static List<Document> assign(IngestionScope scope, String runId, String sourceId,
			Map<String, Object> sourceMetadata, List<Document> chunks) {
		String parentId = parentId(scope, sourceId);
		Map<String, Integer> seen = new HashMap<>();
		TreeSet<String> replaced = new TreeSet<>();
		List<Document> result = new ArrayList<>(chunks.size());
		int i = -1;
		for (Document original : chunks) {
			i++;
			String text = original.getText();
			if (text == null || text.isBlank()) {
				throw new IllegalArgumentException("Chunk " + i + " of source '" + sourceId + "' has no text");
			}
			if (TokenCounter.unpairedSurrogateIndex(text) >= 0) {
				throw new IllegalArgumentException(
						"Chunk " + i + " of source '" + sourceId + "' is not valid UTF-16, so it cannot be hashed");
			}
			String hash = ContentHashing.sha256(text.getBytes(StandardCharsets.UTF_8));
			int occurrence = seen.merge(hash, 1, Integer::sum) - 1;
			// The source's metadata wins over what the splitter added; our own keys win
			// over both
			Map<String, Object> metadata = new LinkedHashMap<>(original.getMetadata());
			metadata.putAll(sourceMetadata);
			for (String key : LINEAGE_KEYS) {
				if (metadata.containsKey(key)) {
					replaced.add(key);
				}
			}
			Object callerSourceId = metadata.get(IngestionMetadata.SOURCE_ID.value());
			if (callerSourceId != null && !sourceId.equals(callerSourceId)) {
				replaced.add(IngestionMetadata.SOURCE_ID.value());
			}
			metadata.putIfAbsent(IngestionMetadata.SOURCE.value(), sourceId);
			metadata.put(IngestionMetadata.SCOPE.value(), scope.id());
			metadata.put(IngestionMetadata.SOURCE_ID.value(), sourceId);
			metadata.put(IngestionMetadata.PARENT_DOCUMENT_ID.value(), parentId);
			metadata.put(IngestionMetadata.CHUNK_INDEX.value(), i);
			metadata.put(IngestionMetadata.TOTAL_CHUNKS.value(), chunks.size());
			metadata.put(IngestionMetadata.INGESTION_RUN_ID.value(), runId);
			Document chunk = Document.builder()
				.id(uuid(scope.id(), sourceId, hash, String.valueOf(occurrence)))
				.text(text)
				.metadata(metadata)
				.build();
			chunk.setContentFormatter(FORMATTER);
			result.add(chunk);
		}
		if (!replaced.isEmpty() && logger.isDebugEnabled()) {
			logger.debug("Metadata of source '" + sourceId + "' uses reserved keys " + replaced
					+ "; the ingestion values replace them");
		}
		return result;
	}

	/**
	 * The id shared by every chunk of one source in one scope. Made from the scope and
	 * the source id together, it is a safe stand-in for both in a filter: a UUID has no
	 * character a store's filter syntax treats specially, and no letter whose case a
	 * store might ignore.
	 * @param scope the scope
	 * @param sourceId the source id
	 * @return the id
	 */
	static String parentId(IngestionScope scope, String sourceId) {
		return uuid(scope.id(), sourceId);
	}

	// Each part is preceded by its length, so the parts can't run into each other
	private static String uuid(String... parts) {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		for (String part : parts) {
			// An unpaired surrogate would be encoded as "?" and give the same id as a
			// real "?"
			if (TokenCounter.unpairedSurrogateIndex(part) >= 0) {
				throw new IllegalArgumentException("Cannot make an id from text that is not valid UTF-16");
			}
			byte[] encoded = part.getBytes(StandardCharsets.UTF_8);
			bytes.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(encoded.length).array());
			bytes.writeBytes(encoded);
		}
		return UUID.nameUUIDFromBytes(bytes.toByteArray()).toString();
	}

}
