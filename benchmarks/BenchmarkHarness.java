import com.sun.management.OperatingSystemMXBean;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.CsvHolidayCalendarLoader;
import com.yubi.bondengine.adapters.out.memory.InMemoryHolidayCalendarRepository;
import com.yubi.bondengine.application.BatchJobService;
import com.yubi.bondengine.application.BatchJobService.BatchConfig;
import com.yubi.bondengine.application.BatchJobService.RunReport;
import com.yubi.bondengine.application.PricingService;
import com.yubi.bondengine.application.ScheduleCache;
import com.yubi.bondengine.domain.pricing.Pricer;
import com.yubi.bondengine.domain.schedule.ScheduleGenerator;
import com.yubi.bondengine.domain.validation.BondValidator;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Phase 8 benchmark harness measuring 1M-bond throughput, p50/p99 chunk latency, stage breakdown,
 * peak heap memory, and machine specifications.
 *
 * <p>Run via: {@code java -cp target/bond-engine.jar benchmarks/BenchmarkHarness.java
 * target/bench_1m.csv}
 */
public final class BenchmarkHarness {

    private BenchmarkHarness() {}

    public static void main(String[] args) throws IOException {
        Path inputCsv = args.length >= 1 ? Path.of(args[0]) : Path.of("target/bench_1m.csv");
        Path outputCsv = Path.of("target/bench_results.csv");
        Path manifestJson = Path.of("target/bench_manifest.json");
        Path reportPath = Path.of("benchmarks/latest_benchmark.txt");

        InMemoryHolidayCalendarRepository repo = new InMemoryHolidayCalendarRepository();
        repo.save(
                new CsvHolidayCalendarLoader()
                        .load("IN_MUMBAI", Path.of("data/sample/holidays_IN_MUMBAI.csv")));

        // Warm up JIT on 10,000 rows (or first chunk) using a small warmup file if present.
        runSinglePass(repo, inputCsv, outputCsv, manifestJson, true);
        resetPeakMemory();

        RunReport report = runSinglePass(repo, inputCsv, outputCsv, manifestJson, false);
        long peakHeapBytes = readPeakHeapBytes();
        System.gc();
        long liveHeapBytes = readUsedHeapBytes();

        String summary = formatReport(report, peakHeapBytes, liveHeapBytes);
        System.out.println(summary);
        Files.createDirectories(reportPath.getParent());
        Files.writeString(reportPath, summary);
    }

    private static RunReport runSinglePass(
            InMemoryHolidayCalendarRepository repo,
            Path inputCsv,
            Path outputCsv,
            Path manifestJson,
            boolean warmup)
            throws IOException {
        ScheduleCache cache = new ScheduleCache(new ScheduleGenerator());
        PricingService pricing = new PricingService(repo, new BondValidator(), new Pricer(cache));
        BatchJobService batch = new BatchJobService(pricing);
        int chunkSize = warmup ? 10_000 : BatchJobService.DEFAULT_CHUNK_SIZE;
        Path out = warmup ? Path.of("target/bench_warmup_out.csv") : outputCsv;
        Path man = warmup ? null : manifestJson;
        if (warmup) {
            // Warmup on a 20k slice so JIT compiles hot loops before timed 1M measurement.
            Path warmIn = Path.of("target/bench_warmup_in.csv");
            try (var reader = Files.newBufferedReader(inputCsv);
                    var writer = Files.newBufferedWriter(warmIn)) {
                for (int i = 0; i <= 20_000; i++) {
                    String line = reader.readLine();
                    if (line == null) break;
                    writer.write(line);
                    writer.write('\n');
                }
            }
            return batch.runProfiled(
                    new BatchConfig(
                            warmIn,
                            out,
                            null,
                            "IN_MUMBAI",
                            LocalDate.of(2026, 3, 16),
                            1,
                            chunkSize,
                            0,
                            new ColumnMapper()));
        }
        return batch.runProfiled(
                new BatchConfig(
                        inputCsv,
                        out,
                        man,
                        "IN_MUMBAI",
                        LocalDate.of(2026, 3, 16),
                        1,
                        chunkSize,
                        0,
                        new ColumnMapper()));
    }

