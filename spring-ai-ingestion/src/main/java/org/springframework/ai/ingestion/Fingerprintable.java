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

package org.springframework.ai.ingestion;

/**
 * A pipeline stage, such as a parser or a splitter, that can say what its settings are.
 * <p>
 * When the ingestor skips a source because it has not changed since the last run, it must
 * also know that the pipeline has not changed: a source parsed or split differently would
 * otherwise keep chunks made the old way. So it remembers each stage's fingerprint along
 * with the source, and redoes the source when a fingerprint differs.
 * <p>
 * A fingerprint is a short, readable string, such as
 * {@code TokenSplitter/1{chunkSize=512,chunkOverlap=64}}. It must be the same for two
 * stages that give the same output for the same input, and differ whenever the output
 * could differ: a different setting, or a new version of the stage's code that cuts or
 * reads differently. The number after the name is that version, raised by hand when the
 * output changes. Library upgrades underneath a stage are not part of it.
 * <p>
 * Only needed for sources the ingestor skips. A stage used without skipping does not have
 * to implement it.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
@FunctionalInterface
public interface Fingerprintable {

	/**
	 * The stage's fingerprint: its name, its version and every setting that changes its
	 * output.
	 * @return the fingerprint, never blank
	 * @throws IllegalStateException if the stage is made of other stages and one of them
	 * has no fingerprint
	 * @since 0.1.0
	 */
	String fingerprint();

}
