package io.repaint.rangeresolver.lang;

import dev.zazr.collection.List;

import io.repaint.rangeresolver.api.PropertyBased;
import io.repaint.rangeresolver.api.RangeResolver;
import io.repaint.rangeresolver.api.Resolve;
import io.repaint.rangeresolver.api.Resolved;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;

/// Writes the changes made to a deps file as a series of git patches, one for each artifact whose entries changed, so
/// they can be applied with `git am` as separate commits.
///
/// The patches apply in order to the deps file as it was before it was rewritten. Each carries the subject
/// `build(deps): Updated group:artifact from OLD to NEW`, or a similar one for an artifact that was added, removed,
/// locked or unlocked. A change that belongs to no single artifact, such as a reformatted comment, goes in a patch of
/// its own: before the others if the original file was not laid out as the writer lays it out, after them otherwise.
public final class DependencyPatchWriter {
    /// The author the patches are attributed to unless another is given.
    public static final String DEFAULT_AUTHOR = "Range Resolver <rangeresolver@repaint.io>";

    private static final String PREFIX = "build(deps): ";

    private static final int CONTEXT = 3;

    private static final String NO_NEWLINE = "\u0000";

    private static final Pattern PATCH_FILE = Pattern.compile("\\d{4}-.*\\.patch");

    /// A change to the deps file, as the commit subject and the unified diff that makes it.
    ///
    /// @param subject the commit subject.
    /// @param diff the unified diff, from its `diff --git` line on.
    public record Patch(String subject, String diff) {}

    /// Writes one patch file for each change from `original` to `updated`, replacing any patch files a previous run
    /// left in `patchDirectory`.
    ///
    /// @param depsFile the deps file the changes are written to. The patches name it relative to the root of the git
    /// work tree it is in.
    /// @param originalSource the deps file's contents before it was rewritten.
    /// @param original the model parsed from `originalSource`.
    /// @param updated the model the deps file is rewritten from.
    /// @param patchDirectory the directory to write the patch files to, created if it does not exist.
    /// @return the patch files written, in the order they apply.
    /// @throws IOException if the patch files cannot be written.
    public static java.util.List<Path> writePatches(
            Path depsFile, String originalSource, RangeResolver original, RangeResolver updated, Path patchDirectory)
            throws IOException {
        return writePatches(
                depsFile, originalSource, original, updated, patchDirectory, DEFAULT_AUTHOR, ZonedDateTime.now());
    }

    /// Writes one patch file for each change from `original` to `updated`, replacing any patch files a previous run
    /// left in `patchDirectory`.
    ///
    /// @param depsFile the deps file the changes are written to. The patches name it relative to the root of the git
    /// work tree it is in.
    /// @param originalSource the deps file's contents before it was rewritten.
    /// @param original the model parsed from `originalSource`.
    /// @param updated the model the deps file is rewritten from.
    /// @param patchDirectory the directory to write the patch files to, created if it does not exist.
    /// @param author the patches' author, as `Name <email>`.
    /// @param date the patches' author date.
    /// @return the patch files written, in the order they apply.
    /// @throws IOException if the patch files cannot be written.
    public static java.util.List<Path> writePatches(
            Path depsFile,
            String originalSource,
            RangeResolver original,
            RangeResolver updated,
            Path patchDirectory,
            String author,
            ZonedDateTime date)
            throws IOException {
        List<Patch> patches = patches(gitPath(depsFile), originalSource, original, updated);

        Files.createDirectories(patchDirectory);
        try (Stream<Path> existing = Files.list(patchDirectory)) {
            for (Path stale : existing.filter(
                            p -> PATCH_FILE.matcher(p.getFileName().toString()).matches())
                    .toList()) {
                Files.delete(stale);
            }
        }

        java.util.List<Path> written = new ArrayList<>();
        for (int i = 0; i < patches.size(); i++) {
            Patch patch = patches.get(i);
            Path file = patchDirectory.resolve(fileName(i + 1, patch.subject()));
            Files.writeString(file, format(patch, i + 1, patches.size(), author, date), UTF_8);
            written.add(file);
        }
        return written;
    }

