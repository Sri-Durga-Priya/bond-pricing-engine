package com.yubi.bondengine.domain.demand;

import java.util.List;
import java.util.Locale;

/** Immutable snapshot of bid (demand) and ask (supply) order-book depth for a bond. */
public record OrderBook(String isin, List<OrderLevel> bids, List<OrderLevel> asks) {

  public OrderBook {
    isin = isin == null ? null : isin.trim().toUpperCase(Locale.ROOT);
    bids = bids == null ? List.of() : List.copyOf(bids);
    asks = asks == null ? List.of() : List.copyOf(asks);
  }
}
