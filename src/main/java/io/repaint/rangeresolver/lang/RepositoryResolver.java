package io.repaint.rangeresolver.lang;

import dev.zazr.collection.HashSet;
import dev.zazr.collection.List;
import dev.zazr.collection.Set;
import dev.zazr.collection.TreeSet;
import dev.zazr.control.Option;

import io.repaint.rangeresolver.api.AbstractRepository;
import io.repaint.rangeresolver.api.AbstractResolve;
import io.repaint.rangeresolver.api.ArtifactType;
import io.repaint.rangeresolver.api.Bound;
import io.repaint.rangeresolver.api.Import;
import io.repaint.rangeresolver.api.Range;
import io.repaint.rangeresolver.api.RangeResolver;
import io.repaint.rangeresolver.api.Repository;
import io.repaint.rangeresolver.api.ResolutionResult;
import io.repaint.rangeresolver.api.Resolve;
import io.repaint.rangeresolver.api.ResolveType;
import io.repaint.rangeresolver.api.Resolved;
import io.repaint.rangeresolver.api.ResolvedType;

import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;
import org.apache.maven.repository.supplier.RepositorySystemSupplier;
import org.apache.maven.repository.supplier.SessionBuilderSupplier;
import org.eclipse.aether.RepositoryException;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.metadata.DefaultMetadata;
import org.eclipse.aether.metadata.Metadata;
import org.eclipse.aether.repository.LocalArtifactRequest;
import org.eclipse.aether.repository.LocalArtifactResult;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.repository.RepositoryPolicy;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.eclipse.aether.resolution.ArtifactResolutionException;
import org.eclipse.aether.resolution.MetadataRequest;
import org.eclipse.aether.resolution.VersionRangeRequest;
import org.eclipse.aether.resolution.VersionRangeResolutionException;
import org.eclipse.aether.resolution.VersionRangeResult;
import org.eclipse.aether.version.Version;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collector;
import java.util.stream.Collectors;

import static com.google.common.base.Strings.emptyToNull;

import static dev.zazr.control.Option.none;
import static dev.zazr.control.Option.some;

import static io.repaint.rangeresolver.api.ArtifactType.MAVEN;
import static io.repaint.rangeresolver.api.ResolvedType.BLACKLISTED;
import static io.repaint.rangeresolver.api.ResolvedType.DEPRECATED;
import static io.repaint.rangeresolver.api.ResolvedType.LOCKED;
import static io.repaint.rangeresolver.api.ResolvedType.RESOLVED;
import static io.repaint.rangeresolver.lang.Memoizer.memo;
import static io.repaint.rangeresolver.lang.RangeResolverProcessor.parseRangeResolver;
import static io.repaint.rangeresolver.lang.RangeResolverVisitor.ALLOW_SNAPSHOTS;
import static io.repaint.rangeresolver.lang.RangeResolverVisitor.DEFAULT_GROUP;
import static io.repaint.rangeresolver.lang.RangeResolverVisitor.FILTER_SNAPSHOTS;

import static org.codehaus.plexus.util.CollectionUtils.mergeMaps;
import static org.eclipse.aether.repository.RepositoryPolicy.CHECKSUM_POLICY_WARN;
import static org.eclipse.aether.repository.RepositoryPolicy.UPDATE_POLICY_ALWAYS;
import static org.eclipse.aether.repository.RepositoryPolicy.UPDATE_POLICY_DAILY;

import static java.util.stream.Collectors.toList;

/** Resolves the version ranges in a range resolver model against Maven repositories. */
public final class RepositoryResolver {
    /** The classifier of the artifact an {@code import} statement fetches. */
    public static final String BILL_OF_MATERIALS = "bill-of-materials";

    /** The extension of the artifact an {@code import} statement fetches. */
    public static final String DEPS = "deps";

    /** The repository used when a script declares none: Maven Central, in the {@code default} grouping. */
    public static final String MAVEN_CENTRAL = "https://repo1.maven.org/maven2";

    /** The id of the default {@link #MAVEN_CENTRAL} repository, matching Maven's own id for Central. */
    public static final String MAVEN_CENTRAL_ID = "central";

    private static final Pattern CENTRAL_SCHEME = Pattern.compile("^https?://");
    private static final Set<String> CENTRAL_LOCATIONS =
            HashSet.of("repo1.maven.org/maven2", "repo.maven.apache.org/maven2");
    private static final String CENTRAL_NAME_TAKEN = """
            Repository %s is declared as 'central', which is now the built-in Maven Central repository (%s). \
            Requests via central, and those without a via clause, search Maven Central rather than %s. Give it \
            another name, or mirror central to it in settings.xml.""";

    private final Consumer<String> infoLogger;
    private final Consumer<String> warningLogger;
    private final String allowUnlocked;
    private final String allowSnapshots;
    private final boolean updateSnapshots;
    private final RepositorySystem repositorySystem;
    private final RepositorySystemSession session;
    private final ReleaseCooldown releaseCooldown;
    private final Option<Duration> cooldownOverride;
    private final List<String> defaultRepositories;

    private RepositoryResolver(
            RepositorySystem repositorySystem,
            RepositorySystemSession session,
            Consumer<String> infoLogger,
            Consumer<String> warningLogger,
            String allowUnlocked,
            String allowSnapshots,
            boolean updateSnapshots,
            Option<Duration> cooldownOverride,
            List<String> defaultRepositories) {
        this.repositorySystem = repositorySystem;
        this.session = session;
        this.releaseCooldown = ReleaseCooldown.create(infoLogger, warningLogger);
        this.cooldownOverride = cooldownOverride;
        this.defaultRepositories = defaultRepositories;
        this.infoLogger = infoLogger;
        this.warningLogger = warningLogger;
        this.allowUnlocked = allowUnlocked;
        this.allowSnapshots = allowSnapshots;
        this.updateSnapshots = updateSnapshots;
    }

