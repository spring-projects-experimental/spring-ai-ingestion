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

import java.util.List;
import java.util.Optional;

import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.VectorSpace;

/**
 * Where the ingestor keeps what it wrote, so that a re-run only does the work that
 * changed.
 * <p>
 * It holds one {@link IngestionRecord} per source, found by the scope and the source id,
 * and for each scope the {@link VectorSpace} its vectors were made in. Records of
 * different scopes never meet, so two pipelines can share one repository. Listing every
 * remembered source id in a scope lets a caller identify sources that have disappeared
 * from a complete listing.
 * <p>
 * The repository and the vector store are separate systems, and nothing makes a write to
 * both atomic. The ingestor copes with that by saving a source's record twice: as not
 * finished before it changes the store, and as finished after. A finished record
 * describes what the store holds for the source; one that is not finished only says that
 * a run stopped part of the way, and the source is written again in full on the next run.
 * See {@link IngestionRecord}.
 * <p>
 * Explicit deletion saves the record as unfinished, retaining committed and pending chunk
 * ids, and removes the record only after deleting all of those chunks. Removing a record
 * directly does not clean up its vectors.
 * <p>
 * Only one ingestion or deletion run at a time may use a scope.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public interface IngestionStateRepository {

	/**
	 * Find the record of a source.
	 * @param scope the scope
	 * @param sourceId the source id
	 * @return the record, or empty if the source has none in this scope
	 * @since 0.1.0
	 */
	Optional<IngestionRecord> find(IngestionScope scope, String sourceId);

	/**
	 * Find every source remembered in this scope, so a caller can compare them with the
	 * sources that still exist. Includes unfinished records and records with no chunks.
	 * The returned list is unmodifiable and does not change when records are later saved
	 * or deleted.
	 * @param scope the scope
	 * @return the source ids, once each and in no particular order, or an empty list if
	 * this scope has no records
	 * @since 0.1.0
	 */
	List<String> findSourceIds(IngestionScope scope);

	/**
	 * Save a record, replacing the one with the same scope and source id.
	 * @param record the record
	 * @since 0.1.0
	 */
	void save(IngestionRecord record);

	/**
	 * Delete the source's state record, if present. This does not delete its stored
	 * chunks or the scope's vector space. Complete chunk cleanup before removing the
	 * record, so an interrupted cleanup can still find the ids it must delete.
	 * @param scope the scope
	 * @param sourceId the source id
	 * @since 0.1.0
	 */
	void delete(IngestionScope scope, String sourceId);

	/**
	 * Find the vector space the vectors of a scope were made in.
	 * @param scope the scope
	 * @return the vector space, or empty if nothing has been written to the scope yet
	 * @since 0.1.0
	 */
	Optional<VectorSpace> findVectorSpace(IngestionScope scope);

	/**
	 * Save the vector space of a scope, replacing the one saved before.
	 * @param scope the scope
	 * @param vectorSpace the vector space
	 * @since 0.1.0
	 */
	void saveVectorSpace(IngestionScope scope, VectorSpace vectorSpace);

}
