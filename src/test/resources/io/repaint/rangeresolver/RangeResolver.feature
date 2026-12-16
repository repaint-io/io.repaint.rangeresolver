Feature: Range Resolver
#  Background:
#    Given the following base script:
#      """
#      // Declare repository locations, independent of build tool.
#      repository https://repo1.maven.org/maven2;
#      """

  Scenario: Parse simple repository declaration
    Given the following raw script:
      """
      // Declare repository locations, independent of build tool.
      repository http://SERVER_HERE/nexus/content/repositories/releases;
      repository http://SERVER_THERE/nexus/content/repositories/snapshots as snapshots;
      """
    Then the repository "http://SERVER_HERE/nexus/content/repositories/releases" should be declared with a grouping of "default"
    And the repository "http://SERVER_THERE/nexus/content/repositories/snapshots" should be declared with a grouping of "snapshots"

  Scenario: Parse import declaration
    Given the following script:
      """
      import com.talios:bill-of-materials:1.0.2;
      """
    Then the import "com.talios:bill-of-materials:1.0.2" should be declared

  Scenario: Parse duplicate import declarations should fail
    Given the following script:
      """
      import com.talios:bill-of-materials:1.0.2;
      import com.talios:bill-of-materials:1.0.2;
      """
    Then it should fail with "Duplicate import declaration found in cucumber"

