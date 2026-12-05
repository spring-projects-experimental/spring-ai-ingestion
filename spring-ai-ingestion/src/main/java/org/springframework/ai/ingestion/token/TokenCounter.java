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

package org.springframework.ai.ingestion.token;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;

/**
 * Counts tokens the way OpenAI's {@code cl100k_base} tokenizer does, so chunk sizes match
 * what most embedding models measure. The splitter and the embedder both count with it,
 * so they agree on how big a piece of text is.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public final class TokenCounter {

	// Loaded once: building an encoding reads the whole vocabulary
	private static final Encoding ENCODING = Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.CL100K_BASE);

	private TokenCounter() {
	}

	/**
	 * Count the tokens in a text. Special markers such as {@code <|endoftext|>} count as
	 * ordinary text, so user content can never make counting fail.
	 * @param text the text
	 * @return the number of tokens
	 * @since 0.1.0
	 */
	public static int count(String text) {
		return ENCODING.countTokensOrdinary(text);
	}

	/**
	 * Find text that is not valid UTF-16: half of a character outside the basic range,
	 * such as an emoji. It can't be counted or embedded properly.
	 * @param text the text
	 * @return the index of the first unpaired surrogate, or -1 if the text is valid
	 * @since 0.1.0
	 */
	public static int unpairedSurrogateIndex(String text) {
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (Character.isHighSurrogate(c) && i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) {
				i++;
			}
			else if (Character.isSurrogate(c)) {
				return i;
			}
		}
		return -1;
	}

}
