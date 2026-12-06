package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.adapters.in.cli.BondEngineCli;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.CsvHolidayCalendarLoader;
import com.yubi.bondengine.adapters.out.csv.OutputRounding;
import com.yubi.bondengine.adapters.out.json.RunManifest;
import com.yubi.bondengine.adapters.out.memory.InMemoryHolidayCalendarRepository;
import com.yubi.bondengine.application.BatchJobService;
import com.yubi.bondengine.application.BatchJobService.BatchConfig;
import com.yubi.bondengine.application.PricingService;
import com.yubi.bondengine.application.ScheduleCache;
import com.yubi.bondengine.domain.model.ErrorCode;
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
import picocli.CommandLine;

/**
 * Integration tests for {@link BatchJobService}, {@link OutputRounding}, and {@link BondEngineCli}.
 */
class BatchJobServiceTest {

  @Test
  void parallelChunkedRunMatchesSingleThreadByteForByteAndPreservesInputOrder(@TempDir Path tempDir)
      throws IOException {
    Path input = tempDir.resolve("batch.csv");
    List<String> lines = new ArrayList<>();
    lines.add(
        "isin,issue_date,maturity_date,face_value,coupon_type,coupon_rate,frequency,day_count,roll_convention,calendar_id,stub_type,currency,quote_type,quote_value");
    for (int i = 0; i < 300; i++) {
      if (i % 10 == 3) {
        // Bad date row
        lines.add(
            "BAD"
                + i
                + ",2024-02-30,2029-01-15,1000,FIXED,0.08,2,ACT/365,UNADJUSTED,IN_MUMBAI,NONE,INR,YIELD,0.08");
      } else if (i % 10 == 7) {
        // Matured row
        lines.add(
            "MAT"
                + i
                + ",2020-01-15,2025-01-15,1000,FIXED,0.08,2,ACT/365,UNADJUSTED,IN_MUMBAI,NONE,INR,YIELD,0.08");
      } else {
        double y = 0.06 + (i % 5) * 0.01;
        lines.add(
            "INE"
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
    PricingService pricingService =
        new PricingService(
            repo, new BondValidator(), new Pricer(new ScheduleCache(new ScheduleGenerator())));
    BatchJobService batchService = new BatchJobService(pricingService);

    Path out1 = tempDir.resolve("out_t1.csv");
    Path man1 = tempDir.resolve("man_t1.json");
    RunManifest m1 =
        batchService.run(
            new BatchConfig(
                input,
                out1,
                man1,
                "IN_MUMBAI",
                LocalDate.of(2026, 3, 16),
                1,
                64,
                1,
                new ColumnMapper()));

    Path out4 = tempDir.resolve("out_t4.csv");
    Path man4 = tempDir.resolve("man_t4.json");
    RunManifest m4 =
        batchService.run(
            new BatchConfig(
                input,
                out4,
                man4,
                "IN_MUMBAI",
                LocalDate.of(2026, 3, 16),
                1,
                64,
                4,
                new ColumnMapper()));

    assertEquals(300L, m1.totalRows());
    assertEquals(240L, m1.okCount());
    assertEquals(60L, m1.errorCount());
    assertEquals(30L, m1.errorBreakdown().get(ErrorCode.BAD_DATE));
    assertEquals(30L, m1.errorBreakdown().get(ErrorCode.MATURED));
    assertEquals(m1.inputSha256(), m4.inputSha256());
    assertEquals(m1.outputSha256(), m4.outputSha256());
    assertArrayEquals(Files.readAllBytes(out1), Files.readAllBytes(out4));
  }

  @Test
  void cliRunsSampleBatchAndOutputRoundingFormatsCleanly(@TempDir Path tempDir) throws IOException {
    assertEquals("0.000000", OutputRounding.formatPrice(-0.0));
    assertEquals("94.924308", OutputRounding.formatPrice(94.92430793273255));
    assertEquals("0.08500000", OutputRounding.formatYield(0.085));

    Path out = tempDir.resolve("sample_out.csv");
    Path man = tempDir.resolve("sample_manifest.json");
    int exit =
        new CommandLine(new BondEngineCli())
            .execute(
                "price-batch",
                "--input",
                "data/sample/bond_master.csv",
                "--output",
                out.toString(),
                "--manifest",
                man.toString(),
                "--calendar",
                "data/sample/holidays_IN_MUMBAI.csv",
                "--valuation-date",
                "2026-03-16");

    assertEquals(0, exit);
    assertTrue(Files.exists(out));
    assertTrue(Files.exists(man));
    String manifestJson = Files.readString(man);
    assertTrue(manifestJson.contains("\"totalRows\" : 12"));
    assertTrue(manifestJson.contains("\"okCount\" : 10"));
    assertTrue(manifestJson.contains("\"errorCount\" : 2"));
  }
}
