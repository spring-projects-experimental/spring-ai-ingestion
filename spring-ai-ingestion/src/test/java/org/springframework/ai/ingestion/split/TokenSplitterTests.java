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

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import org.springframework.ai.ingestion.parsing.Block;
import org.springframework.ai.ingestion.parsing.BlockType;
import org.springframework.ai.ingestion.parsing.ParsedDocument;
import org.springframework.ai.ingestion.token.TokenCounter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * Tests for {@link TokenSplitter}.
 *
 * @author Soby Chacko
 */
class TokenSplitterTests extends AbstractDocumentSplitterTests {

	private static final int LIMIT = 50;

	@Override
	protected DocumentSplitter createSplitter() {
		return TokenSplitter.builder().chunkSize(LIMIT).chunkOverlap(10).build();
	}

	@Override
	protected int chunkLimit() {
		return LIMIT;
	}

	// Fingerprints are stored with every source, so a change to one re-indexes everything
	@Test
	void fingerprintNamesEverySetting() {
		assertThat(TokenSplitter.builder().build().fingerprint())
			.isEqualTo("TokenSplitter/1{chunkSize=512,chunkOverlap=64}");
		assertThat(TokenSplitter.builder().chunkSize(256).build().fingerprint())
			.isEqualTo("TokenSplitter/1{chunkSize=256,chunkOverlap=64}");
		assertThat(TokenSplitter.builder().chunkOverlap(0).build().fingerprint())
			.isEqualTo("TokenSplitter/1{chunkSize=512,chunkOverlap=0}");
	}

	@Test
	void invalidSettingsAreRejected() {
		assertThatIllegalArgumentException().isThrownBy(() -> TokenSplitter.builder().chunkSize(7).build())
			.withMessageContaining("chunkSize");
		assertThatIllegalArgumentException()
			.isThrownBy(() -> TokenSplitter.builder().chunkSize(20).chunkOverlap(-1).build())
			.withMessageContaining("negative");
		assertThatIllegalArgumentException()
			.isThrownBy(() -> TokenSplitter.builder().chunkSize(20).chunkOverlap(20).build())
			.withMessageContaining("smaller");
	}

	@Test
	void smallDocumentIsOneChunkWithBlocksSeparatedByABlankLine() {
		ParsedDocument document = document(Block.of(BlockType.HEADING, "Install"),
				Block.of(BlockType.PARAGRAPH, "Run the script."));

		assertThat(texts(TokenSplitter.builder().build().split(document)))
			.containsExactly("Install\n\nRun the script.");
	}

	@Test
	void blocksArePackedUntilTheLimitAndNeverSplitWhenTheyFit() {
		// ten tokens per block, a blank line is one more: two blocks fit in 25, three do
		// not
		List<Block> blocks = IntStream.range(0, 5)
			.mapToObj(i -> Block.of(BlockType.PARAGRAPH, words(String.valueOf((char) ('a' + i)), 10)))
			.toList();
		TokenSplitter splitter = TokenSplitter.builder().chunkSize(25).chunkOverlap(0).build();

		List<String> chunks = texts(splitter.split(document(blocks.toArray(new Block[0]))));

		assertThat(chunks).hasSize(3);
		assertThat(chunks.get(0)).isEqualTo(blocks.get(0).text() + "\n\n" + blocks.get(1).text());
		assertThat(chunks.get(1)).isEqualTo(blocks.get(2).text() + "\n\n" + blocks.get(3).text());
		assertThat(chunks.get(2)).isEqualTo(blocks.get(4).text());
	}

	@Test
	void chunksOfWholeBlocksDoNotRepeatThePreviousChunk() {
		TokenSplitter splitter = TokenSplitter.builder().chunkSize(25).chunkOverlap(10).build();
		List<Block> blocks = IntStream.range(0, 4)
			.mapToObj(i -> Block.of(BlockType.PARAGRAPH, words(String.valueOf((char) ('a' + i)), 20)))
			.toList();

		List<String> chunks = texts(splitter.split(document(blocks.toArray(new Block[0]))));

		assertThat(chunks).containsExactlyElementsOf(blocks.stream().map(Block::text).toList());
	}