    /**
     * Creates a resolver with its own repository system, using the given local repository.
     *
     * @param infoLogger receives progress messages.
     * @param warningLogger receives warnings, such as duplicate resolutions.
     * @param localRepoDir the local repository directory.
     * @param allowUnlocked a pattern of artifact keys to unlock in imported scripts, or an empty string for none.
     * @param allowSnapshots a pattern of artifact keys in imported scripts allowed to resolve to SNAPSHOT versions, or
     *     an empty string for none.
     * @param updateSnapshots whether to check remote repositories for updates on every resolution rather than daily.
     * @return the resolver.
     */
    public static RepositoryResolver createRepositoryResolver(
            Consumer<String> infoLogger,
            Consumer<String> warningLogger,
            String localRepoDir,
            String allowUnlocked,
            String allowSnapshots,
            boolean updateSnapshots) {
        RepositorySystem system = newRepositorySystem();
        return new RepositoryResolver(
                system,
                newRepositorySystemSession(system, localRepoDir),
                infoLogger,
                warningLogger,
                allowUnlocked,
                allowSnapshots,
                updateSnapshots,
                none(),
                List.empty());
    }

    /**
     * Creates a resolver using an existing repository system and session, such as those of a running Maven build.
     *
     * @param repositorySystem the repository system to resolve with.
     * @param session the session, supplying the local repository and {@code settings.xml} mirrors, proxies and
     *     credentials.
     * @param infoLogger receives progress messages.
     * @param warningLogger receives warnings, such as duplicate resolutions.
     * @param allowUnlocked a pattern of artifact keys to unlock in imported scripts, or an empty string for none.
     * @param allowSnapshots a pattern of artifact keys in imported scripts allowed to resolve to SNAPSHOT versions, or
     *     an empty string for none.
     * @param updateSnapshots whether to check remote repositories for updates on every resolution rather than daily.
     * @return the resolver.
     */
    public static RepositoryResolver createRepositoryResolver(
            RepositorySystem repositorySystem,
            RepositorySystemSession session,
            Consumer<String> infoLogger,
            Consumer<String> warningLogger,
            String allowUnlocked,
            String allowSnapshots,
            boolean updateSnapshots) {
        return new RepositoryResolver(
                repositorySystem,
                session,
                infoLogger,
                warningLogger,
                allowUnlocked,
                allowSnapshots,
                updateSnapshots,
                none(),
                List.empty());
    }

    /**
     * Returns a resolver that uses the given cooldown for every repository, in place of the {@code cooldown} declared
     * on each one.
     *
     * <p>Without this, each repository uses its own {@code cooldown}, or none. Passing zero turns the cooldown off
     * everywhere, such as to pick up an urgent fix the day it is released.
     *
     * @param cooldownDays the number of days a version must have been published before it is resolved, or zero for no
     *     cooldown.
     * @return the resolver.
     * @throws IllegalArgumentException if {@code cooldownDays} is negative.
     */
    public RepositoryResolver withCooldownDays(int cooldownDays) {
        if (cooldownDays < 0) {
            throw new IllegalArgumentException("cooldownDays must not be negative: " + cooldownDays);
        }
        return new RepositoryResolver(
                repositorySystem,
                session,
                infoLogger,
                warningLogger,
                allowUnlocked,
                allowSnapshots,
                updateSnapshots,
                some(Duration.ofDays(cooldownDays)),
                defaultRepositories);
    }

    /**
     * Returns a resolver that also searches the given repositories, as though every script declared them in the
     * {@code default} grouping.
     *
     * <p>They are searched after the declared repositories and {@link #MAVEN_CENTRAL}, by requests without a
     * {@code via} clause and by imports. A URL the script already declares, in any grouping, is not added again, and
     * Maven Central is never added. Like Maven Central they are not added to the model, so they are never written back
     * out. Each replaces the default repositories of this resolver.
     *
     * <p>This lets a build tool supply the repositories its own artifacts are published to, such as bld's RIFE2
     * repository.
     *
     * @param urls the repository URLs.
     * @return the resolver.
     */
    public RepositoryResolver withDefaultRepositories(String... urls) {
        return new RepositoryResolver(
                repositorySystem,
                session,
                infoLogger,
                warningLogger,
                allowUnlocked,
                allowSnapshots,
                updateSnapshots,
                cooldownOverride,
                List.of(urls).filter(url -> !isMavenCentral(url)).distinctBy(RepositoryResolver::normalizeUrl));
    }

    private static RepositorySystem newRepositorySystem() {
        return new RepositorySystemSupplier().get();
    }

    private static RepositorySystemSession newRepositorySystemSession(
            RepositorySystem repositorySystem, String localRepoDir) {
        return new SessionBuilderSupplier(repositorySystem)
                .get()
                .withLocalRepositoryBaseDirectories(Path.of(localRepoDir))
                .build();
    }

