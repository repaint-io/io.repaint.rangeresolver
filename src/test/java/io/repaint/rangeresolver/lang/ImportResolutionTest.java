package io.repaint.rangeresolver.lang;

import io.repaint.rangeresolver.api.ResolutionResult;
import io.repaint.rangeresolver.api.Resolved;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static io.repaint.rangeresolver.lang.RangeResolverProcessor.parseRangeResolver;

import static org.assertj.core.api.Assertions.assertThat;

/// Resolves scripts with imports against a repository on disk.
public class ImportResolutionTest {
    @TempDir
    Path directory;

    private Path repository;
    private final List<String> warnings = new ArrayList<>();

    @BeforeEach
    public void publishWidgets() throws IOException {
        repository = directory.resolve("remote");
        for (var version : List.of("1.0.0", "1.1.0", "1.2.0")) {
            publish("widgets", version, "widgets-%s.pom".formatted(version), """
                    <project>
                      <modelVersion>4.0.0</modelVersion>
                      <groupId>com.example</groupId>
                      <artifactId>widgets</artifactId>
                      <version>%s</version>
                    </project>
                    """.formatted(version));
        }
        Files.writeString(repository.resolve("com/example/widgets/maven-metadata.xml"), """
                <metadata>
                  <groupId>com.example</groupId>
                  <artifactId>widgets</artifactId>
                  <versioning>
                    <versions>
                      <version>1.0.0</version>
                      <version>1.1.0</version>
                      <version>1.2.0</version>
                    </versions>
                  </versioning>
                </metadata>
                """);
    }

    @Test
    public void theNewestVersionWinsWhenTwoImportsLockTheSameArtifact() throws Exception {
        publishScript("first", "locked com.example:widgets:1.1.0;");
        publishScript("second", "locked com.example:widgets:1.0.0;");

        var result = resolve("""
                import com.example:first:1.0.0;
                import com.example:second:1.0.0;
                """);

        assertThat(result.locked()).extracting(Resolved::version).containsExactly("1.1.0");
        assertThat(warnings)
                .contains("Duplicate resolution of com.example:widgets found in: com.example:first:1.0.0 (1.1.0), "
                        + "com.example:second:1.0.0 (1.0.0)");
    }

    @Test
    public void aBlacklistingInOneImportIsKeptWhenAnotherLocksTheSameVersion() throws Exception {
        publishScript("first", "blacklisted com.example:widgets:1.1.0;");
        publishScript("second", "locked com.example:widgets:1.1.0;");

        var result = resolve("""
                import com.example:first:1.0.0;
                import com.example:second:1.0.0;
                """);

        assertThat(result.blacklisted()).extracting(Resolved::version).containsExactly("1.1.0");
        assertThat(result.locked()).isEmpty();
        assertThat(warnings).noneMatch(warning -> warning.startsWith("Duplicate resolution"));
    }

    @Test
    public void anImportMayHaveBothResolvedAndLockedRecordsForAnArtifact() throws Exception {
        publishScript("first", """
                resolved com.example:widgets:1.1.0;
                locked com.example:widgets:1.0.0;
                """);

        var result = resolve("import com.example:first:1.0.0;");

        assertThat(result.locked()).extracting(Resolved::version).containsExactly("1.1.0");
    }

    @Test
    public void aLocalRequestReplacesAnUnlockedImportedRequest() throws Exception {
        publishScript("first", """
                resolve highest com.example:widgets:[1.0.0,2.0.0);
                locked com.example:widgets:1.0.0;
                """);

        var result = resolve("""
                import com.example:first:1.0.0;
                allow unlocked /^com\\.example:.*$/;
                resolve highest com.example:widgets:[1.0.0,1.1.0];
                """);

        assertThat(result.resolved()).extracting(Resolved::version).containsExactly("1.1.0");
    }

    @Test
    public void aLocalOverrideReplacesAnImportedRequest() throws Exception {
        publishScript("first", """
                resolve highest com.example:widgets:[1.0.0,2.0.0);
                locked com.example:widgets:1.1.0;
                """);

        var result = resolve("""
                import com.example:first:1.0.0;
                override highest com.example:widgets:[1.0.0];
                """);

        assertThat(result.resolved()).extracting(Resolved::version).containsExactly("1.0.0");
    }

    @Test
    public void twoImportsMayRequestTheSameUnlockedArtifact() throws Exception {
        publishScript("first", """
                resolve highest com.example:widgets:[1.0.0,1.1.0];
                locked com.example:widgets:1.0.0;
                """);
        publishScript("second", "resolve highest com.example:widgets:[1.0.0,2.0.0);");

        var result = resolve("""
                import com.example:first:1.0.0;
                import com.example:second:1.0.0;
                allow unlocked /^com\\.example:.*$/;
                """);

        assertThat(result.resolved()).extracting(Resolved::version).containsExactly("1.2.0");
    }

    private ResolutionResult resolve(String script) throws IOException {
        var resolver = RepositoryResolver.createRepositoryResolver(
                _ -> {}, warnings::add, directory.resolve("local").toString(), "", "", false);
        var source = "repository %s;\n%s".formatted(repository.toUri(), script);
        return resolver.resolveRanges(parseRangeResolver("test", Reader.of(source), "", ""), "test", "test");
    }

    private void publishScript(String artifact, String script) throws IOException {
        publish(artifact, "1.0.0", "%s-1.0.0-bill-of-materials.deps".formatted(artifact), script);
    }

    private void publish(String artifact, String version, String file, String content) throws IOException {
        var versionDirectory =
                repository.resolve("com/example").resolve(artifact).resolve(version);
        Files.createDirectories(versionDirectory);
        Files.writeString(versionDirectory.resolve(file), content);
    }
}
