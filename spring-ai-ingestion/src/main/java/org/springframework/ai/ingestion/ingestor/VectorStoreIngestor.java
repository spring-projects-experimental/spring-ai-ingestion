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

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;

import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.Fingerprintable;
import org.springframework.ai.ingestion.IngestionMetadata;
import org.springframework.ai.ingestion.IngestionScope;
import org.springframework.ai.ingestion.embed.ChunkRejectedException;
import org.springframework.ai.ingestion.embed.Embedder;
import org.springframework.ai.ingestion.embed.EmbeddingResult;
import org.springframework.ai.ingestion.embed.VectorSpace;
import org.springframework.ai.ingestion.parsing.DocumentParser;
import org.springframework.ai.ingestion.parsing.ParsedDocument;
import org.springframework.ai.ingestion.source.DocumentSource;
import org.springframework.ai.ingestion.source.SourceListing;
import org.springframework.ai.ingestion.source.SourceReader;
import org.springframework.ai.ingestion.split.DocumentSplitter;
import org.springframework.ai.ingestion.split.TokenSplitter;
import org.springframework.ai.ingestion.state.IngestionRecord;
import org.springframework.ai.ingestion.state.IngestionStateRepository;
import org.springframework.ai.ingestion.token.TokenCounter;
import org.springframework.ai.vectorstore.EmbeddedDocument;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.util.Assert;

