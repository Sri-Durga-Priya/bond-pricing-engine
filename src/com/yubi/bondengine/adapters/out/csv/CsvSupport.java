package com.yubi.bondengine.adapters.out.csv;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.csv.DuplicateHeaderMode;

/**
 * Shared CSV encoding, delimiter detection, header validation, and blank-line filtering helpers.
 *
 * <p>Strips leading UTF-8 BOM ({@code \uFEFF}), detects {@code ','}, {@code ';'}, or {@code '\t'}
 * delimiters deterministically from the header line, rejects duplicate or empty column headers with
 * a single error message, and filters whitespace-only trailing records.
 */
public final class CsvSupport {

  private CsvSupport() {}

  /** Opened CSV reader paired with its detected delimiter and corresponding {@link CSVFormat}. */
  public record PreparedCsv(BufferedReader reader, char delimiter, CSVFormat format)
      implements AutoCloseable {
    @Override
    public void close() throws IOException {
      reader.close();
    }
  }

  /** Strips a leading UTF-8 BOM ({@code \uFEFF}) if present. */
  public static String stripBom(String raw) {
    if (raw != null && !raw.isEmpty() && raw.charAt(0) == '\uFEFF') {
      return raw.substring(1);
    }
    return raw;
  }

  /** Builds a streaming {@link PreparedCsv} for a file on disk without buffering the whole file. */
  public static PreparedCsv open(Path path) throws IOException {
    BufferedReader br = Files.newBufferedReader(path, StandardCharsets.UTF_8);
    try {
      return prepareBuffered(br);
    } catch (IOException | RuntimeException ex) {
      br.close();
      throw ex;
    }
  }

  /** Builds a streaming {@link PreparedCsv} for an arbitrary {@link Reader}. */
  public static PreparedCsv open(Reader reader) throws IOException {
    BufferedReader br =
        reader instanceof BufferedReader existing ? existing : new BufferedReader(reader, 65_536);
    return prepareBuffered(br);
  }

  /** Builds a {@link PreparedCsv} from an in-memory CSV string, stripping any UTF-8 BOM. */
  public static PreparedCsv openString(String content) throws IOException {
    return open(new StringReader(content == null ? "" : stripBom(content)));
  }

  /** Builds a Commons {@link CSVFormat} configured for {@code delimiter}. */
  public static CSVFormat formatFor(char delimiter) {
    return CSVFormat.DEFAULT
        .builder()
        .setDelimiter(delimiter)
        .setHeader()
        .setSkipHeaderRecord(true)
        .setIgnoreEmptyLines(true)
        .setIgnoreSurroundingSpaces(true)
        .setTrim(true)
        .setDuplicateHeaderMode(DuplicateHeaderMode.ALLOW_ALL)
        .setAllowMissingColumnNames(true)
        .get();
  }

  /**
   * Validates header row presence, non-empty header names, and uniqueness, returning at most ONE
   * clear diagnostic message.
   */
  public static Optional<String> validateHeaders(List<String> rawHeaders) {
    if (rawHeaders == null || rawHeaders.isEmpty()) {
      return Optional.of("Missing CSV header row.");
    }
    List<Integer> blankColumns = new ArrayList<>();
    Map<String, List<Integer>> positionsByName = new LinkedHashMap<>();
    for (int i = 0; i < rawHeaders.size(); i++) {
      String raw = stripBom(rawHeaders.get(i));
      String trimmed = raw == null ? "" : raw.trim();
      if (trimmed.isEmpty()) {
        blankColumns.add(i + 1);
      } else {
        positionsByName.computeIfAbsent(trimmed, k -> new ArrayList<>()).add(i + 1);
      }
    }
    if (!blankColumns.isEmpty()) {
      return Optional.of(
          "Empty CSV header name at column(s) "
              + blankColumns
              + ". Every column header must be non-empty.");
    }
    List<String> duplicates = new ArrayList<>();
    for (Map.Entry<String, List<Integer>> entry : positionsByName.entrySet()) {
      if (entry.getValue().size() > 1) {
        duplicates.add("'" + entry.getKey() + "' (cols " + entry.getValue() + ")");
      }
    }
    if (!duplicates.isEmpty()) {
      return Optional.of(
          "Duplicate CSV header column(s): "
              + String.join(", ", duplicates)
              + ". Column headers must be unique.");
    }
    return Optional.empty();
  }

  /** Returns {@code true} when a parsed record contains only empty/whitespace cells. */
  public static boolean isEffectivelyBlankRecord(CSVRecord record) {
    if (record == null || record.size() == 0) {
      return true;
    }
    for (int i = 0; i < record.size(); i++) {
      String val = record.get(i);
      if (val != null && !val.trim().isEmpty()) {
        return false;
      }
    }
    return true;
  }

  /** Detects {@code ','}, {@code ';'}, or {@code '\t'} from the first non-empty header line. */
  public static char detectDelimiter(String headerLine) {
    if (headerLine == null || headerLine.isEmpty()) {
      return ',';
    }
    int commas = 0;
    int semicolons = 0;
    int tabs = 0;
    int pipes = 0;
    boolean inQuotes = false;
    for (int i = 0; i < headerLine.length(); i++) {
      char c = headerLine.charAt(i);
      if (c == '"') {
        if (inQuotes && i + 1 < headerLine.length() && headerLine.charAt(i + 1) == '"') {
          i++;
        } else {
          inQuotes = !inQuotes;
        }
        continue;
      }
      if (!inQuotes) {
        if (c == ',') {
          commas++;
        } else if (c == ';') {
          semicolons++;
        } else if (c == '\t') {
          tabs++;
        } else if (c == '|') {
          pipes++;
        }
      }
    }
    if (commas > 0) {
      return ',';
    }
    if (tabs > 0 && semicolons > 0) {
      throw new IllegalArgumentException(
          "Ambiguous CSV delimiter (found both ';' and tab in header). Use ',', ';', or '\\t'.");
    }
    if (tabs > 0) {
      return '\t';
    }
    if (semicolons > 0) {
      return ';';
    }
    if (pipes > 0) {
      throw new IllegalArgumentException(
          "Unsupported CSV delimiter '|'. Supported delimiters are comma (','), semicolon (';'), and tab ('\\t').");
    }
    return ',';
  }

  private static PreparedCsv prepareBuffered(BufferedReader br) throws IOException {
    // Strip UTF-8 BOM cleanly if present at byte 0.
    br.mark(4);
    int first = br.read();
    if (first != -1 && first != '\uFEFF') {
      br.reset();
    }
    // Peek at most 16 KB of the header line so multi-megabyte single lines never invalidate mark().
    br.mark(32_768);
    String firstNonEmpty = readHeaderPrefix(br, 16_384);
    br.reset();
    char delim = detectDelimiter(firstNonEmpty);
    return new PreparedCsv(br, delim, formatFor(delim));
  }

  private static String readHeaderPrefix(BufferedReader br, int maxChars) throws IOException {
    StringBuilder sb = new StringBuilder();
    boolean sawNonWhitespace = false;
    int readCount = 0;
    int ch;
    while (readCount < maxChars && (ch = br.read()) != -1) {
      readCount++;
      if (ch == '\n' || ch == '\r') {
        if (sawNonWhitespace) {
          break;
        }
        sb.setLength(0);
        continue;
      }
      if (!Character.isWhitespace(ch)) {
        sawNonWhitespace = true;
      }
      sb.append((char) ch);
    }
    return sb.toString();
  }
}
