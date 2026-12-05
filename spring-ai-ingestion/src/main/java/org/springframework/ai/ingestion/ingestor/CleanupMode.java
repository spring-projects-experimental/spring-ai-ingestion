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

/**
 * What the ingestor does about chunks written by earlier runs.
 * <p>
 * Deletion by absence requires {@link #FULL} and a complete listing. Explicit
 * {@link DocumentIngestor#delete(Iterable)} is supported under {@link #INCREMENTAL} and
 * {@link #FULL}, independently of listing completeness.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public enum CleanupMode {

	/**
	 * Write the new chunks and leave everything else alone. Chunk ids are stable, so a
	 * chunk whose text did not change is overwritten, not duplicated. Chunks of a file
	 * that was edited or removed stay in the store.
	 */
	NONE,

	/**
	 * After writing a source's new chunks, delete the chunks of that source that earlier
	 * runs wrote. When a source is edited, shortened or emptied, the store then holds
	 * only what the source holds now.
	 * <p>
	 * The new chunks are written first and the old ones deleted after, so a crash in
	 * between leaves duplicates until the next run, never a gap. A source that fails
	 * before anything is written keeps its old chunks as they were. If a store fails part
	 * of the way through writing a source, some of the new chunks may already be there
	 * next to the old ones, and nothing is cleaned up for that source until the next run.
	 * Every source is read and embedded again on every run, except the chunks whose
	 * vectors you supply, and a source that has disappeared altogether is not noticed.
	 * <p>
	 * Every source id may appear only once in a run, because chunks written by one run
	 * are never deleted by it: a second source with the same id would leave the first
	 * one's chunks behind as stale ones, so the run is refused with an
	 * {@code IllegalArgumentException}.
	 * <p>
	 * Only chunks that carry the {@code parent_document_id} of the source can be deleted.
	 * Chunks written before, or by another tool, that do not carry it are never deleted,
	 * on any store, and so they stay after the source they belonged to has been replaced.
	 * Of the chunks that do carry it, those from another run are deleted. A chunk that
	 * carries it but has no {@code ingestion_run_id} at all is deleted on Qdrant and
	 * Redis and kept on pgvector. The key does not prove who wrote a chunk: use a scope
	 * of its own, or clear what is there, when you start on an index that already holds
	 * data.
	 * <p>
	 * It needs a store that supports {@code upsert} and deleting by a filter on metadata,
	 * and only one run at a time per scope: a second run overlapping the first would
	 * delete the chunks the first has just written. The delete filters on two metadata
	 * keys, {@code parent_document_id} (one id for the scope and source together, so no
	 * path, space or capital letter of the source id reaches the store's filter syntax)
	 * and {@code ingestion_run_id}. A store that only filters on keys declared up front,
	 * such as Redis, needs both declared, as tags.
	 */
	REPLACE_SOURCE,

	/**
	 * Remember what was written, and on the next run skip every source that has not
	 * changed. When a source has changed, write it again and delete by id the chunks it
	 * no longer has, as {@link #REPLACE_SOURCE} would, but without re-embedding the
	 * sources that stayed the same.
	 * <p>
	 * A source counts as unchanged when the version its reader gives, or else the hash of
	 * its content, is the same as last time, and so are its metadata, its content type
	 * and the settings of the parser and the splitter. When only the version is needed,
	 * the source is not even opened. For files the version is the last-modified time and
	 * the size, so an edit that keeps both is not seen. Metadata values must be text,
	 * numbers, booleans, dates, or lists and maps of those, so that a change to them can
	 * be seen; a source with any other value fails, and the skip policy decides what
	 * happens next.
	 * <p>
	 * What was written is kept in an {@code IngestionStateRepository}, which must be set,
	 * together with the {@code VectorSpace} of the embedding model; a run whose model
	 * differs from the one the scope was written with stops before it writes anything.
	 * The parser and the splitter must give a fingerprint of their settings, through
	 * {@code Fingerprintable}, so that changing them writes every source again. Old
	 * chunks are deleted by id, so the store needs {@code upsert} only: pgvector, Qdrant,
	 * Redis and Elasticsearch.
	 * <p>
	 * A run that stops part of the way leaves extra chunks, never missing ones, and the
	 * next run finishes each source it left. A source that fails keeps its old chunks and
	 * is tried again on the next run. Every source id may appear only once in a run, and
	 * only one run at a time may use a scope. Sources that have disappeared are not
	 * noticed.
	 */
	INCREMENTAL,

	/**
	 * Keep the index in step with a whole folder or corpus. Uses the same per-source
	 * behavior and requirements as {@link #INCREMENTAL}, then removes remembered sources
	 * that were absent from a complete listing. Unchanged, empty and failed-but-skipped
	 * sources that were listed are kept.
	 * <p>
	 * The listing must describe the entire ingestion scope. Give each root and set of
	 * include/exclude patterns its own scope; scanning a subset in the same scope would
	 * treat everything outside that subset as absent. A plain {@link Iterable} never
	 * establishes completeness. Readers that cannot prove completeness, including the
	 * Spring Integration readers, ingest normally but skip deletion by absence.
	 * <p>
	 * By default, removing more than half the remembered sources is refused, including an
	 * empty listing of a previously populated scope. Adjust this with
	 * {@link VectorStoreIngestor.Builder#maxDeletionShare(double)}. The result reports
	 * whether cleanup ran, was incomplete, or tripped that guard. A cleanup failure stops
	 * the run; retrying finishes the remaining deletions. Only one run at a time may
	 * write a scope.
	 * @since 0.1.0
	 */
	FULL

}