	@Test
	void aBlockThatIsTooBigIsCutAtSentenceEndsWithOverlap() {
		String paragraph = IntStream.range(0, 80)
			.mapToObj(i -> "Sentence number " + i + " is right here.")
			.collect(Collectors.joining(" "));
		ParsedDocument document = document(Block.of(BlockType.PARAGRAPH, paragraph));

		List<String> chunks = texts(createSplitter().split(document));

		assertThat(chunks.size()).isGreaterThan(3);
		assertThat(chunks).allSatisfy(chunk -> assertThat(TokenCounter.count(chunk)).isLessThanOrEqualTo(LIMIT));
		assertThat(chunks.subList(0, chunks.size() - 1)).allSatisfy(chunk -> assertThat(chunk).endsWith("."));
		assertCovers(paragraph, chunks);
		// consecutive chunks share some text
		for (int i = 1; i < chunks.size(); i++) {
			String previous = chunks.get(i - 1);
			String firstSentence = chunks.get(i).split("(?<=\\.) ")[0];
			assertThat(previous).contains(firstSentence);
		}
	}

	@Test
	void withOverlapEveryChunkAddsTextTheLastOneDidNot() {
		// many lengths, so the end of the text falls at every position relative to a cut
		for (int sentences = 20; sentences < 90; sentences++) {
			String text = IntStream.range(0, sentences)
				.mapToObj(i -> "Sentence number " + i + " is right here.")
				.collect(Collectors.joining(" "));

			List<String> chunks = texts(createSplitter().split(document(Block.of(BlockType.PARAGRAPH, text))));

			int previousStart = -1;
			int previousEnd = 0;
			for (String chunk : chunks) {
				int start = text.indexOf(chunk, previousStart + 1);
				assertThat(start + chunk.length()).as("chunk adds text, %d sentences", sentences)
					.isGreaterThan(previousEnd);
				previousStart = start;
				previousEnd = start + chunk.length();
			}
			assertThat(previousEnd).isEqualTo(text.length());
		}
	}

	@Test
	void withoutOverlapNextChunkStartsWhereThePreviousEnded() {
		String paragraph = IntStream.range(0, 80)
			.mapToObj(i -> "Sentence number " + i + " is right here.")
			.collect(Collectors.joining(" "));
		TokenSplitter splitter = TokenSplitter.builder().chunkSize(LIMIT).chunkOverlap(0).build();

		List<String> chunks = texts(splitter.split(document(Block.of(BlockType.PARAGRAPH, paragraph))));

		assertThat(String.join(" ", chunks)).isEqualTo(paragraph);
	}

	@Test
	void aCodeBlockThatIsTooBigIsCutBetweenLines() {
		List<String> lines = IntStream.range(0, 60)
			.mapToObj(i -> "    int value" + i + " = compute(" + i + ");")
			.toList();
		String code = String.join("\n", lines);

		List<String> chunks = texts(createSplitter().split(document(Block.of(BlockType.CODE, code))));

		assertThat(chunks.size()).isGreaterThan(2);
		for (String chunk : chunks) {
			assertThat(lines).containsAll(List.of(chunk.split("\n")));
			assertThat(TokenCounter.count(chunk)).isLessThanOrEqualTo(LIMIT);
		}
		assertCovers(code, chunks);
	}

	@Test
	void aSingleWordLongerThanAChunkIsStillCutAndNothingIsLost() {
		String word = IntStream.range(0, 1_500).mapToObj(Integer::toString).collect(Collectors.joining());

		List<String> chunks = texts(createSplitter().split(document(Block.of(BlockType.PARAGRAPH, word))));

		assertThat(chunks.size()).isGreaterThan(5);
		assertThat(chunks).allSatisfy(chunk -> assertThat(TokenCounter.count(chunk)).isLessThanOrEqualTo(LIMIT));
		assertCovers(word, chunks);
	}

	@Test
	void theTailOfABigBlockIsNotDropped() {
		String text = IntStream.range(0, 200).mapToObj(i -> "n" + i).collect(Collectors.joining(" ")) + " ok";

		List<String> chunks = texts(createSplitter().split(document(Block.of(BlockType.PARAGRAPH, text))));

		assertThat(chunks.get(chunks.size() - 1)).endsWith(" ok");
		assertCovers(text, chunks);
	}

