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

import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.Fingerprintable;
import org.springframework.ai.ingestion.parsing.Block;
import org.springframework.ai.ingestion.parsing.BlockType;
import org.springframework.ai.ingestion.parsing.ParsedDocument;
import org.springframework.ai.ingestion.token.TokenCounter;
import org.springframework.util.Assert;

/**
 * Splits a document into chunks of at most a set number of tokens, without breaking up
 * the blocks the parser found.
 * <p>
 * Whole blocks are packed together, in reading order and separated by a blank line, for
 * as long as the chunk stays within the limit. A block that is too big on its own is cut
 * into several chunks that overlap by up to the configured number of tokens, preferring
 * to cut at the end of a sentence. Code is cut only between lines, unless a single line
 * is longer than a chunk. Chunks made of whole blocks start at a block boundary and do
 * not repeat the previous chunk. Code keeps the indentation of its first line. No text is
 * dropped and no character is broken. The same document always gives the same chunk text;
 * the {@code Document} objects themselves carry throwaway random ids, which the ingestor
 * replaces. Blocks with no text are skipped, and text that is not valid UTF-16 is
 * rejected.
 * <p>
 * Two things are not configurable yet. Sentence ends are only recognized as {@code .},
 * {@code ?}, {@code !} and line breaks, which suits English but not scripts such as
 * Japanese, whose texts are then cut at whitespace or at the limit. Tokens are always
 * counted with {@code cl100k_base}, which matches OpenAI's embedding models but may
 * differ from other models.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public final class TokenSplitter implements DocumentSplitter, Fingerprintable {

	/**
	 * The default chunk size, in tokens.
	 */
	public static final int DEFAULT_CHUNK_SIZE = 512;

	/**
	 * The default overlap between the chunks cut from one big block, in tokens.
	 */
	public static final int DEFAULT_CHUNK_OVERLAP = 64;

	// A single character can take a few tokens, so smaller limits could not be kept
	private static final int MIN_CHUNK_SIZE = 8;

	private static final String BLOCK_SEPARATOR = "\n\n";

	// Raise when the same document would give other chunks
	private static final int VERSION = 1;

	private final int chunkSize;

	private final int chunkOverlap;

	private final TextCutter cutter;

	private TokenSplitter(Builder builder) {
		this.chunkSize = builder.chunkSize;
		this.chunkOverlap = builder.chunkOverlap;
		this.cutter = new TextCutter(builder.chunkSize, builder.chunkOverlap);
	}

	/**
	 * Start building a splitter.
	 * @return a builder with the default settings
	 * @since 0.1.0
	 */
	public static Builder builder() {
		return new Builder();
	}

	/**
	 * The splitter's fingerprint, which includes the chunk size and the overlap.
	 * @return the fingerprint
	 * @since 0.1.0
	 */
	@Override
	public String fingerprint() {
		return "TokenSplitter/" + VERSION + "{chunkSize=" + this.chunkSize + ",chunkOverlap=" + this.chunkOverlap + "}";
	}

	@Override
	public List<Document> split(ParsedDocument document) {
		Assert.notNull(document, "document must not be null");
		List<String> chunks = new ArrayList<>();
		String current = "";
		for (Block block : document.blocks()) {
			String text = trimmed(block);
			if (text.isEmpty()) {
				continue;
			}
			requireValidUtf16(document.sourceId(), text);
			if (TokenCounter.count(text) > this.chunkSize) {
				flush(chunks, current);
				current = "";
				chunks.addAll(this.cutter.cut(text, block.type() == BlockType.CODE));
				continue;
			}
			if (current.isEmpty()) {
				// Already counted above, and it fits
				current = text;
				continue;
			}
			String joined = current + BLOCK_SEPARATOR + text;
			if (TokenCounter.count(joined) <= this.chunkSize) {
				current = joined;
			}
			else {
				flush(chunks, current);
				current = text;
			}
		}
		flush(chunks, current);
		return chunks.stream().map(Document::new).toList();
	}

	// Code keeps the indentation of its first line, or the nesting of the rest would
	// change
	private static String trimmed(Block block) {
		String text = block.text();
		if (block.type() == BlockType.CODE) {
			return text.substring(TextCutter.skipLeading(text, 0, true)).stripTrailing();
		}
		return text.strip();
	}

	// Text with half of an emoji can't be counted, and would end up in a chunk as it is
	private static void requireValidUtf16(String sourceId, String text) {
		int index = TokenCounter.unpairedSurrogateIndex(text);
		if (index >= 0) {
			throw new IllegalArgumentException(
					"Text of source '" + sourceId + "' is not valid UTF-16: unpaired surrogate at index " + index);
		}
	}

	private static void flush(List<String> chunks, String current) {
		if (!current.isEmpty()) {
			chunks.add(current);
		}
	}

	/**
	 * Builds a {@link TokenSplitter}.
	 *
	 * @since 0.1.0
	 */
	public static final class Builder {

		private int chunkSize = DEFAULT_CHUNK_SIZE;

		private int chunkOverlap = DEFAULT_CHUNK_OVERLAP;

		private Builder() {
		}

		/**
		 * The most tokens a chunk may hold. At least 8.
		 * @param chunkSize the limit in tokens
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder chunkSize(int chunkSize) {
			this.chunkSize = chunkSize;
			return this;
		}

		/**
		 * How many tokens each chunk repeats from the one before it, when a big block had
		 * to be cut. Zero turns overlap off; it must be smaller than the chunk size.
		 * @param chunkOverlap the overlap in tokens
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder chunkOverlap(int chunkOverlap) {
			this.chunkOverlap = chunkOverlap;
			return this;
		}

		/**
		 * Build the splitter.
		 * @return the splitter
		 * @since 0.1.0
		 */
		public TokenSplitter build() {
			Assert.isTrue(this.chunkSize >= MIN_CHUNK_SIZE, "chunkSize must be at least " + MIN_CHUNK_SIZE);
			Assert.isTrue(this.chunkOverlap >= 0, "chunkOverlap must not be negative");
			Assert.isTrue(this.chunkOverlap < this.chunkSize, "chunkOverlap must be smaller than chunkSize");
			return new TokenSplitter(this);
		}

	}

}
