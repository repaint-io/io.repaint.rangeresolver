package io.repaint.rangeresolver.lang;

import dev.zazr.Tuple;
import dev.zazr.collection.List;
import dev.zazr.collection.Map;
import dev.zazr.collection.Set;
import dev.zazr.collection.TreeSet;
import dev.zazr.test.Assertion;
import dev.zazr.test.Check;
import dev.zazr.test.Gen;
import dev.zazr.test.TestResult;

import io.repaint.rangeresolver.api.ArtifactType;
import io.repaint.rangeresolver.api.Bound;
import io.repaint.rangeresolver.api.Range;
import io.repaint.rangeresolver.api.RangeResolver;
import io.repaint.rangeresolver.api.Resolve;
import io.repaint.rangeresolver.api.ResolveType;
import io.repaint.rangeresolver.api.Resolved;
import io.repaint.rangeresolver.api.ResolvedType;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.function.Function;
import java.util.regex.Pattern;

import static dev.zazr.control.Option.none;
import static dev.zazr.test.Assertion.assertThat;
import static dev.zazr.test.Assertion.equalTo;
import static dev.zazr.test.Assertion.forall;
import static dev.zazr.test.Assertion.isFalse;
import static dev.zazr.test.Assertion.isSorted;
import static dev.zazr.test.Assertion.isTrue;
import static dev.zazr.test.Assertion.not;

import static io.repaint.rangeresolver.lang.RangeResolverProcessor.parseRangeResolver;
import static io.repaint.rangeresolver.lang.RangeResolverVisitor.ALLOW_SNAPSHOTS;
import static io.repaint.rangeresolver.lang.RepositoryResolver.isNewerVersion;
import static io.repaint.rangeresolver.lang.RepositoryResolver.snapshotDependencies;
import static io.repaint.rangeresolver.lang.RepositoryResolver.unlockDependencies;

/// Property-based tests for the pure model operations of {@link RepositoryResolver}.
///
/// Groups and artifacts are drawn from small pools so that generated keys collide and generated patterns match often.
public class RepositoryResolverPropertiesTest {
    /// The group and artifact that identify a generated artifact.
    private record Key(String group, String artifact) {}

    /// A resolve before and after snapshotDependencies.
    private record Change(Resolve before, Resolve after) {}

    private static final Gen<String> GROUPS = Gen.elements("com.example", "org.acme", "io.repaint");
    private static final Gen<String> ARTIFACTS = Gen.elements("core", "api", "util", "plugin");
    private static final Gen<Key> KEYS = Gen.zipWith(GROUPS, ARTIFACTS, Key::new);

    /// Half the versions are plain releases with no qualifier; the other half take one of the qualifiers.
    private static final Gen<String> QUALIFIERS = Gen.weighted(
            Tuple.of(Gen.constant(""), 1.0), Tuple.of(Gen.elements("-SNAPSHOT", "-alpha-1", "-rc1", "-jre"), 1.0));
    private static final Gen<Integer> PARTS = Gen.integers(0, 3);

    /// Maven versions with one to three numeric parts and an optional qualifier, such as `1`, `2.0.3` or `1.2-rc1`.
    private static final Gen<String> VERSIONS = Gen.zipWith(
            Gen.oneOf(
                    PARTS.map(String::valueOf),
                    Gen.zipWith(PARTS, PARTS, "%d.%d"::formatted),
                    Gen.zipWith(PARTS, PARTS, PARTS, "%d.%d.%d"::formatted)),
            QUALIFIERS,
            String::concat);

    private static final Gen<Resolved> RESOLVEDS = Gen.zipWith(
            KEYS,
            VERSIONS,
            Gen.elements(ResolvedType.values()),
            (key, version, type) -> Resolved.of(
                    "",
                    ArtifactType.MAVEN,
                    key.group(),
                    key.artifact(),
                    version,
                    none(),
                    key.artifact() + ".version",
                    Range.fixed(version),
                    type));

    private static final Gen<Range> RANGES = Gen.zipWith(VERSIONS, VERSIONS, (a, b) -> {
        if (a.equals(b)) {
            return Range.fixed(a);
        }

        return isNewerVersion(a, b) ? Range.excludingUpper(b, a) : Range.excludingUpper(a, b);
    });

    private static final Gen<Resolve> RESOLVES = Gen.zipWith(
            KEYS,
            Gen.elements(Bound.values()),
            RANGES,
            Gen.elements(ResolveType.RESOLVE, ResolveType.OVERRIDE),
            (key, bound, range, type) -> Resolve.of(
                    "",
                    key.group(),
                    key.artifact(),
                    "",
                    "jar",
                    bound,
                    range,
                    type,
                    RangeResolverVisitor.FILTER_SNAPSHOTS,
                    "properties",
                    ""));

