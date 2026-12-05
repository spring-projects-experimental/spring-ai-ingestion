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

import java.util.List;

import org.springframework.ai.chat.metadata.Usage;
import org.springframework.util.Assert;

/**
 * What one ingestion or deletion run did.
 *
 * @param runId the id of the run, which every chunk written by it carries
 * @param sourcesSeen how many sources the run looked at, including empty ones and failed
 * ones; for deletion, the number of distinct requested ids, including unknown ones
 * @param sourcesWritten how many sources had at least one chunk written, in every mode;
 * the only count of written sources with {@link CleanupMode#NONE} and
 * {@link CleanupMode#REPLACE_SOURCE}, which don't tell new sources from changed ones
 * @param sourcesAdded how many sources were written for the first time; only counted with
 * {@link CleanupMode#INCREMENTAL} or {@link CleanupMode#FULL}, which remember what was
 * written, and 0 otherwise
 * @param sourcesUpdated how many sources had changed and were written again, including
 * ones that are now empty; only counted with {@link CleanupMode#INCREMENTAL} or
 * {@link CleanupMode#FULL}, and 0 otherwise
 * @param sourcesUnchanged how many sources had not changed and were skipped; only counted
 * with {@link CleanupMode#INCREMENTAL} or {@link CleanupMode#FULL}, and 0 otherwise
 * @param sourcesDeleted how many source records were removed, explicitly or by absence,
 * including records with no chunks
 * @param sourcesAbsent how many remembered sources were absent from a complete listing;
 * equals {@code sourcesDeleted} when cleanup ran, and 0 when absence was not checked
 * @param deletionByAbsence whether cleanup by absence ran or why it did not; consult this
 * before interpreting a zero absent count
 * @param chunksWritten how many chunks were written in all
 * @param failures the sources that failed and were skipped, in the order they were met
 * @param tokenUsage the tokens the embedding model reported, zero when nothing was
 * embedded
 * @author Soby Chacko
 * @since 0.1.0
 */
public record IngestionResult(String runId, int sourcesSeen, int sourcesWritten, int sourcesAdded, int sourcesUpdated,
		int sourcesUnchanged, int sourcesDeleted, int sourcesAbsent, DeletionByAbsence deletionByAbsence,
		int chunksWritten, List<IngestionFailure> failures, Usage tokenUsage) {

	public IngestionResult {
		Assert.hasText(runId, "runId must not be blank");
		Assert.isTrue(sourcesSeen >= 0, "sourcesSeen must not be negative");
		Assert.isTrue(sourcesWritten >= 0, "sourcesWritten must not be negative");
		Assert.isTrue(sourcesAdded >= 0, "sourcesAdded must not be negative");
		Assert.isTrue(sourcesUpdated >= 0, "sourcesUpdated must not be negative");
		Assert.isTrue(sourcesUnchanged >= 0, "sourcesUnchanged must not be negative");
		Assert.isTrue(sourcesDeleted >= 0, "sourcesDeleted must not be negative");
		Assert.isTrue(sourcesAbsent >= 0, "sourcesAbsent must not be negative");
		Assert.notNull(deletionByAbsence, "deletionByAbsence must not be null");
		Assert.isTrue(chunksWritten >= 0, "chunksWritten must not be negative");
		Assert.notNull(failures, "failures must not be null");
		Assert.notNull(tokenUsage, "tokenUsage must not be null");
		failures = List.copyOf(failures);
	}

	/**
	 * How many sources failed and were skipped.
	 * @return the number of failures
	 * @since 0.1.0
	 */
	public int failed() {
		return this.failures.size();
	}

}