	@Test
	void textWithEmojiAndAccentsIsNeverBroken() {
		String text = IntStream.range(0, 300)
			.mapToObj(i -> "😀 café" + i + " 日本語 ñandú 🎉")
			.collect(Collectors.joining(" "));
		TokenSplitter splitter = TokenSplitter.builder().chunkSize(20).chunkOverlap(5).build();

		List<String> chunks = texts(splitter.split(document(Block.of(BlockType.PARAGRAPH, text))));

		assertThat(chunks.size()).isGreaterThan(10);
		for (String chunk : chunks) {
			assertThat(chunk).doesNotContain("�");
			// a broken character would not survive being written as UTF-8 and read back
			assertThat(new String(chunk.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)).isEqualTo(chunk);
			assertThat(TokenCounter.count(chunk)).isLessThanOrEqualTo(20);
		}
		assertCovers(text, chunks);
	}

	@Test
	void specialMarkersInTheTextAreOrdinaryText() {
		String text = ("<|endoftext|> " + words("x", 100)).strip();

		List<String> chunks = texts(createSplitter().split(document(Block.of(BlockType.PARAGRAPH, text))));

		assertThat(chunks.get(0)).startsWith("<|endoftext|>");
	}

	@Test
	void aLargeDocumentIsSplitQuickly() {
		String big = IntStream.range(0, 200_000).mapToObj(i -> "word" + i).collect(Collectors.joining(" "));
		ParsedDocument document = document(Block.of(BlockType.PARAGRAPH, big));

		List<String> chunks = assertTimeoutPreemptively(Duration.ofSeconds(60),
				() -> texts(TokenSplitter.builder().build().split(document)));

		assertThat(chunks.size()).isGreaterThan(100);
		assertCovers(big, chunks);
	}

	@Test
	void headingsAndParagraphsKeepTheirOrderAcrossChunks() {
		ParsedDocument document = document(Block.of(BlockType.HEADING, "First"),
				Block.of(BlockType.PARAGRAPH, words("a", 30)), Block.of(BlockType.HEADING, "Second"),
				Block.of(BlockType.PARAGRAPH, words("b", 30)));

		List<String> chunks = texts(createSplitter().split(document));

		assertThat(chunks.get(0)).startsWith("First");
		assertThat(chunks.get(chunks.size() - 1)).endsWith(words("b", 30));
		assertThat(String.join("\n", chunks).indexOf("First")).isLessThan(String.join("\n", chunks).indexOf("Second"));
	}

	// "prefix prefix ..." repeated count times
	private static String words(String prefix, int count) {
		return IntStream.range(0, count).mapToObj(i -> prefix + " ").collect(Collectors.joining()).strip();
	}

	// Every character of the original is in some chunk: each chunk is a piece of the
	// original, in order, and between two chunks nothing but whitespace is left out
	private static void assertCovers(String original, List<String> chunks) {
		assertThat(chunks).isNotEmpty();
		int previousStart = -1;
		int previousEnd = 0;
		for (String chunk : chunks) {
			int start = original.indexOf(chunk, previousStart + 1);
			assertThat(start).as("chunk is a piece of the original, after the previous one").isGreaterThanOrEqualTo(0);
			if (start > previousEnd) {
				assertThat(original.substring(previousEnd, start)).as("text between chunks").isBlank();
			}
			previousStart = start;
			previousEnd = Math.max(previousEnd, start + chunk.length());
		}
		assertThat(original.substring(previousEnd)).as("text after the last chunk").isBlank();
	}

	@Test
	void trimmingDoesNotPushAChunkOverTheLimit() {
		// the leading space merges into the first word's token; without it there is one
		// more
		String text = " " + "tremendous ".repeat(8);
		TextCutter cutter = new TextCutter(8, 0);

		assertThat(cutter.cut(text, false))
			.allSatisfy(piece -> assertThat(TokenCounter.count(piece)).isLessThanOrEqualTo(8));
		List<int[]> ranges = cutter.ranges(text, false);
		assertThat(ranges.get(ranges.size() - 1)[1]).isEqualTo(text.stripTrailing().length());
	}

