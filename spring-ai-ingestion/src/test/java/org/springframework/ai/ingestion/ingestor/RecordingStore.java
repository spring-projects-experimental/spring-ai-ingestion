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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.EmbeddedDocument;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;

/**
 * A store that keeps what it is given, supports upsert, and can be told to fail. Shared
 * with other modules through the test-jar.
 *
 * @author Soby Chacko
 */
public final class RecordingStore implements VectorStore {

	/** The rows the store holds now, by id. */
	public final Map<String, Document> rows = new LinkedHashMap<>();

	public final Map<String, float[]> vectors = new LinkedHashMap<>();

	/** Every chunk ever written, in order, including ones replaced or deleted since. */
	public final List<Document> upserted = new ArrayList<>();

	public final List<String> calls = new ArrayList<>();

	public final List<List<String>> idDeletes = new ArrayList<>();

	public int deleteThisManyThenFail = -1;

	/** Fail the next delete by id before deleting anything, once. */
	public boolean failNextDelete;

	public int failOnUpsertCall = -1;

	// When 0 or more: write only this many chunks of an upsert, then fail, like a store
	// that dies halfway
	public int writeThisManyThenFail = -1;

	public int upsertCalls;

	@Override
	public void add(List<Document> documents) {
		this.calls.add("add");
		documents.forEach(document -> this.rows.put(document.getId(), document));
	}

	@Override
	public void upsert(List<EmbeddedDocument> entries) {
		this.calls.add("upsert");
		if (++this.upsertCalls == this.failOnUpsertCall) {
			throw new IllegalStateException("store is down");
		}
		List<EmbeddedDocument> written = (this.writeThisManyThenFail >= 0)
				? entries.subList(0, Math.min(this.writeThisManyThenFail, entries.size())) : entries;
		written.forEach(entry -> {
			this.rows.put(entry.document().getId(), entry.document());
			this.vectors.put(entry.document().getId(), entry.embedding());
			this.upserted.add(entry.document());
		});
		if (this.writeThisManyThenFail >= 0) {
			throw new IllegalStateException("store failed after " + written.size() + " chunks");
		}
	}

	@Override
	public void delete(List<String> idList) {
		this.calls.add("delete-ids");
		this.idDeletes.add(List.copyOf(idList));
		if (this.failNextDelete) {
			this.failNextDelete = false;
			throw new IllegalStateException("delete failed");
		}
		List<String> deleted = (this.deleteThisManyThenFail >= 0)
				? idList.subList(0, Math.min(this.deleteThisManyThenFail, idList.size())) : idList;
		deleted.forEach(id -> {
			this.rows.remove(id);
			this.vectors.remove(id);
		});
		if (this.deleteThisManyThenFail >= 0) {
			throw new IllegalStateException("store failed after deleting " + deleted.size() + " chunks");
		}
	}

	@Override
	public void delete(Filter.Expression filterExpression) {
		this.calls.add("delete");
		List<String> matching = this.rows.values()
			.stream()
			.filter(row -> matches(filterExpression, row.getMetadata()))
			.map(Document::getId)
			.toList();
		matching.forEach(id -> {
			this.rows.remove(id);
			this.vectors.remove(id);
		});
	}

	// Evaluates the filters the ingestor builds: AND, == and != on metadata. A row
	// without the key counts as not equal, as in Qdrant and Redis.
	private static boolean matches(Filter.Operand operand, Map<String, Object> metadata) {
		if (operand instanceof Filter.Group group) {
			return matches(group.content(), metadata);
		}
		Filter.Expression expression = (Filter.Expression) operand;
		return switch (expression.type()) {
			case AND -> matches(expression.left(), metadata) && matches(expression.right(), metadata);
			case EQ -> java.util.Objects.equals(metadata.get(key(expression)), value(expression));
			case NE -> !java.util.Objects.equals(metadata.get(key(expression)), value(expression));
			default -> throw new UnsupportedOperationException("Filter not supported by the test store: " + expression);
		};
	}

	private static String key(Filter.Expression expression) {
		return ((Filter.Key) expression.left()).key();
	}

	private static Object value(Filter.Expression expression) {
		return ((Filter.Value) expression.right()).value();
	}

	@Override
	public List<Document> similaritySearch(SearchRequest request) {
		return List.of();
	}

}