    /**
     * Resolve artifact requests from the resolution model.
     *
     * @param rangeResolver The range resolution model.
     * @param resolverReference A reference to the resolver being processed, used in log and error messages.
     * @param sourceReference The location the resolver was loaded from, used to resolve relative imports.
     * @return A list of resolved artifacts
     */
    public ResolutionResult resolveRanges(
            RangeResolver rangeResolver, String resolverReference, String sourceReference) {
        checkForCentralRepositories(rangeResolver, resolverReference);

        List<RemoteRepository> repositories =
                buildRepositories(declaredRepositories(rangeResolver, none(), defaultRepositories, updateSnapshots));

        var cooldowns = cooldowns(rangeResolver, cooldownOverride);

        List<RangeResolver> importedResolvers =
                parseImports(rangeResolver, sourceReference, session, repositories, cooldowns);

        warnAboutImportConflicts(rangeResolver.imports(), importedResolvers);
        Map<String, Resolved> importedArtifacts =
                importedResolvers.flatMap(this::streamResolvedArtifacts).collect(newestByKey());

        List<Resolve> dockerResolves = ResolveType.DOCKER.from(rangeResolver);
        List<Resolve> resolvedResolves = ResolveType.RESOLVE.from(rangeResolver);
        List<Resolve> overriddenResolves = ResolveType.OVERRIDE.from(rangeResolver);
        List<Resolve> deprecatedResolves = ResolveType.DEPRECATE.from(rangeResolver);
        List<Resolve> blacklistedResolves = ResolveType.BLACKLIST.from(rangeResolver);
        List<String> deprecatedKeysFromLocal = deprecatedResolves.map(Resolve::key);
        Map<String, Resolve> dockerResolvesFromLocal = dockerResolves.collect(Resolve.collectByKey);
        Map<String, Resolve> resolvesFromLocal = resolvedResolves.collect(Resolve.collectByKey);
        Map<String, Resolve> overridesFromLocal = overriddenResolves.collect(Resolve.collectByKey);
        Map<String, Resolve> deprecatesFromLocal = deprecatedResolves.collect(Resolve.collectByKey);
        Map<String, Resolve> blacklistsFromLocal = blacklistedResolves.collect(Resolve.collectByKey);
        Map<String, Resolved> lockedFromLocal = collectAllLockedVersions(rangeResolver, overriddenResolves);
        Map<String, Resolved> resolvedFromLocalForVersionChecking = collectAllResolvedVersions(rangeResolver);

        List<Resolve> imported = importedResolvers.flatMap(RangeResolver::resolves);

        checkForDuplicateResolutions(imported, resolvesFromLocal, blacklistsFromLocal, deprecatesFromLocal);

        Predicate<Resolve> isUpdatedAllowed = matchesAllow(rangeResolver);

        infoLogger.accept("Resolving metadata for " + resolverReference);
        // A local request replaces any imported ones for the same artifact.
        Set<String> localKeys = rangeResolver.resolves().map(Resolve::key).toSet();
        List<Resolve> importedToResolve =
                imported.filter(isUpdatedAllowed).filter(resolve -> !localKeys.contains(resolve.key()));
        List<Resolve> toResolve = importedToResolve.appendAll(rangeResolver.resolves());

        unknownGroupings(rangeResolver, toResolve).forEach(warningLogger);

        resolveArtifacts(session, toResolve);

        var buildRepositories = memo((Resolve resolve) -> buildRepositories(
                declaredRepositories(rangeResolver, some(resolve.grouping()), defaultRepositories, updateSnapshots)));

        var resolveArtifact = memo((Resolve resolve) -> {
            if (resolve.resolveType() == ResolveType.DOCKER) {
                return resolveDockerImage(resolve);
            } else {
                return keepingNewerRecord(
                        rangeResolver,
                        resolvedFromLocalForVersionChecking,
                        resolve,
                        resolveArtifact(
                                resolvedFromLocalForVersionChecking,
                                resolverReference,
                                session,
                                buildRepositories.apply(resolve),
                                cooldowns,
                                resolve));
            }
        });

        Predicate<Resolve> isLocallyDeclaredDocker = isLocallyDeclared(dockerResolvesFromLocal, overridesFromLocal);
        Predicate<Resolve> isLocallyDeclared = isLocallyDeclared(resolvesFromLocal, overridesFromLocal);
        Predicate<Resolve> isLocallyDeprecated = resolve -> deprecatesFromLocal.containsKey(resolve.key());
        Predicate<Resolve> isLocallyBlacklisted = resolve -> blacklistsFromLocal.containsKey(resolve.key());

        Predicate<Resolve> isUpdatedVersion = resolve -> resolveArtifact
                .apply(resolve)
                .map(resolved -> resolve.resolveType() == ResolveType.DOCKER
                        || (isNewerVersion(resolved, importedArtifacts.get(resolve.key()))
                                && isNewerVersion(resolved, resolvedFromLocalForVersionChecking.get(resolve.key()))))
                .getOrElse(false);

        Predicate<Resolve> isResolvable =
                isUpdatedAllowed.and(isUpdatedVersion).or(isLocallyDeclared).or(isLocallyDeclaredDocker);

        Predicate<Resolve> isToBeResolved = isResolvable.and(r -> !deprecatedKeysFromLocal.contains(r.key()));
        Map<String, Resolved> resolvedThings = mergeMaps(
                importedToResolve
                        .filter(isToBeResolved)
                        .collect(resolveArtifact)
                        .collect(newestByKey()),
                rangeResolver
                        .resolves()
                        .filter(isToBeResolved)
                        .collect(resolveArtifact)
                        .collect(Resolved.collectByKey));

        Map<String, Resolved> importedBlacklists = filterImported(importedArtifacts, BLACKLISTED);

        Map<String, Resolved> importedDeprecations = filterImported(importedArtifacts, DEPRECATED);

        Map<String, Resolved> localDeprecations = toResolve
                .filter(isLocallyDeprecated)
                .collect(orPreviously(resolveArtifact, rangeResolver.deprecated()))
                .collect(Resolved.collectByKey);

        Map<String, Resolved> localBlacklists = toResolve
                .filter(isLocallyBlacklisted)
                .collect(orPreviously(resolveArtifact, rangeResolver.blacklisted()))
                .collect(Resolved.collectByKey);

        Map<String, Resolved> deprecatedThings = mergeMaps(importedDeprecations, localDeprecations);
        Map<String, Resolved> blacklistedThings = mergeMaps(importedBlacklists, localBlacklists);

        List<Resolved> sortedUniqueResolved = sortResolvedThings(resolvedThings.values());
        List<Resolved> sortedUniqueDeprecated = sortResolvedThings(deprecatedThings.values());
        List<Resolved> sortedUniqueBlacklisted = sortResolvedThings(blacklistedThings.values());
        List<Resolved> sortedUniqueLocked = resolveSortedUniqueLocked(
                importedArtifacts, lockedFromLocal, resolvedThings, blacklistedThings, deprecatedThings);

        return ResolutionResult.of(
                rangeResolver.aliases(),
                rangeResolver.resolves(),
                sortedUniqueBlacklisted,
                sortedUniqueDeprecated,
                sortedUniqueResolved,
                sortedUniqueLocked);
    }

    /// Keeps the version the script already records for a request when it is newer than the one resolved now, so a
    /// resolution never moves backwards. That happens when an earlier run resolved without the release cooldown, such
    /// as with `cooldownDays` set to zero, and a later run's cooldown still holds that version back.
    ///
    /// The recorded version is kept only while the request would still accept it: inside its range and not excluded
    /// by its filter. A `resolved` record is kept only if it is also newer than the artifact's `locked` record, which
    /// otherwise stays in place on its own. An override is never held to its previous version.
    ///
    /// @param rangeResolver the script, with the records from its previous resolution.
    /// @param lockedFromLocal the script's locked, deprecated and blacklisted records, keyed by artifact.
    /// @param resolve the request.
    /// @param resolved the request's resolution now, if it has one.
    /// @return the recorded resolution if it is to be kept, otherwise `resolved`.
    private Option<Resolved> keepingNewerRecord(
            RangeResolver rangeResolver,
            Map<String, Resolved> lockedFromLocal,
            Resolve resolve,
            Option<Resolved> resolved) {
        ResolvedType resolvedType = getResolvedType(resolve);
        // An unresolvable deprecation or blacklisting already keeps its previous version, see orPreviously.
        if (resolve.resolveType() == ResolveType.OVERRIDE || (resolvedType != RESOLVED && resolved.isEmpty())) {
            return resolved;
        }

        List<Resolved> recorded = switch (resolvedType) {
            case RESOLVED -> rangeResolver.resolved();
            case DEPRECATED -> rangeResolver.deprecated();
            case BLACKLISTED -> rangeResolver.blacklisted();
            default -> List.empty();
        };

        Option<Resolved> kept = recorded.find(previous -> previous.key().equals(resolve.key())
                && previous.resolutionType() == resolvedType
                && accepts(resolve, previous.version())
                && resolved.forAll(now -> isNewerVersion(previous.version(), now.version()))
                && (resolvedType != RESOLVED
                        || isNewerVersion(
                                previous.version(),
                                Option.ofNullable(lockedFromLocal.get(resolve.key()))
                                        .map(Resolved::version)
                                        .getOrNull())));

        kept.forEach(previous -> infoLogger.accept(resolved.map(now -> "Keeping %s:%s, it is newer than %s"
                        .formatted(previous.key(), previous.version(), now.version()))
                .getOrElse(() ->
                        "Keeping %s:%s, nothing newer resolves now".formatted(previous.key(), previous.version()))));
        return kept.orElse(resolved);
    }

