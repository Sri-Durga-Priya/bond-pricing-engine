package com.yubi.bondengine.adapters.out.json;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yubi.bondengine.domain.demand.OrderBook;
import com.yubi.bondengine.domain.demand.OrderLevel;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Jackson adapter reading order-book snapshots from {@code market_quotes.json}. */
public final class MarketQuotesReader {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** JSON wrapper matching {@code data/sample/market_quotes.json}. */
  public record MarketQuotesFile(String valuationDate, List<QuoteBookDto> books) {}

  /** Single bond quote + order-book depth entry. */
  public record QuoteBookDto(
      String isin, double midCleanPrice, List<LevelDto> bids, List<LevelDto> asks) {}

  /** Price/quantity level DTO. */
  public record LevelDto(double price, double quantity) {}

  /** Reads {@code jsonPath} and converts entries into domain {@link OrderBook} snapshots. */
  public List<OrderBook> loadOrderBooks(Path jsonPath) throws IOException {
    MarketQuotesFile file = MAPPER.readValue(jsonPath.toFile(), MarketQuotesFile.class);
    if (file == null || file.books() == null) {
      return List.of();
    }
    return file.books().stream()
        .map(dto -> new OrderBook(dto.isin(), toLevels(dto.bids()), toLevels(dto.asks())))
        .toList();
  }

  private static List<OrderLevel> toLevels(List<LevelDto> dtos) {
    if (dtos == null) {
      return List.of();
    }
    return dtos.stream().map(d -> new OrderLevel(d.price(), d.quantity())).toList();
  }
}
