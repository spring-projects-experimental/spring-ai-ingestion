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

package org.springframework.ai.ingestion.state.jdbc;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.VectorSpace;
import org.springframework.ai.ingestion.parsing.ContentHashing;
import org.springframework.ai.ingestion.state.IngestionRecord;
import org.springframework.ai.ingestion.state.IngestionStateRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.Assert;

/**
 * Keeps the ingestion state in PostgreSQL, so that it survives a restart and the next run
 * still skips what did not change.
 * <p>
 * It uses two tables, {@code AI_INGESTION_RECORD} with one row per source and
 * {@code AI_INGESTION_VECTOR_SPACE} with one row per scope. They are not created for you:
 * run the script at {@link #POSTGRESQL_SCHEMA} once, for example with Spring's
 * {@code ResourceDatabasePopulator}, or copy it into your own migrations. The state can
 * live in the same database as a pgvector store, or in any other PostgreSQL database.
 * <p>
 * Each save is a single statement, so a record is either saved in full or not at all.
 * Times are kept to the microsecond, as PostgreSQL stores them. Rows are found by the
 * SHA-256 of the scope and the source id, so ids of any length fit PostgreSQL's index;
 * the two values are kept in full and checked on every read. Listing a scope's source ids
 * uses a separate indexed scope digest, together with the full scope, so even long scope
 * names can be looked up efficiently.
 * <p>
 * Saves and deletes refuse to run inside a Spring-managed transaction, or on a connection
 * that does not commit each statement on its own. The vector store writes outside any
 * such transaction, so a rollback would bring back a record that no longer matches the
 * store, and a later run would skip a source it should write again. Run the ingestion
 * outside any transaction, on connections with auto-commit on, as a connection pool gives
 * by default.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public final class JdbcIngestionStateRepository implements IngestionStateRepository {

	/**
	 * Where the PostgreSQL schema script is on the classpath.
	 * @since 0.1.0
	 */
	public static final String POSTGRESQL_SCHEMA = "org/springframework/ai/ingestion/state/jdbc/schema-postgresql.sql";

	private static final String FIND_RECORD = """
			SELECT scope, source_id, version, content_hash, metadata_hash, pipeline_fingerprint, chunk_ids,
			pending_chunk_ids, finished, run_id, updated_at
			FROM AI_INGESTION_RECORD WHERE id = ?""";

	private static final String FIND_SOURCE_IDS = """
			SELECT source_id FROM AI_INGESTION_RECORD WHERE scope_key = ? AND scope = ?""";

	private static final String SAVE_RECORD = """
			INSERT INTO AI_INGESTION_RECORD (id, scope, source_id, version, content_hash, metadata_hash,
			pipeline_fingerprint, chunk_ids, pending_chunk_ids, finished, run_id, updated_at, scope_key)
			VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
			ON CONFLICT (id) DO UPDATE SET version = EXCLUDED.version,
			content_hash = EXCLUDED.content_hash, metadata_hash = EXCLUDED.metadata_hash,
			pipeline_fingerprint = EXCLUDED.pipeline_fingerprint, chunk_ids = EXCLUDED.chunk_ids,
			pending_chunk_ids = EXCLUDED.pending_chunk_ids, finished = EXCLUDED.finished,
			run_id = EXCLUDED.run_id, updated_at = EXCLUDED.updated_at""";

	private static final String FIND_VECTOR_SPACE = """
			SELECT scope, model, dimensions FROM AI_INGESTION_VECTOR_SPACE WHERE id = ?""";

	private static final String DELETE_RECORD = """
			DELETE FROM AI_INGESTION_RECORD WHERE id = ? AND scope = ? AND source_id = ?""";

	private static final String SAVE_VECTOR_SPACE = """
			INSERT INTO AI_INGESTION_VECTOR_SPACE (id, scope, model, dimensions) VALUES (?, ?, ?, ?)
			ON CONFLICT (id) DO UPDATE SET model = EXCLUDED.model, dimensions = EXCLUDED.dimensions""";

	private final JdbcTemplate jdbcTemplate;

	/**
	 * Create a repository over the database the template connects to.
	 * @param jdbcTemplate the template
	 * @since 0.1.0
	 */
	public JdbcIngestionStateRepository(JdbcTemplate jdbcTemplate) {
		Assert.notNull(jdbcTemplate, "jdbcTemplate must not be null");
		this.jdbcTemplate = jdbcTemplate;
	}

	@Override
	public Optional<IngestionRecord> find(IngestionScope scope, String sourceId) {
		Assert.notNull(scope, "scope must not be null");
		Assert.notNull(sourceId, "sourceId must not be null");
		List<IngestionRecord> found = this.jdbcTemplate.query(FIND_RECORD, (row, i) -> {
			check(row, scope, sourceId);
			return record(scope, sourceId, row);
		}, key(scope.id(), sourceId));
		return found.stream().findFirst();
	}

	@Override
	public List<String> findSourceIds(IngestionScope scope) {
		Assert.notNull(scope, "scope must not be null");
		return List.copyOf(this.jdbcTemplate.queryForList(FIND_SOURCE_IDS, String.class, key(scope.id()), scope.id()));
	}

	@Override
	public void save(IngestionRecord record) {
		Assert.notNull(record, "record must not be null");
		refuseTransaction();
		this.jdbcTemplate.update(connection -> {
			requireAutoCommit(connection);
			PreparedStatement statement = connection.prepareStatement(SAVE_RECORD);
			statement.setString(1, key(record.scope().id(), record.sourceId()));
			statement.setString(2, record.scope().id());
			statement.setString(3, record.sourceId());
			statement.setString(4, record.version());
			statement.setString(5, record.contentHash());
			statement.setString(6, record.metadataHash());
			statement.setString(7, record.pipelineFingerprint());
			statement.setArray(8, connection.createArrayOf("text", record.chunkIds().toArray()));
			statement.setArray(9, connection.createArrayOf("text", record.pendingChunkIds().toArray()));
			statement.setBoolean(10, record.finished());
			statement.setString(11, record.runId());
			statement.setObject(12, OffsetDateTime.ofInstant(record.updatedAt(), ZoneOffset.UTC));
			statement.setString(13, key(record.scope().id()));
			return statement;
		});
	}

	@Override
	public void delete(IngestionScope scope, String sourceId) {
		Assert.notNull(scope, "scope must not be null");
		Assert.notNull(sourceId, "sourceId must not be null");
		refuseTransaction();
		int deleted = this.jdbcTemplate.update(connection -> {
			requireAutoCommit(connection);
			PreparedStatement statement = connection.prepareStatement(DELETE_RECORD);
			statement.setString(1, key(scope.id(), sourceId));
			statement.setString(2, scope.id());
			statement.setString(3, sourceId);
			return statement;
		});
		if (deleted == 0) {
			// Missing is harmless; a row with this key but another identity is not.
			find(scope, sourceId);
		}
	}

	@Override
	public Optional<VectorSpace> findVectorSpace(IngestionScope scope) {
		Assert.notNull(scope, "scope must not be null");
		List<VectorSpace> found = this.jdbcTemplate.query(FIND_VECTOR_SPACE, (row, i) -> {
			check(row, scope, null);
			return VectorSpace.of(row.getString("model"), row.getInt("dimensions"));
		}, key(scope.id()));
		return found.stream().findFirst();
	}

	@Override
	public void saveVectorSpace(IngestionScope scope, VectorSpace vectorSpace) {
		Assert.notNull(scope, "scope must not be null");
		Assert.notNull(vectorSpace, "vectorSpace must not be null");
		refuseTransaction();
		this.jdbcTemplate.update(connection -> {
			requireAutoCommit(connection);
			PreparedStatement statement = connection.prepareStatement(SAVE_VECTOR_SPACE);
			statement.setString(1, key(scope.id()));
			statement.setString(2, scope.id());
			statement.setString(3, vectorSpace.model());
			statement.setInt(4, vectorSpace.dimensions());
			return statement;
		});
	}

	private static void refuseTransaction() {
		if (TransactionSynchronizationManager.isActualTransactionActive()) {
			throw new IllegalStateException("The ingestion state can't be changed inside a transaction: the vector "
					+ "store writes outside it, so a rollback would leave the state out of step with the store. "
					+ "Run the ingestion outside any transaction");
		}
	}

	// A connection that leaves the commit to someone else may roll the change back later
	private static void requireAutoCommit(Connection connection) throws SQLException {
		if (!connection.getAutoCommit()) {
			throw new IllegalStateException("The ingestion state can't be changed on a connection with auto-commit "
					+ "off: the change could be rolled back after the vector store was written, leaving the state out "
					+ "of step with the store. Use connections that commit each statement");
		}
	}

	// The SHA-256 of the parts, each with its length in front, so that scope "ab" with
	// source "c" never gives the key of scope "a" with source "bc"
	private static String key(String... parts) {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		for (String part : parts) {
			byte[] encoded = part.getBytes(StandardCharsets.UTF_8);
			bytes.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(encoded.length).array());
			bytes.writeBytes(encoded);
		}
		return ContentHashing.sha256(bytes.toByteArray());
	}

	// The row was found by its key: make sure it really is the one asked for
	private static void check(ResultSet row, IngestionScope scope, @Nullable String sourceId) throws SQLException {
		boolean same = scope.id().equals(row.getString("scope"))
				&& (sourceId == null || sourceId.equals(row.getString("source_id")));
		if (!same) {
			throw new IllegalStateException("The ingestion state row found for scope '" + scope.id() + "'"
					+ ((sourceId != null) ? " and source '" + sourceId + "'" : "") + " belongs to another one");
		}
	}

	private static IngestionRecord record(IngestionScope scope, String sourceId, ResultSet row) throws SQLException {
		return new IngestionRecord(scope, sourceId, row.getString("version"), row.getString("content_hash"),
				row.getString("metadata_hash"), row.getString("pipeline_fingerprint"), ids(row, "chunk_ids"),
				ids(row, "pending_chunk_ids"), row.getBoolean("finished"), row.getString("run_id"),
				row.getObject("updated_at", OffsetDateTime.class).toInstant());
	}

	private static List<String> ids(ResultSet row, String column) throws SQLException {
		Array array = row.getArray(column);
		try {
			return Arrays.asList((String[]) array.getArray());
		}
		finally {
			array.free();
		}
	}

}