#  Scenario: Parse circular import declarations should fail
#    Given the following script:
#      """
#      import com.talios:bill-of-materials:1.0.2;
#      """
#    And that "com.talios:bill-of-materials:1.0.2" was previously imported
#    When resolving
#    Then it should fail with "Circular imports detected for com.talios:bill-of-materials:1.0.2 in cucumber-import"

  Scenario: Parse resolution request
    Given the following script:
      """
      resolve lowest io.repaint:io.repaint.api:[1.0.0,2.0.0);
      resolve lowest io.repaint:io.repaint.impl:[1.0.0,2.0.0);

      alias io.repaint:io.repaint.api as test.prop;
      """
    Then the dependency "io.repaint:io.repaint.api" should be resolving against the "lowest" range "[1.0.0,2.0.0)"
    And the dependency "io.repaint:io.repaint.api" should use the property "test.prop"
    And the dependency "io.repaint:io.repaint.impl" should use the property "io.repaint.impl.version"
    And the dependency "io.repaint:io.repaint.impl" should use the classifier ""
    And the dependency "io.repaint:io.repaint.impl" should use the extension "pom"

  Scenario: Parse resolution of artifacts with dashes
    Given the following script:
      """
      resolve lowest io.repaint:io-repaint-api:[1.0.0,2.0.0);

      locked io.repaint:io-repaint-api:1.0.0;
      """
    Then the dependency "io.repaint:io-repaint-api" should be resolving against the "lowest" range "[1.0.0,2.0.0)"
    Then the resolved dependency "io.repaint:io-repaint-api" should be resolving against version "1.0.0"

  Scenario: Parse resolved artifact
    Given the following script:
      """
      resolved io.repaint:io.repaint.api:1.0.2;
      """
    Then the dependency "io.repaint:io.repaint.api:1.0.2" should be resolved

  Scenario: The legacy from clause is no longer part of the language
    Given the following raw script:
      """
      resolved io.repaint:io.repaint.api:1.0.2 from com.talios:bill-of-materials:1.0.2;
      """
    Then it should fail with "Syntax error in cucumber: line 1:41 mismatched input 'from' expecting ';'"

  Scenario: Syntax errors should fail the parse rather than be silently recovered from
    Given the following raw script:
      """
      resolve lowest io.repaint:io.repaint.api:[1.0.0,2.0.0)
      resolve lowest io.repaint:io.repaint.impl:[1.0.0,2.0.0);
      """
    Then it should fail with "Syntax error in cucumber: line 2:0 mismatched input 'resolve' expecting {'filtering', 'via', 'cooldown', ';'}"

  Scenario: Keywords are usable as group, artifact and grouping names
    Given the following raw script:
      """
      repository http://SERVER_HERE/nexus/content/repositories/snapshots as snapshots;
      resolve lowest io.repaint:locked:[1.0.0,2.0.0) via snapshots;
      resolved io.repaint:docker:1.0.0;
      """
    Then it should succeed

  Scenario: Repository URLs may carry a port, credentials and a query string
    Given the following raw script:
      """
      repository https://user:secret@nexus.example.com:8081/repository/releases?foo=bar;
      repository file:///var/tmp/local-repository;
      """
    Then it should succeed

  Scenario: Filtering patterns need not contain regex metacharacters
    Given the following raw script:
      """
      resolve highest io.repaint:io.repaint.api:[1.0.0,2.0.0) filtering /release/;
      resolve highest io.repaint:io.repaint.spi:[1.0.0,2.0.0) filtering /^1\.2\.\d{2}$/;
      """
    Then it should succeed

  Scenario: Half open version ranges are supported
    Given the following raw script:
      """
      resolve lowest io.repaint:io.repaint.api:[1.0.0,);
      resolve highest io.repaint:io.repaint.spi:(,2.0.0];
      """
    Then the dependency "io.repaint:io.repaint.api" should be resolving against the "lowest" range "[1.0.0,)"
    And the dependency "io.repaint:io.repaint.spi" should be resolving against the "highest" range "(,2.0.0]"

  Scenario: Resolutions may declare their own cooldown
    Given the following raw script:
      """
      repository https://repo.example.com/public cooldown 7;
      repository https://repo.example.com/releases as releases;
      blacklist highest io.repaint:io.repaint.old:[1.0.0,2.0.0) cooldown 3;
      deprecate highest io.repaint:io.repaint.test:[1.0.0,2.0.0) cooldown 0;
      resolve highest io.repaint:io.repaint.api:[1.0.0,2.0.0) via releases filtering /^.*rc.*$/ cooldown 14;
      resolve lowest io.repaint:io.repaint.spi:[1.0.0,2.0.0);
      override highest io.repaint:io.repaint.core:[1.0.0,2.0.0) cooldown 30;
      """
    When writing the DSL back out
    Then it should match the follow script:
      """
      repository https://repo.example.com/public cooldown 7;
      repository https://repo.example.com/releases as releases;

      blacklist highest io.repaint:io.repaint.old:[1.0.0,2.0.0) cooldown 3;

      deprecate highest io.repaint:io.repaint.test:[1.0.0,2.0.0) cooldown 0;

      resolve highest io.repaint:io.repaint.api:[1.0.0,2.0.0) via releases filtering /^.*rc.*$/ cooldown 14;
      resolve lowest io.repaint:io.repaint.spi:[1.0.0,2.0.0);

      override highest io.repaint:io.repaint.core:[1.0.0,2.0.0) cooldown 30;
      """

  Scenario: Repository cooldowns may be declared apart from the repository
    Given the following raw script:
      """
      repository https://repo.example.com/releases as releases;
      // hold back public releases
      repository central cooldown 7;
      repository releases cooldown 3;
      resolve highest io.repaint:io.repaint.api:[1.0.0,2.0.0) via releases;
      """
    When writing the DSL back out
    Then it should match the follow script:
      """
      repository https://repo.example.com/releases as releases;
      // hold back public releases
      repository central cooldown 7;
      repository releases cooldown 3;

      resolve highest io.repaint:io.repaint.api:[1.0.0,2.0.0) via releases;
      """

  Scenario: Declaring Maven Central fails resolution
    Given the following script:
      """
      repository https://repo1.maven.org/maven2 as central;
      resolve highest com.fasterxml.jackson.core:jackson-annotations:[2.8.0];
      """
    When resolving
    Then it should fail with a message containing "Repository https://repo1.maven.org/maven2 is redundant: Maven Central is always available as 'central'."

  Scenario: Resolution via central uses the built-in Maven Central
    Given the following script:
      """
      repository https://repo.example.com/releases as releases;
      resolve highest com.fasterxml.jackson.core:jackson-annotations:[2.8.0] via central;
      """
    When resolving
    Then the resolution of "com.fasterxml.jackson.core:jackson-annotations" should be "2.8.0"

  Scenario: Resolution via an undeclared grouping logs a warning
    Given the following script:
      """
      repository file:///nonexistent/repository as releases;
      resolve highest com.example:widgets:[1.0.0,2.0.0) via staging;
      """
    When resolving
    Then a warning message "No repository is declared as 'staging', so com.example:widgets can only be resolved from the local repository" should be logged

  Scenario: A script may end with a comment
    Given the following raw script:
      """
      resolve lowest io.repaint:io.repaint.api:[1.0.0,2.0.0);
      // nothing follows this comment
      """
    Then it should succeed

  Scenario: Resolve resolved artifact with Aether
    Given the following script:
      """
      resolve lowest com.fasterxml.jackson.core:jackson-annotations:[2.7.0,3.0.0];
      """
    When resolving
    Then it should succeed

  Scenario: Resolution filtering should default to preventing SNAPSHOTS selection from Aether
    Given the following script:
      """
      resolve highest com.fasterxml.jackson.core:jackson-annotations:[2.7.0,3.0.0];
      """
    When resolving
    Then the resolution of "com.fasterxml.jackson.core:jackson-annotations" should be "3.0-rc5"

  Scenario: Resolution filtering should limit range selection from Aether
    Given the following script:
      """
      resolve highest com.fasterxml.jackson.core:jackson-annotations:[2.7.0,3.0.0] filtering /^.*(SNAPSHOT|PR|rc).*$/;
      """
    When resolving
    Then the resolution of "com.fasterxml.jackson.core:jackson-annotations" should be "2.23"

  Scenario: Resolution filtering should allow for explicit SNAPSHOT selection from Aether
    Given the following script:
      """
      resolve snapshot com.fasterxml.jackson.core:jackson-annotations:[2.8.0,3.0.0];
      """
    When resolving
    Then the resolution of "com.fasterxml.jackson.core:jackson-annotations" should be "3.0-rc5"

  Scenario: Resolution allows for a single explicit version from Aether
    Given the following script:
      """
      resolve highest com.fasterxml.jackson.core:jackson-annotations:[2.8.0];
      """
    When resolving
    Then the resolution of "com.fasterxml.jackson.core:jackson-annotations" should be "2.8.0"

  Scenario Outline: Overrides are kept whether they resolve higher, equal or lower than the locked version
    Given the following script:
      """
      override highest com.fasterxml.jackson.core:jackson-annotations:[<override>];
      locked com.fasterxml.jackson.core:jackson-annotations:<locked>;
      """
    When resolving
    Then the resolution of "com.fasterxml.jackson.core:jackson-annotations" should be "<override>"

    Examples:
      | case   | locked | override |
      | higher | 2.8.0  | 2.9.0    |
      | same   | 2.8.0  | 2.8.0    |
      | lower  | 2.9.0  | 2.8.0    |

  # A ten year cooldown holds back every release since 2016, as a repository cooldown holds back a release an earlier
  # run picked up with the cooldown turned off.
  Scenario: A cooldown never moves a resolution back to an older version
    Given the following script:
      """
      resolve highest com.fasterxml.jackson.core:jackson-annotations:[2.8.0,3.0.0) filtering /^.*(SNAPSHOT|PR|rc).*$/ cooldown 3650;
      resolved com.fasterxml.jackson.core:jackson-annotations:2.23;
      locked com.fasterxml.jackson.core:jackson-annotations:2.8.0;
      """
    When resolving
    Then the resolution of "com.fasterxml.jackson.core:jackson-annotations" should be "2.23"

  Scenario: A cooldown never moves a deprecation back to an older version
    Given the following script:
      """
      deprecate highest com.fasterxml.jackson.core:jackson-annotations:[2.8.0,3.0.0) filtering /^.*(SNAPSHOT|PR|rc).*$/ cooldown 3650;
      deprecated com.fasterxml.jackson.core:jackson-annotations:2.23;
      """
    When resolving
    Then it should succeed
    And the deprecated dependency "com.fasterxml.jackson.core:jackson-annotations" should be "2.23"

  Scenario: A resolution moves back to an older version when its range no longer accepts the recorded one
    Given the following script:
      """
      resolve highest com.fasterxml.jackson.core:jackson-annotations:[2.8.0];
      resolved com.fasterxml.jackson.core:jackson-annotations:2.23;
      """
    When resolving
    Then the resolution of "com.fasterxml.jackson.core:jackson-annotations" should be "2.8.0"

  Scenario: Unresolvable dependencies keep their previous resolutions
    Given the following script:
      """
      repository file:///nonexistent/repository as nowhere;
      blacklist highest org.bouncycastle:bcprov-jdk15on:[1.4.0,2.0.0) via nowhere;
      deprecate highest joda-time:joda-time:[2.15.0,3.0) via nowhere;
      resolve highest com.fasterxml.jackson.core:jackson-core:[2.23.0,3.0.0) via nowhere;
      blacklisted org.bouncycastle:bcprov-jdk15on:1.70;
      deprecated joda-time:joda-time:2.15.1;
      locked com.fasterxml.jackson.core:jackson-core:2.23.0;
      """
    When resolving
    Then it should succeed
    And the blacklisted dependency "org.bouncycastle:bcprov-jdk15on" should be "1.70"
    And the deprecated dependency "joda-time:joda-time" should be "2.15.1"
    And the locked dependency "com.fasterxml.jackson.core:jackson-core" should be "2.23.0"

  @docker
  Scenario: Resolution of docker images should work
    Given the following script:
      """
      resolve docker almalinux:8-minimal;
      """
    When resolving
    Then the resolution of "almalinux" should be "sha256:771e3223b49005328247f22e21f41164dab2f5c3f80ba06f6f970cfd0fb3691a"
    And the dependency "almalinux" should use the property "almalinux.version"
    And writing the DSL back out
    Then it should match the follow script:
      """
      resolve docker almalinux:8-minimal;

      resolved almalinux@sha256:771e3223b49005328247f22e21f41164dab2f5c3f80ba06f6f970cfd0fb3691a;
      """

  @docker
  Scenario: Parsing of resolved docker images should work
    Given the following script:
      """
      locked almalinux@sha256:dfde3fb768a3200078793476af4d021e58308de1450fc1e1878e2db5e3880e00;
      """
    When importing as unlocked
    And writing the DSL back out
    Then it should match the follow script:
      """
      resolved almalinux@sha256:dfde3fb768a3200078793476af4d021e58308de1450fc1e1878e2db5e3880e00;
      """

  Scenario: Write resolved DSL back out
    Given the following script:
      """
      // comment
      repository https://repo.example.com/public;
      // comment
      import com.talios:bill-of-materials:1.0.2;
      import com.talios.test:bill-of-materials:1.0.2;
      // comment
      allow unlocked /^com.talios.*$/;
      allow snapshots /^com.talios.*$/;
      // other comment
      allow snapshots /^com.talios.*$/;
      // comment
      resolve lowest io.repaint:io.repaint.api:[13.0.0,20.0.0) via releases;
      resolve highest com.talios.test:bill-of-materials:1.0.2;
      deprecate snapshot io.repaint:io.repaint.test:[13.0.0,20.0.0);
      resolve highest com.fasterxml.jackson.core:jackson-annotations:[2.8.0,3.0.0] filtering /^.*(SNAPSHOT|rc.*)$/;
      // comment
      alias io.repaint:io.repaint.api as test.prop;
      // comment
      resolved io.repaint:io.repaint.api:2.0.1;
      // comment
      locked io.repaint:io.repaint.api:2.0.1;
      // comment
      deprecated io.repaint:io.repaint.spi:2.0.1;
      """
    When writing the DSL back out
    Then it should match the follow script:
      """
      // comment
      repository https://repo.example.com/public;

      // comment
      import com.talios:bill-of-materials:1.0.2;
      import com.talios.test:bill-of-materials:1.0.2;

      // other comment
      allow snapshots /^com.talios.*$/;
      // comment
      allow unlocked /^com.talios.*$/;

      deprecate snapshot io.repaint:io.repaint.test:[13.0.0,20.0.0);

      // comment
      resolve lowest io.repaint:io.repaint.api:[13.0.0,20.0.0) via releases;
      resolve highest com.talios.test:bill-of-materials:[1.0.2];
      resolve highest com.fasterxml.jackson.core:jackson-annotations:[2.8.0,3.0.0] filtering /^.*(SNAPSHOT|rc.*)$/;

      // comment
      alias io.repaint:io.repaint.api as test.prop;

      // comment
      deprecated io.repaint:io.repaint.spi:2.0.1;

      // comment
      resolved io.repaint:io.repaint.api:2.0.1;

      // comment
      locked io.repaint:io.repaint.api:2.0.1;
      """

  Scenario: Importing DSL as unlocked
    Given the following script:
      """
      locked io.repaint:io.repaint.api:2.0.1;
      """
    When importing as unlocked
    And writing the DSL back out
    Then it should match the follow script:
      """
      resolved io.repaint:io.repaint.api:2.0.1;
      """

  Scenario: Importing DSL as locked
    Given the following script:
      """
      resolved io.repaint:io.repaint.api:2.0.1;
      """
    When writing the DSL back out
    Then it should match the follow script:
      """
      resolved io.repaint:io.repaint.api:2.0.1;
      """

  Scenario: Importing DSL as snapshots
    Given the following script:
      """
      resolve lowest io.repaint:io.repaint.api:[1.0.0,2.0.0);
      resolve lowest io.repaint:io.repaint.impl:[1.0.0,2.0.0);
      """
    When importing as snapshots
    And writing the DSL back out
    Then it should match the follow script:
      """
      resolve snapshot io.repaint:io.repaint.api:[1.0.0,2.0.0);
      resolve snapshot io.repaint:io.repaint.impl:[1.0.0,2.0.0);
      """