	@Test
	void aLargeOverlapStillAddsNewTextToEveryChunk() {
		String text = "one two three. abcdefghijklmnopqrstuvwxyz0123456789";
		TextCutter cutter = new TextCutter(8, 7);

		List<int[]> ranges = cutter.ranges(text, false);

		int previousEnd = 0;
		for (int[] range : ranges) {
			assertThat(range[1]).as("piece %s adds text", text.substring(range[0], range[1]))
				.isGreaterThan(previousEnd);
			previousEnd = range[1];
		}
		assertThat(previousEnd).isEqualTo(text.length());
	}

	@Test
	void theSharedOverlapNeverExceedsTheSetting() {
		String text = "t        .gamma tremd\t2.";
		TextCutter cutter = new TextCutter(8, 2);

		List<int[]> ranges = cutter.ranges(text, false);

		for (int i = 1; i < ranges.size(); i++) {
			int[] previous = ranges.get(i - 1);
			int[] current = ranges.get(i);
			if (current[0] < previous[1]) {
				assertThat(TokenCounter.count(text.substring(current[0], previous[1]))).isLessThanOrEqualTo(2);
			}
		}
	}

	@Test
	void blankBlocksGiveNoChunks() {
		assertThat(texts(createSplitter().split(document(Block.of(BlockType.PARAGRAPH, " \t\n"))))).isEmpty();
		assertThat(texts(createSplitter().split(document(Block.of(BlockType.PARAGRAPH, " ".repeat(5_000)))))).isEmpty();
	}

	@Test
	void blocksAreTrimmedAndBlankOnesDoNotSeparateOthers() {
		ParsedDocument document = document(Block.of(BlockType.PARAGRAPH, "  first  "),
				Block.of(BlockType.PARAGRAPH, "   "), Block.of(BlockType.PARAGRAPH, "second\n"));

		assertThat(texts(createSplitter().split(document))).containsExactly("first\n\nsecond");
	}

	@Test
	void unpairedSurrogatesAreRejectedWithTheSourceName() {
		ParsedDocument document = document(Block.of(BlockType.PARAGRAPH, "broken \uD83D end"));

		assertThatIllegalArgumentException().isThrownBy(() -> createSplitter().split(document))
			.withMessageContaining("docs/a.md")
			.withMessageContaining("UTF-16");
	}

	@Test
	void randomTextsKeepEveryGuaranteeAtEverySetting() {
		String[] alphabet = { "a", "b", "word", "tremendous", " ", " ", "  ", "\t", "\n", ".", "! ", "? ", ",", "😀",
				"日本語", "é", "0123456789", "<|endoftext|>", "\u00A0", "x" };
		Random random = new Random(42);
		for (int round = 0; round < 3_000; round++) {
			int size = 8 + random.nextInt(40);
			int overlap = random.nextInt(size);
			StringBuilder builder = new StringBuilder();
			int parts = 1 + random.nextInt(120);
			for (int i = 0; i < parts; i++) {
				builder.append(alphabet[random.nextInt(alphabet.length)]);
				if (random.nextInt(4) == 0) {
					builder.append(round % 7).append(i);
				}
			}
			String text = builder.toString();
			boolean code = random.nextBoolean();

			List<int[]> ranges = new TextCutter(size, overlap).ranges(text, code);

			String context = "round " + round + " size " + size + " overlap " + overlap + " code " + code + " text "
					+ text.replace("\n", "\\n");
			int previousEnd = 0;
			for (int[] range : ranges) {
				String piece = text.substring(range[0], range[1]);
				assertThat(piece).as(context).isNotBlank().isEqualTo(code ? piece.stripTrailing() : piece.strip());
				assertThat(TokenCounter.count(piece)).as(context).isLessThanOrEqualTo(size);
				assertThat(range[1]).as("adds text: " + context).isGreaterThan(previousEnd);
				assertThat(text.substring(Math.min(previousEnd, range[0]), range[0])).as("no gap: " + context)
					.isBlank();
				if (range[0] < previousEnd) {
					String shared = text.substring(range[0], previousEnd);
					assertThat(TokenCounter.count(code ? shared.stripTrailing() : shared.strip())).as(context)
						.isLessThanOrEqualTo(overlap);
				}
				// a broken character would not survive being written as UTF-8 and read
				// back
				assertThat(new String(piece.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)).as(context)
					.isEqualTo(piece);
				previousEnd = range[1];
			}
			if (code) {
				assertEveryLineThatFitsIsWhole(text, ranges, size, context);
			}
			assertThat(text.substring(previousEnd)).as("nothing lost at the end: " + context).isBlank();
			assertThat(ranges.isEmpty()).as(context).isEqualTo(text.isBlank());
			assertThat(new TextCutter(size, overlap).ranges(text, code)).as("deterministic: " + context)
				.usingRecursiveComparison()
				.isEqualTo(ranges);
		}
	}

