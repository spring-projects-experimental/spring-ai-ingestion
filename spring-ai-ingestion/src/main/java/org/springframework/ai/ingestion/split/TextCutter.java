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

import org.springframework.ai.ingestion.token.TokenCounter;

/**
 * Cuts one text that is too big for a single chunk into pieces of at most
 * {@code chunkSize} tokens.
 * <p>
 * Every piece starts where the previous one ended, minus a small overlap, so no character
 * is lost and none is ever cut in half: cuts fall between characters, never inside a
 * surrogate pair. Pieces are trimmed of leading and trailing whitespace, except that code
 * keeps the indentation of its first line, and the size and the overlap are measured on
 * the trimmed text, which is what is returned. Every piece adds text the one before it
 * did not contain. The result depends only on the text and the settings.
 * <p>
 * Where it cuts: after the last sentence end in the window (a {@code .}, {@code ?} or
 * {@code !} followed by whitespace, or a line break), as long as that keeps at least half
 * the window. Otherwise at the last whitespace, and as a last resort at the window's end.
 * Code is cut only at line breaks, so lines stay whole, unless a single line is longer
 * than a piece.
 * <p>
 * It works on characters, never on slices of tokens, so a multi-byte character is never
 * split; token counts only decide how far a piece may reach.
 *
 * @author Soby Chacko
 */
final class TextCutter {

	// A token almost never covers more than this many characters. It only bounds how
	// much text is counted for one piece; a piece is never required to reach it.
	private static final int MAX_CHARS_PER_TOKEN = 16;

	private final int chunkSize;

	private final int chunkOverlap;

	TextCutter(int chunkSize, int chunkOverlap) {
		this.chunkSize = chunkSize;
		this.chunkOverlap = chunkOverlap;
	}

	List<String> cut(String text, boolean code) {
		List<String> pieces = new ArrayList<>();
		for (int[] range : ranges(text, code)) {
			pieces.add(text.substring(range[0], range[1]));
		}
		return pieces;
	}

	/**
	 * The pieces as {@code [start, end)} positions in the text, already trimmed of
	 * whitespace. Kept apart from {@link #cut} so tests can check where pieces sit.
	 */
	List<int[]> ranges(String text, boolean code) {
		List<int[]> ranges = new ArrayList<>();
		int length = text.length();
		int start = 0;
		// How far the text has been emitted, ignoring trailing whitespace. Every new
		// piece must reach beyond it.
		int emitted = 0;
		while (true) {
			start = skipLeading(text, start, code);
			if (start >= length) {
				break;
			}
			int end = largestEnd(text, start);
			if (end <= emitted) {
				// The overlap left no room for new text: carry on from what was emitted
				start = emitted;
				continue;
			}
			int cut = (end == length) ? length : chooseCut(text, start, end, emitted, code);
			if (code && cut < length) {
				cut = keepFirstLineWhole(text, start, cut);
			}
			cut = fitTrimmed(text, start, cut, emitted);
			if (cut < 0) {
				start = emitted;
				continue;
			}
			int trimmedEnd = trimEnd(text, start, cut);
			if (trimmedEnd <= start) {
				// Only indentation fits in the window: drop it, the content comes next
				start = skipWhitespace(text, start);
				continue;
			}
			if (trimmedEnd <= emitted) {
				// Only whitespace would be new: carry on from what was emitted
				start = emitted;
				continue;
			}
			ranges.add(new int[] { start, trimmedEnd });
			emitted = trimmedEnd;
			if (cut == length) {
				break;
			}
			start = nextStart(text, start, cut, code);
		}
		return ranges;
	}

