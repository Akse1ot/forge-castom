package forge.ai;

import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;

import java.util.List;

/** Evaluates the color mode of Chromatic Brush against keeping its mana available. */
public class ChooseColorsForNextSpellAi extends SpellAbilityAi {
    @Override
    protected AiAbilityDecision checkApiLogic(Player ai, SpellAbility ability) {
        var phase = ai.getGame().getPhaseHandler();
        if (!phase.isPlayerTurn(ai) || !phase.getPhase().isMain() || !ai.getGame().getStack().isEmpty()) {
            return new AiAbilityDecision(0, AiPlayDecision.AnotherTime);
        }
        if (!hasMulticoloredCastPayoff(ai)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        CardCollection sources = ComputerUtilMana.getAvailableManaSources(ai, true);
        sources.remove(ability.getHostCard());
        int pendingColors = ai.hasNextSpellAddColors() ? ai.getNextSpellAddColors().getColor() : 0;
        for (Card card : ai.getCardsIn(ZoneType.Hand)) {
            int currentColors = card.getColor().getColor() | pendingColors;
            if (Integer.bitCount(currentColors) >= 2) {
                continue;
            }
            for (SpellAbility printed : card.getSpellAbilities()) {
                if (!printed.isSpell()) {
                    continue;
                }
                SpellAbility spell = printed.copy(ai);
                if (!spell.canPlay() || !ComputerUtilCost.canPayCost(spell, ai, false)
                        || (spell.usesTargeting() && !spell.getTargetRestrictions().hasCandidates(spell))) {
                    continue;
                }
                ManaCostBeingPaid mana = ComputerUtilMana.calculateManaCost(spell.getPayCosts(), spell, ai,
                        true, 0, false);
                if (ComputerUtilMana.canPayManaCostForAlternatives(mana, spell, ai, false, sources, 0)) {
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                }
            }
        }
        return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
    }

    private static boolean hasMulticoloredCastPayoff(Player ai) {
        for (ZoneType zone : List.of(ZoneType.Battlefield, ZoneType.Graveyard)) {
            for (Card card : ai.getCardsIn(zone)) {
                if (zone == ZoneType.Battlefield && !card.getController().equals(ai)) {
                    continue;
                }
                if (card.getTriggers().stream().anyMatch(trigger ->
                        trigger.getMode() == TriggerType.SpellCast && !trigger.isSuppressed()
                                && "Card.MultiColor".equals(trigger.getParam("ValidCard"))
                                && "You".equals(trigger.getParam("ValidActivatingPlayer"))
                                && ZoneType.listValueOf(trigger.getParamOrDefault("TriggerZones", "Battlefield"))
                                        .contains(zone))) {
                    return true;
                }
            }
        }
        return false;
    }
}
