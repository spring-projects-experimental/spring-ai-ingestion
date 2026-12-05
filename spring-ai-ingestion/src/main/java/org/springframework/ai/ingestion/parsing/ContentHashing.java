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

import java.io.InputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import org.springframework.util.Assert;

/**
 * Computes the content hash parsers put on a {@link ParsedDocument}.
 * <p>
 * The hash is the SHA-256 of the source's raw bytes, so it changes exactly when the file
 * changes, whatever the parser makes of it. Later it lets the ingestor skip a source
 * whose content hasn't changed since the last run.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public final class ContentHashing {

	private ContentHashing() {
	}

	/**
	 * Hash the given bytes.
	 * @param content the source's raw bytes
	 * @return the SHA-256 of the bytes, as lowercase hex
	 */
	public static String sha256(byte[] content) {
		Assert.notNull(content, "content must not be null");
		return HexFormat.of().formatHex(newDigest().digest(content));
	}

	/**
	 * Wrap a stream so everything read through it is hashed with SHA-256. Read the stream
	 * to the end, then call {@link #hexDigest(DigestInputStream)}.
	 * @param in the stream to hash while it is read
	 * @return the wrapping stream
	 */
	public static DigestInputStream sha256Stream(InputStream in) {
		Assert.notNull(in, "in must not be null");
		return new DigestInputStream(in, newDigest());
	}

	/**
	 * The SHA-256 of everything read so far through a stream from
	 * {@link #sha256Stream(InputStream)}, as lowercase hex.
	 * @param stream the wrapping stream, read to the end
	 * @return the hash
	 */
	public static String hexDigest(DigestInputStream stream) {
		Assert.notNull(stream, "stream must not be null");
		return HexFormat.of().formatHex(stream.getMessageDigest().digest());
	}

	private static MessageDigest newDigest() {
		try {
			return MessageDigest.getInstance("SHA-256");
		}
		catch (NoSuchAlgorithmException ex) {
			// every Java platform is required to support SHA-256
			throw new IllegalStateException(ex);
		}
	}

}