    /// Whether the request would accept the version: inside its range, and not excluded by its filter.
    private static boolean accepts(Resolve resolve, String version) {
        if (resolve.filtering().matcher(version).matches()) {
            return false;
        }
        try {
            return VersionRange.createFromVersionSpec(resolve.range().asVersionRange())
                    .containsVersion(new DefaultArtifactVersion(version));
        } catch (InvalidVersionSpecificationException e) {
            return false;
        }
    }

    /// Falls back to a request's previous resolution when it cannot be resolved now, such as when its repository is
    /// unreachable, so that an unresolvable dependency is kept rather than dropped as though it were unused.
    ///
    /// @param resolveArtifact resolves a request.
    /// @param previously the resolutions already recorded in the script.
    /// @return the request's resolution, or its previous one if it cannot be resolved.
    private Function<Resolve, Option<Resolved>> orPreviously(
            Function<Resolve, Option<Resolved>> resolveArtifact, List<Resolved> previously) {
        Map<String, Resolved> previousByKey = previously.collect(Resolved.collectByKey);
        return resolve -> resolveArtifact.apply(resolve).orElse(() -> {
            Option<Resolved> previous = Option.ofNullable(previousByKey.get(resolve.key()));
            previous.forEach(resolved -> warningLogger.accept(
                    "Keeping %s:%s, it could not be resolved".formatted(resolved.key(), resolved.version())));
            return previous;
        });
    }

