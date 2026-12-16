---
title: Using with bld
description: Declaring bld dependencies from bld.deps with the rangeresolver-bld extension.
---

[bld](https://rife2.com/bld) projects use Range Resolver through the **rangeresolver-bld** extension. It reads
`bld.deps`, supplies the resolved versions to your build file, writes new resolutions back to `bld.deps`, and keeps
the versions of your bld extensions up to date.

## Add the extension

Add the extension to `lib/bld/bld-wrapper.properties`, and make sure Maven Central is one of the repositories:

```properties title="lib/bld/bld-wrapper.properties"
bld.extensions.deps=io.repaint:rangeresolver-bld
bld.repositories=MAVEN_CENTRAL,RIFE2_RELEASES
```

Without a version, bld picks up the latest release of the extension. The extension prints a warning for any bld
extension declared this way. Add a version, such as `io.repaint:rangeresolver-bld:NNN`, for reproducible builds. The
extension can then keep that version up to date (see [Extension versions](#extension-versions)).

## Where `bld.deps` lives

The extension looks for `bld.deps` in the directory bld runs from, next to `lib/`. If there is no `bld.deps` but a
`pom.deps` exists, it uses that instead, so a project moving from Maven can keep its script.

## Declaring dependencies

Use `BldDeps.dep` in place of a version in the build file. It takes the version from the `resolved`, `locked` or
`deprecated` record for the artifact:

```java title="src/bld/java/com/example/ExampleBuild.java"
import io.repaint.rangeresolver.bld.DepsBasedProject;

import static io.repaint.rangeresolver.bld.BldDeps.dep;

public class ExampleBuild extends DepsBasedProject {
    public ExampleBuild() {
        // ...
        scope(compile)
                .include(dep("com.google.guava:guava"))
                .include(dep("org.slf4j", "slf4j-api"));
    }
}
```

`dep` fails if `bld.deps` has no usable record for the artifact. That includes `blacklisted` artifacts, so a build
can't depend on one.

`depOrElse` takes a fallback version as well. It uses the fallback only while `bld.deps` has no record for the
artifact, and prints a warning when it falls back:

```java
scope(compile).include(depOrElse("com.google.guava:guava", "33.4.0-jre"));
```

A `blacklisted` artifact still fails, fallback or not.

## Properties

When a build class registers the [build commands](#build-commands), a property is set for each `resolved`, `locked` and
`deprecated` record, named `<artifactId>.version` or by its [alias](../../language/aliases/). Read it with bld's
`property`, or as a system property:

```java
var guavaVersion = property("guava.version");
```

A property you set yourself, such as with `-D` or in `local.properties`, is kept. If two artifacts would set the same
property, the first by `group:artifact` is used, with a warning to add an alias. `resolve-deps` updates the properties
for the commands that run after it.

## Build commands

The extension provides its commands through base classes. Extend `DepsBasedProject` instead of `Project`, or
`DepsBasedWebProject` instead of `WebProject`:

```java title="src/bld/java/com/example/ExampleBuild.java"
import io.repaint.rangeresolver.bld.DepsBasedProject;

public class ExampleBuild extends DepsBasedProject {
    // ...
}
```

| Command | What it does |
| --- | --- |
| `resolve-deps` | Resolves `bld.deps`, locks the results, then downloads the new versions and purges the old ones. |
| `lock-deps` | Moves every `resolved` record to `locked`, without resolving anything. |
| `verify-deps` | Fails if the project has a dependency that `bld.deps` doesn't declare ([details](#verifying)). |
| `update-lower-bounds` | Raises the lower bound of each `resolve`, `override` or `deprecate` range to the version `bld.deps` records for it ([details](#updating-lower-bounds)). |

Override `configureResolveDeps` or `configureVerifyDeps` in your build class to change how they run, for example
to keep resolutions unlocked:

```java
@Override
public void configureResolveDeps(BldResolveDepsOperation operation) {
    operation.filterUsed(true).lockDeps(false);
}
```

With locking turned off, `resolve-deps` leaves its results as `resolved` records. Run `lock-deps` once you have
tested them. With the default configuration, `resolve-deps` has already locked everything, so `lock-deps` has
nothing to do.

### Other project classes

If your build extends some other project class, implement `DepsBuildCommands` and call `registerDepsCommands()`
from the constructor. It adds the commands to the build, and the `configure` methods work the same way:

```java title="src/bld/java/com/example/ExampleBuild.java"
import io.repaint.rangeresolver.bld.DepsBuildCommands;

public class ExampleBuild extends SomeProject implements DepsBuildCommands {
    public ExampleBuild() {
        registerDepsCommands();
        // ...
    }
}
```

`SomeProject` must extend bld's `BaseProject`, as `Project` and `WebProject` do. A command your build already
declares with `@BuildCommand`, such as its own `verify-deps`, takes precedence over the one the extension adds.

## The update cycle

```sh
./bld resolve-deps   # resolve and lock bld.deps, and download the new versions
git diff             # review what moved
./bld compile test   # build and test with the new versions
```

If a new version breaks the build, restore `bld.deps` from version control, or narrow the range in its `resolve`
statement, and run `resolve-deps` again.

If `resolve-deps` is configured not to lock, accept the results with `lock-deps` once they pass:

```sh
./bld resolve-deps   # resolve bld.deps, leaving the results unlocked
./bld compile test   # build and test with the new versions
./bld lock-deps      # accept them: resolved → locked
```

## Resolving

`BldResolveDepsOperation` resolves `bld.deps` against its [repositories](../../language/repositories/) and writes
the results back to the script. Besides Maven Central, it always searches bld's RIFE2 repository
(`https://repo.rife2.com/releases/`), so bld extensions published there resolve without being declared (see
[Default repositories](../../language/repositories/#default-repositories)). It then updates `lib/bld/bld-wrapper.properties` (see
[Extension versions](#extension-versions)), and moves the project's dependencies to their new versions, so commands
later in the same run, such as `download`, use them.

| Option | Default | What it does |
| --- | --- | --- |
| `filterUsed(boolean)` | `true` | Keeps only the records for artifacts the project depends on, in any scope. |
| `lockDeps(boolean)` | `false`, but the `resolve-deps` command sets it to `true` | Moves every `resolved` record to `locked` after resolving. |
| `cooldown(int)` | each repository's own `cooldown` | Overrides the [release cooldown](../../language/repositories/#release-cooldown) for every repository and request. `0` picks up a release the day it ships. |

### Adding a dependency

`dep` needs a record before the build file can load, so declare a new dependency with `depOrElse`:

1. Add a `resolve` statement to `bld.deps`, and declare the dependency with
   `depOrElse("com.google.guava:guava", "33.4.0-jre")`.
2. Run `./bld resolve-deps`. The build now uses the resolved version. You can switch the declaration to `dep`,
   or leave the fallback in place.

Until it is resolved, the dependency isn't declared in `bld.deps`, so [verifying](#verifying) reports it.

### Extension versions

Every `bld.extension*` entry in `lib/bld/bld-wrapper.properties` whose artifact has a record in `bld.deps` is
rewritten to the resolved version. Add a `resolve` statement for an extension, including rangeresolver-bld itself,
to keep it up to date along with your other dependencies. Entries without a version are left as they are, with a
warning suggesting the version to add.

Only those entries are changed, and the rest of the file is left as it is. When an entry changes, the file gets an
`Updated by` comment with the time of the update.

## Updating lower bounds

`BldUpdateLowerBoundsOperation` raises the lower bound of each `resolve`, `override` and `deprecate` range to the
version in its `resolved`, `locked` or `deprecated` record. A range of `[1.0.0,2.0.0)` locked at `1.4.2` becomes
`[1.4.2,2.0.0)`, so a later resolution can never pick an older version:

```diff lang="rangeresolver"
-resolve highest com.google.guava:guava:[33.0.0-jre,34.0.0);
+resolve highest com.google.guava:guava:[33.4.0-jre,34.0.0);
```

Nothing is resolved, so no repository is contacted, and ranges without a record are left as they are. Run
`resolve-deps` first so the records hold the latest versions. This matches the Maven plugin's
[`update-lower-bounds`](../maven/#goals) goal.

`blacklist` ranges are left alone, as raising them would stop older versions being blacklisted. Only the statements
change; the records and `lib/bld/bld-wrapper.properties` stay as they are.

## Patches

Run `resolve-deps`, `lock-deps` or `update-lower-bounds` with `-DwriteDepsPatches=true` to also write the changes
they make to `bld.deps` as git patches, one for each artifact, to `build/deps-patches`. Each has a subject such as
`build(deps): Updated org.slf4j:slf4j-api from 2.0.16 to 2.0.17`, and they apply in order to `bld.deps` as it was
before the command ran, so you can commit the changes separately:

```sh
./bld -DwriteDepsPatches=true resolve-deps
git checkout bld.deps
git am build/deps-patches/*.patch
```

The patches are authored by `Range Resolver <rangeresolver@repaint.io>` unless `-DdepsPatchAuthor='Jo Bloggs <jo@example.com>'`
names someone else, or the build class overrides `depsPatchAuthor()`. Patches from an earlier run are removed first. To always write them, or to write them elsewhere, override
`depsPatchDirectory()` in the build class; returning `null` writes none. The operations take the directory with
`patchDirectory(File)` and the author with `patchAuthor(String)`.

## Verifying

`BldVerifyDepsOperation` checks that every dependency of the project, in every scope, has a `resolved`, `locked` or
`deprecated` record. It passes exactly when `dep` would accept every dependency. This catches dependencies declared
with a plain version. For each undeclared dependency it prints a line you can add to `bld.deps`:

```text
Undeclared dependencies found in example
Undeclared dependency: org.slf4j:slf4j-api:2.0.17
Add the following script to the file /work/example/bld.deps:

resolve highest org.slf4j:slf4j-api:[2.0.17,3.0.0);
```

The suggested range runs from the declared version up to the next major version.

Unlike the Maven plugin's [`verify`](../maven/#verify) goal, `deprecated` records count as declared.

Verification fails the build by default. Use `strict(false)` to report undeclared dependencies without failing.
