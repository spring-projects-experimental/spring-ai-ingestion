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

package org.springframework.ai.ingestion.integration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class DeletionAwareFileListFilterTests {

	@TempDir
	Path root;

	private final List<File> hints = new ArrayList<>();

	private final DeletionAwareFileListFilter filter = new DeletionAwareFileListFilter(this.hints::add);

	@Test
	void acceptsRegularFilesRepeatedlyButNotDirectoriesMissingFilesOrSymbolicLinks() throws IOException {
		File file = Files.writeString(this.root.resolve("a.txt"), "Alpha").toFile();
		File link = Files.createSymbolicLink(this.root.resolve("link.txt"), file.toPath()).toFile();
		assertThat(this.filter
			.filterFiles(new File[] { file, this.root.toFile(), link, this.root.resolve("missing.txt").toFile() }))
			.containsExactly(file);
		Files.writeString(file.toPath(), "edited");
		assertThat(this.filter.accept(file)).isTrue();
		assertThat(this.filter.supportsSingleFileFiltering()).isTrue();
		assertThat(this.hints).isEmpty();
	}

	@Test
	void reportsMissingAndRepeatedHintsWithoutLookingUpTheDeletedFile() {
		File normalized = this.root.resolve("missing.txt").toAbsolutePath().normalize().toFile();
		assertThat(this.filter.remove(this.root.resolve("nested/../missing.txt").toFile())).isFalse();
		assertThat(this.filter.remove(normalized)).isFalse();
		assertThat(this.hints).containsExactly(normalized, normalized);
	}

	@Test
	void aDirectoryHintExpandsOnlyItsKnownDescendants() throws IOException {
		Path directory = Files.createDirectories(this.root.resolve("docs/nested"));
		File first = Files.writeString(directory.resolve("a.txt"), "Alpha").toFile();
		File second = Files.writeString(this.root.resolve("docs/b.txt"), "Bravo").toFile();
		Path sibling = Files.createDirectory(this.root.resolve("docs-other"));
		File other = Files.writeString(sibling.resolve("c.txt"), "Charlie").toFile();
		this.filter.filterFiles(new File[] { first, second, other });
		Files.delete(first.toPath());
		Files.delete(second.toPath());
		Files.delete(directory);
		Files.delete(directory.getParent());

		assertThat(this.filter.remove(directory.getParent().toFile())).isTrue();
		assertThat(this.hints).containsExactly(first, second);
		assertThat(this.filter.remove(other)).isTrue();
		assertThat(this.hints).containsExactly(first, second, other);
	}

	@Test
	void aRecreatedFileStillProducesAHintForTheConsumerToRecheck() throws IOException {
		File file = Files.writeString(this.root.resolve("a.txt"), "Alpha").toFile();
		assertThat(this.filter.accept(file)).isTrue();
		Files.delete(file.toPath());
		Files.writeString(file.toPath(), "recreated");

		assertThat(this.filter.remove(file)).isTrue();
		assertThat(this.hints).containsExactly(file);
		assertThat(this.filter.accept(file)).isTrue();
	}

	@Test
	void aFailedCallbackKeepsUnreportedDescendants() throws IOException {
		File first = Files.writeString(this.root.resolve("a.txt"), "Alpha").toFile();
		File second = Files.writeString(this.root.resolve("b.txt"), "Bravo").toFile();
		AtomicBoolean fail = new AtomicBoolean(true);
		var filter = new DeletionAwareFileListFilter(file -> {
			if (file.equals(second) && fail.getAndSet(false)) {
				throw new IllegalStateException("enqueue failed");
			}
			this.hints.add(file);
		});
		filter.filterFiles(new File[] { first, second });

		assertThatIllegalStateException().isThrownBy(() -> filter.remove(this.root.toFile()))
			.withMessage("enqueue failed");
		assertThat(this.hints).containsExactly(first);
		assertThat(filter.remove(this.root.toFile())).isTrue();
		assertThat(this.hints).containsExactly(first, second);
	}

	@Test
	void requiresACallback() {
		assertThatIllegalArgumentException().isThrownBy(() -> new DeletionAwareFileListFilter(null));
	}

}
