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

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.security.DigestInputStream;

import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.util.Assert;
import org.springframework.util.FileCopyUtils;

/**
 * The text of a source, read once, together with the hash of its bytes. Text-based
 * parsers start here.
 * <p>
 * {@link #read(DocumentSource, Charset)} reads the source strictly: bytes that are not
 * valid in the charset fail the read instead of being replaced, so a half-written file
 * never overwrites good content with garbled text. A byte order mark at the start is
 * dropped. The hash covers the exact bytes read, so a source that can be read only once
 * is still read only once.
 *
 * @param text the text, without a leading byte order mark
 * @param contentHash the SHA-256 of the source's bytes, as lowercase hex
 * @author Soby Chacko
 * @since 0.1.0
 */
public record SourceText(String text, String contentHash) {

	private static final char BYTE_ORDER_MARK = 0xFEFF;

	public SourceText {
		Assert.notNull(text, "text must not be null");
		Assert.hasText(contentHash, "contentHash must not be blank");
	}

	/**
	 * Read a source's text and hash its bytes.
	 * @param source the source to read
	 * @param charset the charset of its bytes
	 * @return the text and the hash
	 * @throws UncheckedIOException if the source can't be read or holds bytes that are
	 * not valid in the charset; the message names the source
	 * @since 0.1.0
	 */
	public static SourceText read(DocumentSource source, Charset charset) {
		Assert.notNull(source, "source must not be null");
		Assert.notNull(charset, "charset must not be null");
		String content;
		String hash;
		try (DigestInputStream in = ContentHashing.sha256Stream(source.resource().getInputStream());
				InputStreamReader reader = new InputStreamReader(in,
						charset.newDecoder()
							.onMalformedInput(CodingErrorAction.REPORT)
							.onUnmappableCharacter(CodingErrorAction.REPORT))) {
			content = FileCopyUtils.copyToString(reader);
			hash = ContentHashing.hexDigest(in);
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Failed to read " + source.sourceId(), ex);
		}
		if (!content.isEmpty() && content.charAt(0) == BYTE_ORDER_MARK) {
			content = content.substring(1);
		}
		return new SourceText(content, hash);
	}

}
