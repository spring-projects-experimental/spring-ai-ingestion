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

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.ingestion.Fingerprintable;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.util.Assert;
import org.springframework.util.MimeType;

/**
 * Reads plain text files. Each paragraph, meaning text separated by one or more blank
 * lines, becomes one {@link BlockType#PARAGRAPH} block. Paragraphs are all it recognizes:
 * a file with headings, lists or code belongs to a parser that understands its format,
 * such as the Markdown parser.
 * <p>
 * The text is read as UTF-8 unless another charset is given. Bytes that are not valid in
 * that charset make the parse fail instead of being replaced, so a half-written file
 * never overwrites good content with garbled text. Line endings are turned into
 * {@code \n}, so the same file gives the same text on every operating system.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public final class TextDocumentParser implements DocumentParser, Fingerprintable {

	private static final MimeType TEXT_PLAIN = MimeType.valueOf("text/plain");

	// Raise when the same bytes would give other blocks
	private static final int VERSION = 1;

	private final Charset charset;

	/**
	 * Create a parser that reads UTF-8.
	 */
	public TextDocumentParser() {
		this(StandardCharsets.UTF_8);
	}

	/**
	 * Create a parser that reads the given charset.
	 * @param charset the charset of the files
	 */
	public TextDocumentParser(Charset charset) {
		Assert.notNull(charset, "charset must not be null");
		this.charset = charset;
	}

	@Override
	public List<MimeType> supportedMediaTypes() {
		return List.of(TEXT_PLAIN);
	}

	/**
	 * The parser's fingerprint, which includes the charset.
	 * @return the fingerprint
	 * @since 0.1.0
	 */
	@Override
	public String fingerprint() {
		return "TextDocumentParser/" + VERSION + "{charset=" + this.charset.name() + "}";
	}

	@Override
	public ParsedDocument parse(DocumentSource source) {
		Assert.notNull(source, "source must not be null");
		SourceText read = SourceText.read(source, this.charset);
		return ParsedDocument.of(source, read.contentHash(), blocks(read.text()), TEXT_PLAIN);
	}

	// One pass over the lines: a blank line ends the paragraph. A regex split would
	// recurse once per blank line and overflow the stack on long runs of them.
	private static List<Block> blocks(String text) {
		List<Block> blocks = new ArrayList<>();
		List<String> paragraph = new ArrayList<>();
		for (String line : text.replaceAll("\\R", "\n").split("\n", -1)) {
			if (line.isBlank()) {
				addParagraph(blocks, paragraph);
			}
			else {
				paragraph.add(line);
			}
		}
		addParagraph(blocks, paragraph);
		return blocks;
	}

	private static void addParagraph(List<Block> blocks, List<String> lines) {
		if (!lines.isEmpty()) {
			blocks.add(Block.of(BlockType.PARAGRAPH, String.join("\n", lines).strip()));
			lines.clear();
		}
	}

}
