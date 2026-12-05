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

import org.springframework.util.Assert;

/**
 * An ingestion run that had to stop, because of a failure that is not skipped.
 * <p>
 * It says which run, which source and which step it happened in, and keeps the original
 * failure as its cause. A scope-wide failure, such as listing remembered source ids or
 * checking the vector space for an empty run, has an empty source id. Sources written
 * before it stay written. Chunk ids are stable, so running again overwrites them.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public class IngestionException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	/**
	 * The id of the run that stopped.
	 */
	private final String runId;

	/**
	 * The id of the source being processed, or empty for a scope-wide failure.
	 */
	private final String sourceId;

	/**
	 * The step that failed.
	 */
	private final IngestionStage stage;

	/**
	 * Create the exception.
	 * @param runId the id of the run that stopped
	 * @param sourceId the source being processed, or empty for a scope-wide failure
	 * @param stage the step that failed
	 * @param cause the original failure
	 * @since 0.1.0
	 */
	public IngestionException(String runId, String sourceId, IngestionStage stage, Throwable cause) {
		super(message(runId, sourceId, stage, cause), cause);
		this.runId = runId;
		this.sourceId = sourceId;
		this.stage = stage;
	}

	// Checked before super(...) uses them
	private static String message(String runId, String sourceId, IngestionStage stage, Throwable cause) {
		Assert.notNull(runId, "runId must not be null");
		Assert.notNull(sourceId, "sourceId must not be null");
		Assert.notNull(stage, "stage must not be null");
		Assert.notNull(cause, "cause must not be null");
		return "Ingestion run " + runId + " stopped" + ("".equals(sourceId) ? "" : " at source '" + sourceId + "'")
				+ " during " + stage + ": " + cause.getMessage();
	}

	/**
	 * The id of the run that stopped.
	 * @return the run id
	 * @since 0.1.0
	 */
	public String getRunId() {
		return this.runId;
	}

	/**
	 * The id of the source being processed when the run stopped.
	 * @return the source id, or empty if the failure applies to the whole scope
	 * @since 0.1.0
	 */
	public String getSourceId() {
		return this.sourceId;
	}

	/**
	 * The step that failed.
	 * @return the stage
	 * @since 0.1.0
	 */
	public IngestionStage getStage() {
		return this.stage;
	}

}
