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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import redis.clients.jedis.RedisClient;

import org.springframework.ai.document.Document;

/**
 * Reads every row of a Redis vector store straight from Redis.
 * <p>
 * A nearest-neighbour search would not do: when many chunks have the same text, and so
 * the same vector, Redis's vector index does not reliably return all of them once rows
 * have been overwritten and deleted, although the rows are all there.
 *
 * @author Soby Chacko
 */
final class RedisRows {

	private RedisRows() {
	}

	/**
	 * Read the rows whose keys start with the given prefix.
	 * @param client the client
	 * @param prefix the store's key prefix
	 * @return the rows, with their text and the metadata keys the tests read
	 */
	@SuppressWarnings("unchecked")
	static List<Document> read(RedisClient client, String prefix) {
		List<Document> rows = new ArrayList<>();
		for (String key : client.keys(prefix + "*")) {
			Map<String, Object> json = (Map<String, Object>) client.jsonGet(key);
			Map<String, Object> metadata = new HashMap<>();
			for (String name : List.of("scope", "source_id", "parent_document_id", "ingestion_run_id")) {
				if (json.get(name) != null) {
					metadata.put(name, json.get(name));
				}
			}
			rows.add(Document.builder()
				.id(key.substring(prefix.length()))
				.text((String) json.get("content"))
				.metadata(metadata)
				.build());
		}
		return rows;
	}

}
