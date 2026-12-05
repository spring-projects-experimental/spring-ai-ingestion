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

package org.springframework.ai.ingestion.embed;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;

import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.ingestion.token.TokenCounter;
import org.springframework.ai.vectorstore.EmbeddedDocument;
import org.springframework.util.Assert;

/**
 * Turns chunks into vectors, so they can be written with {@code VectorStore.upsert},
 * which stores vectors but never computes them.
 * <p>
 * Chunks are sent to the embedding model in batches, in order. A batch is closed when
 * adding the next chunk would pass the token limit or the limit on chunks per batch. Each
 * chunk is paired with its own vector by its position in the batch, and a response that
 * does not hold exactly one vector per input fails the call instead of shifting vectors
 * onto the wrong chunks. Any failure stops the whole call and nothing partial is
 * returned. The token usage the model reports is added up over all batches.
 * <p>
 * What is counted and sent is {@code embeddingModel.getEmbeddingContent(chunk)}, the text
 * the model really embeds. A chunk that is too big for a batch, or that has no text, is
 * reported before any call is made, with its position in the list.
 * <p>
 * Vectors the caller already has can be supplied through a lookup on the builder. Chunks
 * with a supplied vector are not sent to the model and need no text, so a cache of
 * earlier vectors saves the cost of embedding unchanged chunks again.
 * <p>
 * Embedding options are not passed to the model yet.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public final class Embedder {

	/**
	 * The default limit on tokens in one batch: 8,191 less a 10% reserve, which is what
	 * core's default batching strategy works out to.
	 */
	public static final int DEFAULT_MAX_TOKENS_PER_BATCH = 7_372;

	/**
	 * The default limit on chunks in one batch. It is a conservative choice that matches
	 * Cohere's limit, not a universal minimum: some providers accept more, and some
	 * accept a single input per call, which needs a smaller value.
	 */
	public static final int DEFAULT_MAX_CHUNKS_PER_BATCH = 96;

	private final EmbeddingModel embeddingModel;

	private final int maxTokensPerBatch;

	private final int maxChunksPerBatch;

	private final Function<Document, float @Nullable []> suppliedVectors;

	private Embedder(Builder builder) {
		this.embeddingModel = builder.embeddingModel;
		this.maxTokensPerBatch = builder.maxTokensPerBatch;
		this.maxChunksPerBatch = builder.maxChunksPerBatch;
		this.suppliedVectors = builder.suppliedVectors;
	}

	/**
	 * Start building an embedder for the given model.
	 * @param embeddingModel the model that computes the vectors
	 * @return a builder with the default limits
	 * @since 0.1.0
	 */
	public static Builder builder(EmbeddingModel embeddingModel) {
		return new Builder(embeddingModel);
	}

	/**
	 * Embed the chunks. A chunk for which the supplied-vectors lookup returns a vector is
	 * not sent to the model.
	 * @param chunks the chunks to embed
	 * @return the chunks with their vectors, in the same order
	 * @throws ChunkRejectedException if a chunk that needs embedding has no text, is not
	 * valid UTF-16, or is too big for a batch
	 * @throws IllegalStateException if the model or the supplied-vectors lookup throws
	 * (the cause is kept), a supplied vector is unusable or has another length than the
	 * other vectors, or the model returns the wrong number of vectors, vectors of
	 * different lengths, or an unusable vector
	 * @since 0.1.0
	 */
	public EmbeddingResult embed(List<Document> chunks) {
		Assert.notNull(chunks, "chunks must not be null");
		Assert.noNullElements(chunks, "chunks must not contain null elements");
		List<Document> input = new ArrayList<>(chunks);
		// Every vector is turned into its EmbeddedDocument, which copies it, the moment
		// it is received: a lookup or a model may reuse the same array for the next chunk
		EmbeddedDocument[] results = new EmbeddedDocument[input.size()];
		List<Integer> toEmbed = new ArrayList<>();
		int suppliedLength = -1;
		int firstSupplied = -1;
		for (int i = 0; i < input.size(); i++) {
			float[] vector = suppliedVector(input.get(i), i);
			if (vector == null) {
				toEmbed.add(i);
				continue;
			}
			if (suppliedLength >= 0 && vector.length != suppliedLength) {
				throw new IllegalStateException("The supplied vector for chunk " + i + " has " + vector.length
						+ " values, but the other vectors have " + suppliedLength);
			}
			results[i] = supplied(input.get(i), i, vector);
			if (suppliedLength < 0) {
				suppliedLength = vector.length;
				firstSupplied = i;
			}
		}
		List<Text> texts = textsToEmbed(input, toEmbed);
		List<List<Integer>> batches = batches(texts);
		long promptTokens = 0;
		long totalTokens = 0;
		int modelLength = -1;
		for (int batch = 0; batch < batches.size(); batch++) {
			List<Integer> members = batches.get(batch);
			List<String> batchTexts = members.stream().map(member -> texts.get(member).text()).toList();
			EmbeddingResponse response = callModel(batchTexts, batch + 1, batches.size());
			int returned = response.getResults().size();
			if (returned != members.size()) {
				throw new IllegalStateException("The embedding model returned " + returned + " vectors for "
						+ members.size() + " inputs in batch " + (batch + 1) + " of " + batches.size());
			}
			for (int i = 0; i < members.size(); i++) {
				float[] vector = response.getResults().get(i).getOutput();
				int chunk = texts.get(members.get(i)).chunk();
				// First check the model's vector on its own, so a bad one is blamed on
				// the model
				EmbeddedDocument document = fromModel(input.get(chunk), chunk, vector, batch + 1);
				if (modelLength < 0) {
					modelLength = vector.length;
					if (suppliedLength >= 0 && suppliedLength != modelLength) {
						throw new IllegalStateException("The supplied vector for chunk " + firstSupplied + " has "
								+ suppliedLength + " values, but the other vectors have " + modelLength);
					}
				}
				else if (vector.length != modelLength) {
					throw new IllegalStateException("The embedding model returned vectors of different lengths ("
							+ modelLength + " and " + vector.length + "), the second in batch " + (batch + 1));
				}
				results[chunk] = document;
			}
			Usage usage = response.getMetadata().getUsage();
			promptTokens += orZero(usage.getPromptTokens());
			totalTokens += orZero(usage.getTotalTokens());
		}
		return new EmbeddingResult(Arrays.asList(results),
				new DefaultUsage(capped(promptTokens), 0, capped(totalTokens)));
	}

	// An empty or non-finite supplied vector is the lookup's fault, not the chunk's
	private static EmbeddedDocument supplied(Document chunk, int position, float[] vector) {
		try {
			return new EmbeddedDocument(chunk, vector);
		}
		catch (IllegalArgumentException ex) {
			throw new IllegalStateException(
					"The supplied vector for chunk " + position + " is unusable: " + ex.getMessage(), ex);
		}
	}

	// An empty or non-finite vector from the model is the model's fault
	private static EmbeddedDocument fromModel(Document chunk, int position, float[] vector, int batch) {
		try {
			return new EmbeddedDocument(chunk, vector);
		}
		catch (IllegalArgumentException ex) {
			throw new IllegalStateException("The embedding model returned an unusable vector for chunk " + position
					+ " in batch " + batch + ": " + ex.getMessage(), ex);
		}
	}

	// Wrap what the caller's or the model's code throws, so that a failing model or
	// lookup is never mistaken for a rejected chunk
	private float @Nullable [] suppliedVector(Document chunk, int position) {
		try {
			return this.suppliedVectors.apply(chunk);
		}
		catch (RuntimeException ex) {
			throw new IllegalStateException(
					"The supplied-vectors lookup failed for chunk " + position + ": " + ex.getMessage(), ex);
		}
	}

	private EmbeddingResponse callModel(List<String> texts, int batch, int batches) {
		try {
			return this.embeddingModel.call(new EmbeddingRequest(texts, null));
		}
		catch (RuntimeException ex) {
			throw new IllegalStateException(
					"The embedding model failed in batch " + batch + " of " + batches + ": " + ex.getMessage(), ex);
		}
	}

	private @Nullable String contentOf(Document chunk, int position) {
		try {
			return this.embeddingModel.getEmbeddingContent(chunk);
		}
		catch (RuntimeException ex) {
			throw new IllegalStateException("The embedding model could not give the text to embed for chunk " + position
					+ ": " + ex.getMessage(), ex);
		}
	}

	// The text the model will really embed, checked before any call is made
	private List<Text> textsToEmbed(List<Document> chunks, List<Integer> positions) {
		List<Text> texts = new ArrayList<>(positions.size());
		for (int position : positions) {
			String text = contentOf(chunks.get(position), position);
			if (text == null || text.isBlank()) {
				throw new ChunkRejectedException("Chunk " + position + " has no text to embed");
			}
			int badCharacter = TokenCounter.unpairedSurrogateIndex(text);
			if (badCharacter >= 0) {
				throw new ChunkRejectedException(
						"Chunk " + position + " is not valid UTF-16: unpaired surrogate at index " + badCharacter);
			}
			int tokens = TokenCounter.count(text);
			if (tokens > this.maxTokensPerBatch) {
				throw new ChunkRejectedException("Chunk " + position + " has " + tokens + " tokens, over the limit of "
						+ this.maxTokensPerBatch + " tokens per batch");
			}
			texts.add(new Text(position, text, tokens));
		}
		return texts;
	}

	// Which of the texts go into each batch, in order
	private List<List<Integer>> batches(List<Text> texts) {
		List<List<Integer>> batches = new ArrayList<>();
		List<Integer> current = new ArrayList<>();
		long currentTokens = 0;
		for (int i = 0; i < texts.size(); i++) {
			int tokens = texts.get(i).tokens();
			if (!current.isEmpty()
					&& (currentTokens + tokens > this.maxTokensPerBatch || current.size() >= this.maxChunksPerBatch)) {
				batches.add(current);
				current = new ArrayList<>();
				currentTokens = 0;
			}
			current.add(i);
			currentTokens += tokens;
		}
		if (!current.isEmpty()) {
			batches.add(current);
		}
		return batches;
	}

	private static int orZero(@Nullable Integer value) {
		return (value != null) ? value : 0;
	}

	// Usage that would overflow an int is reported as the largest int
	private static int capped(long value) {
		return (int) Math.min(Integer.MAX_VALUE, value);
	}

	private record Text(int chunk, String text, int tokens) {
	}

	/**
	 * Builds an {@link Embedder}.
	 *
	 * @since 0.1.0
	 */
	public static final class Builder {

		private final EmbeddingModel embeddingModel;

		private int maxTokensPerBatch = DEFAULT_MAX_TOKENS_PER_BATCH;

		private int maxChunksPerBatch = DEFAULT_MAX_CHUNKS_PER_BATCH;

		private Function<Document, float @Nullable []> suppliedVectors = chunk -> null;

		private Builder(EmbeddingModel embeddingModel) {
			Assert.notNull(embeddingModel, "embeddingModel must not be null");
			this.embeddingModel = embeddingModel;
		}

		/**
		 * The most tokens to send in one call. A single chunk above it is rejected.
		 * @param maxTokensPerBatch the limit in tokens
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder maxTokensPerBatch(int maxTokensPerBatch) {
			this.maxTokensPerBatch = maxTokensPerBatch;
			return this;
		}

		/**
		 * The most chunks to send in one call.
		 * @param maxChunksPerBatch the limit
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder maxChunksPerBatch(int maxChunksPerBatch) {
			this.maxChunksPerBatch = maxChunksPerBatch;
			return this;
		}

		/**
		 * A lookup for vectors the caller already has: for each chunk it returns that
		 * chunk's vector, or {@code null} to have the model embed it. Use it for vectors
		 * computed elsewhere, or kept from an earlier run so unchanged chunks are not
		 * embedded again. Chunks with a supplied vector are not sent to the model, need
		 * no text, and add nothing to the reported usage.
		 * <p>
		 * The embedder can't tell which model made a supplied vector. Vectors from a
		 * different model, or from the same model with other settings, would silently end
		 * up next to vectors that mean something else, so only supply vectors made by the
		 * model this embedder uses. If vectors are kept in a cache, key it by the text
		 * the model embeds ({@code getEmbeddingContent}, which may include metadata, not
		 * just the chunk text) together with the model and its settings. All vectors in
		 * one call must have the same length. Each supplied vector, and the supplied
		 * vectors among themselves, are checked before any call to the model, so a bad
		 * one costs nothing. Their length can only be compared with the model's once the
		 * first response arrives.
		 * @param suppliedVectors the lookup
		 * @return this builder
		 * @since 0.1.0
		 */
		public Builder suppliedVectors(Function<Document, float @Nullable []> suppliedVectors) {
			Assert.notNull(suppliedVectors, "suppliedVectors must not be null");
			this.suppliedVectors = suppliedVectors;
			return this;
		}

		/**
		 * Build the embedder.
		 * @return the embedder
		 * @since 0.1.0
		 */
		public Embedder build() {
			Assert.isTrue(this.maxTokensPerBatch > 0, "maxTokensPerBatch must be greater than zero");
			Assert.isTrue(this.maxChunksPerBatch > 0, "maxChunksPerBatch must be greater than zero");
			return new Embedder(this);
		}

	}

}
