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
import java.util.Map;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.Fingerprintable;
import org.springframework.ai.ingestion.parsing.Block;
import org.springframework.ai.ingestion.parsing.BlockType;
import org.springframework.ai.ingestion.parsing.ParsedDocument;
import org.springframework.ai.ingestion.token.TokenCounter;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests every {@link DocumentSplitter} should pass. Extend it and say how to create the
 * splitter and how many tokens a chunk may hold.
 * <p>
 * The tests check what safe re-runs depend on: the same document always gives the same
 * chunks, chunks come in reading order, none is too big to embed, and no text is lost.
 *
 * @author Soby Chacko
 */
abstract class AbstractDocumentSplitterTests {

	/**
	 * Create the splitter under test.
	 * @return the splitter
	 */
	protected abstract DocumentSplitter createSplitter();

	/**
	 * The most tokens the splitter under test allows in a chunk.
	 * @return the limit
	 */
	protected abstract int chunkLimit();

	@Test
	void documentWithoutBlocksGivesNoChunks() {
		assertThat(createSplitter().split(document())).isEmpty();
	}

	@Test
	void sameDocumentGivesTheSameChunks() {
		DocumentSplitter splitter = createSplitter();
		ParsedDocument document = sampleDocument();

		assertThat(texts(splitter.split(document))).isEqualTo(texts(splitter.split(document)));
	}

	@Test
	void chunksComeInReadingOrder() {
		List<String> chunks = texts(createSplitter().split(sampleDocument()));

		String all = String.join(" ", chunks);
		assertThat(all.indexOf("Chapter one")).isLessThan(all.indexOf("Chapter two"));
		assertThat(all.indexOf("Chapter two")).isLessThan(all.indexOf("Chapter three"));
	}

	@Test
	void everyWordOfTheInputAppearsInSomeChunk() {
		ParsedDocument document = sampleDocument();
		String all = String.join(" ", texts(createSplitter().split(document)));

		for (Block block : document.blocks()) {
			for (String word : block.text().split("\\s+")) {
				assertThat(all).contains(word);
			}
		}
	}

	@Test
	void noChunkIsBiggerThanTheLimit() {
		for (String chunk : texts(createSplitter().split(sampleDocument()))) {
			assertThat(TokenCounter.count(chunk)).isLessThanOrEqualTo(chunkLimit());
		}
	}

	@Test
	void chunksHoldTextOnly() {
		for (Document chunk : createSplitter().split(sampleDocument())) {
			assertThat(chunk.getText()).isNotBlank();
			assertThat(chunk.getMetadata()).isEmpty();
		}
	}

	@Test
	void twoSplittersMadeAlikeHaveTheSameFingerprint() {
		DocumentSplitter splitter = createSplitter();
		Assumptions.assumeTrue(splitter instanceof Fingerprintable, "the splitter has no fingerprint");

		String fingerprint = ((Fingerprintable) splitter).fingerprint();

		assertThat(fingerprint).isNotBlank().isEqualTo(((Fingerprintable) createSplitter()).fingerprint());
	}

	// Chapters of several paragraphs, long enough to need more than one chunk. Each
	// paragraph uses words of its own, so a lost paragraph can't hide behind another.
	private static ParsedDocument sampleDocument() {
		return document(Block.of(BlockType.HEADING, "Chapter one"), Block.of(BlockType.PARAGRAPH, paragraph("alpha")),
				Block.of(BlockType.HEADING, "Chapter two"), Block.of(BlockType.PARAGRAPH, "A short paragraph."),
				Block.of(BlockType.CODE, "line1\nline2\nline3"), Block.of(BlockType.HEADING, "Chapter three"),
				Block.of(BlockType.PARAGRAPH, paragraph("gamma")));
	}

	private static String paragraph(String prefix) {
		StringBuilder paragraph = new StringBuilder();
		for (int i = 0; i < 60; i++) {
			paragraph.append(prefix).append(i).append(" has some words in it. ");
		}
		return paragraph.toString().strip();
	}

	static ParsedDocument document(Block... blocks) {
		return new ParsedDocument("docs/a.md", "hash", List.of(blocks), Map.of());
	}

	static List<String> texts(List<Document> chunks) {
		return chunks.stream().map(Document::getText).toList();
	}

}
