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

import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

import org.jspecify.annotations.Nullable;

import org.springframework.integration.file.remote.session.Session;

/**
 * Closes a payload before its session and releases each only once, even on failure.
 */
final class ManagedInputStream extends FilterInputStream {

	private final @Nullable Closeable owner;

	private boolean failed;

	private boolean closed;

	ManagedInputStream(InputStream stream, @Nullable Closeable owner) {
		super(stream);
		this.owner = owner;
	}

	@Override
	public int read() throws IOException {
		checkOpen();
		try {
			return this.in.read();
		}
		catch (IOException | RuntimeException | Error ex) {
			this.failed = true;
			throw ex;
		}
	}

	@Override
	public int read(byte[] bytes, int offset, int length) throws IOException {
		checkOpen();
		try {
			return this.in.read(bytes, offset, length);
		}
		catch (IOException | RuntimeException | Error ex) {
			this.failed = true;
			throw ex;
		}
	}

	@Override
	public long skip(long count) throws IOException {
		checkOpen();
		try {
			return this.in.skip(count);
		}
		catch (IOException | RuntimeException | Error ex) {
			this.failed = true;
			throw ex;
		}
	}

	private void checkOpen() throws IOException {
		if (this.closed) {
			throw new IOException("Stream is closed; consume each source before advancing the listing");
		}
	}

	@Override
	public void close() throws IOException {
		if (this.closed) {
			return;
		}
		this.closed = true;
		Throwable failure = null;
		try {
			this.in.close();
		}
		catch (IOException | RuntimeException | Error ex) {
			failure = ex;
		}
		try {
			if ((this.failed || failure != null) && this.owner instanceof Session<?> session) {
				session.dirty();
			}
		}
		catch (RuntimeException | Error ex) {
			failure = combine(failure, ex);
		}
		try {
			if (this.owner != null && this.owner != this.in) {
				this.owner.close();
			}
		}
		catch (IOException | RuntimeException | Error ex) {
			failure = combine(failure, ex);
		}
		if (failure instanceof IOException ex) {
			throw ex;
		}
		if (failure instanceof RuntimeException ex) {
			throw ex;
		}
		if (failure instanceof Error ex) {
			throw ex;
		}
	}

	private static Throwable combine(@Nullable Throwable first, Throwable next) {
		if (first == null) {
			return next;
		}
		if (first != next) {
			first.addSuppressed(next);
		}
		return first;
	}

}
