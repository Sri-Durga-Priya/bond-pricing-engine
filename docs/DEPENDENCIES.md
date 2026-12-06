# Pinned Dependencies and Build Versions

All runtime libraries, build plugins, wrapper tools, frontend assets, and container base images use exact pinned versions with no version ranges, `LATEST`, or `SNAPSHOT` tags.

| Component | Exact Pinned Artifact or Tag |
|---|---|
| Java | `21` (`maven.compiler.release=21`) |
| Docker Builder | `eclipse-temurin:21.0.13_9-jdk-noble` |
| Docker Runtime | `eclipse-temurin:21.0.13_9-jre-noble` |
| Maven Wrapper | `maven-wrapper-distribution:3.3.4` |
| Maven | `apache-maven:3.9.16` |
| Maven Compiler Plugin | `maven-compiler-plugin:3.16.0` |
| Maven Surefire Plugin | `maven-surefire-plugin:3.6.1` |
| Maven JAR Plugin | `maven-jar-plugin:3.5.1` |
| Maven Shade Plugin | `maven-shade-plugin:3.6.2` |
| JaCoCo Plugin | `jacoco-maven-plugin:0.8.14` |
| Spotless Plugin | `spotless-maven-plugin:3.11.0` |
| Javalin | `io.javalin:javalin:6.7.0` |
| Jackson | `jackson-databind:2.23.0`, `jackson-datatype-jsr310:2.23.0` |
| Apache Commons CSV | `org.apache.commons:commons-csv:1.14.1` |
| Picocli | `info.picocli:picocli:4.7.7` |
| SLF4J Simple | `org.slf4j:slf4j-simple:2.0.20` |
| Chart.js (offline) | `4.4.8` in `web/vendor/chart.umd.min.js` |
| JUnit 5 | `org.junit:junit-bom:5.14.5` |
| jqwik | `net.jqwik:jqwik:1.10.2` |
| ArchUnit | `com.tngtech.archunit:archunit-junit5:1.5.1` |
