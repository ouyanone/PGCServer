package com.shiyuan.chat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import java.math.BigDecimal;

/**
 * What one question has cost so far. The caller owns it, so spend is recorded even when a
 * later step of the tool loop fails.
 */
public final class ChatUsage {

    private long inputTokens;
    private long outputTokens;
    private BigDecimal cost = BigDecimal.ZERO;
    private final List<String> tools = new ArrayList<>();

    public void add(long in, long out, BigDecimal stepCost) {
        inputTokens += in;
        outputTokens += out;
        cost = cost.add(stepCost);
    }

    public long inputTokens() { return inputTokens; }
    public long outputTokens() { return outputTokens; }
    public BigDecimal cost() { return cost; }

    /** A tool that ran for this question (the Spring AI assistant records them; agent eval, live check). */
    public void addTool(String name) { tools.add(name); }

    /** The tools that ran, in call order, repeats kept. */
    public List<String> toolNames() { return Collections.unmodifiableList(tools); }
}
