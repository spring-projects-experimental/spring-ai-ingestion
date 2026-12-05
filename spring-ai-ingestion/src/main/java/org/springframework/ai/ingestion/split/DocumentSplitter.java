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

package org.springframework.ai.ingestion.split;

import java.util.List;
import java.util.function.Function;

import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.parsing.ParsedDocument;

/**
 * Turns one parsed {@link ParsedDocument} into chunks, the pieces of text that get
 * embedded and stored.
 * <p>
 * A splitter returns the chunks in reading order and gives them text only. It does not
 * choose ids or add metadata about where a chunk came from. The ingestor does that right
 * afterwards, in one place, so that every splitter gets stable chunk ids without knowing
 * anything about scopes or runs. A splitter must also be pure: the same document always
 * gives the same chunks.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
@FunctionalInterface
public interface DocumentSplitter extends Function<ParsedDocument, List<Document>> {

	/**
	 * Split a document into chunks.
	 * @param document the parsed document
	 * @return the chunks in reading order, empty if the document has no content
	 * @since 0.1.0
	 */
	List<Document> split(ParsedDocument document);

	@Override
	default List<Document> apply(ParsedDocument document) {
		return split(document);
	}

}
