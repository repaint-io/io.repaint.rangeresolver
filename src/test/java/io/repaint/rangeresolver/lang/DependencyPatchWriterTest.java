package io.repaint.rangeresolver.lang;

import dev.zazr.collection.List;

import io.repaint.rangeresolver.api.RangeResolver;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import static io.repaint.rangeresolver.lang.DependencyPatchWriter.DEFAULT_AUTHOR;
import static io.repaint.rangeresolver.lang.DependencyPatchWriter.Patch;
import static io.repaint.rangeresolver.lang.DependencyPatchWriter.diff;
import static io.repaint.rangeresolver.lang.DependencyPatchWriter.patches;
import static io.repaint.rangeresolver.lang.DependencyPatchWriter.writePatches;
import static io.repaint.rangeresolver.lang.RangeResolverProcessor.parseRangeResolver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import static java.nio.charset.StandardCharsets.UTF_8;

public class DependencyPatchWriterTest {
    private static final String ORIGINAL = """

            resolve highest org.slf4j:slf4j-api:[2.0.0,3.0.0);
            resolve highest com.google.guava:guava:[33.0.0-jre,34.0.0);
            resolve highest org.assertj:assertj-core:[3.0.0,4.0.0);

            resolved com.google.guava:guava:33.0.0-jre;
            resolved org.assertj:assertj-core:3.26.0;
            resolved org.slf4j:slf4j-api:2.0.1;
            """;

    private static final String UPDATED = """

            resolve highest org.slf4j:slf4j-api:[2.0.0,3.0.0);
            resolve highest com.google.guava:guava:[33.0.0-jre,34.0.0);
            resolve highest org.assertj:assertj-core:[3.0.0,4.0.0);

            resolved com.google.guava:guava:33.5.0-jre;
            resolved org.assertj:assertj-core:3.26.0;
            resolved org.slf4j:slf4j-api:2.0.17;
            """;

    @Test
    public void eachUpdatedArtifactHasItsOwnPatch() throws Exception {
        List<Patch> patches = patches("pom.deps", ORIGINAL, parse(ORIGINAL), parse(UPDATED));

        assertThat(patches.map(Patch::subject))
                .containsExactly(
                        "build(deps): Updated org.slf4j:slf4j-api from 2.0.1 to 2.0.17",
                        "build(deps): Updated com.google.guava:guava from 33.0.0-jre to 33.5.0-jre");
        assertThat(patches.get(0).diff()).isEqualTo("""
                diff --git a/pom.deps b/pom.deps
                --- a/pom.deps
                +++ b/pom.deps
                @@ -5,4 +5,4 @@
                \s
                 resolved com.google.guava:guava:33.0.0-jre;
                 resolved org.assertj:assertj-core:3.26.0;
                -resolved org.slf4j:slf4j-api:2.0.1;
                +resolved org.slf4j:slf4j-api:2.0.17;
                """);
    }

    @Test
    public void addedRemovedAndLockedArtifactsAreDescribed() throws Exception {
        var original = """

                resolve highest org.slf4j:slf4j-api:[2.0.0,3.0.0);
                resolve highest junit:junit:[4.0,5.0);

                resolved junit:junit:4.13.2;
                resolved org.slf4j:slf4j-api:2.0.1;
                """;
        var updated = """

                resolve highest org.slf4j:slf4j-api:[2.0.0,3.0.0);
                resolve highest org.assertj:assertj-core:[3.0.0,4.0.0);

                resolved org.assertj:assertj-core:3.26.0;

                locked org.slf4j:slf4j-api:2.0.1;
                """;

        assertThat(patches("pom.deps", original, parse(original), parse(updated))
                        .map(Patch::subject))
                .containsExactly(
                        "build(deps): Locked org.slf4j:slf4j-api at 2.0.1",
                        "build(deps): Added org.assertj:assertj-core at 3.26.0",
                        "build(deps): Removed junit:junit at 4.13.2");
    }

    @Test
    public void raisedLowerBoundsAreDescribedByTheirRanges() throws Exception {
        var original = "\nresolve highest org.slf4j:slf4j-api:[2.0.0,3.0.0);\n";
        var updated = "\nresolve highest org.slf4j:slf4j-api:[2.0.17,3.0.0);\n";

        assertThat(patches("pom.deps", original, parse(original), parse(updated))
                        .map(Patch::subject))
                .containsExactly("build(deps): Updated org.slf4j:slf4j-api from [2.0.0,3.0.0) to [2.0.17,3.0.0)");
    }

    @Test
    public void unchangedFileHasNoPatches() throws Exception {
        assertThat(patches("pom.deps", ORIGINAL, parse(ORIGINAL), parse(ORIGINAL)))
                .isEmpty();
    }

