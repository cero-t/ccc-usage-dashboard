package cero.ninja.ccc.credit;

import jakarta.enterprise.context.ApplicationScoped;

/**
 * Claude API USD rate card per 1M tokens.
 *
 * <p>Cache writes are priced by cache lifetime. Claude Code v2.1.300 and later
 * reports the one-hour share of {@code cache_creation_tokens} as
 * {@code cache_creation_1h_tokens}; those tokens bill at the one-hour rate and
 * the rest at the five-minute rate. Records without that attribute, or with it
 * at zero, are priced entirely as five-minute writes.
 *
 * <p>Fast mode ({@code speed = "fast"} on the Claude Code {@code api_request}
 * event) bills every token category at {@link #FAST_MODE_MULTIPLIER}x the
 * standard rate on the models that support it; prompt caching multipliers
 * stack on top, so the whole rate row scales.
 *
 * <p>Claude Haiku 5.5 is priced by prompt length. A request's prompt length is
 * the sum of its uncached input, cache write and cache read tokens; a request
 * over {@link #HAIKU_5_5_LONG_PROMPT_THRESHOLD} tokens pays the higher row for
 * every token category, and each request is priced on its own.
 */
@ApplicationScoped
public class ClaudeRateCard {

    // {input, 5-minute cache write, 1-hour cache write, cache read, output}.
    // Fable 5.2 / 5.1 and Mythos 5.2 / 5.1 cache reads are 0.025x base input,
    // Opus 5.6 / 5.5 and Sonnet 5.6 / 5.5 0.05x (all others 0.1x).
    private static final Rates FABLE_5_2 = new Rates(8.0, 10.0, 16.0, 0.20, 40.0);
    private static final Rates FABLE_5_1 = new Rates(10.0, 12.50, 20.0, 0.25, 50.0);
    private static final Rates FABLE_5 = new Rates(10.0, 12.50, 20.0, 1.0, 50.0);
    private static final Rates OPUS_5_6_AND_5_5 = new Rates(4.0, 5.0, 8.0, 0.20, 20.0);
    private static final Rates OPUS_5_AND_4_LATEST = new Rates(5.0, 6.25, 10.0, 0.50, 25.0);
    private static final Rates OPUS_4_LEGACY = new Rates(15.0, 18.75, 30.0, 1.50, 75.0);
    private static final Rates SONNET_5_6_AND_5_5 = new Rates(2.0, 2.50, 4.0, 0.10, 10.0);
    // Launched as introductory pricing; made the standard price (the planned
    // 2026-09-01 increase to $3 / $15 was cancelled).
    private static final Rates SONNET_5 = new Rates(2.0, 2.50, 4.0, 0.20, 10.0);
    private static final Rates SONNET_4 = new Rates(3.0, 3.75, 6.0, 0.30, 15.0);
    static final long HAIKU_5_5_LONG_PROMPT_THRESHOLD = 100_000;
    private static final Rates HAIKU_5_5 = new Rates(0.10, 0.125, 0.20, 0.01, 0.50);
    private static final Rates HAIKU_5_5_LONG_PROMPT = new Rates(0.50, 0.625, 1.0, 0.05, 2.50);
    private static final Rates HAIKU_4_5 = new Rates(1.0, 1.25, 2.0, 0.10, 5.0);
    private static final Rates HAIKU_3_5 = new Rates(0.80, 1.0, 1.60, 0.08, 4.0);

    static final double FAST_MODE_MULTIPLIER = 2.0;

    public Costs compute(String model, Long inputTokens, Long cacheCreationTokens,
                         Long cacheReadTokens, Long outputTokens) {
        return compute(model, null, inputTokens, cacheCreationTokens, cacheReadTokens, outputTokens);
    }

    public Costs compute(String model, String speed, Long inputTokens, Long cacheCreationTokens,
                         Long cacheReadTokens, Long outputTokens) {
        return compute(model, speed, inputTokens, cacheCreationTokens, null, cacheReadTokens, outputTokens);
    }

    /**
     * {@code cacheCreation1hTokens} is the part of {@code cacheCreationTokens}
     * written with a one-hour lifetime. Whatever it does not cover is priced as
     * a five-minute write.
     */
    public Costs compute(String model, String speed, Long inputTokens, Long cacheCreationTokens,
                         Long cacheCreation1hTokens, Long cacheReadTokens, Long outputTokens) {
        long promptTokens = count(inputTokens) + count(cacheCreationTokens) + count(cacheReadTokens);
        Rates rates = rateFor(model, speed, promptTokens);
        long cacheCreation1h = Math.max(0, Math.min(count(cacheCreation1hTokens), count(cacheCreationTokens)));
        long cacheCreation5m = count(cacheCreationTokens) - cacheCreation1h;
        double input = usd(inputTokens, rates.inputPerMt());
        double cacheCreation = round(usd(cacheCreation5m, rates.cacheWrite5mPerMt())
                + usd(cacheCreation1h, rates.cacheWrite1hPerMt()));
        double cacheRead = usd(cacheReadTokens, rates.cacheReadPerMt());
        double output = usd(outputTokens, rates.outputPerMt());
        return new Costs(input, cacheCreation, cacheRead, output,
                round(input + cacheCreation + cacheRead + output));
    }