/**
 * Reads sources, parses them, cuts them into chunks, embeds the chunks and writes them to
 * a vector store.
 * <p>
 * Each chunk gets an id that is the same on every run for the same text, and metadata
 * saying which source, run and position it came from. Sources are handled one at a time,
 * in order. A source with no chunks writes nothing.
 * <p>
 * Chunks are written with {@code upsert}, with vectors the {@link Embedder} has already
 * computed, so a chunk with the same id is replaced. The store must support
 * {@code upsert}.
 * <p>
 * With {@link CleanupMode#REPLACE_SOURCE}, the chunks a source had from earlier runs are
 * deleted once its new chunks are written, so an edited, shortened or emptied source
 * leaves nothing stale behind. A source that fails keeps its old chunks. If deleting
 * fails the run stops, with the new chunks already written.
 * <p>
 * With {@link CleanupMode#INCREMENTAL} or {@link CleanupMode#FULL}, the ingestor also
 * remembers what it wrote, in an {@link IngestionStateRepository}, and skips the sources
 * that have not changed since: without opening their resources itself when their version
 * is the same, or after reading them when their content is. A streaming reader may
 * already have opened the remote content before that check. A source that changed is
 * written again and its chunks that are gone are deleted by id. In these modes,
 * {@link #delete(Iterable)} also removes explicitly named sources by deleting their
 * recorded chunks and then their state records.
 * <p>
 * {@link CleanupMode#FULL} also deletes remembered sources absent from a complete
 * {@link SourceListing}, after iteration and closing both succeed, within the limit set
 * by {@link Builder#maxDeletionShare(double)}. The listing must cover this entire
 * ingestion scope. A skipped source failure still counts as present. A complete empty run
 * checks the scope's vector space before cleanup, just like a nonempty run.
 * <p>
 * A failure in the data of one source (a file that cannot be parsed or split, or a chunk
 * that cannot be embedded because of its content) goes to the {@link SkipPolicy}, which
 * by default stops the run. Anything else, such as the embedding model, the store or the
 * state repository failing, always stops the run with an {@link IngestionException}.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public final class VectorStoreIngestor implements DocumentIngestor {

	private static final Log logger = LogFactory.getLog(VectorStoreIngestor.class);

	// Part of the pipeline fingerprint: raise it when this class writes chunks
	// differently for the same input
	private static final int VERSION = 1;

	private final IngestionScope scope;

	private final @Nullable SourceReader reader;

	private final DocumentParser parser;

	private final DocumentSplitter splitter;

	private final VectorStore vectorStore;

	private final Embedder embedder;

	private final SkipPolicy skipPolicy;

	private final CleanupMode cleanupMode;

	private final double maxDeletionShare;

	private final @Nullable IngestionStateRepository stateRepository;

	private final @Nullable String pipelineFingerprint;

	private final @Nullable VectorSpace vectorSpace;

	private VectorStoreIngestor(Builder builder, IngestionScope scope, DocumentParser parser, DocumentSplitter splitter,
			VectorStore vectorStore, Embedder embedder, @Nullable String pipelineFingerprint) {
		this.scope = scope;
		this.reader = builder.reader;
		this.parser = parser;
		this.splitter = splitter;
		this.vectorStore = vectorStore;
		this.embedder = embedder;
		this.skipPolicy = builder.skipPolicy;
		this.cleanupMode = builder.cleanupMode;
		this.maxDeletionShare = (builder.maxDeletionShare != null) ? builder.maxDeletionShare : 0.5;
		this.stateRepository = builder.stateRepository;
		this.pipelineFingerprint = pipelineFingerprint;
		this.vectorSpace = builder.vectorSpace;
	}

	/**
	 * Start building an ingestor.
	 * @return a builder
	 * @since 0.1.0
	 */
	public static Builder builder() {
		return new Builder();
	}

	@Override
	public IngestionResult ingest() {
		SourceReader sourceReader = this.reader;
		if (sourceReader == null) {
			throw new IllegalStateException(
					"No reader is configured: set one on the builder, or call " + "ingest(Iterable<DocumentSource>)");
		}
		return ingest(sourceReader.read(), true);
	}

	@Override
	public IngestionResult ingest(Iterable<DocumentSource> sources) {
		return ingest(sources, this.cleanupMode == CleanupMode.FULL);
	}

	private IngestionResult ingest(Iterable<DocumentSource> sources, boolean closeListing) {
		Assert.notNull(sources, "sources must not be null");
		Run run = new Run(UUID.randomUUID().toString());
		// Also protects unchanged and failed-but-present sources during FULL cleanup.
		Set<String> sourceIds = (this.cleanupMode != CleanupMode.NONE) ? new HashSet<>() : null;
		boolean complete = false;
		if (closeListing && sources instanceof SourceListing listing) {
			try (listing) {
				ingestSources(run, sources, sourceIds);
				complete = this.cleanupMode == CleanupMode.FULL && listing.isComplete();
			}
		}
		else {
			ingestSources(run, sources, sourceIds);
		}
		// A close failure must stop the run before any deletion by absence.
		if (this.cleanupMode == CleanupMode.FULL) {
			deleteAbsentSources(run, Objects.requireNonNull(sourceIds), complete, sources instanceof SourceListing);
		}
		return result(run);
	}

	private void ingestSources(Run run, Iterable<DocumentSource> sources, @Nullable Set<String> sourceIds) {
		for (DocumentSource source : sources) {
			if (sourceIds != null && !sourceIds.add(source.sourceId())) {
				throw new IllegalArgumentException("Source id '" + source.sourceId() + "' appears twice in one run, "
						+ "which CleanupMode." + this.cleanupMode + " cannot handle: the chunks of the first would "
						+ "stay in the store as stale ones. Make the source ids unique, or use CleanupMode.NONE");
			}
			run.sourcesSeen++;
			ingestSource(run, source);
		}
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * Supported only with {@link CleanupMode#INCREMENTAL} or {@link CleanupMode#FULL}.
	 * All ids are validated before anything is deleted. Each known record is saved as
	 * unfinished, its committed and pending chunk ids are deleted, then the record is
	 * removed, without checking or changing the scope's vector space. If a source returns
	 * after an interrupted deletion, its unfinished record forces ingestion to write it
	 * again. Only one ingestion or deletion run may write a scope at a time. The reader,
	 * parser and embedding model are not used.
	 */
	@Override
	public IngestionResult delete(Iterable<String> sourceIds) {
		if (this.cleanupMode != CleanupMode.INCREMENTAL && this.cleanupMode != CleanupMode.FULL) {
			throw new UnsupportedOperationException("Deleting sources requires CleanupMode.INCREMENTAL or FULL");
		}
		Assert.notNull(sourceIds, "sourceIds must not be null");
		Set<String> ids = new LinkedHashSet<>();
		for (String sourceId : sourceIds) {
			Assert.hasText(sourceId, "sourceId must not be blank");
			int badCharacter = TokenCounter.unpairedSurrogateIndex(sourceId);
			Assert.isTrue(badCharacter < 0,
					() -> "sourceId is not valid UTF-16: unpaired surrogate at index " + badCharacter);
			ids.add(sourceId);
		}
		Run run = new Run(UUID.randomUUID().toString());
		run.sourcesSeen = ids.size();
		deleteSources(run, ids);
		return result(run);
	}

	private void deleteAbsentSources(Run run, Set<String> seen, boolean complete, boolean hasListing) {
		if (!complete) {
			run.deletionByAbsence = DeletionByAbsence.INCOMPLETE_LISTING;
			String message = "Skipped deletion by absence for scope '" + this.scope.id()
					+ "': the input did not confirm completeness";
			if (hasListing) {
				logger.warn(message);
			}
			else {
				logger.debug(message);
			}
			return;
		}
		IngestionStateRepository state = Objects.requireNonNull(this.stateRepository);
		if (!run.vectorSpaceChecked) {
			// A complete empty run still checks the scope before deleting its sources.
			checkVectorSpace(run, state, "");
			run.vectorSpaceChecked = true;
		}
		List<String> known;
		try {
			known = state.findSourceIds(this.scope);
		}
		catch (RuntimeException ex) {
			throw new IngestionException(run.id, "", IngestionStage.STATE, ex);
		}
		List<String> absent = known.stream().filter(id -> !seen.contains(id)).toList();
		run.sourcesAbsent = absent.size();
		double deletionShare = known.isEmpty() ? 0.0 : (double) run.sourcesAbsent / known.size();
		if (deletionShare > this.maxDeletionShare) {
			run.deletionByAbsence = DeletionByAbsence.GUARD_TRIPPED;
			logger.warn("Skipped deletion by absence for scope '" + this.scope.id() + "': " + run.sourcesAbsent + " of "
					+ known.size() + " remembered sources are absent, exceeding maxDeletionShare("
					+ this.maxDeletionShare + "). Raise maxDeletionShare(...) if this deletion is intended");
			return;
		}
		deleteSources(run, absent);
		run.deletionByAbsence = DeletionByAbsence.RAN;
	}

	private void deleteSources(Run run, Iterable<String> ids) {
		IngestionStateRepository state = Objects.requireNonNull(this.stateRepository);
		for (String sourceId : ids) {
			IngestionRecord previous = find(run, state, sourceId);
			if (previous == null) {
				continue;
			}
			// A same-version source must be rewritten if deletion stops after removing
			// some chunks. Keep both id lists until all vectors have been deleted.
			save(run, state,
					new IngestionRecord(this.scope, sourceId, previous.version(), previous.contentHash(),
							previous.metadataHash(), previous.pipelineFingerprint(), previous.chunkIds(),
							previous.pendingChunkIds(), false, run.id, Instant.now()));
			List<String> chunks = union(previous.chunkIds(), previous.pendingChunkIds());
			if (!chunks.isEmpty()) {
				deleteChunks(run, sourceId, chunks);
			}
			try {
				state.delete(this.scope, sourceId);
			}
			catch (RuntimeException ex) {
				throw new IngestionException(run.id, sourceId, IngestionStage.STATE, ex);
			}
			run.sourcesDeleted++;
		}
	}

	private IngestionResult result(Run run) {
		Usage usage = new DefaultUsage(capped(run.promptTokens), 0, capped(run.totalTokens));
		return new IngestionResult(run.id, run.sourcesSeen, run.sourcesWritten, run.sourcesAdded, run.sourcesUpdated,
				run.sourcesUnchanged, run.sourcesDeleted, run.sourcesAbsent, run.deletionByAbsence, run.chunksWritten,
				run.failures, usage);
	}

	private void ingestSource(Run run, DocumentSource source) {
		String sourceId = source.sourceId();
		try {
			if (this.cleanupMode == CleanupMode.INCREMENTAL || this.cleanupMode == CleanupMode.FULL) {
				ingestIncrementally(run, source);
			}
			else {
				ingestStatelessly(run, source);
			}
		}
		catch (SourceFailure failure) {
			IngestionFailure ingestionFailure = new IngestionFailure(sourceId, failure.stage, failure.exception);
			boolean skip;
			try {
				skip = this.skipPolicy.shouldSkip(ingestionFailure, run.failures.size());
			}
			catch (RuntimeException ex) {
				// The policy itself failed: say where, and keep the failure it was asked
				// about
				IngestionException stopped = new IngestionException(run.id, sourceId, failure.stage, ex);
				stopped.addSuppressed(failure.exception);
				throw stopped;
			}
			if (!skip) {
				throw new IngestionException(run.id, sourceId, failure.stage, failure.exception);
			}
			run.failures.add(ingestionFailure);
		}
	}

	private void ingestStatelessly(Run run, DocumentSource source) {
		String sourceId = source.sourceId();
		List<Document> chunks = split(run, source, parse(source));
		if (!chunks.isEmpty()) {
			write(run, sourceId, chunks);
		}
		// A source with no chunks left still has its old chunks removed: it was emptied
		if (this.cleanupMode == CleanupMode.REPLACE_SOURCE) {
			deleteChunksOfEarlierRuns(run, sourceId);
		}
	}

	// The order matters for a run that stops part of the way: the record is saved as not
	// finished before the store changes, and as finished only once it holds the source
	private void ingestIncrementally(Run run, DocumentSource source) {
		IngestionStateRepository state = Objects.requireNonNull(this.stateRepository);
		String fingerprint = Objects.requireNonNull(this.pipelineFingerprint);
		String sourceId = source.sourceId();
		if (!run.vectorSpaceChecked) {
			checkVectorSpace(run, state, sourceId);
			run.vectorSpaceChecked = true;
		}
		IngestionRecord last = find(run, state, sourceId);
		String metadataHash;
		try {
			metadataHash = MetadataHash.of(source);
		}
		catch (IllegalArgumentException ex) {
			// A value that can't be compared is a problem of this source's own data
			throw new SourceFailure(IngestionStage.PARSE, ex);
		}
		boolean sameSettings = last != null && last.finished() && last.metadataHash().equals(metadataHash)
				&& last.pipelineFingerprint().equals(fingerprint);
		if (last != null && sameSettings && source.version() != null && source.version().equals(last.version())) {
			run.sourcesUnchanged++;
			return;
		}
		ParsedDocument parsed = parse(source);
		if (last != null && sameSettings && parsed.contentHash().equals(last.contentHash())) {
			if (!Objects.equals(source.version(), last.version())) {
				// Remember the new version, so the next run need not open the source
				IngestionRecord refreshed = new IngestionRecord(this.scope, sourceId, source.version(),
						last.contentHash(), last.metadataHash(), last.pipelineFingerprint(), last.chunkIds(), List.of(),
						true, run.id, Instant.now());
				save(run, state, refreshed);
			}
			run.sourcesUnchanged++;
			return;
		}
		List<Document> chunks = split(run, source, parsed);
		List<EmbeddedDocument> embedded = chunks.isEmpty() ? List.of() : embed(run, sourceId, chunks);
		List<String> newIds = chunks.stream().map(Document::getId).toList();
		List<String> oldIds = (last != null) ? last.chunkIds() : List.of();
		List<String> pending = union((last != null) ? last.pendingChunkIds() : List.of(), newIds);
		// The old version, hashes and ids stay until the source is written in full
		IngestionRecord started = (last != null)
				? new IngestionRecord(this.scope, sourceId, last.version(), last.contentHash(), last.metadataHash(),
						last.pipelineFingerprint(), oldIds, pending, false, run.id, Instant.now())
				: new IngestionRecord(this.scope, sourceId, source.version(), parsed.contentHash(), metadataHash,
						fingerprint, List.of(), pending, false, run.id, Instant.now());
		save(run, state, started);
		if (!embedded.isEmpty()) {
			upsert(run, sourceId, embedded);
		}
		Set<String> current = new HashSet<>(newIds);
		List<String> stale = union(oldIds, pending).stream().filter(id -> !current.contains(id)).toList();
		if (!stale.isEmpty()) {
			deleteChunks(run, sourceId, stale);
		}
		IngestionRecord finished = new IngestionRecord(this.scope, sourceId, source.version(), parsed.contentHash(),
				metadataHash, fingerprint, newIds, List.of(), true, run.id, Instant.now());
		save(run, state, finished);
		if (last == null) {
			run.sourcesAdded++;
		}
		else {
			run.sourcesUpdated++;
		}
		if (!chunks.isEmpty()) {
			run.sourcesWritten++;
			run.chunksWritten += chunks.size();
		}
	}

	private ParsedDocument parse(DocumentSource source) {
		try {
			return this.parser.parse(source);
		}
		catch (RuntimeException ex) {
			throw new SourceFailure(IngestionStage.PARSE, ex);
		}
	}

	private List<Document> split(Run run, DocumentSource source, ParsedDocument parsed) {
		try {
			// The caller's metadata wins over the parser's, and reaches the chunks even
			// when a parser of your own left it out
			Map<String, Object> metadata = new HashMap<>(parsed.metadata());
			metadata.putAll(source.metadata());
			return ChunkIdentity.assign(this.scope, run.id, source.sourceId(), metadata, this.splitter.split(parsed));
		}
		catch (RuntimeException ex) {
			throw new SourceFailure(IngestionStage.SPLIT, ex);
		}
	}

	// Throws SourceFailure for a problem in the source's data, IngestionException for the
	// rest
	private void write(Run run, String sourceId, List<Document> chunks) {
		upsert(run, sourceId, embed(run, sourceId, chunks));
		run.sourcesWritten++;
		run.chunksWritten += chunks.size();
	}

	private List<EmbeddedDocument> embed(Run run, String sourceId, List<Document> chunks) {
		EmbeddingResult embedded;
		try {
			embedded = this.embedder.embed(chunks);
		}
		catch (ChunkRejectedException ex) {
			throw new SourceFailure(IngestionStage.EMBED, ex);
		}
		catch (RuntimeException ex) {
			// The model failed, which skipping would only hide
			throw new IngestionException(run.id, sourceId, IngestionStage.EMBED, ex);
		}
		run.promptTokens += orZero(embedded.usage().getPromptTokens());
		run.totalTokens += orZero(embedded.usage().getTotalTokens());
		checkDimensions(run, sourceId, embedded.documents());
		if (run.vectorSpaceToSave) {
			saveVectorSpace(run, sourceId);
			run.vectorSpaceToSave = false;
		}
		return embedded.documents();
	}

	// The stored vector space is only as good as the declared one: a wrong dimension
	// count would be saved, compared and trusted. All vectors of one call have the same
	// length, so the first one stands for the source.
	private void checkDimensions(Run run, String sourceId, List<EmbeddedDocument> embedded) {
		if (this.vectorSpace == null || embedded.isEmpty()) {
			return;
		}
		int dimensions = embedded.get(0).embedding().length;
		if (dimensions != this.vectorSpace.dimensions()) {
			throw new IngestionException(run.id, sourceId, IngestionStage.EMBED,
					new IllegalStateException("The vectors have " + dimensions + " dimensions, but the vector space is "
							+ this.vectorSpace + ": set vectorSpace(...) to the model this ingestor uses"));
		}
	}

	private void upsert(Run run, String sourceId, List<EmbeddedDocument> embedded) {
		try {
			this.vectorStore.upsert(embedded);
		}
		catch (RuntimeException ex) {
			throw new IngestionException(run.id, sourceId, IngestionStage.WRITE, ex);
		}
	}

	// The new chunks are in the store: remove this source's chunks from other runs
	private void deleteChunksOfEarlierRuns(Run run, String sourceId) {
		FilterExpressionBuilder filter = new FilterExpressionBuilder();
		// The parent id stands for the scope and the source id together. Filtering on it,
		// and not on the two values themselves, keeps paths, spaces, case and punctuation
		// out of the store's filter syntax, where some stores cannot match them exactly.
		Filter.Expression fromEarlierRuns = filter
			.and(filter.eq(IngestionMetadata.PARENT_DOCUMENT_ID.value(), ChunkIdentity.parentId(this.scope, sourceId)),
					filter.ne(IngestionMetadata.INGESTION_RUN_ID.value(), run.id))
			.build();
		try {
			this.vectorStore.delete(fromEarlierRuns);
		}
		catch (RuntimeException ex) {
			throw new IngestionException(run.id, sourceId, IngestionStage.CLEANUP, ex);
		}
	}

	private void deleteChunks(Run run, String sourceId, List<String> ids) {
		try {
			this.vectorStore.delete(ids);
		}
		catch (RuntimeException ex) {
			throw new IngestionException(run.id, sourceId, IngestionStage.CLEANUP, ex);
		}
	}

	// Vectors of two models can't be compared, and unchanged sources keep their old
	// vectors, so a run with another model must stop before it writes anything. Checked
	// at the first source, or before absence cleanup when the listing is empty. A scope
	// with no vector space yet gets one only once a real vector has confirmed its size,
	// so a wrong declaration is never remembered.
	private void checkVectorSpace(Run run, IngestionStateRepository state, String sourceId) {
		VectorSpace configured = Objects.requireNonNull(this.vectorSpace);
		VectorSpace stored;
		try {
			stored = state.findVectorSpace(this.scope).orElse(null);
		}
		catch (RuntimeException ex) {
			throw new IngestionException(run.id, sourceId, IngestionStage.STATE, ex);
		}
		if (stored == null) {
			run.vectorSpaceToSave = true;
			return;
		}
		if (!stored.equals(configured)) {
			throw new IngestionException(run.id, sourceId, IngestionStage.STATE,
					new IllegalStateException("The scope '" + this.scope.id() + "' holds vectors of " + stored
							+ ", and this ingestor makes vectors of " + configured
							+ ". Vectors of two models can't be searched together, and unchanged sources would keep "
							+ "their old ones: ingest into a new scope and a new store, then switch searches over"));
		}
	}

	private void saveVectorSpace(Run run, String sourceId) {
		try {
			Objects.requireNonNull(this.stateRepository)
				.saveVectorSpace(this.scope, Objects.requireNonNull(this.vectorSpace));
		}
		catch (RuntimeException ex) {
			throw new IngestionException(run.id, sourceId, IngestionStage.STATE, ex);
		}
	}

	private @Nullable IngestionRecord find(Run run, IngestionStateRepository state, String sourceId) {
		try {
			return state.find(this.scope, sourceId).orElse(null);
		}
		catch (RuntimeException ex) {
			throw new IngestionException(run.id, sourceId, IngestionStage.STATE, ex);
		}
	}

	private void save(Run run, IngestionStateRepository state, IngestionRecord record) {
		try {
			state.save(record);
		}
		catch (RuntimeException ex) {
			throw new IngestionException(run.id, record.sourceId(), IngestionStage.STATE, ex);
		}
	}

	// Both lists in order, each id once
	private static List<String> union(List<String> first, List<String> second) {
		Set<String> union = new LinkedHashSet<>(first);
		union.addAll(second);
		return List.copyOf(union);
	}

	private static int orZero(@Nullable Integer value) {
		return (value != null) ? value : 0;
	}

	private static int capped(long value) {
		return (int) Math.min(Integer.MAX_VALUE, value);
	}

	// A failure in the data of one source, which the skip policy may skip
	private static final class SourceFailure extends RuntimeException {

		private static final long serialVersionUID = 1L;

		private final IngestionStage stage;

		private final Exception exception;

		SourceFailure(IngestionStage stage, Exception exception) {
			super(exception);
			this.stage = stage;
			this.exception = exception;
		}

	}

	// The counts of one run
	private static final class Run {

		private final String id;

		private final List<IngestionFailure> failures = new ArrayList<>();

		private boolean vectorSpaceChecked;

		private boolean vectorSpaceToSave;

		private int sourcesSeen;

		private int sourcesWritten;

		private int sourcesAdded;

		private int sourcesUpdated;

		private int sourcesUnchanged;

		private int sourcesDeleted;

		private int sourcesAbsent;

		private DeletionByAbsence deletionByAbsence = DeletionByAbsence.NOT_REQUESTED;

		private int chunksWritten;

		private long promptTokens;

		private long totalTokens;

		Run(String id) {
			this.id = id;
		}

	}

	/**
	 * Builds a {@link VectorStoreIngestor}.
	 *
	 * @since 0.1.0
	 */
	public static final class Builder {

		private @Nullable IngestionScope scope;

		private @Nullable SourceReader reader;

		private @Nullable DocumentParser parser;

		private @Nullable DocumentSplitter splitter;

		private @Nullable VectorStore vectorStore;

		private @Nullable Embedder embedder;

		private CleanupMode cleanupMode = CleanupMode.NONE;

		private @Nullable Double maxDeletionShare;

		private SkipPolicy skipPolicy = SkipPolicy.never();

		private @Nullable StoreCapabilities storeCapabilities;

		private @Nullable IngestionStateRepository stateRepository;

		private @Nullable VectorSpace vectorSpace;

		private Builder() {
		}

		/**
		 * The scope the chunks are written to. It is part of every chunk id, so two
		 * scopes never overwrite each other's chunks.
		 * @param scope the scope, required
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder scope(IngestionScope scope) {
			this.scope = scope;
			return this;
		}

		/**
		 * Where {@link DocumentIngestor#ingest()} finds its sources. Not needed if you
		 * always pass the sources yourself.
		 * @param reader the reader
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder reader(SourceReader reader) {
			this.reader = reader;
			return this;
		}

		/**
		 * How sources are read into blocks. There is no default, since the parsers that
		 * suit your files depend on what they are.
		 * @param parser the parser, required
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder parser(DocumentParser parser) {
			this.parser = parser;
			return this;
		}

		/**
		 * How parsed sources are cut into chunks. The default is a {@link TokenSplitter}
		 * with its default settings.
		 * @param splitter the splitter
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder splitter(DocumentSplitter splitter) {
			this.splitter = splitter;
			return this;
		}

		/**
		 * The store the chunks are written to.
		 * @param vectorStore the store, required
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder vectorStore(VectorStore vectorStore) {
			this.vectorStore = vectorStore;
			return this;
		}

		/**
		 * Computes the vectors, since {@code upsert} stores vectors but never computes
		 * them.
		 * @param embedder the embedder, required
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder embedder(Embedder embedder) {
			this.embedder = embedder;
			return this;
		}

		/**
		 * What to do about chunks from earlier runs. The default is
		 * {@link CleanupMode#NONE}. {@link #build()} refuses
		 * {@link CleanupMode#REPLACE_SOURCE} unless the store supports deleting by a
		 * filter, and {@link CleanupMode#INCREMENTAL} or {@link CleanupMode#FULL} unless
		 * a {@link #stateRepository(IngestionStateRepository) state repository} is set.
		 * @param cleanupMode the mode
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder cleanupMode(CleanupMode cleanupMode) {
			Assert.notNull(cleanupMode, "cleanupMode must not be null");
			this.cleanupMode = cleanupMode;
			return this;
		}

		/**
		 * Limit how much of the scope a complete listing may remove by absence. The
		 * default is {@code 0.5}: if more than half of the remembered sources are absent,
		 * the run keeps them all and reports {@link DeletionByAbsence#GUARD_TRIPPED}.
		 * Counts include sources written during this run. Set {@code 1.0} to allow any
		 * share, including an empty listing, or {@code 0.0} to prevent all deletion by
		 * absence. Explicit {@link VectorStoreIngestor#delete(Iterable)} is unaffected.
		 * @param maxDeletionShare a finite value from 0.0 through 1.0, inclusive
		 * @return this builder
		 * @throws IllegalArgumentException from {@link #build()} if the value is outside
		 * the range or the mode is not {@link CleanupMode#FULL}
		 * @since 0.1.0
		 */
		public Builder maxDeletionShare(double maxDeletionShare) {
			this.maxDeletionShare = maxDeletionShare;
			return this;
		}

		/**
		 * Where the ingestor remembers what it wrote, so that it can skip unchanged
		 * sources. Required by {@link CleanupMode#INCREMENTAL} and
		 * {@link CleanupMode#FULL}, so {@link #build()} refuses it with any other mode.
		 * @param stateRepository the repository
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder stateRepository(IngestionStateRepository stateRepository) {
			this.stateRepository = stateRepository;
			return this;
		}

		/**
		 * The embedding model the vectors are made with, and their size. Required by
		 * {@link CleanupMode#INCREMENTAL} and {@link CleanupMode#FULL}, which remember it
		 * for the scope and stop a run whose model differs, since sources it skips keep
		 * the vectors of the old one. A run also stops when the vectors it makes have
		 * another number of dimensions than this says. Used by nothing else, so
		 * {@link #build()} refuses it with any other mode.
		 * @param vectorSpace the vector space
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder vectorSpace(VectorSpace vectorSpace) {
			this.vectorSpace = vectorSpace;
			return this;
		}

		/**
		 * What to do when a source fails. The default stops the run.
		 * @param skipPolicy the policy
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder skipPolicy(SkipPolicy skipPolicy) {
			Assert.notNull(skipPolicy, "skipPolicy must not be null");
			this.skipPolicy = skipPolicy;
			return this;
		}

		/**
		 * State what the store can do, for a store that is not recognized by its class,
		 * such as one wrapped in another class.
		 * @param storeCapabilities the capabilities
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder storeCapabilities(StoreCapabilities storeCapabilities) {
			this.storeCapabilities = storeCapabilities;
			return this;
		}

		/**
		 * Build the ingestor, failing if the settings do not fit together.
		 * @return the ingestor
		 * @throws IllegalArgumentException if a required setting is missing, the store
		 * does not support {@code upsert}, or the cleanup mode needs something that is
		 * missing
		 * @since 0.1.0
		 */
		public VectorStoreIngestor build() {
			if (this.maxDeletionShare != null) {
				Assert.isTrue(this.cleanupMode == CleanupMode.FULL,
						"maxDeletionShare is only used by CleanupMode.FULL");
				Assert.isTrue(this.maxDeletionShare >= 0.0 && this.maxDeletionShare <= 1.0,
						"maxDeletionShare must be between 0.0 and 1.0 inclusive");
			}
			IngestionScope scope = required(this.scope, "scope");
			DocumentParser parser = required(this.parser, "parser");
			VectorStore vectorStore = required(this.vectorStore, "vectorStore");
			Embedder embedder = required(this.embedder, "embedder");
			DocumentSplitter splitter = (this.splitter != null) ? this.splitter : TokenSplitter.builder().build();
			StoreCapabilities capabilities = (this.storeCapabilities != null) ? this.storeCapabilities
					: StoreCapabilities.detect(vectorStore);
			String store = vectorStore.getName();
			Assert.isTrue(capabilities.upsert(),
					() -> "The vector store " + store + " is not known to support upsert, which every write uses. "
							+ "pgvector, Qdrant, Redis and Elasticsearch do; state what the store can do with "
							+ "storeCapabilities(...) if it is not recognized");
			if (this.cleanupMode == CleanupMode.REPLACE_SOURCE) {
				Assert.isTrue(capabilities.filteredDelete(),
						() -> "CleanupMode.REPLACE_SOURCE needs a vector store that supports deleting by a filter, "
								+ "and " + store + " does not. pgvector, Qdrant and Redis do; use another cleanup "
								+ "mode, or state what the store can do with storeCapabilities(...) if it is not "
								+ "recognized");
			}
			String pipelineFingerprint = null;
			if (this.cleanupMode == CleanupMode.INCREMENTAL || this.cleanupMode == CleanupMode.FULL) {
				Assert.isTrue(this.stateRepository != null, "CleanupMode." + this.cleanupMode
						+ " remembers what it wrote in a state repository: set one with stateRepository(...)");
				Assert.isTrue(this.vectorSpace != null,
						"CleanupMode." + this.cleanupMode
								+ " must know which embedding model made the vectors, so that it never "
								+ "mixes two: set it with vectorSpace(...)");
				pipelineFingerprint = pipelineFingerprint(parser, splitter);
			}
			else {
				Assert.isTrue(this.vectorSpace == null,
						() -> "A vector space is only used by CleanupMode.INCREMENTAL or FULL, and the cleanup mode is "
								+ this.cleanupMode + ": remove it, or use CleanupMode.INCREMENTAL or FULL");
				Assert.isTrue(this.stateRepository == null,
						() -> "A state repository is only used by "
								+ "CleanupMode.INCREMENTAL or FULL, and the cleanup mode is " + this.cleanupMode
								+ ": remove the repository, or use CleanupMode.INCREMENTAL or FULL");
			}
			return new VectorStoreIngestor(this, scope, parser, splitter, vectorStore, embedder, pipelineFingerprint);
		}

		// Asked once here, so a stage without a fingerprint, or a composite with such a
		// stage inside it, fails when the ingestor is built and not on the first run
		private static String pipelineFingerprint(DocumentParser parser, DocumentSplitter splitter) {
			return "VectorStoreIngestor/" + VERSION + "{ids=" + ChunkIdentity.VERSION + ",parser="
					+ fingerprintOf("parser", parser) + ",splitter=" + fingerprintOf("splitter", splitter) + "}";
		}

		// With its length in front, like the composite parser, so stages can't run into
		// each other
		private static String fingerprintOf(String role, Object stage) {
			if (!(stage instanceof Fingerprintable fingerprintable)) {
				throw new IllegalArgumentException(
						"CleanupMode.INCREMENTAL and FULL skip sources only when the pipeline "
								+ "is unchanged, so every stage must give a fingerprint, and the " + role + " "
								+ stage.getClass().getName() + " does not: implement Fingerprintable");
			}
			String fingerprint;
			try {
				fingerprint = fingerprintable.fingerprint();
			}
			catch (IllegalStateException ex) {
				throw new IllegalArgumentException("The " + role + " cannot give a fingerprint: " + ex.getMessage(),
						ex);
			}
			Assert.hasText(fingerprint,
					() -> "The " + role + " " + stage.getClass().getName() + " gave a blank fingerprint");
			return fingerprint.length() + ":" + fingerprint;
		}

		private static <T> T required(@Nullable T value, String name) {
			if (value == null) {
				throw new IllegalArgumentException(name + " must be set");
			}
			return value;
		}

	}

}
