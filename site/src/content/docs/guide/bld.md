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
bld.extensions.deps=io.repaint:rangeresolver-bld:<latest release>
bld.repositories=MAVEN_CENTRAL,RIFE2_RELEASES
```

## Where `bld.deps` lives

The extension looks for `bld.deps` in the directory bld runs from, next to `lib/`. If there is no `bld.deps` but a
`pom.deps` exists, it uses that instead, so a project moving from Maven can keep its script.

## Declaring dependencies

Use `BldDeps.dep` in place of a version in the build file. It takes the version from the `resolved`, `locked` or
`deprecated` record for the artifact:

```java title="src/bld/java/com/example/ExampleBuild.java"
import io.repaint.rangeresolver.bld.BldDepsProject;

import static io.repaint.rangeresolver.bld.BldDeps.dep;

public class ExampleBuild extends BldDepsProject {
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
artifact, and prints a warning when it does:

```java
scope(compile).include(depOrElse("com.google.guava:guava", "33.4.0-jre"));
```

A `blacklisted` artifact still fails, fallback or not.

## Build commands

bld only finds build commands on the build class and its superclasses, so the extension provides them through a
base class. Extend `BldDepsProject` instead of `Project`:

```java title="src/bld/java/com/example/ExampleBuild.java"
import io.repaint.rangeresolver.bld.BldDepsProject;

public class ExampleBuild extends BldDepsProject {
    // ...
}
```

| Command | What it does |
| --- | --- |
| `resolve-deps` | Resolves `bld.deps`, locks the results, then downloads the new versions and purges the old ones. |
| `lock-deps` | Moves every `resolved` record to `locked`, without resolving anything. |
| `verify-deps` | Fails if the project has a dependency that `bld.deps` doesn't declare ([details](#verifying)). |

Override `configureResolveDeps` or `configureVerifyDeps` in your build class to change how they run, for example
to keep resolutions unlocked:

```java
@Override
protected void configureResolveDeps(BldResolveDepsOperation operation) {
    operation.filterUsed(true).lockDeps(false);
}
```

With locking turned off, `resolve-deps` leaves its results as `resolved` records. Run `lock-deps` once you have
tested them. With the default configuration, `resolve-deps` has already locked everything, so `lock-deps` has
nothing to do.

If your build already extends another project class, such as `WebProject`, add the commands yourself with the
operations instead:

```java title="src/bld/java/com/example/ExampleBuild.java"
@BuildCommand(value = "resolve-deps", summary = "Resolves bld.deps")
public void resolveDeps() throws Exception {
    new BldResolveDepsOperation().fromProject(this).lockDeps(true).execute();
    download();
    purge();
}

@BuildCommand(value = "lock-deps", summary = "Locks the resolved versions in bld.deps")
public void lockDeps() throws Exception {
    new BldLockDepsOperation().execute();
}

@BuildCommand(value = "verify-deps", summary = "Verifies all dependencies are declared in bld.deps")
public void verifyDeps() throws Exception {
    new BldVerifyDepsOperation().fromProject(this).execute();
}
```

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
the results back to the script. It then updates `lib/bld/bld-wrapper.properties` (see
[Extension versions](#extension-versions)), and moves the project's dependencies to their new versions, so commands
later in the same run, such as `download`, use them.

| Option | Default | What it does |
| --- | --- | --- |
| `filterUsed(boolean)` | `true` | Keeps only the records for artifacts the project depends on, in any scope. |
| `lockDeps(boolean)` | `false` | Moves every `resolved` record to `locked` after resolving. |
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
to keep it up to date along with your other dependencies.

Only those entries are changed, and the rest of the file is left as it is. When an entry changes, the file gets an
`Updated by` comment with the time of the update.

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
