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
import java.util.List;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.EmbeddedDocument;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;

/**
 * A store that passes everything on to another store, writes down the calls, and can be
 * told to fail on the Nth {@code upsert}, the Nth filtered {@code delete} or the Nth
 * {@code delete} by id. It is how the tests stop a run halfway.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public final class CountingVectorStore implements VectorStore {

	private final VectorStore delegate;

	private final List<String> calls = new ArrayList<>();

	private int upsertCalls;

	private int deleteCalls;

	private int failOnUpsertCall = -1;

	private int failOnDeleteCall = -1;

	private int idDeleteCalls;

	private int failOnIdDeleteCall = -1;

	private int deleteIdsThenFail = -1;

	/**
	 * Create a store that passes everything on to the given one.
	 * @param delegate the store that does the work
	 * @since 0.1.0
	 */
	public CountingVectorStore(VectorStore delegate) {
		this.delegate = delegate;
	}

	/**
	 * Fail the Nth {@code upsert} counted from now, where 1 is the next one.
	 * @param n which upsert from now should fail
	 * @since 0.1.0
	 */
	public void failOnNextUpsertNumber(int n) {
		this.failOnUpsertCall = this.upsertCalls + n;
	}

	/**
	 * Fail the Nth filtered {@code delete} counted from now, where 1 is the next one.
	 * @param n which delete from now should fail
	 * @since 0.1.0
	 */
	public void failOnNextDeleteNumber(int n) {
		this.failOnDeleteCall = this.deleteCalls + n;
	}

	/**
	 * Fail the Nth {@code delete} by id counted from now, where 1 is the next one.
	 * @param n which delete by id from now should fail
	 * @since 0.1.0
	 */
	public void failOnNextIdDeleteNumber(int n) {
		this.failOnIdDeleteCall = this.idDeleteCalls + n;
	}

	/**
	 * On the next delete by id, delete up to this many ids in the real store, then fail.
	 * Later calls pass through normally so a test can retry the interrupted deletion.
	 * @param count how many ids to delete before failing
	 * @since 0.1.0
	 */
	public void failAfterDeletingIds(int count) {
		this.deleteIdsThenFail = count;
	}

	/**
	 * The calls made so far, in order, as "add", "upsert", "delete-ids" or "delete". This
	 * is the live list, not a copy, so a test may clear it.
	 * @return the calls
	 * @since 0.1.0
	 */
	public List<String> calls() {
		return this.calls;
	}

	@Override
	public String getName() {
		return this.delegate.getName();
	}

	@Override
	public void add(List<Document> documents) {
		this.calls.add("add");
		this.delegate.add(documents);
	}

	@Override
	public void upsert(List<EmbeddedDocument> entries) {
		this.calls.add("upsert");
		if (++this.upsertCalls == this.failOnUpsertCall) {
			throw new IllegalStateException("the store failed during upsert " + this.upsertCalls);
		}
		this.delegate.upsert(entries);
	}

	@Override
	public void delete(List<String> idList) {
		this.calls.add("delete-ids");
		if (++this.idDeleteCalls == this.failOnIdDeleteCall) {
			throw new IllegalStateException("the store failed during delete by id " + this.idDeleteCalls);
		}
		if (this.deleteIdsThenFail >= 0) {
			int count = Math.min(this.deleteIdsThenFail, idList.size());
			this.deleteIdsThenFail = -1;
			this.delegate.delete(idList.subList(0, count));
			throw new IllegalStateException("the store failed after deleting " + count + " ids");
		}
		this.delegate.delete(idList);
	}

	@Override
	public void delete(Filter.Expression filterExpression) {
		this.calls.add("delete");
		if (++this.deleteCalls == this.failOnDeleteCall) {
			throw new IllegalStateException("the store failed during delete " + this.deleteCalls);
		}
		this.delegate.delete(filterExpression);
	}

	@Override
	public List<Document> similaritySearch(SearchRequest request) {
		return this.delegate.similaritySearch(request);
	}

}
