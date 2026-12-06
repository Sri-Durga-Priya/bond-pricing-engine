package com.yubi.bondengine.adapters.out.csv;

import com.yubi.bondengine.adapters.out.csv.CsvSupport.PreparedCsv;
import com.yubi.bondengine.domain.validation.RawBondInput;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

/**
 * Streaming chunked CSV reader backed by Apache Commons CSV.
 *
 * <p>Reads up to {@code chunkSize} rows at a time so large batches (up to 1M+ bonds) process in
 * bounded memory without materializing the entire file in RAM.
 */
public final class CsvBatchReader {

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
    try (PreparedCsv prepared = CsvSupport.open(csvPath)) {
      streamPrepared(prepared, chunkSize, consumer);
    }
  }

  /** Streams {@code reader} in chunks of {@code chunkSize} rows to {@code consumer}. */
  public void streamChunks(Reader reader, int chunkSize, ChunkConsumer consumer)
      throws IOException {
    try (PreparedCsv prepared = CsvSupport.open(reader)) {
      streamPrepared(prepared, chunkSize, consumer);
    }
  }

  private void streamPrepared(PreparedCsv prepared, int chunkSize, ChunkConsumer consumer)
      throws IOException {
    int effectiveChunkSize = StrictMath.max(1, chunkSize);
    RawBondInput[] buffer = new RawBondInput[effectiveChunkSize];

    try (CSVParser parser = prepared.format().parse(prepared.reader())) {
      List<String> headers = parser.getHeaderNames();
      Optional<String> headerErr = CsvSupport.validateHeaders(headers);
      if (headerErr.isPresent()) {
        throw new IllegalArgumentException(headerErr.get());
      }
      int[] indices = columnMapper.resolveHeaderIndices(headers);
      Iterator<CSVRecord> it = parser.iterator();
      long rowOffset = 0L;
      int count = 0;

      while (it.hasNext()) {
        CSVRecord rec = it.next();
        if (CsvSupport.isEffectivelyBlankRecord(rec)) {
          continue;
        }
        buffer[count++] = ColumnMapper.mapRecord(rec, indices);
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