	private static int skipWhitespace(String text, int from) {
		int i = from;
		while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
			i++;
		}
		return i;
	}

	/**
	 * Where the content starts, skipping the whitespace in front of it. For code only the
	 * blank lines are skipped, so the first line keeps its indentation: dropping it would
	 * change how the code nests.
	 */
	static int skipLeading(String text, int from, boolean code) {
		int content = skipWhitespace(text, from);
		if (!code || content >= text.length()) {
			return content;
		}
		// Only the whitespace in front of the content matters, so look no further back
		for (int i = content - 1; i >= from; i--) {
			if (text.charAt(i) == '\n') {
				return i + 1;
			}
		}
		// Indentation only counts at the start of a line
		boolean atLineStart = from == 0 || text.charAt(from - 1) == '\n';
		return atLineStart ? from : content;
	}

	private static int trimEnd(String text, int start, int end) {
		int i = end;
		while (i > start && Character.isWhitespace(text.charAt(i - 1))) {
			i--;
		}
		return i;
	}

	// The furthest end for which text[start, end) fits. The start of the search is known
	// to fit, so the answer always does, even if token counts were not strictly growing.
	private int largestEnd(String text, int start) {
		int low = start + Character.charCount(text.codePointAt(start));
		int high = (int) Math.min(text.length(), (long) start + (long) this.chunkSize * MAX_CHARS_PER_TOKEN);
		// The cap only keeps counting cheap. If everything up to it still fits, as with a
		// long run of spaces, look further so the piece can reach as far as it may.
		while (high < text.length()
				&& TokenCounter.count(text.substring(start, endBefore(text, high))) <= this.chunkSize) {
			high = (int) Math.min(text.length(), (long) start + 2L * (high - start));
		}
		while (low < high) {
			int middle = (low + high + 1) >>> 1;
			int end = endBefore(text, middle);
			if (end > low && TokenCounter.count(text.substring(start, end)) <= this.chunkSize) {
				low = end;
			}
			else {
				high = middle - 1;
			}
		}
		return low;
	}

	private int chooseCut(String text, int start, int end, int emitted, boolean code) {
		int cut = code ? lineBreakCut(text, start, end, emitted) : sentenceCut(text, start, end, emitted);
		if (cut <= Math.max(start, emitted) || cut >= end) {
			return end;
		}
		return cut;
	}

	// Token counts of prefixes do not always grow with the text (a longer prefix can cost
	// fewer tokens), so the window search can stop inside a line that fits. A line that
	// fits on its own is counted directly and never split. Only a piece that starts at
	// the start of a line needs this: a line that was already cut was too long to begin
	// with. A line start comes up once per line, so each line is counted at most once.
	private int keepFirstLineWhole(String text, int start, int cut) {
		if (start > 0 && text.charAt(start - 1) != '\n') {
			return cut;
		}
		int lineBreak = text.indexOf('\n', start);
		int lineEnd = (lineBreak < 0) ? text.length() : lineBreak + 1;
		if (cut >= lineEnd) {
			return cut;
		}
		int lineTokens = TokenCounter.count(text.substring(start, trimEnd(text, start, lineEnd)));
		return (lineTokens <= this.chunkSize) ? lineEnd : cut;
	}

	// The cut must keep the trimmed piece within the limit: trimming can change how the
	// text is split into tokens. Back off until it fits; -1 if that leaves no new text.
	private int fitTrimmed(String text, int start, int cut, int emitted) {
		int fitted = cut;
		while (TokenCounter.count(text.substring(start, trimEnd(text, start, fitted))) > this.chunkSize) {
			fitted = endBefore(text, fitted - 1);
			if (fitted <= start || fitted <= emitted) {
				return -1;
			}
		}
		return fitted;
	}

	// The token counter rejects half an emoji, so every position we cut or count at must
	// fall between whole characters: back off an end, and move on a start.
	private static int endBefore(String text, int index) {
		return (index < text.length() && Character.isLowSurrogate(text.charAt(index))
				&& Character.isHighSurrogate(text.charAt(index - 1))) ? index - 1 : index;
	}

	private static int startAfter(String text, int index) {
		return (index > 0 && index < text.length() && Character.isLowSurrogate(text.charAt(index))
				&& Character.isHighSurrogate(text.charAt(index - 1))) ? index + 1 : index;
	}

	private static int lineBreakCut(String text, int start, int end, int emitted) {
		// Look back only as far as this piece starts, not to the start of the whole text
		for (int i = end - 1; i >= start; i--) {
			if (text.charAt(i) == '\n') {
				return (i + 1 > emitted) ? i + 1 : -1;
			}
		}
		return -1;
	}

	private static int sentenceCut(String text, int start, int end, int emitted) {
		int minimum = Math.max(start + (end - start) / 2, emitted);
		for (int i = end - 1; i >= minimum; i--) {
			if (endsSentence(text, i)) {
				return i + 1;
			}
		}
		for (int i = end - 1; i > Math.max(start, emitted); i--) {
			if (Character.isWhitespace(text.charAt(i))) {
				return i;
			}
		}
		return -1;
	}

	private static boolean endsSentence(String text, int index) {
		char c = text.charAt(index);
		if (c == '\n') {
			return true;
		}
		return (c == '.' || c == '?' || c == '!')
				&& (index + 1 == text.length() || Character.isWhitespace(text.charAt(index + 1)));
	}

	// Where the next piece starts: back from the cut by about chunkOverlap tokens, but
	// never more than half of this piece, so every piece moves the text forward
	private int nextStart(String text, int start, int cut, boolean code) {
		if (this.chunkOverlap == 0) {
			return cut;
		}
		int low = start + (cut - start) / 2;
		int high = cut;
		while (low < high) {
			int middle = (low + high) >>> 1;
			if (overlapTokens(text, startAfter(text, middle), cut, code) <= this.chunkOverlap) {
				high = middle;
			}
			else {
				low = middle + 1;
			}
		}
		int next = alignToBoundary(text, low, cut, code);
		// Aligning, and trimming the front of the next piece, can change the token count,
		// so check the overlap that is really shared and move forward until it fits
		while (next < cut && overlapTokens(text, startAfter(text, next), cut, code) > this.chunkOverlap) {
			int following = alignToBoundary(text, next + 1, cut, code);
			next = (following > next) ? following : cut;
		}
		return Math.max(startAfter(text, next), start + 1);
	}

	// The tokens the next piece will share with this one, once trimmed
	private static int overlapTokens(String text, int from, int cut, boolean code) {
		int begin = skipLeading(text, from, code);
		return (begin >= cut) ? 0 : TokenCounter.count(text.substring(begin, trimEnd(text, begin, cut)));
	}

	// Start the overlap at the beginning of a word (or a line, for code), not in the
	// middle
	private static int alignToBoundary(String text, int position, int cut, boolean code) {
		for (int i = position; i < cut; i++) {
			char c = text.charAt(i);
			boolean boundary = code ? c == '\n' : Character.isWhitespace(c);
			if (boundary) {
				return i + 1;
			}
		}
		// Code without a line break to start from gets no overlap; text keeps its
		// position
		return code ? cut : position;
	}

}
