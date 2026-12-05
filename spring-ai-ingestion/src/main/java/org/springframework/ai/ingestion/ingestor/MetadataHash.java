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

package org.springframework.ai.ingestion.ingestor;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import org.springframework.ai.ingestion.IngestionMetadata;
import org.springframework.ai.ingestion.parsing.ContentHashing;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.ai.ingestion.token.TokenCounter;
import org.springframework.util.MimeType;

/**
 * Hashes what a source contributes to its chunks besides its content: the metadata it
 * carries and its content type.
 * <p>
 * When either changes, the chunks must be written again even though the text is the same,
 * or they would keep an old access tag or an old category. Both are known from the
 * listing alone, so a source can be judged unchanged without opening it.
 * <p>
 * Keys the ingestor always overwrites on every chunk ({@code source_id} and the lineage
 * keys) are left out, since a caller's value for them never reaches a chunk.
 * <p>
 * The same metadata always gives the same hash, whatever order the map lists its keys in.
 * Each value is written with its type and length, so {@code 1} and {@code "1"}, or
 * {@code ["a,b"]} and {@code ["a", "b"]}, never give the same hash.
 * <p>
 * Only values that can be written without losing anything are accepted: text, booleans,
 * numbers, characters, enums, UUIDs, {@code java.util.Date}, the {@code java.time} types,
 * and maps with text keys, lists, sets and arrays of those. Anything else is refused,
 * since a value whose change could go unseen would leave its chunks with the old value.
 * Text with half of a surrogate pair is refused too, because it would hash the same as a
 * real {@code ?}, and so are a null map key and a map or list that contains itself.
 *
 * @author Soby Chacko
 */
final class MetadataHash {

	private MetadataHash() {
	}

	/**
	 * Hash the metadata and the content type of a source.
	 * @param source the source
	 * @return the SHA-256, as lowercase hex
	 * @throws IllegalArgumentException if a metadata value is of a type that is not
	 * accepted, or is text that is not valid UTF-16
	 */
	static String of(DocumentSource source) {
		StringBuilder canonical = new StringBuilder();
		MimeType contentType = source.contentType();
		if (contentType != null) {
			canonical.append('s');
			text(canonical, contentType.toString(), "content type");
		}
		else {
			canonical.append('n');
		}
		Map<String, Object> kept = new HashMap<>(source.metadata());
		kept.remove(IngestionMetadata.SOURCE_ID.value());
		ChunkIdentity.LINEAGE_KEYS.forEach(kept::remove);
		write(canonical, kept, "", Collections.newSetFromMap(new IdentityHashMap<>()));
		return ContentHashing.sha256(canonical.toString().getBytes(StandardCharsets.UTF_8));
	}

	// The key says where a refused value sits, such as "tags[2]" or "owner.name". The
	// containers holds the maps, collections and arrays being written, to catch a cycle.
	private static void write(StringBuilder out, @Nullable Object value, String key, Set<Object> containers) {
		if (value == null) {
			out.append('n');
		}
		else if (value instanceof String string) {
			out.append('s');
			text(out, string, key);
		}
		else if (value instanceof Map<?, ?> || value instanceof Collection<?> || value.getClass().isArray()) {
			if (!containers.add(value)) {
				throw new IllegalArgumentException("Metadata '" + key + "' contains itself, so it can't be written");
			}
			container(out, value, key, containers);
			containers.remove(value);
		}
		else {
			out.append('o');
			text(out, value.getClass().getName(), key);
			text(out, scalar(value, key), key);
		}
	}

	private static void container(StringBuilder out, Object value, String key, Set<Object> containers) {
		if (value instanceof Map<?, ?> map) {
			// Sorted by key, so the order the map was built in does not matter
			TreeMap<String, @Nullable Object> sorted = new TreeMap<>();
			map.forEach((name, entry) -> {
				if (name == null) {
					throw new IllegalArgumentException("Metadata '" + key + "' has a null key");
				}
				if (!(name instanceof String text)) {
					throw new IllegalArgumentException("Metadata '" + key + "' has a key of type "
							+ name.getClass().getName() + ", and only text keys can be compared from run to run");
				}
				sorted.put(text, entry);
			});
			out.append('m').append(sorted.size()).append(':');
			sorted.forEach((name, entry) -> {
				text(out, name, key);
				write(out, entry, key.isEmpty() ? name : key + "." + name, containers);
			});
		}
		else if (value instanceof Set<?> set) {
			// A set has no order of its own: sort the members by how they are written
			List<String> members = new ArrayList<>();
			for (Object member : set) {
				StringBuilder written = new StringBuilder();
				write(written, member, key + "[]", containers);
				members.add(written.toString());
			}
			members.sort(null);
			out.append('e').append(members.size()).append(':');
			members.forEach(out::append);
		}
		else if (value instanceof Collection<?> collection) {
			out.append('l').append(collection.size()).append(':');
			int i = 0;
			for (Object member : collection) {
				write(out, member, key + "[" + i++ + "]", containers);
			}
		}
		else {
			// An array is told apart from a list, and by the type of its members, since
			// stores write a byte[] as base64 and an int[] as numbers
			int length = Array.getLength(value);
			out.append('a');
			text(out, value.getClass().getComponentType().getName(), key);
			out.append(length).append(':');
			for (int i = 0; i < length; i++) {
				write(out, Array.get(value, i), key + "[" + i + "]", containers);
			}
		}
	}

	// Each written so that two different values never give the same text
	private static String scalar(Object value, String key) {
		if (value instanceof Boolean || value instanceof Byte || value instanceof Short || value instanceof Integer
				|| value instanceof Long || value instanceof BigInteger || value instanceof BigDecimal
				|| value instanceof UUID) {
			return value.toString();
		}
		if (value instanceof Double number) {
			return Long.toHexString(Double.doubleToLongBits(number));
		}
		if (value instanceof Float number) {
			return Integer.toHexString(Float.floatToIntBits(number));
		}
		if (value instanceof Character character && !Character.isSurrogate(character)) {
			return character.toString();
		}
		if (value instanceof Enum<?> constant) {
			return constant.name();
		}
		// Only Date itself: its subclasses, such as java.sql.Timestamp, hold more than
		// the milliseconds
		if (value.getClass() == Date.class) {
			return Long.toString(((Date) value).getTime());
		}
		// The java.time types write themselves in full, in ISO form
		if (value.getClass().getPackageName().equals("java.time")) {
			return value.toString();
		}
		throw refused(key, value);
	}

	private static void text(StringBuilder out, String text, String key) {
		int index = TokenCounter.unpairedSurrogateIndex(text);
		if (index >= 0) {
			throw new IllegalArgumentException("Metadata '" + key
					+ "' is not valid UTF-16: unpaired surrogate at index " + index + ", which would hash like a '?'");
		}
		out.append(text.length()).append(':').append(text);
	}

	private static IllegalArgumentException refused(String key, Object value) {
		return new IllegalArgumentException("Metadata '" + key + "' holds a " + value.getClass().getName()
				+ ", which CleanupMode.INCREMENTAL and FULL can't compare from run to run, "
				+ "so a change to it could go unseen. "
				+ "Use text, a number, a boolean, a date, or a list or map of those");
	}

}
