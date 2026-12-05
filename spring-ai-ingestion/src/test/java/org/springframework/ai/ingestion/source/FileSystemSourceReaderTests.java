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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.List;
import java.util.stream.StreamSupport;

import org.assertj.core.api.Assumptions;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Tests for {@link FileSystemSourceReader}.
 *
 * @author Soby Chacko
 */
class FileSystemSourceReaderTests extends AbstractSourceReaderTests {

	@TempDir
	Path root;

	@BeforeEach
	void createFiles() throws IOException {
		write("index.md", "# Home");
		write("install/linux.md", "# Linux");
		write("install/notes.txt", "notes");
		write("drafts/todo.md", "# Todo");
	}

	@Override
	protected SourceReader createReader() {
		return FileSystemSourceReader.builder(this.root).build();
	}

	@AfterEach
	void restorePermissions() throws IOException {
		if (this.root.getFileSystem().supportedFileAttributeViews().contains("posix")) {
			Files.setPosixFilePermissions(this.root, PosixFilePermissions.fromString("rwx------"));
			Files.setPosixFilePermissions(this.root.resolve("drafts"), PosixFilePermissions.fromString("rwx------"));
		}
	}

	@Override
	protected @Nullable SourceReader createReaderWithSkippedEntry() {
		Path drafts = this.root.resolve("drafts");
		if (!drafts.getFileSystem().supportedFileAttributeViews().contains("posix")) {
			return null;
		}
		try {
			Files.setPosixFilePermissions(drafts, PosixFilePermissions.fromString("---------"));
			return Files.isReadable(drafts) ? null : createReader();
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	@Test
	void sourceIdIsTheRelativePathWithSlashes() {
		assertThat(sourceIds(FileSystemSourceReader.builder(this.root).build())).containsExactly("drafts/todo.md",
				"index.md", "install/linux.md", "install/notes.txt");
	}

	@Test
	void includeMatchesFilesAtTheTopAndInFolders() {
		FileSystemSourceReader reader = FileSystemSourceReader.builder(this.root).include("**/*.md").build();

		assertThat(sourceIds(reader)).containsExactly("drafts/todo.md", "index.md", "install/linux.md");
	}

	@Test
	void excludeIsAppliedAfterInclude() {
		FileSystemSourceReader reader = FileSystemSourceReader.builder(this.root)
			.include("**/*.md")
			.exclude("drafts/**")
			.build();

		assertThat(sourceIds(reader)).containsExactly("index.md", "install/linux.md");
	}

	// Parsers go by the extension, the same on every operating system
	@Test
	void noContentTypeIsDeclared() {
		try (SourceListing listing = FileSystemSourceReader.builder(this.root).include("install/*").build().read()) {
			assertThat(listing).extracting(DocumentSource::contentType).containsOnlyNulls();
		}
	}

	@Test
	void noMetadataIsAdded() {
		assertThat(only("install/linux.md").metadata()).isEmpty();
	}

	@Test
	void resourceReadsTheFile() throws IOException {
		assertThat(only("install/linux.md").resource().getContentAsByteArray()).isEqualTo("# Linux".getBytes());
	}

	@Test
	void versionChangesWhenTheFileChanges() throws IOException {
		Path file = this.root.resolve("index.md");
		Files.setLastModifiedTime(file, FileTime.fromMillis(1_700_000_000_000L));
		String before = only("index.md").version();

		Files.writeString(file, "# Home, edited");
		Files.setLastModifiedTime(file, FileTime.fromMillis(1_700_000_000_000L));

		assertThat(only("index.md").version()).isNotNull().isNotEqualTo(before);
	}

	@Test
	void unreadableFolderIsSkippedAndMarksTheListingIncomplete() throws IOException {
		Path drafts = this.root.resolve("drafts");
		Assumptions.assumeThat(drafts.getFileSystem().supportedFileAttributeViews()).contains("posix");
		Files.setPosixFilePermissions(drafts, PosixFilePermissions.fromString("---------"));
		try {
			Assumptions.assumeThat(Files.isReadable(drafts)).as("running as a user who can read anything").isFalse();

			try (SourceListing listing = FileSystemSourceReader.builder(this.root).build().read()) {
				assertThat(listing).extracting(DocumentSource::sourceId)
					.containsExactly("index.md", "install/linux.md", "install/notes.txt");
				assertThat(listing.isComplete()).isFalse();
			}
		}
		finally {
			Files.setPosixFilePermissions(drafts, PosixFilePermissions.fromString("rwx------"));
		}
	}

	// A folder excluded as a whole isn't walked, so being unreadable can't make the
	// listing incomplete and block FULL's cleanup of other files
	@Test
	void anUnreadableFolderExcludedAsAWholeKeepsTheListingComplete() throws IOException {
		Path drafts = this.root.resolve("drafts");
		Assumptions.assumeThat(drafts.getFileSystem().supportedFileAttributeViews()).contains("posix");
		Files.setPosixFilePermissions(drafts, PosixFilePermissions.fromString("---------"));
		try {
			Assumptions.assumeThat(Files.isReadable(drafts)).as("running as a user who can read anything").isFalse();

			try (SourceListing listing = FileSystemSourceReader.builder(this.root)
				.exclude("drafts/**")
				.build()
				.read()) {
				assertThat(listing).extracting(DocumentSource::sourceId)
					.containsExactly("index.md", "install/linux.md", "install/notes.txt");
				assertThat(listing.isComplete()).isTrue();
			}
			// Excluding only some files under it still needs the folder read
			try (SourceListing listing = FileSystemSourceReader.builder(this.root)
				.exclude("drafts/**/*.md")
				.build()
				.read()) {
				assertThat(listing).hasSize(3);
				assertThat(listing.isComplete()).isFalse();
			}
		}
		finally {
			Files.setPosixFilePermissions(drafts, PosixFilePermissions.fromString("rwx------"));
		}
	}

	// "sub/report/**" excludes a folder named sub/report, not a file with that name. A
	// file whose type can't be read there may be that file, so the listing must not
	// claim to be complete, or FULL would delete it.
	@Test
	void aFileNamedLikeAnExcludedFolderWhoseTypeCantBeReadLeavesTheListingIncomplete() throws IOException {
		Path sub = Files.createDirectory(this.root.resolve("sub"));
		Files.writeString(sub.resolve("report"), "a file, not a folder");
		Assumptions.assumeThat(sub.getFileSystem().supportedFileAttributeViews()).contains("posix");
		// Readable, so the name is listed, but not searchable, so its type can't be read
		Files.setPosixFilePermissions(sub, PosixFilePermissions.fromString("r--------"));
		try {
			Assumptions.assumeThat(Files.isReadable(sub.resolve("report")))
				.as("running as a user who can read anything")
				.isFalse();

			try (SourceListing listing = FileSystemSourceReader.builder(this.root)
				.exclude("sub/report/**")
				.build()
				.read()) {
				assertThat(listing).extracting(DocumentSource::sourceId).doesNotContain("sub/report");
				assertThat(listing.isComplete()).isFalse();
			}
		}
		finally {
			Files.setPosixFilePermissions(sub, PosixFilePermissions.fromString("rwx------"));
		}
	}

	@Test
	void aFileNamedLikeAnExcludedFolderIsStillListed() throws IOException {
		write("sub/report", "a file, not a folder");

		try (SourceListing listing = FileSystemSourceReader.builder(this.root)
			.exclude("sub/report/**")
			.build()
			.read()) {
			assertThat(listing).extracting(DocumentSource::sourceId).contains("sub/report");
		}
	}

	// Java accepts "drafts\/**", but its folder prefix "drafts\" is not a glob on its own
	@Test
	void anExcludeWhoseFolderPrefixIsNotAGlobStillExcludesItsFiles() throws IOException {
		try (SourceListing listing = FileSystemSourceReader.builder(this.root).exclude("drafts\\/**").build().read()) {
			assertThat(listing).extracting(DocumentSource::sourceId)
				.containsExactly("index.md", "install/linux.md", "install/notes.txt");
			assertThat(listing.isComplete()).isTrue();
		}
	}

	@Test
	void anExcludedFolderIsNotWalked() throws IOException {
		write("drafts/deep/more.md", "# More");

		try (SourceListing listing = FileSystemSourceReader.builder(this.root).exclude("**/drafts/**").build().read()) {
			assertThat(listing).extracting(DocumentSource::sourceId)
				.containsExactly("index.md", "install/linux.md", "install/notes.txt");
			assertThat(listing.isComplete()).isTrue();
		}
	}

	@Test
	void versionChangesWhenTheFileChangesWithinOneMillisecond() throws IOException {
		Path file = this.root.resolve("index.md");
		FileTime first = FileTime.from(Instant.parse("2023-11-14T22:13:20.000100Z"));
		FileTime second = FileTime.from(Instant.parse("2023-11-14T22:13:20.000600Z"));
		Files.setLastModifiedTime(file, first);
		Assumptions.assumeThat(Files.getLastModifiedTime(file))
			.as("file system keeps sub-millisecond times")
			.isEqualTo(first);
		DocumentSource before = only("index.md");

		Files.writeString(file, "# Hxme");
		Files.setLastModifiedTime(file, second);
		Assumptions.assumeThat(Files.getLastModifiedTime(file)).isEqualTo(second);
		DocumentSource after = only("index.md");

		assertThat(after.sourceId()).isEqualTo(before.sourceId());
		assertThat(after.version()).isNotEqualTo(before.version());
	}

	@Test
	void symbolicLinkAsTheRootIsWalked() throws IOException {
		Path link = this.root.resolveSibling(this.root.getFileName() + "-link");
		try {
			Files.createSymbolicLink(link, this.root);
		}
		catch (UnsupportedOperationException | IOException ex) {
			Assumptions.assumeThat(ex).as("symbolic links are supported").isNull();
		}
		try (SourceListing listing = FileSystemSourceReader.builder(link).build().read()) {
			assertThat(listing).extracting(DocumentSource::sourceId)
				.containsExactly("drafts/todo.md", "index.md", "install/linux.md", "install/notes.txt");
			assertThat(listing.isComplete()).isTrue();
		}
		finally {
			Files.deleteIfExists(link);
		}
	}

	@Test
	void unreadableRootFails() throws IOException {
		Assumptions.assumeThat(this.root.getFileSystem().supportedFileAttributeViews()).contains("posix");
		Files.setPosixFilePermissions(this.root, PosixFilePermissions.fromString("---------"));
		Assumptions.assumeThat(Files.isReadable(this.root)).as("running as a user who can read anything").isFalse();
		FileSystemSourceReader reader = FileSystemSourceReader.builder(this.root).build();

		assertThatExceptionOfType(UncheckedIOException.class).isThrownBy(reader::read);
	}

	@Test
	void missingFolderFails() {
		FileSystemSourceReader reader = FileSystemSourceReader.builder(this.root.resolve("missing")).build();

		assertThatExceptionOfType(UncheckedIOException.class).isThrownBy(reader::read)
			.withMessageContaining("Not a readable folder");
	}

	private DocumentSource only(String sourceId) {
		try (SourceListing listing = FileSystemSourceReader.builder(this.root).include(sourceId).build().read()) {
			List<DocumentSource> sources = StreamSupport.stream(listing.spliterator(), false).toList();
			assertThat(sources).hasSize(1);
			return sources.get(0);
		}
	}

	private static List<String> sourceIds(SourceReader reader) {
		try (SourceListing listing = reader.read()) {
			return StreamSupport.stream(listing.spliterator(), false).map(DocumentSource::sourceId).toList();
		}
	}

	private void write(String relativePath, String content) throws IOException {
		Path file = this.root.resolve(relativePath);
		Files.createDirectories(file.getParent());
		Files.writeString(file, content);
	}

}
