package com.promptlab.models;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/** One immutable pricing version. Prices are per 1M tokens. */
public record Pricing(long id, long modelId, int version, BigDecimal inputPricePerMtok, BigDecimal outputPricePerMtok,
                      BigDecimal cachedInputPricePerMtok, Integer longContextThresholdTokens,
                      BigDecimal longInputPricePerMtok, BigDecimal longOutputPricePerMtok, String currency,
                      String sourceUrl, LocalDate verifiedOn, String notes, boolean active, OffsetDateTime createdAt,
                      String priceSource) {
    public Pricing(long id, long modelId, int version, BigDecimal inputPricePerMtok, BigDecimal outputPricePerMtok,
                   BigDecimal cachedInputPricePerMtok, Integer longContextThresholdTokens,
                   BigDecimal longInputPricePerMtok, BigDecimal longOutputPricePerMtok, String currency,
                   String sourceUrl, LocalDate verifiedOn, String notes, boolean active, OffsetDateTime createdAt) {
        this(id, modelId, version, inputPricePerMtok, outputPricePerMtok, cachedInputPricePerMtok, longContextThresholdTokens,
                longInputPricePerMtok, longOutputPricePerMtok, currency, sourceUrl, verifiedOn, notes, active, createdAt, "ADMIN");
    }
}