    private static String formatReport(RunReport r, long peakHeapBytes, long liveHeapBytes) {
        List<Long> sortedChunks = new ArrayList<>(r.chunkNanos());
        Collections.sort(sortedChunks);
        double totalSec = r.totalNanos() / 1_000_000_000.0;
        double bondsPerSec = r.manifest().totalRows() / totalSec;
        double p50Ms = percentile(sortedChunks, 0.50) / 1_000_000.0;
        double p99Ms = percentile(sortedChunks, 0.99) / 1_000_000.0;

        OperatingSystemMXBean os =
                (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        long ramMb = os.getTotalMemorySize() / (1024 * 1024);
        String cpu = System.getenv("PROCESSOR_IDENTIFIER");
        if (cpu == null || cpu.isBlank()) {
            cpu = System.getProperty("os.arch");
        }

        return String.format(
                Locale.ROOT,
                """
                === Bond Pricing Engine 1M Benchmark ===
                Machine Specs : OS=%s (%s), CPUs=%d, RAM=%d MB, CPU=%s, Java=%s
                Total Rows    : %d (ok=%d, err=%d), Threads=%d, ChunkSize=%d
                Total Time    : %.3f s
                Throughput    : %.0f bonds/sec
                Chunk Latency : p50=%.2f ms, p99=%.2f ms (%d chunks)
                Stage Breakdown:
                  Read+Parse  : %.3f s (%.1f%%)
                  Price+Solve : %.3f s (%.1f%%)
                  Format+Write: %.3f s (%.1f%%)
                  SHA-256     : %.3f s (%.1f%%)
                Peak Heap Used: %.1f MB (Live After GC: %.1f MB, Max Heap: %.1f MB)
                Output SHA-256: %s
                """,
                System.getProperty("os.name"),
                System.getProperty("os.arch"),
                Runtime.getRuntime().availableProcessors(),
                ramMb,
                cpu,
                System.getProperty("java.version"),
                r.manifest().totalRows(),
                r.manifest().okCount(),
                r.manifest().errorCount(),
                r.manifest().threads(),
                r.manifest().chunkSize(),
                totalSec,
                bondsPerSec,
                p50Ms,
                p99Ms,
                sortedChunks.size(),
                r.readNanos() / 1e9,
                100.0 * r.readNanos() / r.totalNanos(),
                r.priceNanos() / 1e9,
                100.0 * r.priceNanos() / r.totalNanos(),
                r.writeNanos() / 1e9,
                100.0 * r.writeNanos() / r.totalNanos(),
                r.shaNanos() / 1e9,
                100.0 * r.shaNanos() / r.totalNanos(),
                peakHeapBytes / (1024.0 * 1024.0),
                liveHeapBytes / (1024.0 * 1024.0),
                Runtime.getRuntime().maxMemory() / (1024.0 * 1024.0),
                r.manifest().outputSha256());
    }

    private static long readUsedHeapBytes() {
        var usage = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        return usage.getUsed();
    }

    private static long percentile(List<Long> sorted, double p) {
        if (sorted.isEmpty()) return 0L;
        int idx = (int) StrictMath.ceil(p * sorted.size()) - 1;
        idx = StrictMath.max(0, StrictMath.min(sorted.size() - 1, idx));
        return sorted.get(idx);
    }

    private static void resetPeakMemory() {
        System.gc();
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP) {
                pool.resetPeakUsage();
            }
        }
    }

    private static long readPeakHeapBytes() {
        long sum = 0L;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP && pool.getPeakUsage() != null) {
                sum += pool.getPeakUsage().getUsed();
            }
        }
        return sum;
    }
}
