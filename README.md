# Range Resolver

A small dependency resolution language for Maven repositories. You declare the version ranges you accept, resolve them
against your repositories, and lock the results, so builds use exact versions until you choose to update them.

```text
resolve highest com.google.guava:guava:[33.0.0-jre,34.0.0);

locked com.google.guava:guava:33.5.0-jre;
```

This repository holds the language itself: the ANTLR grammar, parser, model, resolver and writer, published as
`io.repaint:io.repaint.rangeresolver`. Most projects use it through one of:

- [rangeresolver-maven-plugin](https://github.com/repaint-io/rangeresolver-maven-plugin) for Apache Maven, with a
  `pom.deps` file.
- [rangeresolver-bld-extension](https://github.com/repaint-io/rangeresolver-bld-extension) for
  [bld](https://rife2.com/bld), with a `bld.deps` file.

See the [documentation](https://repaint-io.github.io/io.repaint.rangeresolver/) for the language reference and guides.
Its source is in [`site`](site).

## Building

Building needs JDK 26, which [mise](https://mise.jdx.dev) installs from `mise.toml`:

```sh
mvn clean install
```

Scenarios tagged `@online` need Maven Central or Docker Hub, and those tagged `@docker` cover Docker images. They run by
default. To skip those that need a connection:

```sh
mvn clean install -Dcucumber.filter.tags='not @online'
```

## License

[The Apache Software License, Version 2.0](https://www.apache.org/licenses/LICENSE-2.0.txt)
