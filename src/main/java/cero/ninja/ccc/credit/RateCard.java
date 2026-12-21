package cero.ninja.ccc.credit;

import jakarta.enterprise.context.ApplicationScoped;

import java.util.Map;

/**
 * OpenAI Codex rate card — credits per 1M tokens as {input, cached, output}.
 * Verified 2026-12-21 against https://learn.chatgpt.com/docs/pricing — it changes.
 *
 * <p>One request's credits are additive over three components:
 * <pre>
 *   uncached_input = max(0, input_tokens - cached_tokens) * input_rate  / 1e6
 *   cached_input   = cached_tokens                        * cached_rate / 1e6
 *   output         = output_tokens                        * output_rate / 1e6
 * </pre>
 * i.e. {@code input_token_count} is the full input (cached is a subset of it).
 *
 * <p>Credits are always computed at the standard rate. The Fast/priority service
 * tier is not surcharged: OTLP completion rows do not carry a reliable per-turn
 * service tier (see {@code dev_docs/codex-data-model.md}), so there is no
 * trustworthy signal to drive a surcharge.
 */
@ApplicationScoped
public class RateCard {

    private static final Map<String, double[]> RATES = Map.ofEntries(
            Map.entry("gpt-6.3-astra", new double[]{200, 10, 1000}),
            Map.entry("gpt-6.2-astra", new double[]{200, 10, 1000}),
            Map.entry("gpt-6-astra", new double[]{250, 25, 1250}),
            Map.entry("gpt-6.2-sol", new double[]{50, 2.5, 250}),
            Map.entry("gpt-6.1-sol", new double[]{50, 2.5, 250}),
            Map.entry("gpt-6.1-terra", new double[]{25, 1.25, 125}),
            Map.entry("gpt-6-sol", new double[]{50, 5, 250}),
            Map.entry("gpt-6-luna", new double[]{2.5, 0.25, 12.5}),
            // Sol promotional pricing (100 / 10 / 500) ran at least through
            // 2026-11-21 and has ended.
            Map.entry("gpt-5.6", new double[]{125, 12.5, 750}),
            Map.entry("gpt-5.6-sol", new double[]{125, 12.5, 750}),
            Map.entry("gpt-5.6-terra", new double[]{50, 5, 300}),
            Map.entry("gpt-5.6-luna", new double[]{5, 0.5, 30}),
            Map.entry("gpt-5.5", new double[]{125, 12.5, 750}),
            Map.entry("gpt-5.4", new double[]{62.5, 6.25, 375}),
            Map.entry("gpt-5.4-mini", new double[]{18.75, 1.875, 113}),
            // Research preview with separate usage limits; no per-token credit rate is published.
            Map.entry("gpt-5.3-codex-spark", new double[]{0, 0, 0}),
            Map.entry("gpt-5.3-codex", new double[]{43.75, 4.375, 350}),
            Map.entry("gpt-5.2", new double[]{43.75, 4.375, 350}),
            // Codex OTLP completion rows do not distinguish image and text tokens.
            // Use the image rate so mixed input is estimated at the published upper bound.
            Map.entry("gpt-image-2", new double[]{200, 50, 750}),
            Map.entry("gpt-image-2.0", new double[]{200, 50, 750}),
            Map.entry("gpt-image-2-2026-04-21", new double[]{200, 50, 750})
    );

    // Unrecognized model is billed at the GPT-6 Sol rate.
    private static final double[] FALLBACK = RATES.get("gpt-6-sol");

    public double[] rateFor(String model) {
        if (model == null) {
            return FALLBACK;
        }
        return RATES.getOrDefault(model.strip().toLowerCase(), FALLBACK);
    }

    public Credits compute(String model, Long inputTokens, Long cachedTokens, Long outputTokens) {
        double[] r = rateFor(model);
        long input = inputTokens == null ? 0 : inputTokens;
        long cached = cachedTokens == null ? 0 : cachedTokens;
        long output = outputTokens == null ? 0 : outputTokens;
        long uncached = Math.max(0, input - cached);

        double inputCredits = uncached * r[0] / 1_000_000.0;
        double cachedCredits = cached * r[1] / 1_000_000.0;
        double outputCredits = output * r[2] / 1_000_000.0;
        return new Credits(inputCredits, cachedCredits, outputCredits,
                inputCredits + cachedCredits + outputCredits);
    }

    public record Credits(double input, double cached, double output, double total) {}
}
