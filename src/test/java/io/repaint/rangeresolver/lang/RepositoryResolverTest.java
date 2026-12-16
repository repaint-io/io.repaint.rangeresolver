package io.repaint.rangeresolver.lang;

import dev.zazr.collection.List;
import dev.zazr.control.Option;

import io.repaint.rangeresolver.api.RangeResolver;
import io.repaint.rangeresolver.api.Repository;
import io.repaint.rangeresolver.api.Resolve;

import org.eclipse.aether.repository.RemoteRepository;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.time.Duration;
import java.util.regex.Pattern;

import static dev.zazr.control.Option.none;
import static dev.zazr.control.Option.some;

import static io.repaint.rangeresolver.lang.RangeResolverProcessor.parseRangeResolver;
import static io.repaint.rangeresolver.lang.RangeResolverVisitor.DEFAULT_GROUP;
import static io.repaint.rangeresolver.lang.RepositoryResolver.checkForCentralRepositories;
import static io.repaint.rangeresolver.lang.RepositoryResolver.cooldowns;
import static io.repaint.rangeresolver.lang.RepositoryResolver.cooldownsFor;
import static io.repaint.rangeresolver.lang.RepositoryResolver.declaredRepositories;
import static io.repaint.rangeresolver.lang.RepositoryResolver.isMavenCentral;
import static io.repaint.rangeresolver.lang.RepositoryResolver.isNewerVersion;
import static io.repaint.rangeresolver.lang.RepositoryResolver.repositoryId;
import static io.repaint.rangeresolver.lang.RepositoryResolver.unknownGroupings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

public class RepositoryResolverTest {
    @Test
    public void versionComparison() {
        assertThat(isNewerVersion("1.0.1", "1.0.2")).isFalse();
        assertThat(isNewerVersion("1.0.1", "1.0.1")).isFalse();
        assertThat(isNewerVersion("1.0.2", "1.0.1")).isTrue();
        assertThat(isNewerVersion("2.0.2", "1.0.1")).isTrue();
        assertThat(isNewerVersion("23.2-jre", "22.0")).isTrue();
    }

    @Test
    public void repositoryIdUsesNameWhenDeclared() {
        var unnamed = Repository.of("", "https://repo.example.com/public", "default", 0);
        var named = Repository.of("", "https://repo.example.com/releases", "internal", 0);

        assertThat(repositoryId(unnamed)).isEqualTo("https://repo.example.com/public");
        assertThat(repositoryId(named)).isEqualTo("internal");
    }

    @Test
    public void mavenCentralIsAvailableWhenNoRepositoriesAreDeclared() throws Exception {
        var rangeResolver =
                parseRangeResolver("test", Reader.of("resolve highest org.slf4j:slf4j-api:[2.0.0,3.0.0);"), "", "");

        assertThat(rangeResolver.repositories().isEmpty()).isTrue();

        for (var grouping : java.util.List.of(Option.<String>none(), some(DEFAULT_GROUP), some("central"))) {
            assertThat(declaredRepositories(rangeResolver, grouping, List.empty(), false))
                    .extracting(RemoteRepository::getId, RemoteRepository::getUrl)
                    .containsExactly(tuple("central", "https://repo1.maven.org/maven2"));
        }

        assertThat(declaredRepositories(rangeResolver, some("internal"), List.empty(), false))
                .isEmpty();
    }

