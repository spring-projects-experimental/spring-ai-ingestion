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

import org.springframework.util.Assert;

/**
 * A source that could not be ingested, and why.
 *
 * @param sourceId the id of the source that failed
 * @param stage the step that failed
 * @param exception what went wrong
 * @author Soby Chacko
 * @since 0.1.0
 */
public record IngestionFailure(String sourceId, IngestionStage stage, Exception exception) {

	public IngestionFailure {
		Assert.hasText(sourceId, "sourceId must not be blank");
		Assert.notNull(stage, "stage must not be null");
		Assert.notNull(exception, "exception must not be null");
	}

}
