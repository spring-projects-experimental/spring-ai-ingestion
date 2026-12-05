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

package org.springframework.ai.ingestion.state;

import java.time.Instant;
import java.util.List;

import org.jspecify.annotations.Nullable;

import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.util.Assert;

/**
 * What the ingestor remembers about one source after writing it: enough to tell on the
 * next run whether anything changed, and which chunks the source has in the store.
 * <p>
 * The version, the hashes, the fingerprint and the chunk ids describe the last time the
 * source was written in full. A source is skipped when its version, or else its content
 * hash, is the same as here, and its metadata hash and pipeline fingerprint are too. When
 * it has changed, the chunk ids say which chunks are already in the store and which old
 * ones to delete.
 * <p>
 * Before a run writes a source's new chunks, it saves the record as not finished, with
 * the new chunk ids added to the pending ones and everything else as it was. Pending ids
 * are only ever added to, never replaced, until a run finishes the source: if two runs in
 * a row stop part of the way, the chunks of both stay accounted for. Once the new chunks
 * are in the store and the old and pending ones it no longer wants are gone, it saves the
 * record again as finished, with nothing pending. A record that is not finished means a
 * run stopped part of the way: the store may hold some, all or none of the chunk ids and
 * the pending ids. The next run must then write the source again in full, even if its
 * content looks unchanged, without trusting any chunk to be in the store, and delete
 * whatever of both lists it no longer wants. A source emptied on purpose has no pending
 * ids, so only the flag tells its two saves apart. A source whose first write never
 * finished has no earlier full write: its record holds the version and hashes of the run
 * that started it, which are never used to skip it.
 *
 * @param scope the scope the source was written under
 * @param sourceId the stable id of the source
 * @param version the version of the source when it was written, or {@code null} if its
 * reader gives none
 * @param contentHash the SHA-256 of the source's bytes, as lowercase hex
 * @param metadataHash a hash of the metadata copied onto the source's chunks
 * @param pipelineFingerprint the fingerprint of the pipeline the chunks were made with
 * @param chunkIds the ids of the source's chunks when it was last written in full, in
 * reading order
 * @param pendingChunkIds the ids of the chunks runs started to write since the source was
 * last written in full, empty when the record is finished
 * @param finished whether the last run that saved the record wrote the source in full
 * @param runId the id of the run that last saved the record
 * @param updatedAt when the record was last saved
 * @author Soby Chacko
 * @since 0.1.0
 */
public record IngestionRecord(IngestionScope scope, String sourceId, @Nullable String version, String contentHash,
		String metadataHash, String pipelineFingerprint, List<String> chunkIds, List<String> pendingChunkIds,
		boolean finished, String runId, Instant updatedAt) {

	public IngestionRecord {
		Assert.notNull(scope, "scope must not be null");
		Assert.hasText(sourceId, "sourceId must not be blank");
		Assert.hasText(contentHash, "contentHash must not be blank");
		Assert.hasText(metadataHash, "metadataHash must not be blank");
		Assert.hasText(pipelineFingerprint, "pipelineFingerprint must not be blank");
		Assert.notNull(chunkIds, "chunkIds must not be null");
		Assert.noNullElements(chunkIds, "chunkIds must not contain null elements");
		Assert.notNull(pendingChunkIds, "pendingChunkIds must not be null");
		Assert.noNullElements(pendingChunkIds, "pendingChunkIds must not contain null elements");
		Assert.isTrue(!finished || pendingChunkIds.isEmpty(), "a finished record must not have pending chunk ids");
		Assert.hasText(runId, "runId must not be blank");
		Assert.notNull(updatedAt, "updatedAt must not be null");
		chunkIds = List.copyOf(chunkIds);
		pendingChunkIds = List.copyOf(pendingChunkIds);
	}

}
