package com.yubi.bondengine;

import com.yubi.bondengine.adapters.in.cli.BondEngineCli;
import picocli.CommandLine;

/** Entry point for the High-Precision Bond Pricing Engine. */
public final class Main {

  private Main() {}

  /** Returns the deterministic startup banner for the engine. */
  public static String greeting() {
    return "Yubi Bond Pricing Engine v0.1.0 (Java " + Runtime.version().feature() + ")";
  }

  /** CLI entry point delegating to {@link BondEngineCli}. */
  public static void main(String[] args) {
    int exitCode = new CommandLine(new BondEngineCli()).execute(args);
    if (exitCode != 0) {
      System.exit(exitCode);
    }
  }
}