    /// The changes from `original` to `updated`, in the order they apply to `originalSource`.
    ///
    /// @param path the deps file's path, as the patches name it.
    /// @param originalSource the deps file's contents before it was rewritten.
    /// @param original the model parsed from `originalSource`.
    /// @param updated the model the deps file is rewritten from.
    /// @return the patches, empty if the rewritten file is unchanged.
    public static List<Patch> patches(
            String path, String originalSource, RangeResolver original, RangeResolver updated) {
        List<Patch> patches = List.empty();
        String fileName = path.substring(path.lastIndexOf('/') + 1);

        String current = originalSource;
        String rendered = render(original);
        if (!rendered.equals(current)) {
            patches = patches.append(new Patch(PREFIX + "Reformatted " + fileName, diff(path, current, rendered)));
            current = rendered;
        }

        RangeResolver model = original;
        for (String key : changedKeys(original, updated)) {
            model = withEntriesFor(model, updated, key);
            String next = render(model);
            if (!next.equals(current)) {
                patches = patches.append(new Patch(describe(key, original, updated), diff(path, current, next)));
                current = next;
            }
        }

        String last = render(updated);
        if (!last.equals(current)) {
            patches = patches.append(new Patch(PREFIX + "Updated " + fileName, diff(path, current, last)));
        }
        return patches;
    }

    /// Formats a patch as `git format-patch` would, so `git am` can apply it.
    static String format(Patch patch, int number, int total, String author, ZonedDateTime date) {
        return "From 0000000000000000000000000000000000000000 Mon Sep 17 00:00:00 2001\n"
                + "From: " + author + "\n"
                + "Date: " + DateTimeFormatter.RFC_1123_DATE_TIME.format(date) + "\n"
                + "Subject: [PATCH " + number + "/" + total + "] " + patch.subject() + "\n"
                + "\n"
                + "---\n"
                + "\n"
                + patch.diff()
                + "-- \n"
                + "rangeresolver\n"
                + "\n";
    }

    /// A `git format-patch` style file name, such as
    /// `0001-build-deps-Updated-org-slf4j-slf4j-api-from-2-0-1-to-2-0-2.patch`.
    static String fileName(int number, String subject) {
        String slug = subject.replaceAll("[^A-Za-z0-9]+", "-").replaceAll("^-|-$", "");
        if (slug.length() > 64) {
            slug = slug.substring(0, 64).replaceAll("-$", "");
        }
        return "%04d-%s.patch".formatted(number, slug);
    }

    /// The deps file's path relative to the root of its git work tree, or just its name if it is not in one.
    static String gitPath(Path depsFile) {
        Path file = depsFile.toAbsolutePath().normalize();
        for (Path dir = file.getParent(); dir != null; dir = dir.getParent()) {
            if (Files.exists(dir.resolve(".git"))) {
                return dir.relativize(file).toString().replace('\\', '/');
            }
        }
        return file.getFileName().toString();
    }

    private static String render(RangeResolver rangeResolver) {
        StringWriter writer = new StringWriter();
        RepositoryWriter.writeRangeResolveSource(rangeResolver, writer);
        return writer.toString();
    }

    /// The keys whose entries differ between the models, in the order the updated model lists them, followed by those
    /// only the original has.
    static Set<String> changedKeys(RangeResolver original, RangeResolver updated) {
        Set<String> keys = new LinkedHashSet<>();
        keys.addAll(keysOf(updated));
        keys.addAll(keysOf(original));
        keys.removeIf(key -> render(entriesFor(original, key)).equals(render(entriesFor(updated, key))));
        return keys;
    }

    private static java.util.List<String> keysOf(RangeResolver model) {
        return Stream.of(
                        model.resolves().map(Resolve::key),
                        model.blacklisted().map(Resolved::key),
                        model.deprecated().map(Resolved::key),
                        model.resolved().map(Resolved::key),
                        model.locked().map(Resolved::key))
                .flatMap(List::stream)
                .toList();
    }

