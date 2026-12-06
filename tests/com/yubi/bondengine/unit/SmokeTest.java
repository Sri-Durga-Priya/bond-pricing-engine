package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.Main;
import org.junit.jupiter.api.Test;

/** Phase 0 smoke test verifying the build, Java 21 runtime, and JUnit 5 wiring. */
class SmokeTest {

  @Test
  void greetingIncludesEngineNameAndJavaVersion() {
    String message = Main.greeting();
    assertTrue(message.contains("Yubi Bond Pricing Engine"));
    assertTrue(message.contains("Java 21"));
  }
}
