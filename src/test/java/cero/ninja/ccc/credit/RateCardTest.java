package cero.ninja.ccc.credit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class RateCardTest {

    private final RateCard rateCard = new RateCard();

    @Test
    void computesGpt6AstraCreditsAtStandardRate() {
        RateCard.Credits credits = rateCard.compute(
                " GPT-6-Astra ",
                1_000_000L,
                200_000L,
                1_000_000L);

        assertEquals(200, credits.input());
        assertEquals(5, credits.cached());
        assertEquals(1250, credits.output());
        assertEquals(1455, credits.total());
    }

    @Test
    void computesGpt62AstraCredits() {
        RateCard.Credits credits = rateCard.compute(
                "gpt-6.2-astra",
                1_000_000L,
                800_000L,
                1_000_000L);

        assertEquals(40, credits.input());
        assertEquals(8, credits.cached());
        assertEquals(1000, credits.output());
        assertEquals(1048, credits.total());
    }

    @Test
    void computesGpt63AstraCredits() {
        RateCard.Credits credits = rateCard.compute(
                "gpt-6.3-astra",
                1_000_000L,
                800_000L,
                1_000_000L);

        assertEquals(40, credits.input());
        assertEquals(8, credits.cached());
        assertEquals(1000, credits.output());
        assertEquals(1048, credits.total());
    }

    @Test
    void mapsGpt62SolWithoutAffectingGpt6Models() {
        assertArrayEquals(new double[]{50, 2.5, 250}, rateCard.rateFor(" GPT-6.2-Sol "));
        assertArrayEquals(new double[]{250, 25, 1250}, rateCard.rateFor("gpt-6-astra"));
        assertArrayEquals(new double[]{50, 5, 250}, rateCard.rateFor("gpt-6-sol"));
    }

    @Test
    void mapsGpt6SolAndLuna() {
        assertArrayEquals(new double[]{50, 5, 250}, rateCard.rateFor("gpt-6-sol"));
        assertArrayEquals(new double[]{2.5, 0.25, 12.5}, rateCard.rateFor(" GPT-6-Luna "));
    }

    @Test
    void computesGpt61SolCreditsWithDiscountedCachedInput() {
        RateCard.Credits credits = rateCard.compute(
                "gpt-6.1-sol",
                1_000_000L,
                800_000L,
                1_000_000L);

        assertEquals(10, credits.input());
        assertEquals(2, credits.cached());
        assertEquals(250, credits.output());
        assertEquals(262, credits.total());
    }

    @Test
    void computesGpt61TerraCredits() {
        RateCard.Credits credits = rateCard.compute(
                "gpt-6.1-terra",
                1_000_000L,
                800_000L,
                1_000_000L);

        assertEquals(5, credits.input());
        assertEquals(1, credits.cached());
        assertEquals(125, credits.output());
        assertEquals(131, credits.total());
    }

    @Test
    void mapsGpt56AliasAndVariants() {
        assertArrayEquals(new double[]{125, 12.5, 750}, rateCard.rateFor("gpt-5.6"));
        assertArrayEquals(new double[]{125, 12.5, 750}, rateCard.rateFor("gpt-5.6-sol"));
        assertArrayEquals(new double[]{50, 5, 300}, rateCard.rateFor("gpt-5.6-terra"));
        assertArrayEquals(new double[]{5, 0.5, 30}, rateCard.rateFor("gpt-5.6-luna"));
    }

    @Test
    void fallsBackToGpt6SolRates() {
        assertArrayEquals(new double[]{50, 5, 250}, rateCard.rateFor(null));
        assertArrayEquals(new double[]{50, 5, 250}, rateCard.rateFor("future-model"));
    }

    @Test
    void mapsCodexSparkToNoPublishedCreditRate() {
        assertArrayEquals(new double[]{0, 0, 0}, rateCard.rateFor("gpt-5.3-codex-spark"));
    }

    @Test
    void mapsGptImage2NamesToImageRates() {
        double[] imageRates = {200, 50, 750};
        assertArrayEquals(imageRates, rateCard.rateFor("gpt-image-2"));
        assertArrayEquals(imageRates, rateCard.rateFor("GPT-Image-2.0"));
        assertArrayEquals(imageRates, rateCard.rateFor("gpt-image-2-2026-04-21"));
    }

    @Test
    void computesGptImage2CreditsWithoutUsingUnknownModelFallback() {
        RateCard.Credits credits = rateCard.compute(
                "gpt-image-2",
                1_000_000L,
                200_000L,
                1_000_000L);

        assertEquals(160, credits.input());
        assertEquals(10, credits.cached());
        assertEquals(750, credits.output());
        assertEquals(920, credits.total());
    }
}
