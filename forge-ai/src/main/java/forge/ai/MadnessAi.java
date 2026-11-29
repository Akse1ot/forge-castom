package forge.ai;

import java.util.List;

import forge.card.mana.ManaCost;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.cost.CostDiscard;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.player.Player;
import forge.game.replacement.ReplacementEffect;
import forge.game.spellability.PlayEffectCostHelper;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;

/** Evaluates each linked Madness permission using the same candidates as its Play effect. */
public final class MadnessAi {
    private MadnessAi() {
    }

    public static SpellAbility bestPlayable(final Player player, final Card card, final ManaCost reserved) {
        SpellAbility best = null;
        for (KeywordInterface keyword : card.getKeywords(Keyword.MADNESS)) {
            final SpellAbility candidate = bestPlayable(player, card, keyword, reserved);
            if (candidate != null && (best == null || score(candidate, player) < score(best, player))) {
                best = candidate;
            }
        }
        return best;
    }

    private static SpellAbility bestPlayable(final Player player, final Card card, final KeywordInterface keyword,
                                             final ManaCost reserved) {
        SpellAbility best = null;
        for (Trigger trigger : keyword.getTriggers()) {
            if (trigger.getMode() != TriggerType.Exiled || trigger.getOverridingAbility() == null) {
                continue;
            }
            final SpellAbility permission = trigger.getOverridingAbility().copy(card, false);
            permission.setActivatingPlayer(player);
            for (SpellAbility spell : AbilityUtils.getBasicSpellsFromPlayEffect(card, player)) {
                if (!spell.isSpell() || "ManaCost".equals(permission.getParam("PlayCost"))
                        && spell.getCardState().getManaCost().isNoCost()) {
                    continue;
                }
                for (SpellAbility candidate : PlayEffectCostHelper.prepareVariants(spell, permission)) {
                    if (!hasTargets(candidate) || !ComputerUtilCost.canPayCost(candidate, player, false)) {
                        continue;
                    }
                    if (reserved != null && !reserved.isNoCost()) {
                        final ManaCostBeingPaid total = ComputerUtilMana.calculateManaCost(candidate.getPayCosts(),
                                candidate, player, true, 0, false);
                        total.addManaCost(reserved);
                        if (!ComputerUtilMana.canPayManaCost(total, candidate, player, false)) {
                            continue;
                        }
                    }
                    if (best == null || score(candidate, player) < score(best, player)) {
                        best = candidate;
                    }
                }
            }
        }
        return best;
    }

    private static boolean hasTargets(final SpellAbility spell) {
        for (SpellAbility part = spell; part != null; part = part.getSubAbility()) {
            if (part.usesTargeting() && part.getTargetRestrictions().getMinTargets(part.getHostCard(), part) > 0
                    && (part.getTargetRestrictions().getZone().contains(ZoneType.Stack)
                    ? part.getTargetRestrictions().getNumCandidates(part) == 0
                    : !part.getTargetRestrictions().hasCandidates(part))) {
                return false;
            }
        }
        return true;
    }

    private static int score(final SpellAbility candidate, final Player player) {
        return 10 * ComputerUtilMana.calculateManaCost(candidate.getPayCosts(), candidate, player, true, 0, false)
                .getConvertedManaCost() + candidate.getPayCosts().getCostParts().size();
    }

    public static ReplacementEffect chooseReplacement(final List<ReplacementEffect> choices, final Player player) {
        ReplacementEffect best = choices.get(0);
        // Preserve the existing policy for unrelated replacement effects.
        if (!best.isKeyword(Keyword.MADNESS)) {
            return best;
        }
        int bestScore = Integer.MAX_VALUE;
        for (ReplacementEffect replacement : choices) {
            if (!replacement.isKeyword(Keyword.MADNESS)) {
                continue;
            }
            final SpellAbility candidate = bestPlayable(player, replacement.getHostCard(), replacement.getKeyword(), null);
            if (candidate != null && score(candidate, player) < bestScore) {
                best = replacement;
                bestScore = score(candidate, player);
            }
        }
        return best;
    }

    /** A conservative immediate use: a usable free discard outlet and a newly affordable discounted spell. */
    public static boolean shouldGrant(final Player player, final SpellAbility grant) {
        boolean outletAvailable = false;
        for (Card permanent : player.getCardsIn(ZoneType.Battlefield)) {
            for (SpellAbility ability : permanent.getSpellAbilities()) {
                if (!ability.isActivatedAbility() || ability.usesTargeting() || ability.getPayCosts() == null
                        || ability.getPayCosts().getCostPartByType(CostDiscard.class) == null
                        || !ability.getPayCosts().getTotalMana().isZero()) {
                    continue;
                }
                final SpellAbility copy = ability.copy(player);
                if (copy.canPlay() && ComputerUtilCost.canPayCost(copy, player, false)) {
                    outletAvailable = true;
                    break;
                }
            }
        }
        if (!outletAvailable) {
            return false;
        }
        for (Card card : player.getCardsIn(ZoneType.Hand)) {
            if (card == grant.getHostCard() || card.getManaCost().getGenericCost() == 0) {
                continue;
            }
            final KeywordInterface temporary = Keyword.getInstance("Madness:ManaCost:2");
            temporary.createTraits(card, false);
            final SpellAbility discounted = bestPlayable(player, card, temporary, grant.getPayCosts().getTotalMana());
            final SpellAbility existing = bestPlayable(player, card, grant.getPayCosts().getTotalMana());
            if (discounted != null && (existing == null || score(discounted, player) < score(existing, player))) {
                return true;
            }
        }
        return false;
    }
}
