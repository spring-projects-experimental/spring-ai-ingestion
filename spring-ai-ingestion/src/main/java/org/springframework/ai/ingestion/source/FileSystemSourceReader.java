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
import java.nio.file.FileSystem;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.PatternSyntaxException;

import org.springframework.core.io.FileSystemResource;
import org.springframework.util.Assert;

/**
 * Lists the files in a folder and its subfolders.
 * <p>
 * Each file becomes one {@link DocumentSource}:
 * <ul>
 * <li>its source id is the path relative to the folder, with {@code /} between names on
 * every operating system, such as {@code install/linux.md};</li>
 * <li>its version is the last-modified time and the size, so it changes when the file is
 * edited;</li>
 * <li>it declares no content type, so parsers go by the file extension.</li>
 * </ul>
 * <p>
 * Patterns choose which files are listed. They are globs matched against the relative
 * path, for example {@code **}{@code /*.md}. A pattern starting with {@code **}{@code /}
 * also matches files directly in the folder. With no include pattern every file is
 * listed; exclude patterns are applied after the include patterns.
 * <p>
 * An exclude pattern ending in {@code /**}, such as {@code drafts/**}, excludes a whole
 * folder: it isn't walked at all, so a folder there that can't be read doesn't matter.
 * <p>
 * If any other subfolder can't be read, or a file's attributes can't be, it is skipped
 * and the listing is marked incomplete, so one bad folder doesn't stop the run. A file
 * whose content can't be read is still listed, and fails when it is parsed. If the folder
 * itself can't be read, {@link #read()} fails.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public final class FileSystemSourceReader implements SourceReader {

	private final Path root;

	private final List<String> includes;

	private final List<String> excludes;

	private FileSystemSourceReader(Builder builder) {
		this.root = builder.root;
		this.includes = List.copyOf(builder.includes);
		this.excludes = List.copyOf(builder.excludes);
	}

	/**
	 * Start building a reader for the given folder.
	 * @param root the folder to list
	 * @return a builder
	 */
	public static Builder builder(Path root) {
		return new Builder(root);
	}

	@Override
	public SourceListing read() {
		// A missing folder is an error, not an empty listing
		if (!Files.isDirectory(this.root)) {
			throw new UncheckedIOException(new IOException("Not a readable folder: " + this.root));
		}
		Path realRoot = realRoot();
		FileSystem fileSystem = realRoot.getFileSystem();
		List<PathMatcher> includeMatchers = matchers(fileSystem, this.includes);
		List<PathMatcher> excludeMatchers = matchers(fileSystem, this.excludes);
		List<PathMatcher> excludedFolders = excludedFolders(fileSystem, this.excludes);
		List<DocumentSource> sources = new ArrayList<>();
		// Did we see everything? Set to false if anything can't be read, and it stays
		// false. (An array so the visitor below can change it.)
		boolean[] complete = { true };
		try {
			Files.walkFileTree(realRoot, new SimpleFileVisitor<>() {

				@Override
				public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
					return (!dir.equals(realRoot) && matchesAny(excludedFolders, realRoot.relativize(dir)))
							? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
					if (!attributes.isRegularFile()) {
						return FileVisitResult.CONTINUE;
					}
					// "install/linux.md", not "/data/docs/install/linux.md"
					Path relative = realRoot.relativize(file);
					if ((includeMatchers.isEmpty() || matchesAny(includeMatchers, relative))
							&& !matchesAny(excludeMatchers, relative)) {
						sources.add(toSource(file, relative, attributes));
					}
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFileFailed(Path file, IOException ex) throws IOException {
					if (file.equals(realRoot)) {
						throw ex;
					}
					// An unopenable folder lands here, not in preVisitDirectory.
					// Skip the bad spot, but note the list may have gaps,
					// unless the spot was excluded anyway.
					if (!excludedAsAFolder(file, realRoot.relativize(file))) {
						complete[0] = false;
					}
					return FileVisitResult.CONTINUE;
				}

				// Inside an excluded folder is always excluded. The path
				// itself only if it is confirmed to be a folder: a file
				// with that name is still listed, and one whose type
				// can't be read leaves the listing incomplete.
				private boolean excludedAsAFolder(Path file, Path relative) {
					for (Path parent = relative.getParent(); parent != null; parent = parent.getParent()) {
						if (matchesAny(excludedFolders, parent)) {
							return true;
						}
					}
					if (!matchesAny(excludedFolders, relative)) {
						return false;
					}
					try {
						return Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
							.isDirectory();
					}
					catch (IOException ex) {
						return false;
					}
				}

			});
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Failed to list " + this.root, ex);
		}
		// Same order on every run
		sources.sort(Comparator.comparing(DocumentSource::sourceId));
		return SourceListing.of(sources, complete[0]);
	}

	// A symbolic link as the root would otherwise be listed as a link, not walked
	private Path realRoot() {
		try {
			return this.root.toRealPath();
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Failed to resolve " + this.root, ex);
		}
	}

	private static DocumentSource toSource(Path file, Path relative, BasicFileAttributes attributes) {
		String sourceId = toSourceId(relative);
		// Cheap "did it change?" check: an edit changes the time or the size
		String version = attributes.lastModifiedTime().toInstant() + "-" + attributes.size();
		return new DocumentSource(new FileSystemResource(file), sourceId, version, null, Map.of());
	}

	private static String toSourceId(Path relative) {
		// Always "/", so Windows and Linux give the same id
		List<String> names = new ArrayList<>();
		relative.forEach(name -> names.add(name.toString()));
		return String.join("/", names);
	}

	private static List<PathMatcher> matchers(FileSystem fileSystem, List<String> globs) {
		List<PathMatcher> matchers = new ArrayList<>();
		for (String glob : globs) {
			matchers.add(fileSystem.getPathMatcher("glob:" + glob));
			// "**/" needs at least one folder in Java's glob syntax; also match the top
			// level
			if (glob.startsWith("**/")) {
				matchers.add(fileSystem.getPathMatcher("glob:" + glob.substring(3)));
			}
		}
		return matchers;
	}

	// "drafts/**" excludes everything under "drafts", so that folder needn't be walked.
	// A prefix that isn't a valid glob on its own, such as the "sub\" of "sub\/**",
	// gets no shortcut; the full pattern still excludes each file.
	private static List<PathMatcher> excludedFolders(FileSystem fileSystem, List<String> excludes) {
		List<PathMatcher> folders = new ArrayList<>();
		for (String glob : excludes) {
			if (glob.endsWith("/**")) {
				try {
					folders.addAll(matchers(fileSystem, List.of(glob.substring(0, glob.length() - 3))));
				}
				catch (PatternSyntaxException ex) {
					// leave this exclude to the per-file matcher
				}
			}
		}
		return folders;
	}

	private static boolean matchesAny(List<PathMatcher> matchers, Path relative) {
		for (PathMatcher matcher : matchers) {
			if (matcher.matches(relative)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Builds a {@link FileSystemSourceReader}.
	 *
	 * @since 0.1.0
	 */
	public static final class Builder {

		private final Path root;

		private final List<String> includes = new ArrayList<>();

		private final List<String> excludes = new ArrayList<>();

		private Builder(Path root) {
			Assert.notNull(root, "root must not be null");
			this.root = root;
		}

		/**
		 * List only files whose relative path matches one of these globs.
		 * @param globs patterns such as {@code **}{@code /*.md}
		 * @return this builder
		 */
		public Builder include(String... globs) {
			Assert.noNullElements(globs, "globs must not contain null elements");
			this.includes.addAll(List.of(globs));
			return this;
		}

		/**
		 * Leave out files whose relative path matches one of these globs.
		 * @param globs patterns such as {@code drafts/**}
		 * @return this builder
		 */
		public Builder exclude(String... globs) {
			Assert.noNullElements(globs, "globs must not contain null elements");
			this.excludes.addAll(List.of(globs));
			return this;
		}

		/**
		 * Build the reader.
		 * @return the reader
		 */
		public FileSystemSourceReader build() {
			return new FileSystemSourceReader(this);
		}

	}

}