    public Rates rateFor(String model, String speed) {
        return rateFor(model, speed, 0);
    }

    public Rates rateFor(String model, String speed, long promptTokens) {
        Rates rates = isHaiku55(model) && promptTokens > HAIKU_5_5_LONG_PROMPT_THRESHOLD
                ? HAIKU_5_5_LONG_PROMPT
                : rateFor(model);
        return isFast(speed) && supportsFastMode(model) ? rates.times(FAST_MODE_MULTIPLIER) : rates;
    }

    /** Standard-speed rates; for Haiku 5.5 this is the short-prompt row. */
    public Rates rateFor(String model) {
        if (model == null || model.isBlank()) {
            return FABLE_5;
        }
        String m = model.strip().toLowerCase();
        if (isFable52(m)) {
            return FABLE_5_2;
        }
        if (m.contains("fable-5-1") || m.contains("fable-5.1")
                || m.contains("mythos-5-1") || m.contains("mythos-5.1")) {
            return FABLE_5_1;
        }
        if (m.contains("fable-5") || m.contains("mythos-5")) {
            return FABLE_5;
        }
        if (m.contains("opus-5-6") || m.contains("opus-5.6")
                || m.contains("opus-5-5") || m.contains("opus-5.5")) {
            return OPUS_5_6_AND_5_5;
        }
        if (m.contains("opus-5")
                || m.contains("opus-4-8") || m.contains("opus-4.8")
                || m.contains("opus-4-7") || m.contains("opus-4.7")
                || m.contains("opus-4-6") || m.contains("opus-4.6")
                || m.contains("opus-4-5") || m.contains("opus-4.5")) {
            return OPUS_5_AND_4_LATEST;
        }
        if (m.contains("opus-4-1") || m.contains("opus-4.1") || m.contains("opus-4")) {
            return OPUS_4_LEGACY;
        }
        if (m.contains("sonnet-5-6") || m.contains("sonnet-5.6")
                || m.contains("sonnet-5-5") || m.contains("sonnet-5.5")) {
            return SONNET_5_6_AND_5_5;
        }
        if (m.contains("sonnet-5")) {
            return SONNET_5;
        }
        if (m.contains("sonnet-4")) {
            return SONNET_4;
        }
        if (isHaiku55(m)) {
            return HAIKU_5_5;
        }
        if (m.contains("haiku-4-5") || m.contains("haiku-4.5")) {
            return HAIKU_4_5;
        }
        if (m.contains("haiku-3-5") || m.contains("haiku-3.5")) {
            return HAIKU_3_5;
        }
        return FABLE_5;
    }

    private static boolean isFable52(String model) {
        if (model == null) {
            return false;
        }
        String m = model.strip().toLowerCase();
        return m.contains("fable-5-2") || m.contains("fable-5.2")
                || m.contains("mythos-5-2") || m.contains("mythos-5.2");
    }

    private static boolean isHaiku55(String model) {
        if (model == null) {
            return false;
        }
        String m = model.strip().toLowerCase();
        return m.contains("haiku-5-5") || m.contains("haiku-5.5");
    }

    private static boolean isFast(String speed) {
        return speed != null && speed.strip().equalsIgnoreCase("fast");
    }

    // Fast mode runs on Fable 5.2, Mythos 5.2, Opus 5.6, Opus 5.5 and Opus 5
    // only. Opus 5.6 has it on Google Cloud but not on the Anthropic API, where
    // Claude Code runs it at standard speed. Opus 4.8 supported it until
    // 2026-11-30 and stays here for requests made before then; the API rejects
    // later ones. Opus 4.6 requests asking for fast mode run and bill at
    // standard speed.
    private static boolean supportsFastMode(String model) {
        if (model == null) {
            return false;
        }
        String m = model.strip().toLowerCase();
        return isFable52(m)
                || m.contains("opus-5") || m.contains("opus-4-8") || m.contains("opus-4.8");
    }

    private static long count(Long tokens) {
        return tokens == null ? 0 : tokens;
    }

    private static double usd(Long tokens, double usdPerMt) {
        return round(count(tokens) * usdPerMt / 1_000_000.0);
    }

    private static double round(double value) {
        return Math.round(value * 1_000_000.0) / 1_000_000.0;
    }

    public record Rates(double inputPerMt, double cacheWrite5mPerMt, double cacheWrite1hPerMt,
                        double cacheReadPerMt, double outputPerMt) {

        Rates times(double multiplier) {
            return new Rates(inputPerMt * multiplier, cacheWrite5mPerMt * multiplier,
                    cacheWrite1hPerMt * multiplier, cacheReadPerMt * multiplier,
                    outputPerMt * multiplier);
        }
    }

    public record Costs(double input, double cacheCreation, double cacheRead,
                        double output, double total) {}
}
