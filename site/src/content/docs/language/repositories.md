---
title: Repositories
description: Declaring the Maven repositories a script resolves against.
---

```text
repository <url> [as <name>] [cooldown <days>];
repository <name> cooldown <days>;
```

A `repository` statement adds a Maven repository to search. [Maven Central](#maven-central) is built in, so you only
declare the others.

```rangeresolver
repository https://repo.example.com/public/;
repository https://repo.example.com/releases/ as internal;
repository https://repo.example.com/snapshots/ as snapshots;
```

## Maven Central

Maven Central (`https://repo1.maven.org/maven2`) is always available, without being declared, as the repository
`central`:

- Requests without a `via` clause search it after any repositories declared without a name.
- Requests `via central` search only it.
- Its repository id is `central`, so `settings.xml` entries with `<id>central</id>` or `<mirrorOf>central</mirrorOf>`
  apply to it.

It is never written into the script. Declaring it is an error that fails resolution, whether by its URL (at
`repo1.maven.org` or `repo.maven.apache.org`, with any name or none) or by naming another repository `central`. A
repository named `central` used to receive `via central` requests, which now go to Maven Central, so the error says
so. To send Central's traffic to a repository manager, mirror `central` in `settings.xml`.

## Default repositories

A tool running the resolver can add default repositories of its own, such as the
[bld extension](../../guide/bld/), which adds bld's RIFE2 repository (`https://repo.rife2.com/releases/`). They behave
like undeclared, unnamed repositories:

- Requests without a `via` clause search them after Maven Central.
- Their repository id is their URL.
- One the script already declares, by any name, is searched only as declared.

Like Maven Central, they are never written into the script.

A request `via` a name that no repository is declared as can only be resolved from the local repository, and a
warning says so.

## URLs

Any `scheme://` URL is accepted, including ports, embedded credentials, query strings and `file://` URLs:

```rangeresolver
repository https://user:secret@nexus.example.com:8081/repository/releases?foo=bar;
repository file:///var/tmp/local-repository;
```

Prefer `settings.xml` for credentials over embedding them in the URL. See [Named repositories](#named-repositories).

## Groupings

The optional `as <name>` clause puts the repository in a named **grouping**. A repository without one goes into the
`default` grouping.

A [resolution request](../resolution/) searches one grouping: the one named by its `via` clause, or `default` if it
has none. Several repositories can share a name, and a request `via` that name searches all of them.

```rangeresolver
repository https://repo.example.com/releases/ as internal;

resolve highest org.slf4j:slf4j-api:[2.0.0,3.0.0) via central;
resolve highest com.example:widgets:[1.0.0,2.0.0) via internal;
```

[Imports](../imports/) are fetched from all declared repositories, whatever their grouping, and from Maven Central.

## Named repositories

A named repository uses its name as its Maven repository **id**. An unnamed repository uses its URL as its id. When
resolution runs inside Maven, the mirrors, proxies and `<server>` credentials in `settings.xml` are matched against
that id:

```xml title="~/.m2/settings.xml"
<servers>
  <server>
    <id>internal</id>
    <username>deployer</username>
    <password>${env.REPO_TOKEN}</password>
  </server>
</servers>
```

## Release cooldown

To avoid picking up a release the day it ships, add `cooldown <days>` to a repository. Versions found in that
repository that were published within that many days are held back, and each range resolves to the newest version
that is old enough:

```rangeresolver
repository https://repo.example.com/public/ cooldown 7;
repository https://repo.example.com/releases/ as internal;
```

A `repository <name> cooldown <days>;` statement sets the cooldown of a named repository apart from its declaration,
and is the only way to give the built-in `central` one. It applies to every repository declared with that name:

```rangeresolver
repository https://repo.example.com/releases/ as internal;

repository central cooldown 7;
repository internal cooldown 1;
```

A name can be given a cooldown only once, either on its declaration or in its own statement, and must be `central`
or the name of a declared repository.

The cooldown belongs to the repository, so you can hold back releases from a public repository while picking up
your own internal releases straight away. A repository without a cooldown has none. Where a mirror in
`settings.xml` stands in for several repositories, it uses the longest of their cooldowns.

Maven metadata doesn't record when each version was published, so the resolver sends a `HEAD` request for each
candidate version's POM and reads its `Last-Modified` header. It starts at the newest version and works down until
one is old enough, so usually only a few requests are needed per artifact. The request goes to the repository the
version was found in, with the credentials from your `settings.xml`. Versions in a repository without a cooldown are
never checked.

A version that exists only in your local repository, such as one you installed yourself, is looked up in each of the
request's repositories in turn, and the cooldown of the first one that has it applies.

When a repository doesn't give a date, for example because it doesn't send `Last-Modified` or fails the request, the
time the version was downloaded from that repository is used instead. That's the modification time of its POM in your
local repository, if the POM was downloaded from that repository rather than installed locally. Failing that, it's the
`lastUpdated` time in that repository's metadata for the artifact, if the metadata lists the version. Neither is earlier
than the real publish date, so a version can be held back for longer than the cooldown, but never for less. Each date
found this way is logged.

A version is held back whenever no date can be found at all, such as a locally installed version that no repository
lists. Each held-back version is logged with the reason.

Some things to be aware of:

- A repository manager that proxies Maven Central may report when it cached a POM rather than when it was
  published, so versions can stay held back for longer than the cooldown.
- The cooldown checks only the newest versions. A lower version published more recently, such as a backport
  release, isn't held back once a newer version has passed the cooldown.
- The `settings.xml` proxy configuration isn't used for these requests yet.
- Versions you've already locked stay locked. The cooldown only affects which new version a range moves to.

### Overriding the cooldown

The Maven plugin's `cooldownDays` parameter, or `withCooldownDays` in the Java API, replaces the cooldown of every
repository for that run. Set it to `0` to pick up an urgent fix the day it is released without editing the script:

```sh
mvn rangeresolver:resolve-deps -DcooldownDays=0
```

A positive value applies to every repository too, including ones declared without a cooldown. The override also
replaces any [`cooldown` declared on a request](../resolution/#cooldown).

### Cooling down a single artifact

A request can declare its own `cooldown`, which replaces the repository cooldown for that artifact. See
[Resolution requests](../resolution/#cooldown).

## Snapshot updates

Repositories are checked for new metadata once a day, which is Maven's default policy. Pass
`updateSnapshots = true` to the resolver to check on every run.
