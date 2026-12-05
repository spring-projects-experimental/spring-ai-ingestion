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

package org.springframework.ai.ingestion.source;

import java.util.Iterator;
import java.util.List;

import org.springframework.util.Assert;

/**
 * The sources a {@link SourceReader} found in one read.
 * <p>
 * A listing can be produced lazily, for example while walking a large folder, so iterate
 * it once and close it when done. Some readers supply streams that remain usable only
 * until the iterator advances (including a call to hasNext) or the listing closes.
 * Consume each source before advancing; collecting such sources for later use is not
 * supported. Closing the listing releases unread resources as well.
 * <p>
 * After iterating, {@link #isComplete()} says whether the reader saw everything it was
 * asked to list. A listing that hit an unreadable folder is incomplete. Deletion by
 * absence requires a complete listing covering the entire ingestion scope, or a temporary
 * read error could wipe content that still exists. Under
 * {@link org.springframework.ai.ingestion.ingestor.CleanupMode#FULL}, the ingestor owns
 * and closes a supplied listing before that cleanup, so a close failure prevents it too.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public interface SourceListing extends Iterable<DocumentSource>, AutoCloseable {

	/**
	 * Whether the reader saw everything it was asked to list. Only meaningful after the
	 * listing has been iterated to the end.
	 * @return {@code true} only if the reader can confirm that it saw every source;
	 * reaching the end without an error does not by itself establish completeness
	 */
	boolean isComplete();

	/**
	 * Release anything the listing holds open. Does nothing by default.
	 */
	@Override
	default void close() {
	}

	/**
	 * Create a listing over sources that are already known.
	 * @param sources the sources
	 * @param complete whether the list holds everything the reader was asked to list
	 * @return the listing
	 */
	static SourceListing of(List<DocumentSource> sources, boolean complete) {
		Assert.notNull(sources, "sources must not be null");
		Assert.noNullElements(sources, "sources must not contain null elements");
		List<DocumentSource> copy = List.copyOf(sources);
		return new SourceListing() {

			@Override
			public Iterator<DocumentSource> iterator() {
				return copy.iterator();
			}

			@Override
			public boolean isComplete() {
				return complete;
			}

		};
	}

}
