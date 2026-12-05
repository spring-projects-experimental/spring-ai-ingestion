# Contributing to Spring AI Ingestion

Spring AI Ingestion is an experimental Spring AI project, released under the Apache 2.0 license.

**We accept contributions created with the help of AI coding agents, but they must be carefully reviewed by a human who remains accountable for the quality of the contribution.**
Every line of code in this repository is reviewed by a maintainer before it is committed.

## How work is organized

Work is organized as MVPs, each answering one user ask.
An MVP is a milestone, not a release; the first release will come after several of them.
An MVP is done only when it has code, unit tests, contract tests for any new SPI, Testcontainers integration tests with no API keys, a runnable sample under `samples/`, and documentation under `docs/`.
Changes are made in small commits, one reviewable step at a time.

## Commit message

A commit message should include a short title (if possible less than 50 characters) starting with an uppercase verb.
The title should *not* include prefixes like `fix:`, `feat:` or `docs:` or the issue/PR number.

- ✅ Add Contribution Guidelines
- ❌ GH-123: Add Contribution Guidelines
- ❌ docs: Add Contribution Guidelines
- ❌ Add Contribution Guidelines (#123)

The commit description should be wrapped at approximately 72 characters.

Commit messages should allow discoverability of related issues and PRs [by linking them](https://docs.github.com/en/issues/tracking-your-work-with-issues/using-issues/linking-a-pull-request-to-an-issue#linking-a-pull-request-to-an-issue-using-a-keyword) after the description with for example `Closes #123` if the issue number is 123.
That allows bi-directional navigation from the commit to the issue/PR, but also in the other way around as related mentions are added by GitHub.

All commits must include a __Signed-off-by__ trailer at the end of each commit message to indicate that the contributor agrees to the Developer Certificate of Origin.
For additional details, please refer to the blog post [Hello DCO, Goodbye CLA: Simplifying Contributions to Spring](https://spring.io/blog/2025/01/06/hello-dco-goodbye-cla-simplifying-contributions-to-spring).

Please find below the example of a typical commit message:

```text
    Add Contribution Guidelines

    This commit adds CONTRIBUTING.md describing the Contribution
    procedure, mentions Contribution Guidelines in the README.md and
    mentions CODE_OF_CONDUCT in the README.md.

    Fixes #123

    Signed-off-by: Firstname Lastname <username@users.noreply.github.com>
```

If you want to only reference some issue or PR without closing it, you can use `See #123`.
Annotations should be enclosed in backticks to avoid mentioning potential related GitHub users.  

If the commit has both an issue and a PR associated, the Spring AI committer merging the PR should reference both the issue and the PR and ensure the title does not contain the number of the PR, for example with an issue #123 and a PR #456:
```text
    Add Contribution Guidelines

    ...

    Fixes #123
    Closes #456

    Signed-off-by: Firstname Lastname <username@users.noreply.github.com>
```

## Source code style

Source code style follows the checkstyle guidelines used by the [core Spring Framework project](https://github.com/spring-projects/spring-framework/wiki/Code-Style) with some exceptions.
See also related [IntelliJ IDEA Editor Settings](https://github.com/spring-projects/spring-framework/blob/main/src/idea/spring-framework.xml).

The code is formatted using the [java-format plugin](https://github.com/spring-io/spring-javaformat) as part of the build.
Correct formatting is checked by the build.

To format the code specifically:

```shell
./mvnw process-sources
```
Note that this will not format the import order which is documented below.

Code formatting is applied automatically by local builds.
To disable it, add `-Dspring-javaformat.skip=true` to the build command.
To check formatting without modifying files, add `-P'!format-apply,format-check'` instead.

### Formatting

Please carefully follow the whitespace and formatting conventions already present in the framework.

* UTF-8 encoding
* Tabs, not spaces
* Unix (LF), not DOS (CRLF) line endings
* Eliminate all trailing whitespace
* Wrap Javadoc at 90 characters
* Aim to wrap code at 120 characters, but favor readability over wrapping
* Preserve existing formatting; i.e. do not reformat code for its own sake
* For plain text documents like `.adoc` or `.md`, one sentence per line

The import statements are structured as follows:

* import `java.*`
* blank line
* import `javax.*`
* import `jakarta.*`
* blank line
* import all other imports
* blank line
* import `org.springframework.*`
* blank line
* import static all other imports

Static imports should not be used in production code, but they should be used in test code, especially for things like `import static org.assertj.core.api.Assertions.assertThat;`.

Although static imports are generally forbidden in production code, the following are use cases for which static imports are permissible.

* constants (including enum constants): such as those in `java.nio.charset.StandardCharsets` or `org.springframework.core.annotation.MergedAnnotations.SearchStrategy`
* static factory methods for third-party DSLs: such as the methods in `org.junit.platform.engine.discovery.DiscoverySelectors` when used with the JUnit Platform `Launcher` API

Wildcard imports such as `import java.util.*` or `import static org.assertj.core.api.Assertions.*` are forbidden, even in test code.

### Source file structure

A source file consists of the following, in this exact order:

* License
* Package statement
* Import statements
* Exactly one top-level class

Exactly one blank line separates each of the above sections.

#### License

```java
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
```

#### `@since` tags

Use `@since` tags for newly-added public API types and methods, with the project release that first ships them; everything added before the first release is `0.1.0`, e.g.

```java
/**
 * ...
 *
 * @since 0.1.0
 */
```

## Working with the code

### Building from source

The project targets Java 17 and builds against Spring AI `2.1.0`.
The build commands are in the README.
Integration tests use Testcontainers only and need no API keys.

### Documentation

User documentation lives in `docs/` and is built with mkdocs.
For plain text documents like `.md`, one sentence per line.
