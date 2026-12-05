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

package org.springframework.ai.ingestion.state;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.VectorSpace;
import org.springframework.util.Assert;

/**
 * Keeps the ingestion state in memory, for tests and for jobs that run repeatedly inside
 * one long-lived application.
 * <p>
 * Everything is lost when the application stops. The next run then knows no source, so it
 * embeds and writes every source again, as a first run would. Use a repository that keeps
 * its state when that cost matters.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public final class InMemoryIngestionStateRepository implements IngestionStateRepository {

	private final Map<Key, IngestionRecord> records = new ConcurrentHashMap<>();

	private final Map<IngestionScope, VectorSpace> vectorSpaces = new ConcurrentHashMap<>();

	/**
	 * Create an empty repository.
	 * @since 0.1.0
	 */
	public InMemoryIngestionStateRepository() {
	}

	@Override
	public Optional<IngestionRecord> find(IngestionScope scope, String sourceId) {
		Assert.notNull(scope, "scope must not be null");
		Assert.notNull(sourceId, "sourceId must not be null");
		return Optional.ofNullable(this.records.get(new Key(scope, sourceId)));
	}

	@Override
	public List<String> findSourceIds(IngestionScope scope) {
		Assert.notNull(scope, "scope must not be null");
		return this.records.keySet().stream().filter(key -> key.scope().equals(scope)).map(Key::sourceId).toList();
	}

	@Override
	public void save(IngestionRecord record) {
		Assert.notNull(record, "record must not be null");
		this.records.put(new Key(record.scope(), record.sourceId()), record);
	}

	@Override
	public void delete(IngestionScope scope, String sourceId) {
		Assert.notNull(scope, "scope must not be null");
		Assert.notNull(sourceId, "sourceId must not be null");
		this.records.remove(new Key(scope, sourceId));
	}

	@Override
	public Optional<VectorSpace> findVectorSpace(IngestionScope scope) {
		Assert.notNull(scope, "scope must not be null");
		return Optional.ofNullable(this.vectorSpaces.get(scope));
	}

	@Override
	public void saveVectorSpace(IngestionScope scope, VectorSpace vectorSpace) {
		Assert.notNull(scope, "scope must not be null");
		Assert.notNull(vectorSpace, "vectorSpace must not be null");
		this.vectorSpaces.put(scope, vectorSpace);
	}

	private record Key(IngestionScope scope, String sourceId) {
	}

}
