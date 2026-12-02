package forge.ai;

import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardUtil;
import forge.game.cost.CostPart;
import forge.game.cost.CostReveal;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

import java.util.List;
import java.util.Set;

/** Bridges reflected mana from a reveal cost with the planner's existing color choice. */
final class RevealManaAi {
    private RevealManaAi() { }

    static Set<String> reflectedColors(SpellAbility ability, Player payer) {
        return reflectedColors(ability, payer, null);
    }

    static Set<String> reflectedColors(SpellAbility ability, Player payer, Card castingCard) {
        CostReveal reveal = revealCost(ability);
        if (reveal == null) {
            return CardUtil.getReflectableManaColors(ability);
        }
        return CardUtil.getReflectableManaColors(ability, candidates(reveal, ability, payer, castingCard));
    }

    static CostReveal revealCost(SpellAbility ability) {
        if (ability.getApi() != ApiType.ManaReflected || !"Defined.Revealed".equals(ability.getParam("Valid"))
                || !("Produce".equals(ability.getParam("ReflectProperty"))
                || "Is".equals(ability.getParam("ReflectProperty"))) || ability.getPayCosts() == null) {
            return null;
        }
        CostReveal reveal = null;
        for (CostPart part : ability.getPayCosts().getCostParts()) {
            if (part instanceof CostReveal candidate) {
                if (reveal != null || "SameColor".equals(candidate.getType())) {
                    return null;
                }
                reveal = candidate;
            }
        }
        return reveal;
    }

    static CardCollection chooseCards(CostReveal reveal, SpellAbility ability, Player payer, String plannedColor) {
        CardCollection available = candidates(reveal, ability, payer, null);
        if (available.isEmpty()) {
            return available;
        }
        if ("Hand".equals(reveal.getType())) {
            return CardUtil.getReflectableManaColors(ability, available).contains(plannedColor)
                    ? available : new CardCollection();
        }
        for (Card card : available) {
            if (CardUtil.getReflectableManaColors(ability, List.of(card)).contains(plannedColor)) {
                CardCollection selected = new CardCollection(card);
                for (Card other : available) {
                    if (selected.size() >= reveal.getAbilityAmount(ability)) {
                        break;
                    }
                    selected.add(other);
                }
                return selected;
            }
        }
        return new CardCollection();
    }

    private static CardCollection candidates(CostReveal reveal, SpellAbility ability, Player payer, Card castingCard) {
        if ("Hand".equals(reveal.getType())) {
            CardCollection hand = new CardCollection(payer.getCardsIn(reveal.getRevealFrom()));
            hand.remove(castingCard);
            return hand;
        }
        int amount = reveal.getAbilityAmount(ability);
        if (amount <= 0) {
            return new CardCollection();
        }
        if (reveal.payCostFromSource()) {
            return !ability.getHostCard().equals(castingCard)
                    && payer.getCardsIn(reveal.getRevealFrom()).contains(ability.getHostCard())
                    ? new CardCollection(ability.getHostCard()) : new CardCollection();
        }
        CardCollection available = reveal.getRevealCandidates(ability, payer);
        available.remove(castingCard);
        return available.size() >= amount ? available : new CardCollection();
    }
}
