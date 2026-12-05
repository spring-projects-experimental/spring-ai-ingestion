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
 * Whether a run removed sources that disappeared from a complete listing, or why it left
 * them alone. A failure during cleanup throws instead of returning a result.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public enum DeletionByAbsence {

	/**
	 * The run did not use {@link CleanupMode#FULL}, or was an explicit deletion.
	 */
	NOT_REQUESTED,

	/**
	 * Cleanup finished, even if no sources were absent.
	 */
	RAN,

	/**
	 * The input did not declare a complete listing, so no sources were removed by absence
	 * and the absent count is unknown.
	 */
	INCOMPLETE_LISTING,

	/**
	 * More than the allowed share was absent. All remembered sources were kept; use
	 * {@link IngestionResult#sourcesAbsent()} to decide whether to raise the limit.
	 */
	GUARD_TRIPPED

}
