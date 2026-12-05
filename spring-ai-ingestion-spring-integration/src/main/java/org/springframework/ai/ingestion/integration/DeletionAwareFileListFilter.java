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
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import org.springframework.integration.file.filters.AbstractFileListFilter;
import org.springframework.integration.file.filters.ResettableFileListFilter;
import org.springframework.integration.file.inbound.FileReadingMessageSource;
import org.springframework.util.Assert;

/**
 * Accepts regular files on every watch event and reports deletion hints through a
 * callback. Directories and symbolic links are not accepted.
 * <p>
 * Install this filter directly on a {@link FileReadingMessageSource}, without a wrapper
 * that hides {@link ResettableFileListFilter}, using its watch service with CREATE,
 * MODIFY, and DELETE enabled. Set {@code scanEachPoll=true} so queued files do not delay
 * watch processing. The watch service calls {@link #remove(File)} for deletes while
 * polling, including polls that return no file message.
 * <p>
 * The callback should only enqueue the path, without doing ingestion or deletion. Process
 * hints and file messages through one serial consumer per ingestion scope, including
 * after an empty poll. Recheck a hinted path before deleting its source: if the file has
 * returned, ingest it instead. A directory hint reports its previously accepted
 * descendants; an unrecognized path is reported as given.
 * <p>
 * Observed paths are kept only in memory. This filter does not recover events missed
 * during downtime or watch overflow. Callbacks must arrange their own retry and must not
 * silently drop hints. Do not use {@code remove} merely to reset an accept-once filter:
 * every call here reports a deletion hint.
 *
 * @author Soby Chacko
 * @since 0.1.0
 */
public final class DeletionAwareFileListFilter extends AbstractFileListFilter<File>
		implements ResettableFileListFilter<File> {

	private final Consumer<File> onDelete;

	private final Set<Path> observed = new LinkedHashSet<>();

	/**
	 * Create a filter whose callback enqueues deletion hints.
	 * @param onDelete receives normalized absolute paths, without requiring existence
	 * @since 0.1.0
	 */
	public DeletionAwareFileListFilter(Consumer<File> onDelete) {
		Assert.notNull(onDelete, "onDelete must not be null");
		this.onDelete = onDelete;
	}

	/**
	 * Accept a regular file, remembering its path for directory deletion hints. Repeated
	 * acceptance is intentional, so edits are offered again.
	 * @param file the candidate file
	 * @return whether the candidate is a regular file rather than a symbolic link
	 * @since 0.1.0
	 */
	@Override
	public synchronized boolean accept(File file) {
		Assert.notNull(file, "file must not be null");
		Path path = file.toPath().toAbsolutePath().normalize();
		if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
			return false;
		}
		this.observed.add(path);
		return true;
	}

	/**
	 * Report a deletion hint for a path or its known descendants. The callback receives a
	 * hint even if this filter has not previously accepted the path.
	 * @param file the deleted file or directory
	 * @return whether any observed paths were removed from this filter
	 * @since 0.1.0
	 */
	@Override
	public synchronized boolean remove(File file) {
		Assert.notNull(file, "file must not be null");
		Path path = file.toPath().toAbsolutePath().normalize();
		List<Path> descendants = this.observed.stream().filter(candidate -> candidate.startsWith(path)).toList();
		if (descendants.isEmpty()) {
			this.onDelete.accept(path.toFile());
		}
		else {
			for (Path descendant : descendants) {
				this.onDelete.accept(descendant.toFile());
				this.observed.remove(descendant);
			}
		}
		return !descendants.isEmpty();
	}

}