    @Test
    public void mavenCentralIsSearchedAfterDeclaredRepositories() throws Exception {
        var rangeResolver = parseRangeResolver("test", Reader.of("""
                        repository https://repo.example.com/public;
                        repository https://repo.example.com/releases as internal;
                        """), "", "");

        var central = tuple("central", "https://repo1.maven.org/maven2");
        var publicRepository = tuple("https://repo.example.com/public", "https://repo.example.com/public");
        var internal = tuple("internal", "https://repo.example.com/releases");

        assertThat(declaredRepositories(rangeResolver, none(), List.empty(), false))
                .extracting(RemoteRepository::getId, RemoteRepository::getUrl)
                .containsExactly(publicRepository, internal, central);
        assertThat(declaredRepositories(rangeResolver, some(DEFAULT_GROUP), List.empty(), false))
                .extracting(RemoteRepository::getId, RemoteRepository::getUrl)
                .containsExactly(publicRepository, central);
        assertThat(declaredRepositories(rangeResolver, some("central"), List.empty(), false))
                .extracting(RemoteRepository::getId, RemoteRepository::getUrl)
                .containsExactly(central);
        assertThat(declaredRepositories(rangeResolver, some("internal"), List.empty(), false))
                .extracting(RemoteRepository::getId, RemoteRepository::getUrl)
                .containsExactly(internal);
    }

    @Test
    public void defaultRepositoriesAreSearchedAfterMavenCentral() throws Exception {
        var rangeResolver = parseRangeResolver("test", Reader.of("""
                        repository https://repo.example.com/public;
                        repository https://repo.example.com/releases as internal;
                        """), "", "");
        var defaults = List.of("https://repo.example.com/extra/");

        var central = tuple("central", "https://repo1.maven.org/maven2");
        var publicRepository = tuple("https://repo.example.com/public", "https://repo.example.com/public");
        var internal = tuple("internal", "https://repo.example.com/releases");
        var extra = tuple("https://repo.example.com/extra/", "https://repo.example.com/extra/");

        assertThat(declaredRepositories(rangeResolver, none(), defaults, false))
                .extracting(RemoteRepository::getId, RemoteRepository::getUrl)
                .containsExactly(publicRepository, internal, central, extra);
        assertThat(declaredRepositories(rangeResolver, some(DEFAULT_GROUP), defaults, false))
                .extracting(RemoteRepository::getId, RemoteRepository::getUrl)
                .containsExactly(publicRepository, central, extra);
        assertThat(declaredRepositories(rangeResolver, some("central"), defaults, false))
                .extracting(RemoteRepository::getId, RemoteRepository::getUrl)
                .containsExactly(central);
        assertThat(declaredRepositories(rangeResolver, some("internal"), defaults, false))
                .extracting(RemoteRepository::getId, RemoteRepository::getUrl)
                .containsExactly(internal);
    }

    @Test
    public void declaredRepositoriesAreNotAddedAgainAsDefaults() throws Exception {
        var rangeResolver = parseRangeResolver(
                "test", Reader.of("repository https://repo.example.com/releases as internal;"), "", "");

        assertThat(declaredRepositories(rangeResolver, none(), List.of("https://repo.example.com/releases/"), false))
                .extracting(RemoteRepository::getId)
                .containsExactly("internal", "central");
    }

    @Test
    public void withDefaultRepositoriesLeavesOutMavenCentralAndDuplicates() {
        var resolver = RepositoryResolver.createRepositoryResolver(_ -> {}, _ -> {}, "target/unused", "", "", false)
                .withDefaultRepositories(
                        "https://repo.example.com/extra",
                        "https://repo.maven.apache.org/maven2/",
                        "https://repo.example.com/extra/");

        assertThat(resolver).extracting("defaultRepositories").isEqualTo(List.of("https://repo.example.com/extra"));
    }

    @Test
    public void cooldownOverrideKeepsDefaultRepositories() {
        var resolver = RepositoryResolver.createRepositoryResolver(_ -> {}, _ -> {}, "target/unused", "", "", false)
                .withDefaultRepositories("https://repo.example.com/extra")
                .withCooldownDays(3);

        assertThat(resolver).extracting("defaultRepositories").isEqualTo(List.of("https://repo.example.com/extra"));
    }