    private Option<Resolved> resolveDockerImage(Resolve resolve) {
        var imageName = resolve.artifact();

        try {
            var resolved = resolveNamedDockerImage(imageName);

            return resolved.flatMap(image -> {
                if (!image.contains("@")) {
                    warningLogger.accept("Unable to resolve image for %s".formatted(imageName));
                    return Option.none();
                } else {
                    var parts = image.split("@", 2);
                    var artifact = parts[0];
                    var version = parts[1];
                    var range = Range.of("", version, version, "");
                    return Option.some(Resolved.of(
                            "",
                            ArtifactType.DOCKER,
                            resolve.group(),
                            artifact,
                            version,
                            none(),
                            resolve.propertyName(),
                            range,
                            RESOLVED));
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void pullDockerImage(String image) throws IOException {
        var pullReader = new ProcessBuilder("docker", "pull", image)
                .redirectErrorStream(true)
                .start()
                .inputReader();

        pullReader.lines().forEach(infoLogger);
        pullReader.close();
    }

    private Option<String> resolveNamedDockerImage(String image) throws IOException {
        pullDockerImage(image);
        var reader = new ProcessBuilder("docker", "inspect", "--format={{index .RepoDigests 0}}", image)
                .redirectErrorStream(true)
                .start()
                .inputReader();

        var resolved = reader.lines().findFirst();

        reader.close();

        return Option.ofOptional(resolved);
    }

    private Map<String, Resolved> collectAllLockedVersions(
            RangeResolver rangeResolver, List<Resolve> overriddenResolves) {
        List<String> overriddenKeys = overriddenResolves.map(Resolve::key);
        return rangeResolver
                .locked()
                .filter(r -> !overriddenKeys.contains(r.key()))
                .collect(Resolved.collectByKey);
    }

    private Map<String, Resolved> collectAllResolvedVersions(RangeResolver rangeResolver) {
        return rangeResolver
                .blacklisted()
                .appendAll(rangeResolver.locked())
                .appendAll(rangeResolver.deprecated())
                .collect(Resolved.collectByKey);
    }

    private <K, V> Map<K, V> mergeMaps(Map<K, V> importedDeprecations, Map<K, V> localDeprecations) {
        Map<K, V> deprecatedThings = new HashMap<>();
        deprecatedThings.putAll(importedDeprecations);
        deprecatedThings.putAll(localDeprecations);
        return deprecatedThings;
    }

    private Map<String, Resolved> filterImported(Map<String, Resolved> importedArtifacts, ResolvedType blacklisted) {
        return dev.zazr.collection.HashMap.ofAll(importedArtifacts)
                .filterValues(res -> res.resolutionType() == blacklisted)
                .asJavaMap();
    }

    private List<Resolved> resolveSortedUniqueLocked(
            Map<String, Resolved> importedArtifacts,
            Map<String, Resolved> lockedFromLocal,
            Map<String, Resolved> resolvedThings,
            Map<String, Resolved> blacklistedThings,
            Map<String, Resolved> deprecatedThings) {
        Map<String, Resolved> localArtifacts = new HashMap<>(importedArtifacts);
        for (Resolved localResolved : lockedFromLocal.values()) {
            Resolved importedResolved = localArtifacts.get(localResolved.key());
            if (!isNewerVersion(importedResolved, localResolved)) {
                localArtifacts.put(localResolved.key(), localResolved);
            }
        }

        return sortResolvedThings(localArtifacts.values().stream()
                .filter(r -> !blacklistedThings.containsKey(r.key()))
                .filter(r -> !deprecatedThings.containsKey(r.key()))
                .filter(r -> !resolvedThings.containsKey(r.key()))
                .collect(toList()));
    }

    private Predicate<Resolve> isLocallyDeclared(
            Map<String, Resolve> resolvesFromLocal, Map<String, Resolve> overridesFromLocal) {
        return resolve -> resolvesFromLocal.containsKey(resolve.key()) || overridesFromLocal.containsKey(resolve.key());
    }

    private void resolveArtifacts(RepositorySystemSession session, List<Resolve> toResolve) {
        List<MetadataRequest> metadataRequests = toResolve.map(this::buildMetaDataRequest);

        repositorySystem.resolveMetadata(session, metadataRequests.asJava());
    }

    @SafeVarargs
    private void checkForDuplicateResolutions(
            List<Resolve> imported, Map<String, Resolve> resolvesFromLocal, Map<String, Resolve>... resolutions) {
        for (Map<String, Resolve> resolveMap : resolutions) {
            // Check for duplicate resolves
            List<Resolve> resolvedInBoth =
                    imported.filter(r -> resolvesFromLocal.keySet().contains(r.key()));

            List<String> duplicateResolutions = resolvedInBoth
                    .filter(r -> resolveMap.keySet().contains(r.key()))
                    .map(Resolve::key);

            if (!duplicateResolutions.isEmpty()) {
                throw new IllegalStateException("pom.deps contains duplicate resolution declarations for: %s"
                        .formatted(duplicateResolutions.mkString(", ")));
            }
        }
    }

    private Predicate<Resolve> matchesAllow(RangeResolver rangeResolver) {
        Predicate<String> predicate = matchesAny(allowPatterns(rangeResolver))
                .and(matchesAny(withheldPatterns(rangeResolver)).negate());

        return resolve -> predicate.test(resolve.key());
    }

    private List<RangeResolver> parseImports(
            RangeResolver rangeResolver,
            String sourceReference,
            RepositorySystemSession session,
            List<RemoteRepository> repositories,
            Function<RemoteRepository, Duration> cooldowns) {
        return rangeResolver.imports().map(i -> parseImport(sourceReference, session, repositories, cooldowns, i));
    }

    private List<Resolved> streamResolvedArtifacts(RangeResolver resolver) {
        return resolver.locked()
                .appendAll(resolver.resolved())
                .appendAll(resolver.deprecated())
                .appendAll(resolver.blacklisted());
    }

    /**
     * Sorts resolved artifacts by their key.
     *
     * @param values the artifacts to sort.
     * @return the artifacts ordered by key.
     */
    public static List<Resolved> sortResolvedThings(Iterable<Resolved> values) {
        return List.ofAll(values).sortBy(Resolved::key);
    }

    /**
     * Build remote repositories, applying the session's mirror, proxy and authentication selectors so that credentials
     * from {@code settings.xml} are attached.
     */
    private List<RemoteRepository> buildRepositories(List<RemoteRepository> declared) {
        return List.ofAll(repositorySystem.newResolutionRepositories(session, declared.asJava()));
    }

    /// Collects artifacts into a map keyed by artifact, keeping the newest version of each. Between records of the same
    /// version, a blacklisting is kept over a deprecation, and either over a plain record.
    private static Collector<Resolved, ?, Map<String, Resolved>> newestByKey() {
        return Collectors.toMap(Resolved::key, Function.identity(), (first, second) -> {
            if (isNewerVersion(first, second)) {
                return first;
            }
            return isNewerVersion(second, first) || severity(second) > severity(first) ? second : first;
        });
    }

    private static int severity(Resolved resolved) {
        return switch (resolved.resolutionType()) {
            case BLACKLISTED -> 2;
            case DEPRECATED -> 1;
            default -> 0;
        };
    }

    /// Warns of artifacts that imports record at different versions, naming the version each import has.
    ///
    /// @param imports the script's imports.
    /// @param importedResolvers the script of each import, in the same order.
    private void warnAboutImportConflicts(List<Import> imports, List<RangeResolver> importedResolvers) {
        var versions = new TreeMap<String, Map<String, String>>();
        imports.zip(importedResolvers)
                .forEach(imported -> streamResolvedArtifacts(imported._2())
                        .collect(newestByKey())
                        .forEach((key, resolved) -> versions.computeIfAbsent(key, _ -> new LinkedHashMap<>())
                                .put(imported._1().gav(), resolved.version())));

        versions.forEach((key, versionByImport) -> {
            if (versionByImport.values().stream().distinct().count() > 1) {
                var sources = versionByImport.entrySet().stream()
                        .map(entry -> "%s (%s)".formatted(entry.getKey(), entry.getValue()))
                        .collect(Collectors.joining(", "));
                warningLogger.accept("Duplicate resolution of %s found in: %s".formatted(key, sources));
            }
        });
    }

    /**
     * Collects the patterns of a model's {@code allow} rules.
     *
     * @param rangeResolver the model.
     * @return the allow patterns.
     */
    public static Set<Pattern> allowPatterns(RangeResolver rangeResolver) {
        TreeSet<Pattern> emptyPatterns = TreeSet.of(Comparator.comparing(Pattern::toString));
        return rangeResolver.allows().foldLeft(emptyPatterns, (patterns, allow) -> patterns.add(allow.pattern()));
    }

    /**
     * Collects the patterns of a model's {@code withhold} rules.
     *
     * @param rangeResolver the model.
     * @return the withhold patterns.
     */
    public static Set<Pattern> withheldPatterns(RangeResolver rangeResolver) {
        TreeSet<Pattern> emptyPatterns = TreeSet.of(Comparator.comparing(Pattern::toString));
        return rangeResolver
                .withheld()
                .foldLeft(emptyPatterns, (patterns, withheld) -> patterns.add(withheld.pattern()));
    }

    private RangeResolver parseImport(
            String sourceReference,
            RepositorySystemSession session,
            List<RemoteRepository> repositories,
            Function<RemoteRepository, Duration> cooldowns,
            Import i) {
        boolean requestSnapshots = i.version().endsWith("-SNAPSHOT");
        Bound importBound = requestSnapshots ? Bound.SNAPSHOT : Bound.HIGHEST;
        Pattern importFilter = requestSnapshots ? ALLOW_SNAPSHOTS : FILTER_SNAPSHOTS;
        Resolve imported = Resolve.of(
                "",
                i.group(),
                i.artifact(),
                BILL_OF_MATERIALS,
                DEPS,
                importBound,
                Range.fixed(i.version()),
                ResolveType.IMPORT,
                importFilter,
                sourceReference,
                "imported");

        // TODO Make resolveArtifact accept both Resolve and Imported
        try {
            resolveArtifact(new HashMap<>(), sourceReference, session, repositories, cooldowns, imported);
        } catch (IllegalStateException ignored) {
            // ignore
        }

        Artifact artifact = new DefaultArtifact(i.group(), i.artifact(), BILL_OF_MATERIALS, DEPS, i.version());
        Path artifactPath;

        LocalArtifactRequest lar = new LocalArtifactRequest(artifact, repositories.asJava(), "");
        LocalArtifactResult localArtifactResult =
                session.getLocalRepositoryManager().find(session, lar);

        artifactPath = localArtifactResult.getPath();
        if (artifactPath == null) {
            throw new IllegalArgumentException(
                    "Unable to resolve " + artifact + " in either local or remote repositories.");
        }

        try (Reader reader = Files.newBufferedReader(artifactPath)) {
            RangeResolver resolver = parseRangeResolver(i.gav(), reader, allowUnlocked, allowSnapshots);
            return snapshotDependencies(resolver, warningLogger, i.snapshots());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Moves locked artifacts whose keys match any of the patterns into the resolved list, so they are re-resolved.
     *
     * @param resolver the model to unlock.
     * @param unlocked patterns of artifact keys to unlock.
     * @return the model with matching artifacts unlocked.
     */
    public static RangeResolver unlockDependencies(RangeResolver resolver, Set<Pattern> unlocked) {
        Predicate<Resolved> isMatchingUnlocked =
                resolved -> matchesAny(unlocked).test(resolved.key());
        List<Resolved> allResolved =
                resolver.locked().filter(isMatchingUnlocked).appendAll(resolver.resolved());

        List<Resolved> locked = resolver.locked().filter(isMatchingUnlocked.negate());

        return resolver.withResolved(sortResolvedThings(allResolved)).withLocked(sortResolvedThings(locked));
    }

    /**
     * Lets resolution requests whose keys match any of the patterns resolve to SNAPSHOT versions.
     *
     * @param importedRangeResolver the model to adjust.
     * @param warningLogger receives a warning for each request allowed to resolve a SNAPSHOT.
     * @param snapshots patterns of artifact keys to allow SNAPSHOTs for.
     * @return the model with matching requests switched to {@link Bound#SNAPSHOT}.
     */
    public static RangeResolver snapshotDependencies(
            RangeResolver importedRangeResolver, Consumer<String> warningLogger, Set<Pattern> snapshots) {
        Predicate<Resolve> isMatchingSnapshot = resolve -> matchesAny(snapshots).test(resolve.key());

        List<Resolve> snapshotResolves = importedRangeResolver.resolves().map(r -> {
            if (isMatchingSnapshot.test(r)) {
                warningLogger.accept("Allowing SNAPSHOT resolution of " + r.key());
                return r.withBounds(Bound.SNAPSHOT).withFiltering(ALLOW_SNAPSHOTS);
            } else {
                return r;
            }
        });

        return importedRangeResolver.withResolves(snapshotResolves);
    }

    private static Predicate<String> matchesAny(Set<Pattern> patterns) {
        return value -> patterns.exists(pattern -> pattern.matcher(value).matches());
    }

    private Option<Resolved> resolveArtifact(
            Map<String, Resolved> lockedFromLocal,
            String sourceReference,
            RepositorySystemSession session,
            List<RemoteRepository> repositories,
            Function<RemoteRepository, Duration> cooldowns,
            Resolve resolve) {
        try {
            Option<Range> resolvedVersionRange = resolveVersionRange(session, repositories, cooldowns, resolve);

            if (!resolvedVersionRange.isDefined()) {
                String repositorySource =
                        repositories.map(RemoteRepository::toString).mkString("[", "|", "]");

                String baseError = "Unable to resolve %s releases in the range %s from %s, declared in %s"
                        .formatted(resolve.key(), resolve.range().asVersionRange(), repositorySource, sourceReference);

                warningLogger.accept(baseError);
                return none();

            } else {
                boolean deprecated = resolve.resolveType() == ResolveType.DEPRECATE;
                boolean blacklisted = resolve.resolveType() == ResolveType.BLACKLIST;
                // An override's local lock is discarded, so its resolution must always be returned, even when
                // unchanged, or an imported lock for the same artifact takes its place.
                boolean overridden = resolve.resolveType() == ResolveType.OVERRIDE;

                Range constrainedRange = resolvedVersionRange.get();
                String boundVersion =
                        resolve.bounds() == Bound.LOWEST ? constrainedRange.lower() : constrainedRange.upper();

                ResolvedType resolvedType = getResolvedType(resolve);

                // Has resolved version actually changed?
                Resolved previouslyLockedResolution = lockedFromLocal.get(resolve.key());

                if (previouslyLockedResolution == null
                        || deprecated
                        || blacklisted
                        || overridden
                        || isNewerVersion(boundVersion, previouslyLockedResolution.version())) {
                    String existingVersion =
                            previouslyLockedResolution == null ? "[undefined]" : previouslyLockedResolution.version();

                    if (previouslyLockedResolution != null
                            && isNewerVersion(boundVersion, previouslyLockedResolution.version())) {
                        infoLogger.accept("%s %s: %s is newer than %s"
                                .formatted(
                                        capitalize(resolvedType.name().toLowerCase(Locale.ROOT)),
                                        resolve.key(),
                                        boundVersion,
                                        existingVersion));
                    }

                    Resolved newlyResolved = Resolved.of(
                            "",
                            MAVEN,
                            resolve.group(),
                            resolve.artifact(),
                            boundVersion,
                            some(sourceReference),
                            resolve.propertyName(),
                            constrainedRange,
                            resolvedType);

                    return some(newlyResolved);
                } else {
                    return none();
                }
            }

        } catch (RepositoryException e) {
            warningLogger.accept(e.getMessage());
            return none();
        }
    }

    private ResolvedType getResolvedType(Resolve resolve) {
        return switch (resolve.resolveType()) {
            case DEPRECATE -> DEPRECATED;
            case BLACKLIST -> BLACKLISTED;
            case RESOLVE -> RESOLVED;
            default -> LOCKED;
        };
    }

    private Option<Range> resolveVersionRange(
            RepositorySystemSession session,
            List<RemoteRepository> repositories,
            Function<RemoteRepository, Duration> cooldowns,
            Resolve resolve)
            throws VersionRangeResolutionException, ArtifactResolutionException {
        Artifact artifact = resolveToArtifact(resolve);
        VersionRangeRequest rangeRequest = new VersionRangeRequest();
        rangeRequest.setArtifact(artifact);
        rangeRequest.setRepositories(repositories.asJava());

        VersionRangeResult rangeResult = repositorySystem.resolveVersionRange(session, rangeRequest);
        List<Version> resolvedVersions = releaseCooldown.apply(
                session,
                rangeResult,
                resolve,
                List.ofAll(rangeResult.getVersions()).filter(filterVersion(resolve)),
                cooldownsFor(resolve, cooldowns, cooldownOverride));

        if (resolvedVersions.isEmpty()) {
            return none();
        } else {
            Range resolvedRange = resolveBoundRange(resolvedVersions);
            Set<ArtifactRequest> resolvedArtifactRequests =
                    resolveArtifactRequests(repositories, resolve, resolvedRange);
            repositorySystem.resolveArtifacts(session, resolvedArtifactRequests.asJava());
            return some(resolvedRange);
        }
    }

    private Set<ArtifactRequest> resolveArtifactRequests(
            List<RemoteRepository> repositories, Resolve resolve, Range range) {
        Artifact lowerArtifact = new DefaultArtifact(
                resolve.group(), resolve.artifact(), resolve.classifier(), resolve.extension(), range.lower());
        Artifact upperArtifact = new DefaultArtifact(
                resolve.group(), resolve.artifact(), resolve.classifier(), resolve.extension(), range.upper());

        return HashSet.of(
                new ArtifactRequest(lowerArtifact, repositories.asJava(), ""),
                new ArtifactRequest(upperArtifact, repositories.asJava(), ""));
    }

    private Range resolveBoundRange(List<Version> versions) {
        String lower = versions.get(0).toString();
        if (versions.size() == 1) {
            return Range.fixed(lower);
        } else {
            return Range.excludingUpper(lower, versions.get(versions.size() - 1).toString());
        }
    }

    /**
     * Compares two version strings using Maven version ordering.
     *
     * @param first the version to test.
     * @param second the version to compare against.
     * @return {@code true} if {@code first} is newer than {@code second}, or if only {@code second} is {@code null}.
     */
    public static boolean isNewerVersion(@Nullable String first, @Nullable String second) {
        if (second == null && first != null) {
            return true;
        }
        if (first == null) {
            return false;
        }

        DefaultArtifactVersion vF = new DefaultArtifactVersion(first);
        DefaultArtifactVersion vS = new DefaultArtifactVersion(second);
        return vF.compareTo(vS) > 0;
    }

    /**
     * Compares the versions of two resolved artifacts using Maven version ordering.
     *
     * @param first the artifact to test.
     * @param second the artifact to compare against.
     * @return {@code true} if {@code first} is newer than {@code second}, or if only {@code second} is {@code null}.
     */
    public static boolean isNewerVersion(@Nullable Resolved first, @Nullable Resolved second) {
        if (second == null && first != null) {
            return true;
        }
        if (first == null) {
            return false;
        }

        return isNewerVersion(first.version(), second != null ? second.version() : null);
    }

    private Predicate<Version> filterVersion(Resolve resolve) {
        return v -> !resolve.filtering().matcher(v.toString()).matches();
    }

    private DefaultArtifact resolveToArtifact(Resolve resolve) {
        return new DefaultArtifact(
                resolve.group(),
                resolve.artifact(),
                emptyToNull(resolve.classifier()),
                resolve.extension(),
                resolve.range().asVersionRange());
    }

    private MetadataRequest buildMetaDataRequest(AbstractResolve rep) {
        return new MetadataRequest(new DefaultMetadata(rep.group(), rep.artifact(), Metadata.Nature.RELEASE));
    }

    /**
     * The repositories a script resolves against, before mirrors, proxies and credentials are applied.
     *
     * <p>{@link #MAVEN_CENTRAL}, with the id {@link #MAVEN_CENTRAL_ID}, is always searched after the declared
     * repositories of the {@code default} grouping, and is the only repository of the {@code central} grouping. It is
     * not added to the model, so it is never written back out. The resolver's default repositories follow it in the
     * {@code default} grouping, leaving out any the script declares.
     *
     * @param rangeResolver the script.
     * @param grouping the grouping to select, or none for every repository.
     * @param defaultRepositories the URLs of the repositories to search after Maven Central.
     * @param updateSnapshots whether to check the repositories for updates on every request.
     * @return the repositories.
     */
    static List<RemoteRepository> declaredRepositories(
            RangeResolver rangeResolver,
            Option<String> grouping,
            List<String> defaultRepositories,
            boolean updateSnapshots) {
        var repositories = grouping.isDefined()
                ? rangeResolver.repositories().get(grouping.get())
                : rangeResolver.repositories().values();

        var declared =
                List.ofAll(repositories).map(repo -> buildRepository(repositoryId(repo), repo.url(), updateSnapshots));

        var central = grouping.forAll(List.of(DEFAULT_GROUP, MAVEN_CENTRAL_ID)::contains)
                ? declared.append(buildRepository(MAVEN_CENTRAL_ID, MAVEN_CENTRAL, updateSnapshots))
                : declared;

        if (!grouping.forAll(DEFAULT_GROUP::equals)) {
            return central;
        }
        var declaredUrls = List.ofAll(rangeResolver.repositories().values())
                .map(repo -> normalizeUrl(repo.url()))
                .toSet();
        return central.appendAll(defaultRepositories
                .filter(url -> !declaredUrls.contains(normalizeUrl(url)))
                .map(url -> buildRepository(url, url, updateSnapshots)));
    }

    /** Normalizes a repository URL for comparison, ignoring case and any trailing slashes. */
    static String normalizeUrl(String url) {
        return url.replaceAll("/+$", "").toLowerCase(Locale.ROOT);
    }

    /**
     * Warns of requests {@code via} a grouping that names no declared repository, as they can only be resolved from the
     * local repository.
     *
     * @param rangeResolver the script being resolved.
     * @param resolves the requests to resolve, including those imported.
     * @return a warning for each unknown grouping, naming the requests that use it.
     */
    static List<String> unknownGroupings(RangeResolver rangeResolver, List<Resolve> resolves) {
        var unknown = new TreeMap<String, java.util.Set<String>>();
        for (var resolve : resolves) {
            var grouping = resolve.grouping();
            if (resolve.resolveType() != ResolveType.DOCKER
                    && !List.of(DEFAULT_GROUP, MAVEN_CENTRAL_ID).contains(grouping)
                    && !rangeResolver.repositories().containsKey(grouping)) {
                unknown.computeIfAbsent(grouping, g -> new java.util.LinkedHashSet<>())
                        .add(resolve.key());
            }
        }

        return List.ofAll(unknown.entrySet())
                .map(entry -> "No repository is declared as '%s', so %s can only be resolved from the local repository"
                        .formatted(entry.getKey(), String.join(", ", entry.getValue())));
    }

    /**
     * Rejects declarations of Maven Central, which is always available as {@link #MAVEN_CENTRAL_ID}.
     *
     * <p>Declaring the Central URL is redundant, whatever the declaration is named. Declaring another URL as
     * {@code central} would once have sent {@code via central} requests to it, but they now always go to Maven Central.
     * Only the script being resolved is checked, so published bills of materials that declare Central can still be
     * imported.
     *
     * @param rangeResolver the script being resolved.
     * @param resolverReference the script's name, for the error message.
     * @throws IllegalStateException listing every such declaration.
     */
    static void checkForCentralRepositories(RangeResolver rangeResolver, String resolverReference) {
        var problems = List.ofAll(rangeResolver.repositories().values()).flatMap(repo -> {
            var named = repo.grouping().equals(MAVEN_CENTRAL_ID);
            if (isMavenCentral(repo.url())) {
                var instead = named || repo.grouping().equals(DEFAULT_GROUP)
                        ? ""
                        : " Use 'via central' in place of 'via %s'.".formatted(repo.grouping());
                var cooldown = repo.cooldown() > 0
                        ? " Use 'repository central cooldown %d;' to keep its cooldown.".formatted(repo.cooldown())
                        : "";
                return List.of("Repository %s is redundant: Maven Central is always available as 'central'."
                                .formatted(repo.url())
                        + instead
                        + cooldown);
            }

            if (named) {
                return List.of(CENTRAL_NAME_TAKEN.formatted(repo.url(), MAVEN_CENTRAL, repo.url()));
            }

            return List.<String>empty();
        });

        if (!problems.isEmpty()) {
            throw new IllegalStateException(
                    "Maven Central declared in %s:\n  %s".formatted(resolverReference, problems.mkString("\n  ")));
        }
    }

    /** Whether a URL is Maven Central's, at either of its hosts, ignoring the scheme, case and a trailing slash. */
    static boolean isMavenCentral(String url) {
        var location = CENTRAL_SCHEME.matcher(url.toLowerCase(Locale.ROOT)).replaceFirst("");
        return CENTRAL_LOCATIONS.contains(location.replaceAll("/+$", ""));
    }

    /**
     * A named repository ({@code repository <url> as <name>}) uses its name as its id, so it matches the
     * {@code <server>} and {@code <mirror>} entries in {@code settings.xml}. Unnamed repositories use their URL.
     */
    static String repositoryId(AbstractRepository repo) {
        return repo.grouping().equals(DEFAULT_GROUP) ? repo.url() : repo.grouping();
    }

    /**
     * Maps each repository used for resolution to the cooldown declared on it with {@code cooldown <days>}.
     *
     * <p>Repositories are matched by id. A mirror takes the longest cooldown of the repositories it mirrors, and a
     * repository with no declared cooldown has none. An override, when given, applies to every repository instead.
     */
    static Function<RemoteRepository, Duration> cooldowns(
            RangeResolver rangeResolver, Option<Duration> cooldownOverride) {
        if (cooldownOverride.isDefined()) {
            Duration cooldown = cooldownOverride.get();
            return remote -> cooldown;
        }
        Map<String, Integer> cooldownDays = new HashMap<>();
        for (Repository repo : rangeResolver.repositories().values()) {
            cooldownDays.merge(repositoryId(repo), repo.cooldown(), Math::max);
        }

        for (var repositoryCooldown : rangeResolver.repositoryCooldowns()) {
            var ids = repositoryCooldown.name().equals(MAVEN_CENTRAL_ID)
                    ? List.of(MAVEN_CENTRAL_ID)
                    : List.ofAll(rangeResolver.repositories().get(repositoryCooldown.name()))
                            .map(RepositoryResolver::repositoryId);
            ids.forEach(id -> cooldownDays.merge(id, repositoryCooldown.cooldown(), Math::max));
        }

        return remote -> Duration.ofDays(List.of(remote)
                .appendAll(remote.getMirroredRepositories())
                .map(r -> cooldownDays.getOrDefault(r.getId(), 0))
                .max()
                .getOrElse(0));
    }

    /**
     * Narrows the repository cooldowns to a single request.
     *
     * <p>A {@code cooldown <days>} declared on the request replaces the cooldown of every repository, so
     * {@code cooldown 0} exempts it. An override, when given, still applies over the request's own cooldown.
     *
     * @param resolve the request being resolved.
     * @param repositoryCooldowns the cooldown of each repository, from {@link #cooldowns}.
     * @param cooldownOverride the cooldown that applies to everything, if any.
     * @return the cooldown to apply to versions of this request found in each repository.
     */
    static Function<RemoteRepository, Duration> cooldownsFor(
            Resolve resolve,
            Function<RemoteRepository, Duration> repositoryCooldowns,
            Option<Duration> cooldownOverride) {
        if (cooldownOverride.isDefined() || resolve.cooldown().isEmpty()) {
            return repositoryCooldowns;
        }
        Duration cooldown = Duration.ofDays(resolve.cooldown().orElseThrow());
        return remote -> cooldown;
    }

    private static RemoteRepository buildRepository(String id, String url, boolean updateSnapshots) {
        var updatePolicy = updateSnapshots ? UPDATE_POLICY_ALWAYS : UPDATE_POLICY_DAILY;

        var builder = new RemoteRepository.Builder(id, "default", url)
                .setPolicy(new RepositoryPolicy(true, updatePolicy, CHECKSUM_POLICY_WARN));

        return builder.build();
    }

    /**
     * Upper-cases the first character of a word.
     *
     * @param word the word, which may be {@code null}.
     * @return the capitalized word, or an empty string if the word is {@code null} or blank.
     */
    public static String capitalize(String word) {
        return word == null || word.trim().isEmpty()
                ? ""
                : word.substring(0, 1).toUpperCase(Locale.ROOT) + word.substring(1);
    }
}
