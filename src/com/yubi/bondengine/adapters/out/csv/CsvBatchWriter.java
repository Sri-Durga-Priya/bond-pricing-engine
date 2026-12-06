package com.yubi.bondengine.adapters.out.csv;

import com.yubi.bondengine.domain.model.PriceResult;
import com.yubi.bondengine.domain.validation.RawBondInput;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Deterministic CSV writer outputting priced rows strictly in input order using LF ({@code \n})
 * line endings, a 64 KB output buffer, and {@link OutputRounding}.
 */
public final class CsvBatchWriter implements Closeable {

  private static final String HEADER_LINE =
      "row_index,isin,status,error_code,error_detail,clean_price,dirty_price,accrued,ytm,"
          + "modified_duration,convexity,dv01\n";
  private static final int BUFFER_BYTES = 65_536;

  private final BufferedWriter writer;
  private final StringBuilder rowBuffer = new StringBuilder(256);

  public CsvBatchWriter(Path outputPath) throws IOException {
    Path parent = outputPath.getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    this.writer =
        new BufferedWriter(
            Files.newBufferedWriter(outputPath, StandardCharsets.UTF_8), BUFFER_BYTES);
    this.writer.write(HEADER_LINE);
  }

  /** Writes {@code count} results in exact input index order starting at {@code startRowIndex}. */
  public void writeChunk(
      RawBondInput[] inputs, PriceResult[] results, int count, long startRowIndex)
      throws IOException {
    StringBuilder sb = rowBuffer;
    for (int i = 0; i < count; i++) {
      long rowIdx = startRowIndex + i;
      String rawIsin = inputs[i].isin();
      String isin = rawIsin == null ? "" : rawIsin.trim().toUpperCase(Locale.ROOT);
      PriceResult result = results[i];

      sb.setLength(0);
      sb.append(rowIdx).append(',');
      appendCsvField(sb, isin);

      if (result instanceof PriceResult.Ok ok) {
        sb.append(",OK,,,");
        OutputRounding.appendPrice(sb, ok.clean());
        sb.append(',');
        OutputRounding.appendPrice(sb, ok.dirty());
        sb.append(',');
        OutputRounding.appendPrice(sb, ok.accrued());
        sb.append(',');
        OutputRounding.appendYield(sb, ok.ytm());
        sb.append(',');
        OutputRounding.appendPrice(sb, ok.modifiedDuration());
        sb.append(',');
        OutputRounding.appendPrice(sb, ok.convexity());
        sb.append(',');
        OutputRounding.appendPrice(sb, ok.dv01());
        sb.append('\n');
      } else {
        PriceResult.Err err = (PriceResult.Err) result;
        sb.append(",ERR,").append(err.errorCode().name()).append(',');
        appendCsvField(sb, err.detail() == null ? "" : err.detail());
        sb.append(",,,,,,,\n");
      }
      writer.append(sb);
    }
  }

  private static void appendCsvField(StringBuilder sb, String value) {
    boolean needsQuotes = false;
    for (int i = 0; i < value.length(); i++) {
      char ch = value.charAt(i);
      if (ch == ',' || ch == '"' || ch == '\n' || ch == '\r') {
        needsQuotes = true;
        break;
      }
    }
    if (!needsQuotes) {
      sb.append(value);
      return;
    }
    sb.append('"');
    for (int i = 0; i < value.length(); i++) {
      char ch = value.charAt(i);
      if (ch == '"') {
        sb.append("\"\"");
      } else {
        sb.append(ch);
      }
    }
    sb.append('"');
  }

  @Override
  public void close() throws IOException {
    writer.flush();
    writer.close();
  }
}
