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
import java.util.function.Function;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;

import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;

/**
 * A model for unit tests that records its calls, can be told to fail or misbehave, and
 * gives each text a vector derived from it, so a vector next to the wrong chunk shows.
 * Shared with other modules through the test-jar.
 *
 * @author Soby Chacko
 */
public final class RecordingEmbeddingModel implements EmbeddingModel {

	public final List<List<String>> calls = new ArrayList<>();

	public int usagePerInput = 1;

	public int dropResultsInCall = -1;

	public int extraResultsInCall = -1;

	public int failInCall = -1;

	public @Nullable RuntimeException failureToThrow;

	public boolean notANumber;

	public boolean reuseBuffers;

	private final List<float[]> pool = new ArrayList<>();

	public @Nullable Usage usageOverride;

	public Function<String, Integer> dimensionOf = text -> 3;

	public Function<Document, @Nullable String> contentOf = Document::getText;

	public static float[] vectorOf(@Nullable String text) {
		String value = (text != null) ? text : "";
		return new float[] { value.length(), Math.abs(value.hashCode() % 10_007), value.chars().sum() % 997 };
	}

	public List<Integer> batchSizes() {
		return this.calls.stream().map(List::size).collect(Collectors.toList());
	}

	@Override
	public EmbeddingResponse call(EmbeddingRequest request) {
		this.calls.add(List.copyOf(request.getInstructions()));
		int callNumber = this.calls.size();
		if (callNumber == this.failInCall) {
			throw (this.failureToThrow != null) ? this.failureToThrow : new IllegalStateException("model is down");
		}
		List<Embedding> results = new ArrayList<>();
		for (int i = 0; i < request.getInstructions().size(); i++) {
			String text = request.getInstructions().get(i);
			float[] vector = vectorOf(text);
			int dimension = this.dimensionOf.apply(text);
			float[] sized = this.reuseBuffers ? pooled(i, dimension) : new float[dimension];
			System.arraycopy(vector, 0, sized, 0, Math.min(dimension, vector.length));
			if (this.notANumber) {
				sized[0] = Float.NaN;
			}
			results.add(new Embedding(sized, i));
		}
		if (callNumber == this.dropResultsInCall) {
			results.remove(results.size() - 1);
		}
		if (callNumber == this.extraResultsInCall) {
			results.add(new Embedding(new float[] { 1, 2, 3 }, results.size()));
		}
		int tokens = this.usagePerInput * request.getInstructions().size();
		Usage usage = (this.usageOverride != null) ? this.usageOverride : new DefaultUsage(tokens, 0, tokens);
		return new EmbeddingResponse(results, new EmbeddingResponseMetadata("stub", usage));
	}

	// The same array for the same position in every call, like a client that reuses
	// buffers
	private float[] pooled(int index, int dimension) {
		while (this.pool.size() <= index) {
			this.pool.add(new float[dimension]);
		}
		return this.pool.get(index);
	}

	@Override
	public float[] embed(Document document) {
		throw new UnsupportedOperationException("the embedder calls the model with texts");
	}

	@Override
	public @Nullable String getEmbeddingContent(Document document) {
		return this.contentOf.apply(document);
	}

}