    @Test
    public void layoutTheWriterChangesIsPatchedFirst() throws Exception {
        var original = ORIGINAL.replace("\n\n", "\n\n\n");

        assertThat(patches("pom.deps", original, parse(original), parse(UPDATED))
                        .map(Patch::subject))
                .startsWith("build(deps): Reformatted pom.deps")
                .hasSize(3);
    }

    @Test
    public void missingNewlineAtEndOfFileIsMarked() {
        assertThat(diff("pom.deps", "a\nb", "a\nb\n")).isEqualTo("""
                diff --git a/pom.deps b/pom.deps
                --- a/pom.deps
                +++ b/pom.deps
                @@ -1,2 +1,2 @@
                 a
                -b
                \\ No newline at end of file
                +b
                """);
    }

    @Test
    public void distantChangesAreSeparateHunks() {
        var before = "1\n2\n3\n4\n5\n6\n7\n8\n9\n10\n11\n12\n";
        var after = "one\n2\n3\n4\n5\n6\n7\n8\n9\n10\n11\ntwelve\n";

        assertThat(diff("pom.deps", before, after)).isEqualTo("""
                diff --git a/pom.deps b/pom.deps
                --- a/pom.deps
                +++ b/pom.deps
                @@ -1,4 +1,4 @@
                -1
                +one
                 2
                 3
                 4
                @@ -9,4 +9,4 @@
                 9
                 10
                 11
                -12
                +twelve
                """);
    }

    @Test
    public void patchesApplyInOrderWithGitAm(@TempDir Path repo) throws Exception {
        assumeTrue(git(repo, "init", "-q") == 0, "git is not available");
        assertThat(git(repo, "config", "user.email", "test@example.com")).isZero();
        assertThat(git(repo, "config", "user.name", "Test")).isZero();
        assertThat(git(repo, "config", "commit.gpgsign", "false")).isZero();

        Path depsFile = repo.resolve("module/pom.deps");
        Files.createDirectories(depsFile.getParent());
        var original = ORIGINAL.replace("\n\n", "\n\n\n");
        Files.writeString(depsFile, original, UTF_8);
        assertThat(git(repo, "add", ".")).isZero();
        assertThat(git(repo, "commit", "-q", "-m", "initial")).isZero();

        Path patchDirectory = repo.resolve("module/target/deps-patches");
        Files.createDirectories(patchDirectory);
        Files.writeString(patchDirectory.resolve("0009-stale.patch"), "stale", UTF_8);

        var written = writePatches(
                depsFile,
                original,
                parse(original),
                parse(UPDATED),
                patchDirectory,
                DEFAULT_AUTHOR,
                ZonedDateTime.of(2026, 12, 15, 10, 0, 0, 0, ZoneOffset.ofHours(13)));

        assertThat(written)
                .extracting(p -> p.getFileName().toString())
                .containsExactly(
                        "0001-build-deps-Reformatted-pom-deps.patch",
                        "0002-build-deps-Updated-org-slf4j-slf4j-api-from-2-0-1-to-2-0-17.patch",
                        "0003-build-deps-Updated-com-google-guava-guava-from-33-0-0-jre-to-33.patch");
        assertThat(patchDirectory.resolve("0009-stale.patch")).doesNotExist();

        var command = new java.util.ArrayList<>(java.util.List.of("am", "-q"));
        written.forEach(p -> command.add(p.toString()));
        assertThat(git(repo, command.toArray(String[]::new))).isZero();

        assertThat(Files.readString(depsFile, UTF_8)).isEqualTo(render(parse(UPDATED)));
        assertThat(output(repo, "log", "--format=%an|%s", "-3")).isEqualTo("""
                        Range Resolver|build(deps): Updated com.google.guava:guava from 33.0.0-jre to 33.5.0-jre
                        Range Resolver|build(deps): Updated org.slf4j:slf4j-api from 2.0.1 to 2.0.17
                        Range Resolver|build(deps): Reformatted pom.deps
                        """);
    }

    private static RangeResolver parse(String script) throws IOException {
        return parseRangeResolver("test", Reader.of(script), "", "");
    }

    private static String render(RangeResolver rangeResolver) {
        var writer = new StringWriter();
        RepositoryWriter.writeRangeResolveSource(rangeResolver, writer);
        return writer.toString();
    }

    private static int git(Path repo, String... args) throws IOException, InterruptedException {
        try {
            return start(repo, args).waitFor();
        } catch (IOException e) {
            return -1;
        }
    }

    private static String output(Path repo, String... args) throws IOException, InterruptedException {
        Process process = start(repo, args);
        String out = new String(process.getInputStream().readAllBytes(), UTF_8);
        assertThat(process.waitFor()).as(out).isZero();
        return out;
    }

    private static Process start(Path repo, String... args) throws IOException {
        var command = new java.util.ArrayList<String>();
        command.add("git");
        command.addAll(java.util.List.of(args));
        return new ProcessBuilder(command)
                .directory(repo.toFile())
                .redirectErrorStream(true)
                .start();
    }
}
