package com.yubi.bondengine.e2e;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.Main;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.CsvHolidayCalendarLoader;
import com.yubi.bondengine.adapters.out.json.RunManifest;
import com.yubi.bondengine.adapters.out.memory.InMemoryHolidayCalendarRepository;
import com.yubi.bondengine.application.BatchJobService;
import com.yubi.bondengine.application.BatchJobService.BatchConfig;
import com.yubi.bondengine.application.PricingService;
import com.yubi.bondengine.application.ScheduleCache;
import com.yubi.bondengine.domain.pricing.Pricer;
import com.yubi.bondengine.domain.schedule.ScheduleGenerator;
import com.yubi.bondengine.domain.validation.BondValidator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** End-to-end batch tests: 30% garbage rows, cross-run determinism, and sample data execution. */
class BatchE2eAndDeterminismTest {

  @Test
  void handlesThirtyPercentGarbageRowsAndProducesIdenticalHashesAcrossRuns(@TempDir Path tempDir)
      throws IOException {
    Path input = tempDir.resolve("mixed_1000.csv");
    List<String> lines = new ArrayList<>(1001);
    lines.add(
        "isin,issue_date,maturity_date,face_value,coupon_type,coupon_rate,frequency,day_count,roll_convention,calendar_id,stub_type,currency,quote_type,quote_value");

    String[] garbageKinds = {
      ",2024-01-15,2029-01-15,1000,FIXED,0.08,2,ACT/365,UNADJUSTED,IN_MUMBAI,NONE,INR,YIELD,0.08",
      "G1,2024-02-30,2029-01-15,1000,FIXED,0.08,2,ACT/365,UNADJUSTED,IN_MUMBAI,NONE,INR,YIELD,0.08",
      "G2,2024-01-15,2029-01-15,abc,FIXED,0.08,2,ACT/365,UNADJUSTED,IN_MUMBAI,NONE,INR,YIELD,0.08",
      "G3,2024-01-15,2029-01-15,-500,FIXED,0.08,2,ACT/365,UNADJUSTED,IN_MUMBAI,NONE,INR,YIELD,0.08",
      "G4,2024-01-15,2029-01-15,1000,FIXED,-0.02,2,ACT/365,UNADJUSTED,IN_MUMBAI,NONE,INR,YIELD,0.08",
      "G5,2024-01-15,2029-01-15,1000,FIXED,0.08,3,ACT/365,UNADJUSTED,IN_MUMBAI,NONE,INR,YIELD,0.08",
      "G6,2024-01-15,2029-01-15,1000,FIXED,0.08,2,ACT/366,UNADJUSTED,IN_MUMBAI,NONE,INR,YIELD,0.08",
      "G7,2024-01-15,2029-01-15,1000,FIXED,0.08,2,ACT/365,UNADJUSTED,BAD_CAL,NONE,INR,YIELD,0.08",
      "G8,2020-01-15,2025-01-15,1000,FIXED,0.08,2,ACT/365,UNADJUSTED,IN_MUMBAI,NONE,INR,YIELD,0.08",
      "G9,2024-01-15,2029-01-15,1000,FIXED,0.08,2,ACT/365,UNADJUSTED,IN_MUMBAI,NONE,INR,CLEAN_PRICE,9999"
    };

    for (int i = 0; i < 1000; i++) {
      if (i % 10 < 3) {
        lines.add(garbageKinds[i % garbageKinds.length]);
      } else {
        double y = 0.05 + (i % 10) * 0.005;
        lines.add(
            "OK"
                + i
                + ",2024-01-15,2029-01-15,1000,FIXED,0.0825,2,ACT/365,MODIFIED_FOLLOWING,IN_MUMBAI,NONE,INR,YIELD,"
                + y);
      }
    }
    Files.write(input, lines);

    InMemoryHolidayCalendarRepository repo = new InMemoryHolidayCalendarRepository();
    repo.save(
        new CsvHolidayCalendarLoader()
            .load("IN_MUMBAI", Path.of("data", "sample", "holidays_IN_MUMBAI.csv")));
    BatchJobService svc =
        new BatchJobService(
            new PricingService(
                repo, new BondValidator(), new Pricer(new ScheduleCache(new ScheduleGenerator()))));

    Path outA = tempDir.resolve("runA.csv");
    Path manA = tempDir.resolve("manA.json");
    RunManifest runA =
        svc.run(
            new BatchConfig(
                input,
                outA,
                manA,
                "IN_MUMBAI",
                LocalDate.of(2026, 3, 16),
                1,
                200,
                1,
                new ColumnMapper()));

    Path outB = tempDir.resolve("runB.csv");
    Path manB = tempDir.resolve("manB.json");
    RunManifest runB =
        svc.run(
            new BatchConfig(
                input,
                outB,
                manB,
                "IN_MUMBAI",
                LocalDate.of(2026, 3, 16),
                1,
                200,
                8,
                new ColumnMapper()));

    assertEquals(1000L, runA.totalRows());
    assertEquals(700L, runA.okCount());
    assertEquals(300L, runA.errorCount());
    assertEquals(runA.inputSha256(), runB.inputSha256());
    assertEquals(runA.outputSha256(), runB.outputSha256());
    assertArrayEquals(Files.readAllBytes(outA), Files.readAllBytes(outB));
  }

  @Test
  void mainRunsEndToEndOnSampleDataWithZeroArgs() throws IOException {
    Main.main(new String[0]);
    Path results = Path.of("target", "sample_results.csv");
    Path manifest = Path.of("target", "sample_manifest.json");
    assertTrue(Files.exists(results));
    assertTrue(Files.exists(manifest));
    List<String> rows = Files.readAllLines(results);
    assertEquals(13, rows.size()); // header + 12 sample rows
    assertTrue(Files.readString(manifest).contains("\"okCount\" : 10"));
  }
}
