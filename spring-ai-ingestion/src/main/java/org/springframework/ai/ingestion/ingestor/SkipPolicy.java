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
 * Decides whether a run goes on after one source failed, or stops.
 * <p>
 * It is asked about failures of a single source: a file that cannot be read, parsed or
 * split, whatever the cause, or a chunk the embedder rejects for its content
 * ({@code ChunkRejectedException}). A file that can't be read counts too, even when the
 * cause is a lost connection, so a limit is safer than {@link #always()} for remote
 * sources. It is never asked about a failing embedding model, supplied-vectors lookup or
 * vector store, which stop the run, because skipping past them would silently write
 * nothing.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
@FunctionalInterface
public interface SkipPolicy {

	/**
	 * Decide what to do about a failure.
	 * @param failure the failure
	 * @param failuresSoFar how many failures this run has already skipped, not counting
	 * this one
	 * @return {@code true} to skip the source and go on, {@code false} to stop the run
	 * @since 0.1.0
	 */
	boolean shouldSkip(IngestionFailure failure, int failuresSoFar);

	/**
	 * Never skip: the first failure stops the run. This is the default.
	 * @return the policy
	 * @since 0.1.0
	 */
	static SkipPolicy never() {
		return (failure, failuresSoFar) -> false;
	}

	/**
	 * Skip every failed source, whatever the number of failures.
	 * @return the policy
	 * @since 0.1.0
	 */
	static SkipPolicy always() {
		return (failure, failuresSoFar) -> true;
	}

	/**
	 * Skip failed sources until this many have been skipped, then stop at the next one.
	 * @param maxSkipped how many failed sources may be skipped, zero or more
	 * @return the policy
	 * @since 0.1.0
	 */
	static SkipPolicy limit(int maxSkipped) {
		Assert.isTrue(maxSkipped >= 0, "maxSkipped must not be negative");
		return (failure, failuresSoFar) -> failuresSoFar < maxSkipped;
	}

}
