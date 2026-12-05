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

package org.springframework.ai.ingestion.parsing.markdown;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.BulletList;
import org.commonmark.node.Code;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.jspecify.annotations.Nullable;

import org.springframework.ai.ingestion.Fingerprintable;
import org.springframework.ai.ingestion.parsing.Block;
import org.springframework.ai.ingestion.parsing.BlockType;
import org.springframework.ai.ingestion.parsing.DocumentParser;
import org.springframework.ai.ingestion.parsing.ParsedDocument;
import org.springframework.ai.ingestion.parsing.SourceText;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.util.Assert;
import org.springframework.util.MimeType;

/**
 * Reads Markdown files and keeps their structure.
 * <p>
 * It hands over the text of every heading, paragraph, list item, quote and code block,
 * indented code included, and leaves the cutting to the splitter. It has no options yet,
 * such as switches for code blocks, quotes and horizontal rules.
 * <p>
 * Headings, paragraphs, code blocks and list items each become a {@link Block} of their
 * own, with the Markdown syntax removed. Every block also records the headings it sits
 * under, such as {@code ["Install", "Linux"]}, so a splitter can cut at headings and keep
 * code blocks whole. A heading's own path includes the heading itself. A heading inside a
 * quote or a list item only applies until that quote or item ends.
 * <p>
 * Inside a block, a link keeps its text and drops its URL, and a line that was only
 * wrapped in the source becomes a space. HTML blocks, inline HTML tags and horizontal
 * rules are discarded.
 * <p>
 * The file is read as UTF-8. That is this parser's own choice, since the Markdown
 * specification leaves the encoding open. Invalid bytes make the parse fail, and so does
 * a document nested so deeply that it can't be parsed safely; the error names the source.
 * <p>
 * Front matter is not treated specially: the Markdown parser sees
 * {@code ---\ntitle: x\n---} as ordinary Markdown, which usually turns {@code title: x}
 * into a heading. Tables are not understood either and come out as paragraph text.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public final class MarkdownDocumentParser implements DocumentParser, Fingerprintable {

	private static final MimeType TEXT_MARKDOWN = MimeType.valueOf("text/markdown");

	// Raise when the same bytes would give other blocks
	private static final int VERSION = 1;

	private final Parser parser = Parser.builder().build();

	/**
	 * Create a Markdown parser.
	 */
	public MarkdownDocumentParser() {
	}

	@Override
	public List<MimeType> supportedMediaTypes() {
		return List.of(TEXT_MARKDOWN);
	}

	/**
	 * The parser's fingerprint. It has no settings yet.
	 * @return the fingerprint
	 * @since 0.1.0
	 */
	@Override
	public String fingerprint() {
		return "MarkdownDocumentParser/" + VERSION + "{}";
	}

	@Override
	public ParsedDocument parse(DocumentSource source) {
		Assert.notNull(source, "source must not be null");
		SourceText read = SourceText.read(source, StandardCharsets.UTF_8);
		BlockCollector collector = new BlockCollector();
		try {
			collector.collect(this.parser.parse(read.text()));
		}
		catch (StackOverflowError ex) {
			// Last resort: commonmark and the inline text walk recurse, so absurdly deep
			// nesting can still overflow. Fail this one source instead of the whole run.
			throw new IllegalArgumentException("Markdown in '" + source.sourceId() + "' is nested too deeply to parse",
					ex);
		}
		return ParsedDocument.of(source, read.contentHash(), collector.blocks, TEXT_MARKDOWN);
	}

	/**
	 * Walks the Markdown tree in source order and builds the blocks, remembering which
	 * headings are currently open. It uses a loop and the nodes' parent links instead of
	 * recursion, so deeply nested lists and quotes only cost memory, not stack.
	 */
	private static final class BlockCollector {

		private final List<Block> blocks = new ArrayList<>();

		private List<OpenHeading> openHeadings = new ArrayList<>();

		// Headings open when we entered each quote or list item we are inside of
		private final Deque<List<OpenHeading>> enclosingHeadings = new ArrayDeque<>();

		// Paragraphs of the current list item that haven't been written out yet
		private final List<String> itemParagraphs = new ArrayList<>();

		void collect(Node document) {
			Node node = document.getFirstChild();
			while (node != null) {
				if (isContainer(node) && node.getFirstChild() != null) {
					enter(node);
					node = node.getFirstChild();
				}
				else {
					handle(node);
					node = nextAfter(node, document);
				}
			}
			flushListItem();
		}

		// The next node in source order, leaving the containers we climb out of
		private @Nullable Node nextAfter(Node node, Node document) {
			Node current = node;
			while (current.getNext() == null) {
				current = current.getParent();
				if (current == document) {
					return null;
				}
				leave(current);
			}
			return current.getNext();
		}

		private void enter(Node container) {
			flushListItem();
			if (container instanceof BlockQuote || container instanceof ListItem) {
				this.enclosingHeadings.push(this.openHeadings);
				this.openHeadings = new ArrayList<>(this.openHeadings);
			}
		}

		private void leave(Node container) {
			flushListItem();
			if (container instanceof BlockQuote || container instanceof ListItem) {
				this.openHeadings = this.enclosingHeadings.pop();
			}
		}

		private void handle(Node node) {
			if (node instanceof Paragraph) {
				if (node.getParent() instanceof ListItem) {
					this.itemParagraphs.add(plainText(node));
				}
				else {
					add(BlockType.PARAGRAPH, plainText(node));
				}
				return;
			}
			flushListItem();
			if (node instanceof Heading heading) {
				addHeading(heading);
			}
			else if (node instanceof FencedCodeBlock code) {
				add(BlockType.CODE, stripTrailingNewline(code.getLiteral()));
			}
			else if (node instanceof IndentedCodeBlock code) {
				add(BlockType.CODE, stripTrailingNewline(code.getLiteral()));
			}
			// Anything else (HTML blocks, thematic breaks, empty containers) is left out
		}

		private static boolean isContainer(Node node) {
			return node instanceof BlockQuote || node instanceof BulletList || node instanceof OrderedList
					|| node instanceof ListItem;
		}

		private void addHeading(Heading heading) {
			String text = plainText(heading);
			if (text.isEmpty()) {
				return;
			}
			// A new heading closes every open heading at its level or deeper
			this.openHeadings.removeIf(open -> open.level() >= heading.getLevel());
			this.openHeadings.add(new OpenHeading(heading.getLevel(), text));
			add(BlockType.HEADING, text);
		}

		// Adjacent paragraphs of one list item are one block. Anything between them
		// (code, a nested list) ends it, so the blocks stay in source order.
		private void flushListItem() {
			if (!this.itemParagraphs.isEmpty()) {
				add(BlockType.LIST_ITEM, String.join("\n", this.itemParagraphs));
				this.itemParagraphs.clear();
			}
		}

		private void add(BlockType type, String text) {
			if (!text.isEmpty()) {
				this.blocks.add(new Block(type, text, this.openHeadings.stream().map(OpenHeading::text).toList()));
			}
		}

		private static String stripTrailingNewline(String literal) {
			return literal.endsWith("\n") ? literal.substring(0, literal.length() - 1) : literal;
		}

		private static String plainText(Node node) {
			StringBuilder text = new StringBuilder();
			node.accept(new AbstractVisitor() {

				@Override
				public void visit(Text visited) {
					text.append(visited.getLiteral());
				}

				@Override
				public void visit(Code visited) {
					text.append(visited.getLiteral());
				}

				@Override
				public void visit(SoftLineBreak visited) {
					text.append(' ');
				}

				@Override
				public void visit(HardLineBreak visited) {
					text.append('\n');
				}

			});
			return text.toString().strip();
		}

		private record OpenHeading(int level, String text) {
		}

	}

}
