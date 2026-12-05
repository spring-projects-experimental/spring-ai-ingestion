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

import org.springframework.ai.ingestion.source.DocumentSource;

/**
 * Ingests sources: reads them, cuts them into chunks, and writes the chunks where they
 * can be searched.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public interface DocumentIngestor {

	/**
	 * Ingest everything the configured reader lists. One call is one run. The ingestor
	 * closes the listing on success or failure, releasing unread streams it owns. With
	 * {@link CleanupMode#FULL}, deletion by absence waits for a complete listing and a
	 * successful close, and is subject to the deletion-share limit.
	 * @return what the run did
	 * @throws IllegalStateException if no reader is configured
	 * @throws IngestionException if a failure that is not skipped stops the run; failures
	 * of the reader itself, which has no source to name, are thrown as they are
	 * @since 0.1.0
	 */
	IngestionResult ingest();

	/**
	 * Ingest the given sources. One call is one run. Sources are consumed one at a time,
	 * before the iterator advances. With {@link CleanupMode#FULL}, a supplied
	 * {@link org.springframework.ai.ingestion.source.SourceListing} is owned and closed
	 * by the ingestor, even on failure. Only a listing that declares itself complete
	 * after iteration and closes successfully permits deletion by absence. It must cover
	 * the entire scope; an ordinary iterable never establishes completeness. In other
	 * modes the caller owns the listing and must close it, for example with
	 * try-with-resources.
	 * @param sources the sources, handled in the order given
	 * @return what the run did
	 * @throws IllegalArgumentException if a source id repeats within the run and the
	 * cleanup mode is not {@link CleanupMode#NONE}
	 * @throws IngestionException if a failure that is not skipped stops the run
	 * @throws RuntimeException if listing, iteration, completeness or closing fails;
	 * deletion by absence has not started, and earlier ingestion writes remain
	 * @since 0.1.0
	 */
	IngestionResult ingest(Iterable<DocumentSource> sources);

	/**
	 * Delete the given sources from this ingestor's scope. One call is one run. Repeated
	 * ids are handled once, and unknown ids are harmless. A successful result counts
	 * distinct requested ids in {@code sourcesSeen} and removed source records in
	 * {@code sourcesDeleted}, including records with no chunks. This removes indexed
	 * content and state, not the original file or object.
	 * <p>
	 * A failure stops the run without consulting {@link SkipPolicy}; earlier deletions
	 * remain applied. Retry the same ids to finish an interrupted deletion.
	 * @param sourceIds the exact ids used for ingestion, handled in the order given
	 * @return what the run did, with zero embedding token usage
	 * @throws UnsupportedOperationException if deletion is not supported; this is checked
	 * before validating ids
	 * @throws IllegalArgumentException if the iterable is null or an id is null, blank or
	 * contains invalid UTF-16
	 * @throws IngestionException if a state or vector store failure stops the run
	 * @since 0.1.0
	 */
	default IngestionResult delete(Iterable<String> sourceIds) {
		throw new UnsupportedOperationException("This ingestor does not support deleting sources");
	}

}
