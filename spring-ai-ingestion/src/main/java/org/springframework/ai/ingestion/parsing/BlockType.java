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

package org.springframework.ai.ingestion.parsing;

/**
 * What kind of content a {@link Block} holds.
 * <p>
 * More types arrive with the parsers that produce them, such as tables with the PDF
 * parser.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public enum BlockType {

	/**
	 * A heading or title.
	 */
	HEADING,

	/**
	 * A paragraph of running text.
	 */
	PARAGRAPH,

	/**
	 * A block of source code or other preformatted text, kept exactly as written.
	 */
	CODE,

	/**
	 * One item of a bulleted or numbered list.
	 */
	LIST_ITEM

}
