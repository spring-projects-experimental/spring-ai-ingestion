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
import java.util.Optional;

import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.VectorSpace;
import org.springframework.ai.ingestion.state.InMemoryIngestionStateRepository;
import org.springframework.ai.ingestion.state.IngestionRecord;
import org.springframework.ai.ingestion.state.IngestionStateRepository;

/**
 * A state repository that keeps records in memory, writes down the calls, and can be told
 * to fail on the Nth save, on every find, or on every vector space lookup. It is how the
 * tests stop a run between the store and the state.
 */
final class CountingStateRepository implements IngestionStateRepository {

	private final IngestionStateRepository delegate = new InMemoryIngestionStateRepository();

	final List<String> calls = new ArrayList<>();

	final List<IngestionRecord> savedRecords = new ArrayList<>();

	private int saveCalls;

	private int failOnSaveCall = -1;

	boolean failFinds;

	boolean failVectorSpaces;

	boolean failDeletes;

	boolean failSourceIds;

	// Fail the Nth save counted from now, where 1 is the next one
	void failOnNextSaveNumber(int n) {
		this.failOnSaveCall = this.saveCalls + n;
	}

	@Override
	public Optional<IngestionRecord> find(IngestionScope scope, String sourceId) {
		this.calls.add("find");
		if (this.failFinds) {
			throw new IllegalStateException("the state repository failed during find");
		}
		return this.delegate.find(scope, sourceId);
	}

	@Override
	public List<String> findSourceIds(IngestionScope scope) {
		this.calls.add("find-source-ids");
		if (this.failSourceIds) {
			throw new IllegalStateException("the state repository failed during findSourceIds");
		}
		return this.delegate.findSourceIds(scope);
	}

	@Override
	public void save(IngestionRecord record) {
		this.calls.add(record.finished() ? "save-finished" : "save-unfinished");
		if (++this.saveCalls == this.failOnSaveCall) {
			throw new IllegalStateException("the state repository failed during save " + this.saveCalls);
		}
		this.delegate.save(record);
		this.savedRecords.add(record);
	}

	@Override
	public void delete(IngestionScope scope, String sourceId) {
		this.calls.add("delete");
		if (this.failDeletes) {
			throw new IllegalStateException("the state repository failed during delete");
		}
		this.delegate.delete(scope, sourceId);
	}

	@Override
	public Optional<VectorSpace> findVectorSpace(IngestionScope scope) {
		this.calls.add("find-vector-space");
		if (this.failVectorSpaces) {
			throw new IllegalStateException("the state repository failed during findVectorSpace");
		}
		return this.delegate.findVectorSpace(scope);
	}

	@Override
	public void saveVectorSpace(IngestionScope scope, VectorSpace vectorSpace) {
		this.calls.add("save-vector-space");
		this.delegate.saveVectorSpace(scope, vectorSpace);
	}

}
