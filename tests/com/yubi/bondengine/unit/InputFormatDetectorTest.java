package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.adapters.in.CsvFileProfiler.FileKind;
import com.yubi.bondengine.adapters.in.InputFormatDetector;
import com.yubi.bondengine.adapters.in.InputFormatDetector.DetectedFormat;
import com.yubi.bondengine.adapters.in.InputFormatDetector.DetectionResult;
import com.yubi.bondengine.domain.model.ErrorCode;
import java.io.IOException;
import org.junit.jupiter.api.Test;

/** Unit tests for Step 3 {@link InputFormatDetector} across JSON, trade-sheet CSV, and CSV. */
class InputFormatDetectorTest {

  private final InputFormatDetector detector = new InputFormatDetector();

  @Test
  void detectsFlatJsonObjectJsonArrayAndNestedJsonSchemas() throws IOException {
    DetectionResult obj =
        detector.detect(
            """
            {
              "isin": "INE583D07695",
              "issueDate": "2024-01-15",
              "maturityDate": "2029-01-15",
              "couponRate": 0.0825
            }
            """);
    assertEquals(DetectedFormat.JSON_OBJECT, obj.format());
    assertEquals(1L, obj.recordCount());
    assertTrue(obj.validSyntax());
    assertNull(obj.error());
    assertTrue(obj.recognizedCanonicalFields().contains("isin"));

    DetectionResult arr =
        detector.detect(
            """
            [
              {"isin": "INE583D07695", "couponRate": 0.08},
              {"isin": "INE115A07OF5", "couponRate": 0.085}
            ]
            """);
    assertEquals(DetectedFormat.JSON_ARRAY, arr.format());
    assertEquals(2L, arr.recordCount());
    assertTrue(arr.validSyntax());

    DetectionResult nested =
        detector.detect(
            """
            {
              "valuationDate": "2026-12-04",
              "instruments": [
                {
                  "security": {"isin": "INE583D07695"},
                  "terms": {"issueDate": "2024-01-15", "couponRate": 0.10},
                  "quote": {"yield": 0.108834}
                }
              ]
            }
            """);
    assertEquals(DetectedFormat.NESTED_JSON, nested.format());
    assertEquals(1L, nested.recordCount());
    assertTrue(nested.discoveredFields().contains("instruments.terms.couponRate"));
    assertTrue(nested.recognizedCanonicalFields().contains("coupon_rate"));
  }

  @Test
  void detectsRealNseCbmTrdHeadersAndGenericRecognizedCsv() throws IOException {
    String realCbmTrd =
        """
        Trade Date,ISIN,Last Trade Price (in Rs.),Last Trade Value (Rs. in lacs),Total Trade Value (Rs. in lacs),Last Trade Yield (YTM) (Annualized) (%),Weighted Average Price  (Rs.),Weighted Average Yield (YTM) (%)
        04-Dec-26,INE583D07695 ,99.0687,4,151.2,11.25,99.3908,10.8834
        04-Dec-26,INE115A07OF5 ,98.756,280,3720,8.5,98.756,8.5
        04-Dec-26,INE033L07IY0 ,99.1065,2500,15000,8.62,99.1065,8.62
        """;
    DetectionResult tradeRes = detector.detect(realCbmTrd);
    assertEquals(DetectedFormat.TRADE_SHEET_CSV, tradeRes.format());
    assertEquals(FileKind.TRADE_REPORT, tradeRes.csvFileKind());
    assertEquals(3L, tradeRes.recordCount());
    assertTrue(tradeRes.recognizedCanonicalFields().contains("last_trade_yield"));
    assertTrue(tradeRes.recognizedCanonicalFields().contains("traded_value"));
    assertTrue(tradeRes.recognizedCanonicalFields().contains("quote_value"));

    String genericMaster =
        """
        isin,issue_date,maturity_date,face_value,coupon_type,coupon_rate,frequency,day_count
        INE583D07695,2024-01-15,2029-01-15,1000,FIXED,0.0825,2,ACT/365
        """;
    DetectionResult csvRes = detector.detect(genericMaster);
    assertEquals(DetectedFormat.GENERIC_CSV, csvRes.format());
    assertEquals(FileKind.BOND_MASTER, csvRes.csvFileKind());
    assertEquals(1L, csvRes.recordCount());
  }

  @Test
  void classifiesEmptyMalformedHtmlAndUnknownCsvWithoutGuessing() throws IOException {
    DetectionResult empty = detector.detect("   ");
    assertEquals(DetectedFormat.UNKNOWN, empty.format());
    assertFalse(empty.validSyntax());
    assertEquals(ErrorCode.MISSING_FIELD, empty.error().code());

    DetectionResult malformed = detector.detect("{\"isin\": \"INE1\",");
    assertEquals(DetectedFormat.UNKNOWN, malformed.format());
    assertFalse(malformed.validSyntax());
    assertEquals(ErrorCode.UNSUPPORTED_FORMAT, malformed.error().code());

    DetectionResult html = detector.detect("<html><body>Not CSV</body></html>");
    assertEquals(DetectedFormat.UNKNOWN, html.format());
    assertFalse(html.validSyntax());
    assertEquals(ErrorCode.UNSUPPORTED_FORMAT, html.error().code());

    DetectionResult unknownCsv = detector.detect("col_a,col_b,col_c\n1,2,3\n");
    assertEquals(DetectedFormat.UNKNOWN, unknownCsv.format());
    assertEquals(FileKind.UNKNOWN, unknownCsv.csvFileKind());
    assertEquals(1L, unknownCsv.recordCount());
    assertEquals(ErrorCode.UNSUPPORTED_FORMAT, unknownCsv.error().code());
  }
}
