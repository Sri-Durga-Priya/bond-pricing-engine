package com.yubi.bondengine.application;

import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.CsvBatchReader;
import com.yubi.bondengine.adapters.out.csv.CsvBatchWriter;
import com.yubi.bondengine.adapters.out.csv.OutputRounding;
import com.yubi.bondengine.adapters.out.json.RunManifest;
import com.yubi.bondengine.adapters.out.json.RunManifestWriter;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.PriceResult;
import com.yubi.bondengine.domain.validation.RawBondInput;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Streaming, chunked, parallel-by-index batch pricing orchestrator.
 *
 * <p>Reads input CSV in bounded chunks (default 100,000 rows), prices each chunk across worker
 * threads writing exclusively to preallocated {@code results[i]} slots, writes output strictly in
 * input order, and emits a SHA-256 verified JSON run manifest.
 */
public final class BatchJobService {

  public static final String ENGINE_VERSION = "0.1.0";
  public static final int DEFAULT_CHUNK_SIZE = 100_000;

  private final PricingService pricingService;

  public BatchJobService(PricingService pricingService) {
    this.pricingService = pricingService;
  }

  /** Configuration for one deterministic batch pricing run. */
  public record BatchConfig(
      Path inputCsv,
      Path outputCsv,
      Path manifestJson,
      String calendarId,
      LocalDate valuationDate,
      int settlementLag,
      int chunkSize,
      int threads,
      ColumnMapper columnMapper) {}

  /** Detailed stage and per-chunk timing measurements alongside the {@link RunManifest}. */
  public record RunReport(
      RunManifest manifest,
      long totalNanos,
      long shaNanos,
      long readNanos,
      long priceNanos,
      long writeNanos,
      List<Long> chunkNanos) {}

  /** Executes the batch job and returns the completed {@link RunManifest}. */
  public RunManifest run(BatchConfig config) throws IOException {
    return runProfiled(config).manifest();
  }

  /** Executes the batch job while recording stage and per-chunk nanosecond latencies. */
  public RunReport runProfiled(BatchConfig config) throws IOException {
    long startAll = System.nanoTime();
    int chunkSize = config.chunkSize() > 0 ? config.chunkSize() : DEFAULT_CHUNK_SIZE;
    int threads =
        config.threads() > 0
            ? config.threads()
            : StrictMath.max(1, Runtime.getRuntime().availableProcessors());

    long t0 = System.nanoTime();
    String inputSha = RunManifestWriter.sha256(config.inputCsv());
    long shaNanos = System.nanoTime() - t0;

    PriceResult[] results = new PriceResult[chunkSize];
    long[] counts = new long[3]; // [total, ok, error]
    long[] stageNanos = new long[3]; // [totalReadAndLoop, price, write]
    List<Long> chunkNanos = new ArrayList<>();
    Map<ErrorCode, Long> errorBreakdown = new EnumMap<>(ErrorCode.class);

    CsvBatchReader reader = new CsvBatchReader(config.columnMapper());
    ExecutorService pool = threads > 1 ? Executors.newFixedThreadPool(threads) : null;
    long streamStart = System.nanoTime();
    try (CsvBatchWriter writer = new CsvBatchWriter(config.outputCsv())) {
      reader.streamChunks(
          config.inputCsv(),
          chunkSize,
          (chunk, count, startRowIndex) -> {
            long cStart = System.nanoTime();
            long pStart = System.nanoTime();
            priceChunk(
                chunk,
                results,
                count,
                config.valuationDate(),
                config.settlementLag(),
                threads,
                pool);
            long pEnd = System.nanoTime();
            stageNanos[1] += (pEnd - pStart);

            long wStart = System.nanoTime();
            writer.writeChunk(chunk, results, count, startRowIndex);
            tallyCounts(results, count, counts, errorBreakdown);
            long wEnd = System.nanoTime();
            stageNanos[2] += (wEnd - wStart);

            chunkNanos.add(wEnd - cStart);
          });
    } finally {
      if (pool != null) {
        pool.shutdownNow();
      }
    }
    long streamTotal = System.nanoTime() - streamStart;
    stageNanos[0] = StrictMath.max(0L, streamTotal - stageNanos[1] - stageNanos[2]);

    long outShaStart = System.nanoTime();
    String outputSha = RunManifestWriter.sha256(config.outputCsv());
    shaNanos += System.nanoTime() - outShaStart;

    RunManifest manifest =
        new RunManifest(
            ENGINE_VERSION,
            config.valuationDate().toString(),
            config.settlementLag(),
            chunkSize,
            threads,
            OutputRounding.policySummary(),
            config.calendarId(),
            config.inputCsv().toString().replace('\\', '/'),
            inputSha,
            config.outputCsv().toString().replace('\\', '/'),
            outputSha,
            counts[0],
            counts[1],
            counts[2],
            errorBreakdown);
    if (config.manifestJson() != null) {
      RunManifestWriter.write(config.manifestJson(), manifest);
    }
    long totalNanos = System.nanoTime() - startAll;
    return new RunReport(
        manifest,
        totalNanos,
        shaNanos,
        stageNanos[0],
        stageNanos[1],
        stageNanos[2],
        List.copyOf(chunkNanos));
  }

  private void priceChunk(
      RawBondInput[] chunk,
      PriceResult[] results,
      int count,
      LocalDate valuationDate,
      int settlementLag,
      int threads,
      ExecutorService pool) {
    if (pool == null || threads <= 1 || count < 128) {
      priceRange(chunk, results, 0, count, valuationDate, settlementLag);
      return;
    }
    int workers = StrictMath.min(threads, count);
    int slice = (count + workers - 1) / workers;
    List<Future<?>> futures = new ArrayList<>(workers);
    for (int start = 0; start < count; start += slice) {
      int from = start;
      int to = StrictMath.min(count, start + slice);
      futures.add(
          pool.submit(() -> priceRange(chunk, results, from, to, valuationDate, settlementLag)));
    }
    awaitAll(futures);
  }

  private void priceRange(
      RawBondInput[] chunk,
      PriceResult[] results,
      int from,
      int to,
      LocalDate valuationDate,
      int settlementLag) {
    // Disjoint index ranges allow lock-free, order-preserving parallel writes into results[i].
    for (int i = from; i < to; i++) {
      results[i] = pricingService.price(chunk[i], valuationDate, settlementLag);
    }
  }

  private static void awaitAll(List<Future<?>> futures) {
    for (int i = 0; i < futures.size(); i++) {
      try {
        futures.get(i).get();
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Batch pricing interrupted", ex);
      } catch (ExecutionException ex) {
        throw new IllegalStateException("Batch worker failed", ex.getCause());
      }
    }
  }

  private static void tallyCounts(
      PriceResult[] results, int count, long[] counts, Map<ErrorCode, Long> errorBreakdown) {
    counts[0] += count;
    for (int i = 0; i < count; i++) {
      PriceResult res = results[i];
      if (res instanceof PriceResult.Ok) {
        counts[1]++;
      } else {
        counts[2]++;
        ErrorCode code = ((PriceResult.Err) res).errorCode();
        errorBreakdown.merge(code, 1L, Long::sum);
      }
    }
  }
}
