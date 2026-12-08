package forge.gamemodes.limited;

import forge.card.ColorSet;
import forge.item.PaperCard;
import forge.item.PaperCardPredicates;
import forge.model.FModel;
import forge.util.IterableUtil;

import java.util.IdentityHashMap;
import java.util.List;

/**
 * Uses Chaos valuations for the selection order of an AI Limited deck.
 */
public final class FullChaosBoosterDeckBuilder extends BoosterDeckBuilder {
    private final ChaosDraftEvaluator evaluator;

    public FullChaosBoosterDeckBuilder(final List<PaperCard> cards, final DeckColors deckColors) {
        this(cards, deckColors, FullChaosDraftPicker.deckEvaluator(List.copyOf(cards), deckColors, null));
    }

    FullChaosBoosterDeckBuilder(List<PaperCard> cards, DeckColors deckColors, ChaosDraftEvaluator evaluator) {
        super(cards, deckColors);
        this.evaluator = evaluator;
    }

    private void rank(final List<PaperCard> cards) {
        final var scores = new IdentityHashMap<PaperCard, Double>();
        cards.forEach(card -> scores.computeIfAbsent(card, this::score));
        // Java's stable sort preserves Forge's original order on ties.
        cards.sort((left, right) -> Double.compare(scores.get(right), scores.get(left)));
    }

    private double score(final PaperCard card) {
        return evaluator.poolValue(card, evaluator.strength(card));
    }

    @Override
    protected void addManaCurveCreatures(final Iterable<PaperCard> creatures, final int num) {
        // Avoid the native 16-creature opening quota monopolizing the 22 spell slots
        // when strong noncreature spells are available; the native fallback can still
        // add additional creatures if the pool lacks enough good noncreature spells.
        // The parent views and its extra-spell selection all share this backing list.
        rank(rankedColorList);
        super.addManaCurveCreatures(creatures, Math.min(num, 12));
    }

    @Override
    protected void addThirdColorCards(final int num) {
        if (num <= 0) {
            return;
        }
        // Preserve the parent's choice of third color, then rank within that color plan.
        var others = IterableUtil.filter(aiPlayables, PaperCardPredicates.IS_NON_LAND);
        var ranked = CardRanker.rankCardsInPack(others, deckList, colors, true);
        for (PaperCard card : ranked) {
            ColorSet off = colors.getOffColors(card.getRules().getColor());
            if (off.isMonoColor()) {
                colors = ColorSet.combine(colors, off);
                break;
            }
        }
        hasColor = new MatchColorIdentity(colors).or(COLORLESS_CARDS);
        ranked.removeIf(card -> !hasColor.test(card.getRules()));
        rank(ranked);
        var added = ranked.subList(0, Math.min(num, ranked.size()));
        deckList.addAll(added);
        aiPlayables.removeAll(added);
        rankedColorList.removeAll(added);
    }

    @Override
    protected void addNonBasicLands() {
        super.addNonBasicLands();
        // Keep the native size repair from entering its zero-color, empty-pool loop.
        if (landsNeeded <= 0 && deckList.size() < getDeckSizeTarget()
                && java.util.Arrays.stream(calculateLandNeeds()).sum() == 0) {
            landsNeeded = 1;
        }
    }

    @Override
    protected void addLands(final int[] colorNeeds, final String landSetCode) {
        if (java.util.Arrays.stream(colorNeeds).sum() > 0) {
            super.addLands(colorNeeds, landSetCode);
            return;
        }
        PaperCard wastes = FModel.getMagicDb().getCommonCards().getCard("Wastes");
        PaperCard basic = wastes == null ? getBasicLand(0, landSetCode) : wastes;
        if (basic == null) {
            throw new IllegalStateException("No basic land for a colorless Chaos deck");
        }
        while (deckList.size() < getDeckSizeTarget()) {
            deckList.add(basic);
        }
    }
}
