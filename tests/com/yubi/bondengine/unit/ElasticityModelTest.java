package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.adapters.out.json.MarketQuotesReader;
import com.yubi.bondengine.domain.demand.ElasticityModel;
import com.yubi.bondengine.domain.demand.ElasticityResult;
import com.yubi.bondengine.domain.demand.ElasticityResult.Reason;
import com.yubi.bondengine.domain.demand.OrderBook;
import com.yubi.bondengine.domain.demand.OrderLevel;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ElasticityModel}, {@link MarketQuotesReader}, and order-book edge cases.
 */
class ElasticityModelTest {

  private static final double EPS = 1e-11;

  @Test
  void computesHandCalculatedArcElasticityAndExactPowerLawLogLogRegression() {
    // Two levels: (100, 100) and (90, 200) -> cumulative (100, 100) and (90, 300).
    // avg(Q) = 200, avg(P) = 95, (300-100)/200 = 1.0, (90-100)/95 = -10/95 -> E = -9.5.
    OrderBook twoLevel =
        new OrderBook(
            "TEST2",
            List.of(new OrderLevel(100.0, 100.0), new OrderLevel(90.0, 200.0)),
            List.of(new OrderLevel(101.0, 100.0)));
    ElasticityResult.Ok ok2 =
        assertInstanceOf(ElasticityResult.Ok.class, ElasticityModel.analyze(twoLevel));
    assertEquals(1, ok2.arcSegments().size());
    assertEquals(-9.5, ok2.arcSegments().get(0).arcElasticity(), EPS);
    assertEquals(-9.5, ok2.averageArcElasticity(), EPS);
    assertTrue(ok2.assumptionNotice().startsWith("ASSUMPTION_BASED"));

    // Exact power law Q(P) = 1_000_000 * P^(-2):
    // P=100 -> Q=100; P=50 -> Q=400 (add 300); P=25 -> Q=1600 (add 1200).
    OrderBook powerLaw =
        new OrderBook(
            "POWER2",
            List.of(
                new OrderLevel(25.0, 1200.0), // deliberately unsorted input
                new OrderLevel(100.0, 100.0),
                new OrderLevel(50.0, 300.0)),
            List.of());
    ElasticityResult.Ok okPower =
        assertInstanceOf(ElasticityResult.Ok.class, ElasticityModel.analyze(powerLaw));
    assertEquals(StrictMath.log(1_000_000.0), okPower.logLogIntercept(), EPS);
    assertEquals(2.0, okPower.logLogElasticity(), EPS);
    assertEquals(1.0, okPower.rSquared(), EPS);
  }

  @Test
  void handlesEmptySingleLevelZeroQuantityAndCrossedOrderBooks() {
    ElasticityResult empty = ElasticityModel.analyze(new OrderBook("E", List.of(), List.of()));
    assertEquals(
        Reason.EMPTY_BOOK, assertInstanceOf(ElasticityResult.Unavailable.class, empty).reason());

    // Two orders at the exact same price merge into a single price level.
    ElasticityResult single =
        ElasticityModel.analyze(
            new OrderBook(
                "S", List.of(new OrderLevel(99.5, 100.0), new OrderLevel(99.5, 250.0)), List.of()));
    assertEquals(
        Reason.SINGLE_LEVEL, assertInstanceOf(ElasticityResult.Unavailable.class, single).reason());

    ElasticityResult zeroQty =
        ElasticityModel.analyze(
            new OrderBook(
                "Z", List.of(new OrderLevel(99.5, 0.0), new OrderLevel(99.0, 0.0)), List.of()));
    assertEquals(
        Reason.ZERO_QUANTITY,
        assertInstanceOf(ElasticityResult.Unavailable.class, zeroQty).reason());
    assertTrue(ElasticityModel.arcElasticity(100.0, 0.0, 99.0, 100.0).isEmpty());
    assertTrue(ElasticityModel.arcElasticity(100.0, 100.0, 100.0, 200.0).isEmpty());

    ElasticityResult crossed =
        ElasticityModel.analyze(
            new OrderBook(
                "C",
                List.of(new OrderLevel(100.5, 100.0), new OrderLevel(99.5, 200.0)),
                List.of(new OrderLevel(100.0, 150.0))));
    ElasticityResult.Unavailable crossedUnavail =
        assertInstanceOf(ElasticityResult.Unavailable.class, crossed);
    assertEquals(Reason.CROSSED_BOOK, crossedUnavail.reason());
    assertTrue(crossedUnavail.assumptionNotice().startsWith("ASSUMPTION_BASED"));
  }

  @Test
  void loadsSampleMarketQuotesJsonAndEstimatesElasticity() throws IOException {
    MarketQuotesReader reader = new MarketQuotesReader();
    List<OrderBook> books = reader.loadOrderBooks(Path.of("data", "sample", "market_quotes.json"));

    assertEquals(2, books.size());
    for (OrderBook book : books) {
      ElasticityResult.Ok ok =
          assertInstanceOf(ElasticityResult.Ok.class, ElasticityModel.analyze(book));
      assertTrue(ok.averageArcElasticity() < 0.0);
      assertTrue(ok.logLogElasticity() > 0.0);
      assertTrue(ok.rSquared() >= 0.0 && ok.rSquared() <= 1.0 + 1e-12);
      assertTrue(ok.assumptionNotice().startsWith("ASSUMPTION_BASED"));
    }
  }
}
