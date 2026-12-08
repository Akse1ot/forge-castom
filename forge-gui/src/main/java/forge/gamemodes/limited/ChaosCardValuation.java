package forge.gamemodes.limited;

import forge.item.PaperCard;

/** Context-free evidence on the Chaos Draft scale. */
final class ChaosCardValuation {
    enum Confidence { RATED, DEMONSTRATED, APPROXIMATE, INSUFFICIENT }
    enum Coverage { NONE, COMPLETE, PARTIAL, UNRECOGNIZED }

    record Base(double value, String source, Confidence confidence, Coverage coverage) {
        Base(double value, String source, Confidence confidence) {
            this(value, source, confidence, confidence == Confidence.DEMONSTRATED ? Coverage.COMPLETE : null);
        }

        double comparisonValue() {
            if (confidence != Confidence.APPROXIMATE) {
                return value;
            }
            return value - (coverage == Coverage.UNRECOGNIZED ? 4 : coverage == Coverage.PARTIAL ? 2 : 0);
        }
    }

    static final Base UNKNOWN = new Base(30, "unrated", Confidence.INSUFFICIENT, Coverage.UNRECOGNIZED);

    private ChaosCardValuation() {}

    static Base rated(PaperCard card, ChaosRatings.Rating external) {
        if (external != null) {
            return new Base(external.value(), external.source(), Confidence.RATED);
        }
        // Read the exact edition directly. CardRanker also consults the active custom Limited format.
        Double rank = DraftRankCache.getRanking(card.getName(), card.getEdition());
        if (rank == null || !Double.isFinite(rank) || rank < 0 || rank > 1
                || ChaosRatings.isCustom(card) && !ChaosRatings.isCanonicalCustom(card)) {
            return null;
        }
        return new Base(calibrate(100 * (1 - rank)), "forge_rnk", Confidence.RATED);
    }

    static double calibrate(double nativeScore) {
        // Rounded monotone fit on shared official rankings, with a shallower slope below the median.
        return 48 + .25 * nativeScore + .50 * Math.max(0, nativeScore - 50);
    }
}