    /// The model reduced to the `resolve` statements and recorded versions of a single key.
    private static RangeResolver entriesFor(RangeResolver model, String key) {
        return RangeResolver.of(
                com.google.common.collect.ImmutableMultimap.of(),
                List.empty(),
                dev.zazr.collection.HashSet.empty(),
                dev.zazr.collection.HashSet.empty(),
                model.resolves().filter(r -> r.key().equals(key)),
                List.empty(),
                model.resolved().filter(r -> r.key().equals(key)),
                model.deprecated().filter(r -> r.key().equals(key)),
                model.blacklisted().filter(r -> r.key().equals(key)),
                model.locked().filter(r -> r.key().equals(key)));
    }

    /// The model with the entries for `key` replaced by those in `target`.
    private static RangeResolver withEntriesFor(RangeResolver model, RangeResolver target, String key) {
        return model.withResolves(merge(model.resolves(), target.resolves(), key))
                .withBlacklisted(merge(model.blacklisted(), target.blacklisted(), key))
                .withDeprecated(merge(model.deprecated(), target.deprecated(), key))
                .withResolved(merge(model.resolved(), target.resolved(), key))
                .withLocked(merge(model.locked(), target.locked(), key));
    }

    /// Replaces the entries for `key` in `current` with those in `target`. They go after the last entry `target`
    /// lists before them that `current` also has, so an unchanged order is kept.
    static <T> List<T> merge(List<T> current, List<T> target, String key) {
        List<T> others = current.filter(t -> !keyOf(t).equals(key));
        List<T> entries = target.filter(t -> keyOf(t).equals(key));
        if (entries.isEmpty()) {
            return others;
        }

        int first = target.indexWhere(t -> keyOf(t).equals(key));
        int at = 0;
        for (T before : target.take(first).reverse()) {
            String beforeKey = keyOf(before);
            int found = others.lastIndexWhere(t -> keyOf(t).equals(beforeKey));
            if (found >= 0) {
                at = found + 1;
                break;
            }
        }
        return others.insertAll(at, entries);
    }

    private static String keyOf(Object entry) {
        return switch (entry) {
            case PropertyBased propertyBased -> propertyBased.key();
            case Resolved resolved -> resolved.key();
            default -> throw new IllegalArgumentException("No key for " + entry);
        };
    }

    /// The commit subject for the changes to `key`.
    static String describe(String key, RangeResolver original, RangeResolver updated) {
        String before = versionsOf(original, key);
        String after = versionsOf(updated, key);

        if (before.isEmpty() && !after.isEmpty()) {
            return PREFIX + "Added %s at %s".formatted(key, after);
        }
        if (!before.isEmpty() && after.isEmpty()) {
            return PREFIX + "Removed %s at %s".formatted(key, before);
        }
        if (!before.equals(after)) {
            return PREFIX + "Updated %s from %s to %s".formatted(key, before, after);
        }

        boolean wasLocked = original.locked().exists(r -> r.key().equals(key));
        boolean isLocked = updated.locked().exists(r -> r.key().equals(key));
        if (!before.isEmpty() && !wasLocked && isLocked) {
            return PREFIX + "Locked %s at %s".formatted(key, after);
        }
        if (!before.isEmpty() && wasLocked && !isLocked) {
            return PREFIX + "Unlocked %s at %s".formatted(key, after);
        }

        String rangeBefore = rangesOf(original, key);
        String rangeAfter = rangesOf(updated, key);
        if (!rangeBefore.equals(rangeAfter)) {
            if (rangeBefore.isEmpty()) {
                return PREFIX + "Added %s %s".formatted(key, rangeAfter);
            }
            if (rangeAfter.isEmpty()) {
                return PREFIX + "Removed %s %s".formatted(key, rangeBefore);
            }
            return PREFIX + "Updated %s from %s to %s".formatted(key, rangeBefore, rangeAfter);
        }
        return PREFIX + "Updated " + key;
    }

    private static String versionsOf(RangeResolver model, String key) {
        return model.locked()
                .appendAll(model.resolved())
                .appendAll(model.deprecated())
                .appendAll(model.blacklisted())
                .filter(r -> r.key().equals(key))
                .map(Resolved::version)
                .distinct()
                .mkString(", ");
    }

