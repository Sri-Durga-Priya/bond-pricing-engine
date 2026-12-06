package com.yubi.bondengine.adapters.out.json;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Writes {@link RunManifest} JSON files and computes deterministic streaming SHA-256 digests. */
public final class RunManifestWriter {

  private static final ObjectMapper MAPPER =
      new ObjectMapper()
          .enable(SerializationFeature.INDENT_OUTPUT)
          .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

  private RunManifestWriter() {}

  /** Writes {@code manifest} as deterministic indented UTF-8 JSON to {@code manifestPath}. */
  public static void write(Path manifestPath, RunManifest manifest) throws IOException {
    Path parent = manifestPath.getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    MAPPER.writeValue(manifestPath.toFile(), manifest);
  }

  /** Computes lowercase hexadecimal SHA-256 of {@code filePath} using a 64 KB buffer. */
  public static String sha256(Path filePath) throws IOException {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 unavailable", ex);
    }
    byte[] buffer = new byte[65_536];
    try (InputStream in = Files.newInputStream(filePath)) {
      int read;
      while ((read = in.read(buffer)) != -1) {
        digest.update(buffer, 0, read);
      }
    }
    return HexFormat.of().formatHex(digest.digest());
  }
}
