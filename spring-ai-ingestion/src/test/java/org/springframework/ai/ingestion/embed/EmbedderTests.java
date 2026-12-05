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
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.document.Document;
import org.springframework.ai.ingestion.ingestor.RecordingEmbeddingModel;
import org.springframework.ai.ingestion.token.TokenCounter;
import org.springframework.ai.vectorstore.EmbeddedDocument;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * Tests for {@link Embedder}.
 *
 * @author Soby Chacko
 */
class EmbedderTests {

	@Test
	void everyChunkGetsItsOwnVectorAcrossBatchBoundaries() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		List<Document> chunks = chunks(10);

		EmbeddingResult result = Embedder.builder(model).maxChunksPerBatch(3).build().embed(chunks);

		assertThat(model.batchSizes()).containsExactly(3, 3, 3, 1);
		assertThat(result.documents()).hasSize(10);
		for (int i = 0; i < chunks.size(); i++) {
			EmbeddedDocument embedded = result.documents().get(i);
			assertThat(embedded.document()).isSameAs(chunks.get(i));
			// the stub puts the chunk's own text into its vector, so a swapped vector
			// shows
			assertThat(embedded.embedding()).isEqualTo(RecordingEmbeddingModel.vectorOf(chunks.get(i).getText()));
		}
	}

	@Test
	void batchesAreClosedByTheTokenLimit() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		// ten tokens each: two fit in 25, three do not
		List<Document> chunks = IntStream.range(0, 7)
			.mapToObj(i -> new Document(("w" + (char) ('a' + i) + " ").repeat(5).strip()))
			.toList();
		int tokens = TokenCounter.count(chunks.get(0).getText());

		Embedder.builder(model).maxTokensPerBatch(tokens * 2 + 1).build().embed(chunks);

		assertThat(model.batchSizes()).containsExactly(2, 2, 2, 1);
	}

	@Test
	void usageIsSummedOverAllBatches() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		model.usagePerInput = 5;

		EmbeddingResult result = Embedder.builder(model).maxChunksPerBatch(4).build().embed(chunks(10));

		assertThat(result.usage().getPromptTokens()).isEqualTo(50);
		assertThat(result.usage().getTotalTokens()).isEqualTo(50);
		assertThat(result.usage().getCompletionTokens()).isZero();
	}

	@Test
	void everyCallHoldsAtLeastOneChunkAndNothingIsSentTwice() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		List<Document> chunks = chunks(25);

		Embedder.builder(model).maxChunksPerBatch(4).build().embed(chunks);

		assertThat(model.calls).allSatisfy(call -> assertThat(call).isNotEmpty());
		assertThat(model.calls.stream().flatMap(List::stream).toList())
			.isEqualTo(chunks.stream().map(Document::getText).toList());
	}

	@Test
	void theTextThatIsCountedIsTheTextThatIsSent() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		model.contentOf = document -> "passage: passage: passage: " + document.getText();
		Document chunk = new Document("short text");
		int bare = TokenCounter.count("short text");
		int sent = TokenCounter.count(model.contentOf.apply(chunk));
		assertThat(sent).isGreaterThan(bare);

		// fits as a bare chunk, but not as the text the model gets
		assertThatExceptionOfType(ChunkRejectedException.class)
			.isThrownBy(() -> Embedder.builder(model).maxTokensPerBatch(bare).build().embed(List.of(chunk)))
			.withMessageContaining("Chunk 0");
		Embedder.builder(model).maxTokensPerBatch(sent).build().embed(List.of(chunk));
		assertThat(model.calls.get(0)).containsExactly(model.contentOf.apply(chunk));
	}

	@Test
	void aChunkThatIsTooBigFailsBeforeAnyCallAndNamesItsPosition() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		List<Document> chunks = List.of(new Document("small"), new Document("big ".repeat(200)), new Document("small"));

		assertThatExceptionOfType(ChunkRejectedException.class)
			.isThrownBy(() -> Embedder.builder(model).maxTokensPerBatch(50).build().embed(chunks))
			.withMessageContaining("Chunk 1")
			.withMessageContaining("over the limit of 50");

		assertThat(model.calls).isEmpty();
	}

	@Test
	void aShortResponseFailsAndNamesTheBatch() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		model.dropResultsInCall = 2;

		assertThatIllegalStateException()
			.isThrownBy(() -> Embedder.builder(model).maxChunksPerBatch(3).build().embed(chunks(9)))
			.withMessageContaining("returned 2 vectors for 3 inputs in batch 2 of 3");
	}

	@Test
	void aLongResponseFailsToo() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		model.extraResultsInCall = 1;

		assertThatIllegalStateException()
			.isThrownBy(() -> Embedder.builder(model).maxChunksPerBatch(3).build().embed(chunks(3)))
			.withMessageContaining("returned 4 vectors for 3 inputs in batch 1 of 1");
	}

	@Test
	void blankOrMissingTextFailsAndNamesTheChunk() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		model.contentOf = document -> "gone".equals(document.getText()) ? null : document.getText();

		assertThatExceptionOfType(ChunkRejectedException.class)
			.isThrownBy(
					() -> Embedder.builder(model).build().embed(List.of(new Document("fine"), new Document("gone"))))
			.withMessageContaining("Chunk 1 has no text");
		assertThatExceptionOfType(ChunkRejectedException.class)
			.isThrownBy(() -> Embedder.builder(model).build().embed(List.of(new Document("   "))))
			.withMessageContaining("Chunk 0 has no text");
		assertThat(model.calls).isEmpty();
	}

	@Test
	void vectorsOfDifferentLengthsFail() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		model.dimensionOf = text -> text.startsWith("chunk 3") ? 5 : 3;

		assertThatIllegalStateException()
			.isThrownBy(() -> Embedder.builder(model).maxChunksPerBatch(2).build().embed(chunks(6)))
			.withMessageContaining("different lengths (3 and 5)")
			.withMessageContaining("batch 2");
	}

	@Test
	void aVectorWithNotANumberIsRejected() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		model.notANumber = true;

		assertThatIllegalStateException().isThrownBy(() -> Embedder.builder(model).build().embed(chunks(2)))
			.withMessageContaining("unusable vector for chunk 0 in batch 1")
			.withMessageContaining("finite")
			.withCauseInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void noChunksMeansNoCallAndAnEmptyResult() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();

		EmbeddingResult result = Embedder.builder(model).build().embed(List.of());

		assertThat(model.calls).isEmpty();
		assertThat(result.documents()).isEmpty();
		assertThat(result.usage().getTotalTokens()).isZero();
	}

	@Test
	void aFailingModelStopsTheCallWithoutPartialResults() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		model.failInCall = 2;

		assertThatIllegalStateException()
			.isThrownBy(() -> Embedder.builder(model).maxChunksPerBatch(2).build().embed(chunks(6)))
			.withMessageContaining("model is down")
			.withMessageContaining("batch 2 of 3")
			.withCauseInstanceOf(IllegalStateException.class);
		assertThat(model.calls).hasSize(2);
	}

	@Test
	void settingsAreValidated() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();

		assertThatIllegalArgumentException().isThrownBy(() -> Embedder.builder(model).maxTokensPerBatch(0).build())
			.withMessageContaining("maxTokensPerBatch");
		assertThatIllegalArgumentException().isThrownBy(() -> Embedder.builder(model).maxChunksPerBatch(0).build())
			.withMessageContaining("maxChunksPerBatch");
	}

	@Test
	void textWithAnUnpairedSurrogateFailsAndNamesTheChunk() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();

		assertThatExceptionOfType(ChunkRejectedException.class).isThrownBy(
				() -> Embedder.builder(model).build().embed(List.of(new Document("fine"), new Document("a\uD800b"))))
			.withMessageContaining("Chunk 1 is not valid UTF-16")
			.withMessageContaining("index 1");
		assertThat(model.calls).isEmpty();
	}

	@Test
	void aChunkExactlyAtTheLimitFitsAndOneTokenMoreDoesNot() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		String text = "word ".repeat(20).strip();
		int tokens = TokenCounter.count(text);

		Embedder.builder(model).maxTokensPerBatch(tokens).build().embed(List.of(new Document(text)));
		assertThatExceptionOfType(ChunkRejectedException.class).isThrownBy(
				() -> Embedder.builder(model).maxTokensPerBatch(tokens - 1).build().embed(List.of(new Document(text))))
			.withMessageContaining("Chunk 0");
	}

	@Test
	void chunksThatTogetherFillABatchExactlyStayTogether() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		String text = "word ".repeat(10).strip();
		int tokens = TokenCounter.count(text);

		Embedder.builder(model)
			.maxTokensPerBatch(tokens * 2)
			.build()
			.embed(List.of(new Document(text), new Document(text), new Document(text)));

		assertThat(model.batchSizes()).containsExactly(2, 1);
	}

	@Test
	void aModelThatReportsNoPromptTokensCountsAsZero() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		model.usageOverride = new DefaultUsage(null, null, 12);

		EmbeddingResult result = Embedder.builder(model).build().embed(chunks(2));

		assertThat(result.usage().getPromptTokens()).isZero();
		assertThat(result.usage().getTotalTokens()).isEqualTo(12);
	}

	@Test
	void usageThatWouldOverflowIsCappedAtTheLargestInt() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		model.usageOverride = new DefaultUsage(Integer.MAX_VALUE, 0, Integer.MAX_VALUE);

		EmbeddingResult result = Embedder.builder(model).maxChunksPerBatch(1).build().embed(chunks(3));

		assertThat(result.usage().getPromptTokens()).isEqualTo(Integer.MAX_VALUE);
		assertThat(result.usage().getTotalTokens()).isEqualTo(Integer.MAX_VALUE);
	}

	@Test
	void nullElementsInTheInputAreRejected() {
		List<Document> chunks = new ArrayList<>(chunks(2));
		chunks.add(null);

		assertThatIllegalArgumentException()
			.isThrownBy(() -> Embedder.builder(new RecordingEmbeddingModel()).build().embed(chunks))
			.withMessageContaining("null elements");
	}

	@Test
	void suppliedVectorsAreUsedAndOnlyTheOtherChunksAreEmbedded() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		List<Document> chunks = chunks(6);
		float[] mine = { 9, 9, 9 };

		EmbeddingResult result = Embedder.builder(model)
			.suppliedVectors(chunk -> chunk.getText().startsWith("chunk 0") || chunk.getText().startsWith("chunk 2")
					|| chunk.getText().startsWith("chunk 5") ? mine : null)
			.build()
			.embed(chunks);

		assertThat(model.calls.stream().flatMap(List::stream).toList()).containsExactly(chunks.get(1).getText(),
				chunks.get(3).getText(), chunks.get(4).getText());
		for (int i = 0; i < chunks.size(); i++) {
			boolean suppliedOne = i == 0 || i == 2 || i == 5;
			assertThat(result.documents().get(i).document()).isSameAs(chunks.get(i));
			assertThat(result.documents().get(i).embedding())
				.isEqualTo(suppliedOne ? mine : RecordingEmbeddingModel.vectorOf(chunks.get(i).getText()));
		}
	}

	@Test
	void whenEveryVectorIsSuppliedTheModelIsNeverCalledAndUsageIsZero() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();

		EmbeddingResult result = Embedder.builder(model)
			.suppliedVectors(chunk -> new float[] { 1, 2, 3 })
			.build()
			.embed(chunks(4));

		assertThat(model.calls).isEmpty();
		assertThat(result.documents()).hasSize(4);
		assertThat(result.usage().getTotalTokens()).isZero();
	}

	@Test
	void usageCountsOnlyWhatTheModelEmbedded() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		model.usagePerInput = 5;

		EmbeddingResult result = Embedder.builder(model)
			.suppliedVectors(chunk -> chunk.getText().startsWith("chunk 1") ? new float[] { 1, 2, 3 } : null)
			.build()
			.embed(chunks(4));

		assertThat(result.usage().getTotalTokens()).isEqualTo(15);
	}

	@Test
	void aChunkWithASuppliedVectorNeedsNoTextAndMayBeHuge() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		List<Document> chunks = List.of(new Document("   "), new Document("big ".repeat(5_000)), new Document("plain"));

		EmbeddingResult result = Embedder.builder(model)
			.maxTokensPerBatch(50)
			.suppliedVectors(chunk -> chunk.getText().equals("plain") ? null : new float[] { 4, 5, 6 })
			.build()
			.embed(chunks);

		assertThat(result.documents()).hasSize(3);
		assertThat(model.calls).containsExactly(List.of("plain"));
	}

	@Test
	void aChunkWithoutASuppliedVectorIsStillCheckedForTextAndSize() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();

		assertThatExceptionOfType(ChunkRejectedException.class)
			.isThrownBy(() -> Embedder.builder(model)
				.suppliedVectors(chunk -> chunk.getText().equals("mine") ? new float[] { 1, 2, 3 } : null)
				.build()
				.embed(List.of(new Document("mine"), new Document("  "))))
			.withMessageContaining("Chunk 1 has no text");
	}

	@Test
	void aSuppliedVectorOfAnotherLengthFailsAndNamesTheChunk() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();

		assertThatIllegalStateException()
			.isThrownBy(() -> Embedder.builder(model)
				.suppliedVectors(chunk -> chunk.getText().startsWith("chunk 2") ? new float[] { 1, 2 } : null)
				.build()
				.embed(chunks(4)))
			.withMessageContaining("supplied vector for chunk 2 has 2 values")
			.withMessageContaining("other vectors have 3");
	}

	@Test
	void anUnusableSuppliedVectorFailsAndNamesTheChunk() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();

		assertThatIllegalStateException()
			.isThrownBy(() -> Embedder.builder(model)
				.suppliedVectors(chunk -> new float[] { 1, Float.NaN, 3 })
				.build()
				.embed(chunks(2)))
			.withMessageContaining("supplied vector for chunk 0 is unusable")
			.withCauseInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void theLookupIsAskedOncePerChunkInOrder() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		List<String> asked = new ArrayList<>();

		Embedder.builder(model).suppliedVectors(chunk -> {
			asked.add(chunk.getText());
			return null;
		}).build().embed(chunks(5));

		assertThat(asked).isEqualTo(chunks(5).stream().map(Document::getText).toList());
	}

	@Test
	void randomMixesOfSuppliedAndEmbeddedChunksKeepEveryVectorWithItsChunk() {
		java.util.Random random = new java.util.Random(5);
		for (int round = 0; round < 300; round++) {
			int count = random.nextInt(60);
			int limit = 1 + random.nextInt(7);
			boolean[] supplied = new boolean[count];
			List<Document> chunks = IntStream.range(0, count)
				.mapToObj(i -> new Document("chunk number " + i + " " + "x".repeat(i % 5)))
				.toList();
			for (int i = 0; i < count; i++) {
				supplied[i] = random.nextInt(3) == 0;
			}
			RecordingEmbeddingModel model = new RecordingEmbeddingModel();
			EmbeddingResult result = Embedder.builder(model).maxChunksPerBatch(limit).suppliedVectors(chunk -> {
				int index = chunks.indexOf(chunk);
				return supplied[index] ? tagged(chunk.getText()) : null;
			}).build().embed(chunks);

			assertThat(result.documents()).hasSize(count);
			for (int i = 0; i < count; i++) {
				String text = chunks.get(i).getText();
				assertThat(result.documents().get(i).document()).isSameAs(chunks.get(i));
				assertThat(result.documents().get(i).embedding()).as("round %d chunk %d", round, i)
					.isEqualTo(supplied[i] ? tagged(text) : RecordingEmbeddingModel.vectorOf(text));
			}
		}
	}

	@Test
	void aLookupThatReusesOneBufferStillGivesEachChunkItsOwnVector() {
		float[] buffer = new float[3];
		int[] next = { 0 };

		EmbeddingResult result = Embedder.builder(new RecordingEmbeddingModel()).suppliedVectors(chunk -> {
			buffer[0] = next[0]++;
			return buffer;
		}).build().embed(chunks(3));

		assertThat(result.documents()).extracting(embedded -> embedded.embedding()[0]).containsExactly(0f, 1f, 2f);
	}

	@Test
	void aModelThatReusesItsResponseArraysAcrossBatchesStillGivesEachChunkItsOwnVector() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		model.reuseBuffers = true;
		List<Document> chunks = chunks(6);

		EmbeddingResult result = Embedder.builder(model).maxChunksPerBatch(2).build().embed(chunks);

		for (int i = 0; i < chunks.size(); i++) {
			assertThat(result.documents().get(i).embedding())
				.isEqualTo(RecordingEmbeddingModel.vectorOf(chunks.get(i).getText()));
		}
	}

	@Test
	void aBadSuppliedVectorCostsNoModelCall() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();

		assertThatIllegalStateException()
			.isThrownBy(() -> Embedder.builder(model)
				.maxChunksPerBatch(1)
				.suppliedVectors(
						chunk -> chunk.getText().startsWith("chunk 0") ? new float[] { Float.NaN, 2, 3 } : null)
				.build()
				.embed(chunks(3)))
			.withMessageContaining("supplied vector for chunk 0 is unusable");

		assertThat(model.calls).isEmpty();
	}

	@Test
	void suppliedVectorsOfDifferentLengthsCostNoModelCall() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();

		assertThatIllegalStateException()
			.isThrownBy(() -> Embedder.builder(model)
				.suppliedVectors(chunk -> chunk.getText().startsWith("chunk 0") ? new float[] { 1, 2, 3 }
						: chunk.getText().startsWith("chunk 1") ? new float[] { 1, 2 } : null)
				.build()
				.embed(chunks(4)))
			.withMessageContaining("supplied vector for chunk 1 has 2 values")
			.withMessageContaining("other vectors have 3");

		assertThat(model.calls).isEmpty();
	}

	@Test
	void aBadVectorFromTheModelStopsLaterBatches() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		model.notANumber = true;

		assertThatIllegalStateException()
			.isThrownBy(() -> Embedder.builder(model).maxChunksPerBatch(1).build().embed(chunks(3)))
			.withMessageContaining("chunk 0 in batch 1");

		assertThat(model.calls).hasSize(1);
	}

	@Test
	void aSuppliedLengthThatDiffersFromTheModelIsFoundAfterTheFirstCall() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();

		assertThatIllegalStateException()
			.isThrownBy(() -> Embedder.builder(model)
				.maxChunksPerBatch(1)
				.suppliedVectors(chunk -> chunk.getText().startsWith("chunk 0") ? new float[] { 1, 2 } : null)
				.build()
				.embed(chunks(4)))
			.withMessageContaining("supplied vector for chunk 0 has 2 values")
			.withMessageContaining("other vectors have 3");

		assertThat(model.calls).hasSize(1);
	}

	@Test
	void aBadModelVectorIsBlamedOnTheModelEvenWhenSuppliedVectorsExist() {
		RecordingEmbeddingModel notANumber = new RecordingEmbeddingModel();
		notANumber.notANumber = true;
		RecordingEmbeddingModel empty = new RecordingEmbeddingModel();
		empty.dimensionOf = text -> 0;

		for (RecordingEmbeddingModel model : List.of(notANumber, empty)) {
			assertThatIllegalStateException()
				.isThrownBy(() -> Embedder.builder(model)
					.suppliedVectors(chunk -> chunk.getText().startsWith("chunk 0") ? new float[] { 1, 2, 3 } : null)
					.build()
					.embed(chunks(3)))
				.withMessageContaining("unusable vector for chunk 1 in batch 1");
		}
	}

	// A vector that can't be mistaken for the stub model's
	private static float[] tagged(String text) {
		float[] vector = RecordingEmbeddingModel.vectorOf(text);
		return new float[] { -vector[0] - 1, -vector[1] - 1, -vector[2] - 1 };
	}

	private static List<Document> chunks(int count) {
		return IntStream.range(0, count).mapToObj(i -> new Document("chunk " + i + " has its own words")).toList();
	}

	@Test
	void aModelThatThrowsIllegalArgumentExceptionIsNotMistakenForABadChunk() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		model.failInCall = 1;
		model.failureToThrow = new IllegalArgumentException("model rejects this request");

		assertThatIllegalStateException().isThrownBy(() -> Embedder.builder(model).build().embed(chunks(2)))
			.withMessageContaining("model rejects this request")
			.withCauseInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void aModelThatCannotGiveTheTextToEmbedIsNotMistakenForABadChunk() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();
		model.contentOf = document -> {
			throw new IllegalArgumentException("no content for you");
		};

		assertThatIllegalStateException().isThrownBy(() -> Embedder.builder(model).build().embed(chunks(2)))
			.withMessageContaining("chunk 0")
			.withMessageContaining("no content for you")
			.withCauseInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void aLookupThatThrowsIllegalArgumentExceptionIsNotMistakenForABadChunk() {
		RecordingEmbeddingModel model = new RecordingEmbeddingModel();

		assertThatIllegalStateException().isThrownBy(() -> Embedder.builder(model).suppliedVectors(chunk -> {
			throw new IllegalArgumentException("cache is broken");
		}).build().embed(chunks(2)))
			.withMessageContaining("lookup failed for chunk 0")
			.withMessageContaining("cache is broken")
			.withCauseInstanceOf(IllegalArgumentException.class);
		assertThat(model.calls).isEmpty();
	}

}
