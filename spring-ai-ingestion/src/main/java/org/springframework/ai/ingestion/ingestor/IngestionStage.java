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
 * The step of the ingestion of one source that failed.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public enum IngestionStage {

	/**
	 * Reading the source's content and turning it into blocks, or, with
	 * {@link CleanupMode#INCREMENTAL} or {@link CleanupMode#FULL}, checking that its
	 * metadata can be compared from run to run.
	 */
	PARSE,

	/**
	 * Cutting the parsed source into chunks, and giving the chunks their ids.
	 */
	SPLIT,

	/**
	 * Computing the vectors of the chunks.
	 */
	EMBED,

	/**
	 * Writing the chunks to the vector store. A failure here always stops the run.
	 */
	WRITE,

	/**
	 * Deleting the chunks of earlier runs after the new chunks were written. The new
	 * chunks are in the store and the old ones are not yet removed, so running again
	 * fixes it. A failure here always stops the run.
	 */
	CLEANUP,

	/**
	 * Reading or saving what the ingestor remembers about the source, with
	 * {@link CleanupMode#INCREMENTAL} or {@link CleanupMode#FULL}. A failure here always
	 * stops the run; running again finishes what was left part of the way.
	 */
	STATE

}