    /// Key patterns of the kinds a build passes to unlock or snapshot dependencies, including ones matching everything
    /// and nothing.
    private static final Gen<Pattern> PATTERNS = Gen.oneOf(
            GROUPS.map(group -> Pattern.compile(Pattern.quote(group) + ":.*")),
            Gen.zipWith(GROUPS, ARTIFACTS, (group, artifact) -> Pattern.compile(Pattern.quote(group + ":" + artifact))),
            ARTIFACTS.map(artifact -> Pattern.compile(".*:" + Pattern.quote(artifact))),
            Gen.constant(Pattern.compile(".*")),
            Gen.constant(Pattern.compile("com\\.nowhere:.*")));

    private static final Gen<Set<Pattern>> PATTERN_SETS = Gen.integers(0, 3)
            .flatMap(n -> Gen.vectorN(n, PATTERNS))
            .map(patterns -> TreeSet.ofAll(Comparator.comparing(Pattern::toString), patterns));

    private static final Gen<List<Resolved>> RESOLVED_LISTS =
            Gen.integers(0, 8).flatMap(n -> Gen.vectorN(n, RESOLVEDS)).map(List::ofAll);

    private static final Gen<List<Resolve>> RESOLVE_LISTS =
            Gen.integers(0, 8).flatMap(n -> Gen.vectorN(n, RESOLVES)).map(List::ofAll);

    private static final Gen<RangeResolver> MODELS = Gen.zipWith(
            RESOLVED_LISTS,
            RESOLVED_LISTS,
            RESOLVE_LISTS,
            (locked, resolved, resolves) ->
                    emptyModel().withLocked(locked).withResolved(resolved).withResolves(resolves));

    private static final Comparator<Resolved> BY_KEY = Comparator.comparing(Resolved::key);

    // unlockDependencies

    @Test
    public void unlockingKeepsEveryArtifact() {
        Check.check(MODELS, PATTERN_SETS, (model, patterns) -> {
            RangeResolver unlocked = unlockDependencies(model, patterns);

            return assertThat(
                    counts(unlocked.locked().appendAll(unlocked.resolved())),
                    equalTo(counts(model.locked().appendAll(model.resolved()))));
        });
    }

    @Test
    public void unlockingLeavesNoMatchingArtifactLocked() {
        Check.check(
                MODELS,
                PATTERN_SETS,
                (model, patterns) ->
                        assertThat(unlockDependencies(model, patterns).locked(), forall(not(matchingAny(patterns)))));
    }

    @Test
    public void unlockingMovesEveryMatchingArtifactToResolved() {
        Check.check(MODELS, PATTERN_SETS, (model, patterns) -> {
            List<Resolved> matching = model.locked().filter(r -> matches(patterns, r.key()));
            List<Resolved> resolved = unlockDependencies(model, patterns).resolved();

            return assertThat(
                    matching,
                    forall(Assertion.of(
                            "in resolved",
                            r -> resolved.contains(r)
                                    ? TestResult.succeed()
                                    : TestResult.fail("%s was not moved to resolved".formatted(r)))));
        });
    }

    @Test
    public void unlockingSortsBothListsByKey() {
        Check.check(MODELS, PATTERN_SETS, (model, patterns) -> {
            RangeResolver unlocked = unlockDependencies(model, patterns);

            return assertThat(unlocked.locked(), isSorted(BY_KEY).label("locked"))
                    .and(assertThat(unlocked.resolved(), isSorted(BY_KEY).label("resolved")));
        });
    }

    @Test
    public void unlockingTwiceIsUnlockingOnce() {
        Check.check(MODELS, PATTERN_SETS, (model, patterns) -> {
            RangeResolver once = unlockDependencies(model, patterns);

            return assertThat(unlockDependencies(once, patterns), equalTo(once));
        });
    }

    @Test
    public void unlockingNothingOnlySortsTheArtifacts() {
        Check.check(MODELS, model -> {
            RangeResolver unlocked = unlockDependencies(model, TreeSet.empty(Comparator.comparing(Pattern::toString)));

            return assertThat(unlocked.locked(), equalTo(RepositoryResolver.sortResolvedThings(model.locked())))
                    .and(assertThat(
                            unlocked.resolved(), equalTo(RepositoryResolver.sortResolvedThings(model.resolved()))));
        });
    }

    // snapshotDependencies

