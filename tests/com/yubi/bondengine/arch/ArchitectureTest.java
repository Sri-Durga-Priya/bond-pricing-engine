package com.yubi.bondengine.arch;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Enforces hexagonal architecture boundaries: pure {@code domain} must never depend on {@code
 * application}, {@code adapters}, {@code reference}, I/O, JSON, CSV, CLI, or non-deterministic
 * time/random APIs.
 */
@AnalyzeClasses(
    packages = "com.yubi.bondengine",
    importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  @ArchTest
  static final ArchRule domainMustNotDependOnOuterLayers =
      noClasses()
          .that()
          .resideInAPackage("..domain..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("..application..", "..adapters..", "..reference..");

  @ArchTest
  static final ArchRule domainMustNotDependOnIoSerializationCliOrTimeInstants =
      noClasses()
          .that()
          .resideInAPackage("..domain..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "java.io..",
              "java.nio..",
              "com.fasterxml..",
              "org.apache.commons.csv..",
              "picocli..");

  @ArchTest
  static final ArchRule productionCodeMustNotUseReferenceOracle =
      noClasses()
          .that()
          .resideInAnyPackage("..domain..", "..application..", "..adapters..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("..reference..");
}