	@Test
	void codeKeepsItsIndentation() {
		TokenSplitter splitter = TokenSplitter.builder().build();

		assertThat(texts(splitter.split(document(Block.of(BlockType.CODE, "    first()\n    second()")))))
			.containsExactly("    first()\n    second()");
		assertThat(texts(splitter.split(document(Block.of(BlockType.CODE, "\n\n    first()\n    second()\n\n")))))
			.containsExactly("    first()\n    second()");
	}

	@Test
	void proseIsStillTrimmedOfIndentation() {
		assertThat(texts(TokenSplitter.builder().build().split(document(Block.of(BlockType.PARAGRAPH, "   text  ")))))
			.containsExactly("text");
	}

	@Test
	void aCodeLineThatFitsTheBudgetIsNeverSplitByTheWindowCap() {
		String code = "x" + " ".repeat(200) + "y\n" + "z ".repeat(20);

		List<String> pieces = new TextCutter(8, 0).cut(code, true);

		assertThat(pieces.get(0)).isEqualTo("x" + " ".repeat(200) + "y");
	}

	@Test
	void aCodeLineThatFitsIsKeptWholeEvenWhenAPrefixOfItCostsMore() {
		// "a b c d e f g functio" costs 9 tokens but the whole line costs 8, so token
		// counts do not always grow with the text
		String code = "a b c d e f g function\ntail";

		assertThat(new TextCutter(8, 0).cut(code, true)).containsExactly("a b c d e f g function", "tail");
	}

	@Test
	void aCodeLineWithTrailingSpacesIsStillKeptWhole() {
		// the spaces put the line break far past the end of the window
		String code = "a b c d e f g function" + " ".repeat(100) + "\ntail";

		assertThat(new TextCutter(8, 0).cut(code, true)).containsExactly("a b c d e f g function", "tail");
	}

	@Test
	void aLongRunOfSpacesDoesNotLimitHowFarAPieceReaches() {
		String text = "start" + " ".repeat(300) + "end";

		// three tokens or so in total: one piece, however many characters it spans
		assertThat(new TextCutter(20, 0).cut(text, false)).containsExactly(text);
	}

	// A line that fits the limit on its own must sit whole inside at least one piece
	private static void assertEveryLineThatFitsIsWhole(String text, List<int[]> ranges, int size, String context) {
		int lineStart = 0;
		while (lineStart < text.length()) {
			int lineBreak = text.indexOf('\n', lineStart);
			int lineEnd = (lineBreak < 0) ? text.length() : lineBreak;
			String line = text.substring(lineStart, lineEnd);
			if (!line.isBlank() && TokenCounter.count(line.stripTrailing()) <= size) {
				int contentStart = lineStart + (line.length() - line.stripLeading().length());
				int contentEnd = lineStart + line.stripTrailing().length();
				assertThat(ranges).as("line '%s' kept whole: %s", line, context)
					.anyMatch(range -> range[0] <= contentStart && range[1] >= contentEnd);
			}
			lineStart = lineEnd + 1;
		}
	}

	// Quadratic cost made 8 MiB take over a minute; linear cost takes about a second
	@Test
	void aVeryLongCodeLineIsSplitInLinearTime() {
		String line = "word ".repeat(1_600_000);

		List<String> chunks = assertTimeoutPreemptively(Duration.ofSeconds(30),
				() -> texts(TokenSplitter.builder().build().split(document(Block.of(BlockType.CODE, line)))));

		assertThat(chunks.size()).isGreaterThan(1_000);
		assertThat(chunks).allSatisfy(chunk -> assertThat(chunk).startsWith("word"));
	}

}