    @Test
    public void snapshottingChangesOnlyMatchingResolves() {
        Check.check(MODELS, PATTERN_SETS, (model, patterns) -> {
            List<Resolve> snapshotted =
                    snapshotDependencies(model, warning -> {}, patterns).resolves();

            return assertThat(snapshotted.size(), equalTo(model.resolves().size()))
                    .and(assertThat(
                            model.resolves().zipWith(snapshotted, Change::new),
                            forall(Assertion.of("snapshotted if matching", change -> {
                                Resolve before = change.before();
                                Resolve resolve = change.after();

                                if (!matches(patterns, before.key())) {
                                    return assertThat(resolve, equalTo(before));
                                }

                                return assertThat(resolve.bounds(), equalTo(Bound.SNAPSHOT))
                                        .and(assertThat(
                                                resolve.filtering().pattern(), equalTo(ALLOW_SNAPSHOTS.pattern())))
                                        .and(assertThat(
                                                resolve.withBounds(before.bounds())
                                                        .withFiltering(before.filtering()),
                                                equalTo(before)));
                            }))));
        });
    }

    @Test
    public void snapshottingKeepsTheLockedArtifacts() {
        Check.check(
                MODELS,
                PATTERN_SETS,
                (model, patterns) -> assertThat(
                        snapshotDependencies(model, warning -> {}, patterns).locked(), equalTo(model.locked())));
    }

    @Test
    public void snapshottingWarnsOncePerMatchingResolve() {
        Check.check(MODELS, PATTERN_SETS, (model, patterns) -> {
            var warnings = new ArrayList<String>();
            snapshotDependencies(model, warnings::add, patterns);

            return assertThat(warnings.size(), equalTo(model.resolves().count(r -> matches(patterns, r.key()))));
        });
    }

    @Test
    public void snapshottingTwiceIsSnapshottingOnce() {
        Check.check(MODELS, PATTERN_SETS, (model, patterns) -> {
            RangeResolver once = snapshotDependencies(model, warning -> {}, patterns);

            return assertThat(snapshotDependencies(once, warning -> {}, patterns), equalTo(once));
        });
    }

    // isNewerVersion

    @Test
    public void noVersionIsNewerThanItself() {
        Check.check(VERSIONS, version -> assertThat(isNewerVersion(version, new String(version)), isFalse()));
    }

    @Test
    public void twoVersionsAreNeverNewerThanEachOther() {
        Check.check(
                VERSIONS,
                VERSIONS,
                (a, b) -> isNewerVersion(a, b)
                        ? assertThat(isNewerVersion(b, a), isFalse().label("%s is newer than %s".formatted(b, a)))
                        : TestResult.succeed());
    }

    @Test
    public void newerIsTransitive() {
        Check.check(
                VERSIONS,
                VERSIONS,
                VERSIONS,
                (a, b, c) -> isNewerVersion(a, b) && isNewerVersion(b, c)
                        ? assertThat(isNewerVersion(a, c), isTrue().label("%s is newer than %s".formatted(a, c)))
                        : TestResult.succeed());
    }

    @Test
    public void anyVersionIsNewerThanNone() {
        Check.check(
                VERSIONS,
                version -> assertThat(isNewerVersion(version, (String) null), isTrue())
                        .and(assertThat(isNewerVersion((String) null, version), isFalse())));
    }

    @Test
    public void resolvedArtifactsCompareByTheirVersions() {
        Check.check(
                RESOLVEDS,
                RESOLVEDS,
                (a, b) -> assertThat(isNewerVersion(a, b), equalTo(isNewerVersion(a.version(), b.version()))));
    }

    @Test
    public void noVersionIsNewerThanNothing() {
        Check.checkAll(Gen.constant((String) null), version -> assertThat(isNewerVersion(version, version), isFalse()));
    }

    private static RangeResolver emptyModel() {
        try {
            return parseRangeResolver("properties", Reader.of(""), "", "");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static boolean matches(Set<Pattern> patterns, String key) {
        return patterns.exists(pattern -> pattern.matcher(key).matches());
    }

    private static Assertion<Resolved> matchingAny(Set<Pattern> patterns) {
        return Assertion.of(
                "matches " + patterns,
                r -> matches(patterns, r.key())
                        ? TestResult.succeed()
                        : TestResult.fail("%s matches none of %s".formatted(r.key(), patterns)));
    }

    /// How many times each element occurs, so lists can be compared regardless of order.
    private static Map<Resolved, Integer> counts(List<Resolved> resolveds) {
        return resolveds.groupBy(Function.identity()).mapValues(List::size);
    }
}
