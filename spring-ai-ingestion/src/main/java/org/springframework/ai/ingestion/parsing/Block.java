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

import java.util.List;

import org.springframework.util.Assert;

/**
 * One piece of a parsed document, such as a heading, a paragraph or a code block.
 * <p>
 * Keeping these apart, instead of flattening a file into one string, lets a splitter cut
 * at headings and keep code blocks whole.
 *
 * @param type what kind of content this is
 * @param text the content, without markup such as Markdown's {@code #}, and with
 * {@code \n} as its only line break
 * @param headingPath the headings this block sits under, outermost first, such as
 * {@code ["Install", "Linux"]}; empty at the top of a document
 * @author Soby Chacko
 * @since 0.1.0
 */
public record Block(BlockType type, String text, List<String> headingPath) {

	public Block {
		Assert.notNull(type, "type must not be null");
		Assert.notNull(text, "text must not be null");
		Assert.notNull(headingPath, "headingPath must not be null");
		headingPath = List.copyOf(headingPath);
	}

	/**
	 * Create a block that sits under no heading.
	 * @param type what kind of content this is
	 * @param text the content
	 * @return the block
	 */
	public static Block of(BlockType type, String text) {
		return new Block(type, text, List.of());
	}

}
