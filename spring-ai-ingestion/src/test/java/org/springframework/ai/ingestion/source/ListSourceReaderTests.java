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

import org.springframework.core.io.ByteArrayResource;

/**
 * Runs {@link AbstractSourceReaderTests} against a reader over a fixed list, so the suite
 * itself is tested.
 *
 * @author Soby Chacko
 */
class ListSourceReaderTests extends AbstractSourceReaderTests {

	@Override
	protected SourceReader createReader() {
		return () -> SourceListing.of(List.of(source("install.md"), source("upgrade.md")), true);
	}

	@Override
	protected SourceReader createReaderWithSkippedEntry() {
		return () -> SourceListing.of(List.of(source("install.md"), source("upgrade.md")), false);
	}

	private static DocumentSource source(String sourceId) {
		return DocumentSource.of(new ByteArrayResource(new byte[0]), sourceId);
	}

}
