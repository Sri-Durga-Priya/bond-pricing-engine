import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Random;

/**
 * Standalone Java synthetic bond CSV generator with a fixed seed for 1M-bond benchmarks.
 *
 * <p>Run via: {@code java data/generator/SyntheticBondGenerator.java 1000000 target/bench_1m.csv}
 */
public final class SyntheticBondGenerator {

    private static final long DEFAULT_SEED = 20261205L;
    private static final String HEADER =
            "isin,issue_date,maturity_date,face_value,coupon_type,coupon_rate,frequency,"
                    + "day_count,roll_convention,calendar_id,stub_type,currency,"
                    + "discount_curve_id,spread_curve_id,quote_type,quote_value\n";

    private static final String[] DAY_COUNTS = {
        "ACT/365", "ACT/360", "30/360", "30E/360", "ACT/ACT ISDA"
    };
    private static final int[] FREQUENCIES = {1, 2, 4, 12};
    private static final String[] ROLLS = {
        "MODIFIED_FOLLOWING", "FOLLOWING", "PRECEDING", "UNADJUSTED"
    };
    private static final String[] STUBS = {"NONE", "SHORT_FRONT", "LONG_FRONT", "SHORT_BACK"};

    private SyntheticBondGenerator() {}

    public static void main(String[] args) throws IOException {
        int rows = args.length >= 1 ? Integer.parseInt(args[0]) : 1_000_000;
        Path outPath = args.length >= 2 ? Path.of(args[1]) : Path.of("target/bench_1m.csv");
        long seed = args.length >= 3 ? Long.parseLong(args[2]) : DEFAULT_SEED;

        long startNs = System.nanoTime();
        generate(rows, outPath, seed);
        double elapsedSec = (System.nanoTime() - startNs) / 1_000_000_000.0;
        System.out.printf(
                Locale.ROOT,
                "Generated %d synthetic bonds (seed=%d) to %s in %.2f s%n",
                rows,
                seed,
                outPath,
                elapsedSec);
    }

    public static void generate(int rows, Path outPath, long seed) throws IOException {
        Path parent = outPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Random rng = new Random(seed);
        LocalDate baseIssue = LocalDate.of(2022, 1, 15);
        StringBuilder sb = new StringBuilder(256);

        try (BufferedWriter writer =
                Files.newBufferedWriter(outPath, StandardCharsets.UTF_8)) {
            writer.write(HEADER);
            for (int i = 0; i < rows; i++) {
                LocalDate issue = baseIssue.plusDays(rng.nextInt(1095));
                int tenorYears = 2 + rng.nextInt(15);
                LocalDate maturity = issue.plusYears(tenorYears);
                boolean zeroCoupon = rng.nextInt(10) == 0;
                String couponType = zeroCoupon ? "ZERO_COUPON" : "FIXED";
                double couponRate = zeroCoupon ? 0.0 : (0.05 + rng.nextInt(700) / 10_000.0);
                int freq = FREQUENCIES[rng.nextInt(FREQUENCIES.length)];
                String dc = DAY_COUNTS[rng.nextInt(DAY_COUNTS.length)];
                String roll = ROLLS[rng.nextInt(ROLLS.length)];
                String stub = STUBS[rng.nextInt(STUBS.length)];
                boolean priceQuote = rng.nextInt(10) < 3; // 70% YIELD, 30% CLEAN_PRICE
                String quoteType = priceQuote ? "CLEAN_PRICE" : "YIELD";
                double quoteVal =
                        priceQuote
                                ? (92.0 + rng.nextInt(1600) / 100.0)
                                : (0.04 + rng.nextInt(900) / 10_000.0);

                sb.setLength(0);
                sb.append("INE")
                        .append(String.format(Locale.ROOT, "%09d", i))
                        .append(',')
                        .append(issue)
                        .append(',')
                        .append(maturity)
                        .append(",1000,")
                        .append(couponType)
                        .append(',')
                        .append(String.format(Locale.ROOT, "%.4f", couponRate))
                        .append(',')
                        .append(freq)
                        .append(',')
                        .append(dc)
                        .append(',')
                        .append(roll)
                        .append(",IN_MUMBAI,")
                        .append(stub)
                        .append(",INR,,,")
                        .append(quoteType)
                        .append(',')
                        .append(String.format(Locale.ROOT, "%.4f", quoteVal))
                        .append('\n');
                writer.write(sb.toString());
            }
        }
    }
}
