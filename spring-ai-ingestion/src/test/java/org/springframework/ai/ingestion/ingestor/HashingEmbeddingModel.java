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

import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;

/**
 * An embedding model for integration tests: it needs no key and no download, and gives
 * each text a vector of the given length derived from the text's hash, the same every
 * time. Not to be confused with core Spring AI's {@code FixedDimensionEmbeddingModel},
 * which gives every text one constant vector.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public final class HashingEmbeddingModel implements EmbeddingModel {

	private final int dimensions;

	/**
	 * Create a model whose vectors have the given length.
	 * @param dimensions the length of every vector
	 * @since 0.1.0
	 */
	public HashingEmbeddingModel(int dimensions) {
		this.dimensions = dimensions;
	}

	@Override
	public int dimensions() {
		return this.dimensions;
	}

	@Override
	public EmbeddingResponse call(EmbeddingRequest request) {
		List<Embedding> embeddings = new ArrayList<>();
		for (int i = 0; i < request.getInstructions().size(); i++) {
			embeddings.add(new Embedding(vectorOf(request.getInstructions().get(i)), i));
		}
		int tokens = request.getInstructions().size();
		return new EmbeddingResponse(embeddings,
				new EmbeddingResponseMetadata("fixed", new DefaultUsage(tokens, 0, tokens)));
	}

	@Override
	public float[] embed(Document document) {
		return vectorOf(document.getText());
	}

	// Finite and not zero, so a store that rejects an all-zero vector accepts it
	private float[] vectorOf(String text) {
		float[] vector = new float[this.dimensions];
		int seed = (text != null) ? text.hashCode() : 0;
		for (int i = 0; i < vector.length; i++) {
			seed = seed * 31 + i + 7;
			vector[i] = ((Math.abs(seed) % 1000) + 1) / 1000f;
		}
		return vector;
	}

}
