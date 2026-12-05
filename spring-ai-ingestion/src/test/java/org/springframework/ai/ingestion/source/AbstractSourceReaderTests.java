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

package org.springframework.ai.ingestion.source;

import java.util.List;
import java.util.stream.StreamSupport;

import org.assertj.core.api.Assumptions;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests every {@link SourceReader} should pass. Extend it and return a reader over a
 * fixed set of at least two sources that doesn't change while the tests run.
 * <p>
 * The tests check what safe re-runs depend on: reading the same content twice gives the
 * same source ids, and no two sources share an id.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public abstract class AbstractSourceReaderTests {

	/**
	 * Create the reader under test.
	 * @return a reader over at least two sources that don't change during the test
	 */
	protected abstract SourceReader createReader();

	/**
	 * Whether a successful pass can confirm that it saw every source.
	 * @return the expected completeness, even when nothing failed
	 * @since 0.1.0
	 */
	protected boolean expectsCompleteListing() {
		return true;
	}

	/**
	 * Create a reader that cannot confirm that its listing is complete. Return
	 * {@code null} if the reader cannot produce an incomplete listing, and the test is
	 * skipped.
	 * @return a reader whose listing is incomplete, or {@code null}
	 */
	protected @Nullable SourceReader createReaderWithSkippedEntry() {
		return null;
	}

	@Test
	protected void listsSources() {
		assertThat(read(createReader())).hasSizeGreaterThanOrEqualTo(2);
	}

	@Test
	protected void sameSourceIdsOnEveryRead() {
		SourceReader reader = createReader();

		assertThat(read(reader)).isEqualTo(read(reader));
	}

	@Test
	protected void sameSourceIdsFromANewReader() {
		assertThat(read(createReader())).isEqualTo(read(createReader()));
	}

	@Test
	protected void sourceIdsAreUnique() {
		assertThat(read(createReader())).doesNotHaveDuplicates();
	}

	@Test
	protected void completenessMatchesTheReadersGuarantee() {
		try (SourceListing listing = createReader().read()) {
			listing.forEach(source -> {
			});
			assertThat(listing.isComplete()).isEqualTo(expectsCompleteListing());
		}
	}

	@Test
	protected void incompleteWhenCoverageCannotBeConfirmed() {
		SourceReader reader = createReaderWithSkippedEntry();
		Assumptions.assumeThat(reader).as("reader can't fail part-way").isNotNull();

		try (SourceListing listing = reader.read()) {
			listing.forEach(source -> {
			});
			assertThat(listing.isComplete()).isFalse();
		}
	}

	private static List<String> read(SourceReader reader) {
		try (SourceListing listing = reader.read()) {
			return StreamSupport.stream(listing.spliterator(), false).map(DocumentSource::sourceId).sorted().toList();
		}
	}

}
