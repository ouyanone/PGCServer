package com.shiyuan.chat;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

/** Dollar cost of a model call, from per-million-token prices held in configuration. */
public class ChatPricing {

    public record Price(BigDecimal inputPerMTok, BigDecimal outputPerMTok) {}

    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000);

    private final Map<String, Price> prices;

    public ChatPricing(Map<String, Price> prices) {
        this.prices = Map.copyOf(prices);
    }

    /** Writing input to Claude's prompt cache costs a quarter more than plain input. */
    private static final BigDecimal CACHE_WRITE = new BigDecimal("1.25");
    /** Reading it back costs at most a tenth (less on newer models): rounded up, so the budget is never overspent. */
    private static final BigDecimal CACHE_READ = new BigDecimal("0.10");

    public BigDecimal cost(String model, long inputTokens, long outputTokens) {
        return cost(model, inputTokens, 0, 0, outputTokens);
    }

    /** @param inputTokens input that was neither written to nor read from the prompt cache */
    public BigDecimal cost(String model, long inputTokens, long cacheWriteTokens, long cacheReadTokens,
                           long outputTokens) {
        Price p = prices.get(model);
        if (p == null) {
            throw new IllegalStateException("no price configured for model " + model);
        }
        BigDecimal in = p.inputPerMTok().multiply(BigDecimal.valueOf(inputTokens)
                .add(CACHE_WRITE.multiply(BigDecimal.valueOf(cacheWriteTokens)))
                .add(CACHE_READ.multiply(BigDecimal.valueOf(cacheReadTokens))));
        BigDecimal out = p.outputPerMTok().multiply(BigDecimal.valueOf(outputTokens));
        return in.add(out).divide(MILLION, 6, RoundingMode.HALF_UP);
    }
}
