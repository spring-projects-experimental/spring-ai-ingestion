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

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import org.springframework.core.io.ByteArrayResource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link SourceListing}.
 *
 * @author Soby Chacko
 */
class SourceListingTests {

	private final DocumentSource install = DocumentSource.of(new ByteArrayResource(new byte[0]), "install.md");

	private final DocumentSource upgrade = DocumentSource.of(new ByteArrayResource(new byte[0]), "upgrade.md");

	@Test
	void listsTheSourcesInOrder() {
		try (SourceListing listing = SourceListing.of(List.of(this.install, this.upgrade), true)) {
			assertThat(listing).containsExactly(this.install, this.upgrade);
		}
	}

	@Test
	void reportsCompleteness() {
		assertThat(SourceListing.of(List.of(), true).isComplete()).isTrue();
		assertThat(SourceListing.of(List.of(), false).isComplete()).isFalse();
	}

	@Test
	void copiesTheList() {
		List<DocumentSource> sources = new ArrayList<>(List.of(this.install));
		SourceListing listing = SourceListing.of(sources, true);

		sources.add(this.upgrade);

		assertThat(listing).containsExactly(this.install);
	}

}
