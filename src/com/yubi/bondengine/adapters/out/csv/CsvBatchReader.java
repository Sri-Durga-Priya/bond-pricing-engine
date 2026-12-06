package com.yubi.bondengine.adapters.out.csv;

import com.yubi.bondengine.domain.validation.RawBondInput;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

/**
 * Streaming chunked CSV reader backed by Apache Commons CSV.
 *
 * <p>Reads up to {@code chunkSize} rows at a time so large batches (up to 1M+ bonds) process in
 * bounded memory without materializing the entire file in RAM.
 */
public final class CsvBatchReader {

  private static final CSVFormat FORMAT =
      CSVFormat.DEFAULT
          .builder()
          .setHeader()
          .setSkipHeaderRecord(true)
          .setIgnoreEmptyLines(true)
          .setIgnoreSurroundingSpaces(true)
          .setTrim(true)
          .get();

  private final ColumnMapper columnMapper;

  public CsvBatchReader() {
    this(new ColumnMapper());
  }

  public CsvBatchReader(ColumnMapper columnMapper) {
    this.columnMapper = columnMapper;
  }

  /** Callback receiving each chunk of {@code count} parsed rows starting at {@code offset}. */
  @FunctionalInterface
  public interface ChunkConsumer {
    void accept(RawBondInput[] chunk, int count, long startRowIndex) throws IOException;
  }

  /** Streams {@code csvPath} in chunks of {@code chunkSize} rows to {@code consumer}. */
  public void streamChunks(Path csvPath, int chunkSize, ChunkConsumer consumer) throws IOException {
    try (Reader reader = Files.newBufferedReader(csvPath, StandardCharsets.UTF_8)) {
      streamChunks(reader, chunkSize, consumer);
    }
  }

  /** Streams {@code reader} in chunks of {@code chunkSize} rows to {@code consumer}. */
  public void streamChunks(Reader reader, int chunkSize, ChunkConsumer consumer)
      throws IOException {
    int effectiveChunkSize = StrictMath.max(1, chunkSize);
    RawBondInput[] buffer = new RawBondInput[effectiveChunkSize];

    try (CSVParser parser = FORMAT.parse(reader)) {
      int[] indices = columnMapper.resolveHeaderIndices(parser.getHeaderNames());
      Iterator<CSVRecord> it = parser.iterator();
      long rowOffset = 0L;
      int count = 0;

      while (it.hasNext()) {
        buffer[count++] = ColumnMapper.mapRecord(it.next(), indices);
        if (count == effectiveChunkSize) {
          consumer.accept(buffer, count, rowOffset);
          rowOffset += count;
          count = 0;
        }
      }
      if (count > 0) {
        consumer.accept(buffer, count, rowOffset);
      }
    }
  }
}