    private static String rangesOf(RangeResolver model, String key) {
        return model.resolves()
                .filter(r -> r.key().equals(key))
                .map(r -> r.range().asVersionRange())
                .distinct()
                .mkString(", ");
    }

    /// A git unified diff of `path` from `before` to `after`, with three lines of context.
    static String diff(String path, String before, String after) {
        java.util.List<String> a = lines(before);
        java.util.List<String> b = lines(after);

        // Longest common subsequence, by suffix, so the edit script can be walked from the start.
        int[][] lcs = new int[a.size() + 1][b.size() + 1];
        for (int i = a.size() - 1; i >= 0; i--) {
            for (int j = b.size() - 1; j >= 0; j--) {
                lcs[i][j] = a.get(i).equals(b.get(j)) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }

        // The edit script: ' ' keeps a line, '-' removes a line of `a`, '+' adds a line of `b`.
        record Edit(char op, int aIndex, int bIndex) {}
        java.util.List<Edit> edits = new ArrayList<>();
        int i = 0;
        int j = 0;
        while (i < a.size() || j < b.size()) {
            if (i < a.size() && j < b.size() && a.get(i).equals(b.get(j)) && lcs[i][j] == lcs[i + 1][j + 1] + 1) {
                edits.add(new Edit(' ', i++, j++));
            } else if (i < a.size() && (j == b.size() || lcs[i + 1][j] >= lcs[i][j + 1])) {
                edits.add(new Edit('-', i++, j));
            } else {
                edits.add(new Edit('+', i, j++));
            }
        }

        StringBuilder out = new StringBuilder();
        out.append("diff --git a/%s b/%s\n--- a/%s\n+++ b/%s\n".formatted(path, path, path, path));

        int e = 0;
        while (e < edits.size()) {
            if (edits.get(e).op() == ' ') {
                e++;
                continue;
            }
            // A hunk runs from the first change to the last one with no more than twice the context between them.
            int start = Math.max(0, e - CONTEXT);
            int end = e;
            int lastChange = e;
            while (end < edits.size() && end - lastChange <= 2 * CONTEXT) {
                if (edits.get(end).op() != ' ') {
                    lastChange = end;
                }
                end++;
            }
            end = Math.min(edits.size(), lastChange + CONTEXT + 1);

            int aStart = edits.get(start).aIndex();
            int bStart = edits.get(start).bIndex();
            int aLength = 0;
            int bLength = 0;
            StringBuilder body = new StringBuilder();
            for (Edit edit : edits.subList(start, end)) {
                String line;
                if (edit.op() == '+') {
                    line = b.get(edit.bIndex());
                    bLength++;
                } else {
                    line = a.get(edit.aIndex());
                    aLength++;
                    if (edit.op() == ' ') {
                        bLength++;
                    }
                }
                if (line.endsWith(NO_NEWLINE)) {
                    body.append(edit.op())
                            .append(line, 0, line.length() - NO_NEWLINE.length())
                            .append("\n\\ No newline at end of file\n");
                } else {
                    body.append(edit.op()).append(line).append('\n');
                }
            }

            out.append("@@ -%s +%s @@\n".formatted(range(aStart, aLength), range(bStart, bLength)))
                    .append(body);
            e = end;
        }
        return out.toString();
    }

    private static String range(int start, int length) {
        return "%d,%d".formatted(length == 0 ? start : start + 1, length);
    }

    /// The lines of `text`, without their line feeds. A last line with no line feed is marked with [#NO_NEWLINE], so
    /// it differs from the same line with one.
    private static java.util.List<String> lines(String text) {
        if (text.isEmpty()) {
            return java.util.List.of();
        }
        if (text.endsWith("\n")) {
            return java.util.List.of(text.substring(0, text.length() - 1).split("\n", -1));
        }
        java.util.List<String> lines = new ArrayList<>(java.util.List.of(text.split("\n", -1)));
        lines.set(lines.size() - 1, lines.getLast() + NO_NEWLINE);
        return lines;
    }

    private DependencyPatchWriter() {}
}
