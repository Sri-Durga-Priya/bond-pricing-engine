package com.yubi.bondengine.domain.demand;

import com.yubi.bondengine.domain.demand.ElasticityResult.ArcSegment;
import com.yubi.bondengine.domain.demand.ElasticityResult.Reason;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.TreeMap;

/**
 * Assumption-based price elasticity of demand estimator over visible order-book depth.
 *
 * <p>Builds cumulative bid demand {@code Q(P)} from highest bid price downward, computes midpoint
 * arc elasticity {@code E = ((Q2 - Q1) / avg(Q)) / ((P2 - P1) / avg(P))} between adjacent price
 * levels, and fits log-log OLS regression {@code ln Q = a - e * ln P} with {@code R^2}.
 */
public final class ElasticityModel {

  private ElasticityModel() {}

  /**
   * Computes midpoint arc elasticity between two price/quantity points. Returns empty when either
   * point is non-positive, {@code p1 == p2}, or {@code avg(Q) == 0}.
   */
  public static OptionalDouble arcElasticity(double p1, double q1, double p2, double q2) {
    if (!Double.isFinite(p1)
        || !Double.isFinite(q1)
        || !Double.isFinite(p2)
        || !Double.isFinite(q2)) {
      return OptionalDouble.empty();
    }
    if (p1 <= 0.0 || p2 <= 0.0 || q1 <= 0.0 || q2 <= 0.0) {
      return OptionalDouble.empty();
    }
    double avgQ = 0.5 * (q1 + q2);
    double avgP = 0.5 * (p1 + p2);
    double pctQ = (q2 - q1) / avgQ;
    double pctP = (p2 - p1) / avgP;
    if (pctP == 0.0) {
      return OptionalDouble.empty();
    }
    return OptionalDouble.of(pctQ / pctP);
  }

  /** Estimates arc elasticities and log-log regression elasticity for an {@link OrderBook}. */
  public static ElasticityResult analyze(OrderBook book) {
    if (book == null || book.bids().isEmpty()) {
      String id = book == null ? "" : book.isin();
      return unavailable(id, Reason.EMPTY_BOOK, "bid book is empty");
    }
    String isin = book.isin() == null ? "" : book.isin();

    // Validate prices/quantities first, aggregate duplicate bid prices, and find best bid/ask.
    TreeMap<Double, Double> bidQtyByPrice = new TreeMap<>(Comparator.reverseOrder());
    double bestBid = Double.NEGATIVE_INFINITY;
    boolean sawZeroQty = false;
    for (int i = 0; i < book.bids().size(); i++) {
      OrderLevel lvl = book.bids().get(i);
      if (!Double.isFinite(lvl.price())
          || !Double.isFinite(lvl.quantity())
          || lvl.price() <= 0.0
          || lvl.quantity() < 0.0) {
        return unavailable(isin, Reason.INVALID_INPUT, "invalid bid level at index " + i);
      }
      if (lvl.quantity() == 0.0) {
        sawZeroQty = true;
        continue;
      }
      if (lvl.price() > bestBid) {
        bestBid = lvl.price();
      }
      bidQtyByPrice.merge(lvl.price(), lvl.quantity(), Double::sum);
    }

    if (bidQtyByPrice.isEmpty()) {
      return unavailable(
          isin,
          sawZeroQty ? Reason.ZERO_QUANTITY : Reason.EMPTY_BOOK,
          "no positive-quantity bid levels");
    }

    for (int i = 0; i < book.asks().size(); i++) {
      OrderLevel ask = book.asks().get(i);
      if (!Double.isFinite(ask.price())
          || !Double.isFinite(ask.quantity())
          || ask.price() <= 0.0
          || ask.quantity() < 0.0) {
        return unavailable(isin, Reason.INVALID_INPUT, "invalid ask level at index " + i);
      }
      if (ask.quantity() > 0.0 && bestBid >= ask.price()) {
        return unavailable(
            isin, Reason.CROSSED_BOOK, "bestBid " + bestBid + " >= bestAsk " + ask.price());
      }
    }

    if (bidQtyByPrice.size() < 2) {
      return unavailable(isin, Reason.SINGLE_LEVEL, "need at least 2 distinct price levels");
    }

    int n = bidQtyByPrice.size();
    double[] prices = new double[n];
    double[] cumQty = new double[n];
    double runningQty = 0.0;
    int idx = 0;
    for (Map.Entry<Double, Double> entry : bidQtyByPrice.entrySet()) {
      prices[idx] = entry.getKey();
      runningQty += entry.getValue();
      cumQty[idx] = runningQty;
      idx++;
    }

    List<ArcSegment> segments = new ArrayList<>(n - 1);
    double arcSum = 0.0;
    for (int i = 0; i < n - 1; i++) {
      double arc = arcElasticity(prices[i], cumQty[i], prices[i + 1], cumQty[i + 1]).orElse(0.0);
      segments.add(new ArcSegment(prices[i], cumQty[i], prices[i + 1], cumQty[i + 1], arc));
      arcSum += arc;
    }
    double avgArc = arcSum / segments.size();

    double[] regression = fitLogLogRegression(prices, cumQty);
    return new ElasticityResult.Ok(
        isin,
        List.copyOf(segments),
        avgArc,
        regression[0],
        regression[1],
        regression[2],
        ElasticityResult.ASSUMPTION_NOTICE);
  }

  /** Fits {@code ln Q = a - e * ln P} via ordinary least squares, returning {@code [a, e, R^2]}. */
  private static double[] fitLogLogRegression(double[] prices, double[] cumQty) {
    int n = prices.length;
    double sumX = 0.0;
    double sumY = 0.0;
    double[] xs = new double[n];
    double[] ys = new double[n];
    for (int i = 0; i < n; i++) {
      xs[i] = StrictMath.log(prices[i]);
      ys[i] = StrictMath.log(cumQty[i]);
      sumX += xs[i];
      sumY += ys[i];
    }
    double meanX = sumX / n;
    double meanY = sumY / n;

    double sxx = 0.0;
    double syy = 0.0;
    double sxy = 0.0;
    for (int i = 0; i < n; i++) {
      double dx = xs[i] - meanX;
      double dy = ys[i] - meanY;
      sxx += dx * dx;
      syy += dy * dy;
      sxy += dx * dy;
    }
    if (sxx == 0.0) {
      return new double[] {meanY, 0.0, 0.0};
    }
    double slope = sxy / sxx;
    double elasticityE = -slope; // ln Q = a - e * ln P
    double interceptA = meanY - slope * meanX;
    double rSquared = (syy == 0.0) ? 1.0 : (sxy * sxy) / (sxx * syy);
    return new double[] {interceptA, elasticityE, rSquared};
  }

  private static ElasticityResult.Unavailable unavailable(
      String isin, Reason reason, String detail) {
    return new ElasticityResult.Unavailable(
        isin, reason, detail, ElasticityResult.ASSUMPTION_NOTICE);
  }
}