    @Test
    public void mavenCentralUrlsAreRecognised() {
        assertThat(isMavenCentral("https://repo1.maven.org/maven2")).isTrue();
        assertThat(isMavenCentral("https://repo1.maven.org/maven2/")).isTrue();
        assertThat(isMavenCentral("http://REPO1.maven.org/maven2")).isTrue();
        assertThat(isMavenCentral("https://repo.maven.apache.org/maven2/")).isTrue();
        assertThat(isMavenCentral("https://repo.example.com/maven2")).isFalse();
        assertThat(isMavenCentral("https://repo1.maven.org/maven2/sub")).isFalse();
    }

    @Test
    public void declaringMavenCentralIsRedundant() throws Exception {
        for (var declaration : java.util.List.of(
                "repository https://repo1.maven.org/maven2/ as central;",
                "repository https://repo1.maven.org/maven2;",
                "repository https://repo.maven.apache.org/maven2/;")) {
            var rangeResolver = parseRangeResolver("test", Reader.of(declaration), "", "");

            assertThatThrownBy(() -> checkForCentralRepositories(rangeResolver, "pom.deps"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageStartingWith("Maven Central declared in pom.deps:")
                    .hasMessageContaining("is redundant: Maven Central is always available as 'central'.")
                    .hasMessageNotContaining("via")
                    .hasMessageNotContaining("cooldown");
        }
    }

    @Test
    public void redundantMavenCentralSuggestsItsReplacements() throws Exception {
        var rangeResolver = parseRangeResolver(
                "test", Reader.of("repository https://repo1.maven.org/maven2 as maven cooldown 7;"), "", "");

        assertThatThrownBy(() -> checkForCentralRepositories(rangeResolver, "pom.deps"))
                .hasMessageContaining("Use 'via central' in place of 'via maven'.")
                .hasMessageContaining("Use 'repository central cooldown 7;' to keep its cooldown.");
    }

    @Test
    public void anotherRepositoryCannotBeNamedCentral() throws Exception {
        var rangeResolver = parseRangeResolver("test", Reader.of("""
                        repository https://nexus.example.com/public as central;
                        repository https://repo1.maven.org/maven2;
                        """), "", "");

        assertThatThrownBy(() -> checkForCentralRepositories(rangeResolver, "pom.deps"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("""
                        Maven Central declared in pom.deps:
                          Repository https://nexus.example.com/public is declared as 'central', which is now the \
                        built-in Maven Central repository (https://repo1.maven.org/maven2). Requests via central, and \
                        those without a via clause, search Maven Central rather than \
                        https://nexus.example.com/public. Give it another name, or mirror central to it in \
                        settings.xml.
                          Repository https://repo1.maven.org/maven2 is redundant: Maven Central is always \
                        available as 'central'.""");
    }

    @Test
    public void otherRepositoriesAreAccepted() throws Exception {
        var rangeResolver = parseRangeResolver("test", Reader.of("""
                        repository https://repo.example.com/public;
                        repository https://repo.example.com/releases as internal;
                        repository central cooldown 7;
                        """), "", "");

        checkForCentralRepositories(rangeResolver, "pom.deps");
    }

    @Test
    public void requestsViaUnknownGroupingsAreReported() throws Exception {
        var rangeResolver = parseRangeResolver("test", Reader.of("""
                        repository https://repo.example.com/releases as internal;
                        resolve highest com.example:widgets:[1.0.0,2.0.0) via internal;
                        resolve highest com.example:gadgets:[1.0.0,2.0.0) via staging;
                        resolve highest com.example:gizmos:[1.0.0,2.0.0) via staging;
                        resolve highest com.example:doohickeys:[1.0.0,2.0.0) via archive;
                        resolve highest org.slf4j:slf4j-api:[2.0.0,3.0.0) via central;
                        resolve highest org.slf4j:slf4j-simple:[2.0.0,3.0.0);
                        resolve docker almalinux:8-minimal;
                        """), "", "");

        assertThat(unknownGroupings(rangeResolver, rangeResolver.resolves()))
                .containsExactly(
                        "No repository is declared as 'archive', so com.example:doohickeys can only be resolved from"
                                + " the local repository",
                        "No repository is declared as 'staging', so com.example:gadgets, com.example:gizmos can only"
                                + " be resolved from the local repository");
    }

    @Test
    public void repositoryCooldownStatementsSetCooldowns() throws Exception {
        var rangeResolver = parseRangeResolver("test", Reader.of("""
                        repository https://repo.example.com/releases as internal;
                        repository https://repo.example.com/staging as internal;
                        repository central cooldown 7;
                        repository internal cooldown 3;
                        """), "", "");
        var cooldowns = cooldowns(rangeResolver, none());

        assertThat(cooldowns.apply(remote("central"))).isEqualTo(Duration.ofDays(7));
        assertThat(cooldowns.apply(remote("internal"))).isEqualTo(Duration.ofDays(3));
        assertThat(cooldowns.apply(remote("undeclared"))).isEqualTo(Duration.ZERO);
        assertThat(cooldowns(rangeResolver, some(Duration.ZERO)).apply(remote("central")))
                .isEqualTo(Duration.ZERO);
    }

    @Test
    public void repositoryCooldownStatementsAreChecked() {
        assertThatThrownBy(() -> parseRangeResolver("test", Reader.of("""
                        repository central cooldown 7;
                        repository central cooldown 3;
                        """), "", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Duplicate cooldown for repository 'central' at line 2 in test");
        assertThatThrownBy(() -> parseRangeResolver("test", Reader.of("""
                        repository https://repo.example.com/releases as internal;
                        repository releases cooldown 3;
                        """), "", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Cooldown for undeclared repository 'releases' at line 2 in test");
        assertThatThrownBy(() -> parseRangeResolver("test", Reader.of("""
                        repository https://repo.example.com/releases as internal cooldown 7;
                        // too many cooldowns
                        repository internal cooldown 3;
                        """), "", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Repository 'internal' already declares a cooldown, so it cannot be given another at line"
                        + " 3 in test");
        assertThatThrownBy(() -> parseRangeResolver("test", Reader.of("repository central cooldown week;"), "", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Invalid cooldown 'week' at line 1 in test, expected a whole number of days");
    }

    @Test
    public void repositoryCooldownStatementsAreWrittenBackOut() throws Exception {
        var script = """
                repository https://repo.example.com/releases as internal;
                // hold back public releases
                repository central cooldown 7;
                repository internal cooldown 3;
                """;
        var rangeResolver = parseRangeResolver("test", Reader.of(script), "", "");

        var written = new StringWriter();
        RepositoryWriter.writeRangeResolveSource(rangeResolver, written);

        assertThat(written.toString()).isEqualTo(script);
    }

    @Test
    public void rangesWithEqualOrNoBoundsKeepTheirBrackets() throws Exception {
        assertThat(rewrite("resolve highest com.example:widgets:(,);")).contains("widgets:(,);");
        assertThat(rewrite("resolve highest com.example:widgets:(1.0,1.0);")).contains("widgets:(1.0,1.0);");
        assertThat(rewrite("resolve highest com.example:widgets:[1.0,1.0];")).contains("widgets:[1.0];");
    }

    @Test
    public void dockerImagesMayComeFromARegistryWithAPort() throws Exception {
        var script = """

                resolve docker registry.example.com:5000/almalinux:8;

                resolved registry.example.com:5000/almalinux@sha256:abc123;
                """;
        var rangeResolver = parseRangeResolver("test", Reader.of(script), "", "");

        assertThat(rangeResolver.resolves().head().key()).isEqualTo("registry.example.com:5000/almalinux");
        assertThat(rangeResolver.resolved().head().key()).isEqualTo("registry.example.com:5000/almalinux");
        assertThat(rewrite(script)).isEqualTo(script);
    }

    @Test
    public void rulesFromTheCommandLineLeaveNoTrace() throws Exception {
        var script = """

                resolve highest com.example:widgets:[1.0,2.0);
                """;
        var written = new StringWriter();
        RepositoryWriter.writeRangeResolveSource(parseRangeResolver("test", Reader.of(script), ".*", ".*"), written);

        assertThat(written.toString()).isEqualTo(script);
    }

    @Test
    public void withheldPatternsReachTheImports() throws Exception {
        var rangeResolver = parseRangeResolver("test", Reader.of("""
                        import com.example:platform:1.0.0;
                        withhold /^com.example:widgets$/;
                        """), "", "");

        assertThat(rangeResolver.imports().head().withheld())
                .extracting(Pattern::pattern)
                .containsExactly("^com.example:widgets$");
    }

    @Test
    public void dockerRequestsRecordTheirScript() throws Exception {
        var rangeResolver = parseRangeResolver("test", Reader.of("resolve docker almalinux:8;"), "", "");

        assertThat(rangeResolver.resolves().head().sourceReference()).isEqualTo("test");
    }

    @Test
    public void duplicateDeclarationsAreRejected() {
        assertThatThrownBy(() -> rewrite("""
                        // once
                        import com.example:platform:1.0.0;
                        // twice
                        import com.example:platform:1.0.0;
                        """))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Duplicate import declaration found in test");
        assertThatThrownBy(() -> rewrite("""
                        alias com.example:widgets as one;
                        alias com.example:widgets as two;
                        """))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Duplicate alias declaration for com.example:widgets found in test");
        assertThatThrownBy(() -> rewrite("""
                        resolve highest com.example:widgets:[1.0,2.0);
                        resolve lowest com.example:widgets:[1.0,3.0);
                        """))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Duplicate resolve declaration for com.example:widgets found in test");
    }

    @Test
    public void invalidPatternsAreReportedWithTheirLocation() {
        assertThatThrownBy(() -> rewrite("""
                        // an unclosed group
                        allow unlocked /foo(bar/;
                        """))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Invalid pattern /foo(bar/ at line 2 in test: Unclosed group");
    }

    private static String rewrite(String script) throws IOException {
        var written = new StringWriter();
        RepositoryWriter.writeRangeResolveSource(parseRangeResolver("test", Reader.of(script), "", ""), written);
        return written.toString();
    }

    @Test
    public void defaultRepositoryIsNotWrittenBackOut() throws Exception {
        var script = "resolve highest org.slf4j:slf4j-api:[2.0.0,3.0.0);";
        var rangeResolver = parseRangeResolver("test", Reader.of(script), "", "");
        declaredRepositories(rangeResolver, none(), List.empty(), false);

        var written = new StringWriter();
        RepositoryWriter.writeRangeResolveSource(rangeResolver, written);

        assertThat(written.toString()).doesNotContain("repository");
    }

    @Test
    public void cooldownsComeFromEachRepository() throws Exception {
        var rangeResolver = parseRangeResolver("test", Reader.of("""
                        repository https://repo.example.com/public cooldown 7;
                        repository https://repo.example.com/releases as internal;
                        repository https://repo.example.com/staging as staging cooldown 3;
                        """), "", "");
        var cooldowns = cooldowns(rangeResolver, none());

        var publicRepository = remote("https://repo.example.com/public");
        var internal = remote("internal");
        var staging = remote("staging");
        var mirror = new RemoteRepository.Builder("mirror", "default", "https://mirror.example.com")
                .setMirroredRepositories(java.util.List.of(internal, staging))
                .build();

        assertThat(cooldowns.apply(publicRepository)).isEqualTo(Duration.ofDays(7));
        assertThat(cooldowns.apply(internal)).isEqualTo(Duration.ZERO);
        assertThat(cooldowns.apply(staging)).isEqualTo(Duration.ofDays(3));
        assertThat(cooldowns.apply(mirror)).isEqualTo(Duration.ofDays(3));
        assertThat(cooldowns.apply(remote("undeclared"))).isEqualTo(Duration.ZERO);
    }

    @Test
    public void cooldownOverrideAppliesToEveryRepository() throws Exception {
        var rangeResolver = parseRangeResolver("test", Reader.of("""
                        repository https://repo.example.com/public cooldown 7;
                        repository https://repo.example.com/releases as internal;
                        """), "", "");

        var disabled = cooldowns(rangeResolver, some(Duration.ZERO));
        assertThat(disabled.apply(remote("https://repo.example.com/public"))).isEqualTo(Duration.ZERO);

        var stricter = cooldowns(rangeResolver, some(Duration.ofDays(14)));
        assertThat(stricter.apply(remote("https://repo.example.com/public"))).isEqualTo(Duration.ofDays(14));
        assertThat(stricter.apply(remote("internal"))).isEqualTo(Duration.ofDays(14));
    }

    @Test
    public void statementCooldownsReplaceRepositoryCooldowns() throws Exception {
        var rangeResolver = parseRangeResolver("test", Reader.of("""
                        repository https://repo.example.com/public cooldown 7;
                        repository https://repo.example.com/releases as internal;
                        resolve highest com.example:longer:[1,2) cooldown 30;
                        resolve highest com.example:exempt:[1,2) cooldown 0;
                        deprecate highest com.example:inherits:[1,2);
                        """), "", "");
        var repositoryCooldowns = cooldowns(rangeResolver, none());
        var publicRepository = remote("https://repo.example.com/public");
        var internal = remote("internal");

        var longer = resolve(rangeResolver, "com.example:longer");
        var exempt = resolve(rangeResolver, "com.example:exempt");
        var inherits = resolve(rangeResolver, "com.example:inherits");

        assertThat(cooldownsFor(longer, repositoryCooldowns, none()).apply(publicRepository))
                .isEqualTo(Duration.ofDays(30));
        assertThat(cooldownsFor(longer, repositoryCooldowns, none()).apply(internal))
                .isEqualTo(Duration.ofDays(30));
        assertThat(cooldownsFor(exempt, repositoryCooldowns, none()).apply(publicRepository))
                .isEqualTo(Duration.ZERO);
        assertThat(cooldownsFor(inherits, repositoryCooldowns, none()).apply(publicRepository))
                .isEqualTo(Duration.ofDays(7));
        assertThat(cooldownsFor(inherits, repositoryCooldowns, none()).apply(internal))
                .isEqualTo(Duration.ZERO);
    }

    @Test
    public void cooldownOverrideAppliesOverStatementCooldowns() throws Exception {
        var rangeResolver = parseRangeResolver("test", Reader.of("""
                        repository https://repo.example.com/public cooldown 7;
                        resolve highest com.example:longer:[1,2) cooldown 30;
                        """), "", "");
        var override = some(Duration.ZERO);
        var repositoryCooldowns = cooldowns(rangeResolver, override);

        assertThat(cooldownsFor(resolve(rangeResolver, "com.example:longer"), repositoryCooldowns, override)
                        .apply(remote("https://repo.example.com/public")))
                .isEqualTo(Duration.ZERO);
    }

    @Test
    public void invalidCooldownsAreRejected() {
        assertThatThrownBy(() -> parseRangeResolver(
                        "test", Reader.of("resolve highest com.example:widget:[1,2) cooldown -3;"), "", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Invalid cooldown '-3' at line 1 in test, expected a whole number of days");
        assertThatThrownBy(() -> parseRangeResolver(
                        "test", Reader.of("repository https://repo.example.com/public cooldown week;"), "", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Invalid cooldown 'week' at line 1 in test, expected a whole number of days");
    }

    private static Resolve resolve(RangeResolver rangeResolver, String key) {
        return rangeResolver.resolves().find(r -> r.key().equals(key)).get();
    }

    private static RemoteRepository remote(String id) {
        return new RemoteRepository.Builder(id, "default", "https://example.com/" + id).build();
    }
}
