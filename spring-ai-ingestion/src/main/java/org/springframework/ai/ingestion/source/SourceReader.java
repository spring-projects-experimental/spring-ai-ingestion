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

/**
 * Lists the sources to ingest, such as the files in a folder.
 * <p>
 * A reader lists sources and leaves parsing to the parser. Some adapters open streams
 * while listing, even for sources ingestion will skip unchanged. Each call to
 * {@link #read()} starts one pass, which may be produced lazily. Consume each source
 * before advancing and close the listing when done so it can release unread streams.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
@FunctionalInterface
public interface SourceReader {

	/**
	 * List the sources that exist now.
	 * @return the listing; close it when done
	 */
	SourceListing read();

}
