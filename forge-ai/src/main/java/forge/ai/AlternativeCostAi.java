package forge.ai;

import forge.card.mana.ManaCost;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.cost.*;
import forge.game.mana.ManaConversionMatrix;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.keyword.Keyword;
import forge.game.keyword.MelodyUtil;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

import java.util.*;

/** Resource budget shared by nested alternatives in one payment, never by different abilities. */
final class AlternativeCostAi {
    private final List<CostPart> obligations = new ArrayList<>();
    private boolean deferred = true;
    private CostPartMana baseMana;

    void prepare(final List<CostPart> parts, final boolean defer) {
        obligations.clear();
        add(parts);
        deferred = defer;
        baseMana = parts.stream().filter(CostPartMana.class::isInstance).map(CostPartMana.class::cast)
                .findFirst().orElse(null);
    }

    private void add(final List<CostPart> parts) {
        for (CostPart part : parts) {
            if (part instanceof CostPartMana || part instanceof CostPayLife) {
                obligations.add(part);
            }
        }
    }

    void decided(final CostPart part) {
        if (!deferred) {
            obligations.remove(part);
        }
    }

    boolean isDeferred() {
        return deferred;
    }

    List<CostPart> snapshot() {
        return new ArrayList<>(obligations);
    }

    void restore(final List<CostPart> parts) {
        obligations.clear();
        obligations.addAll(parts);
    }

    void add(final Cost branch) {
        add(branch.getCostParts());
    }

    boolean canPay(final Player player, final SpellAbility ability, final boolean effect,
                   final CardCollection excluded) {
        // Separate trials cannot reserve the same delve/convoke/etc. material across multiple mana payments.
        // Keep a single-payment alternative usable, but do not claim a joint plan that Forge has not produced.
        if ((obligations.stream().filter(part -> part instanceof CostPartMana).count() > 1
                || !excluded.isEmpty()) && hasSharedResourceReduction(player, ability)) {
            return false;
        }
        final Map<AiCardMemory.MemorySet, Set<Card>> memory = new EnumMap<>(AiCardMemory.MemorySet.class);
        for (AiCardMemory.MemorySet key : List.of(AiCardMemory.MemorySet.PAYS_TAP_COST,
                AiCardMemory.MemorySet.PAYS_SAC_COST)) {
            Set<Card> cards = AiCardMemory.getMemorySet(player, key);
            if (cards != null) {
                memory.put(key, new HashSet<>(cards));
            }
        }
        final ManaConversionMatrix matrix = new ManaConversionMatrix();
        matrix.restoreColorReplacements();
        matrix.applyCardMatrix(player.getManaPool());
        try {
            ManaCostBeingPaid total = new ManaCostBeingPaid(ManaCost.ZERO);
            int life = 0;
            for (CostPart part : obligations) {
                if (part instanceof CostPayLife) {
                    life += part.getAbilityAmount(ability);
                } else if (part instanceof CostPartMana mana) {
                    if (mana.isExiledCreatureCost()
                            && (ability.getPaidList(CostExile.HashLKIListKey, true) == null
                            || ability.getPaidList(CostExile.HashLKIListKey, true).isEmpty())) {
                        return false; // The amount cannot be known until the exile payment has actually happened.
                    }
                    Cost payment = new Cost(ManaCost.ZERO, ability.isAbility());
                    payment.getCostParts().clear();
                    payment.getCostParts().add(mana);
                    final ManaCostBeingPaid adjusted = ComputerUtilMana.calculateManaCostForPayment(payment, ability, player, effect);
                    total.addManaCost(adjusted.toManaCost());
                    if (mana == baseMana) {
                        total.includeXLifeEligibility(adjusted);
                    }
                }
            }
            CardCollection sources = ComputerUtilMana.getAvailableManaSources(player, true);
            sources.removeAll(excluded);
            return ComputerUtilMana.canPayManaCostForAlternatives(total, ability, player, effect, sources, life);
        } finally {
            player.getManaPool().restoreColorReplacements();
            player.getManaPool().applyCardMatrix(matrix);
            for (Map.Entry<AiCardMemory.MemorySet, Set<Card>> entry : memory.entrySet()) {
                Set<Card> cards = AiCardMemory.getMemorySet(player, entry.getKey());
                cards.clear();
                cards.addAll(entry.getValue());
            }
        }
    }

    private static boolean hasSharedResourceReduction(final Player player, final SpellAbility ability) {
        Card host = ability.getHostCard();
        return host.hasKeyword(Keyword.DELVE) || host.hasKeyword(Keyword.CONVOKE)
                || host.hasKeyword(Keyword.IMPROVISE) || host.hasKeyword(Keyword.COALESCE)
                || host.hasKeyword(Keyword.SWALLOW) || host.hasKeyword(Keyword.ABYSSAL)
                || host.hasKeyword(Keyword.ASSIST) || ability.isOffering() || ability.isEmerge()
                || ability.hasParam(CostPayment.PAY_GENERIC_WITH_RETURN) || ability.hasParam("TapCreaturesForMana")
                || ability.getMaxWaterbend() != null
                || (MelodyUtil.canUseMelody(ability) && !MelodyUtil.getAvailableCards(player).isEmpty());
    }

    /** Prefer free information and smaller comparable payments. Unknown resources retain the legacy choice. */
    static boolean preferRight(final Cost left, final List<PaymentDecision> leftDecisions,
                               final Cost right, final List<PaymentDecision> rightDecisions,
                               final SpellAbility ability, final Player player, final boolean effect) {
        Cost l = flatten(left, leftDecisions);
        Cost r = flatten(right, rightDecisions);
        if (only(l, CostReveal.class) && !only(r, CostReveal.class)) {
            return false;
        }
        if (only(r, CostReveal.class) && !only(l, CostReveal.class)) {
            return true;
        }
        if (only(l, CostPartMana.class) && only(r, CostPartMana.class)) {
            return manaValue(r, ability, player, effect) < manaValue(l, ability, player, effect);
        }
        if ((only(l, CostPayLife.class) && only(r, CostPayLife.class))
                || (only(l, CostPayEnergy.class) && only(r, CostPayEnergy.class))) {
            return life(rightDecisions) < life(leftDecisions);
        }
        // The existing Phyrexian payment mechanism values a mana shard at two life.
        if (only(l, CostPayLife.class) && only(r, CostPartMana.class)) {
            return life(leftDecisions) >= 2 * manaValue(r, ability, player, effect);
        }
        if (only(r, CostPayLife.class) && only(l, CostPartMana.class)) {
            return life(rightDecisions) < 2 * manaValue(l, ability, player, effect);
        }
        return r.hasSpecificCostType(CostSacrifice.class);
    }

    private static int manaValue(final Cost cost, final SpellAbility ability, final Player player, final boolean effect) {
        return ComputerUtilMana.calculateManaCostForPayment(cost, ability, player, effect).getConvertedManaCost();
    }

    private static boolean only(final Cost cost, final Class<? extends CostPart> type) {
        for (CostPart part : cost.getCostParts()) {
            if (part instanceof CostPartMana mana && mana.getMana().isZero()) {
                continue;
            }
            if (!type.isInstance(part)) {
                return false;
            }
        }
        return true;
    }

    private static int life(final List<PaymentDecision> decisions) {
        int result = 0;
        for (PaymentDecision decision : decisions) {
            result += decision.nested == null ? decision.c : life(decision.nested);
        }
        return result;
    }

    private static Cost flatten(final Cost cost, final List<PaymentDecision> decisions) {
        Cost result = new Cost(ManaCost.ZERO, false);
        for (int i = 0; i < cost.getCostParts().size(); i++) {
            CostPart part = cost.getCostParts().get(i);
            PaymentDecision decision = decisions.get(i);
            if (part instanceof CostOr or) {
                result.add(flatten("Left".equals(decision.type) ? or.getLeftCost() : or.getRightCost(), decision.nested), false);
            } else {
                Cost single = new Cost(ManaCost.ZERO, false);
                single.getCostParts().clear();
                single.getCostParts().add(part);
                result.add(single, false);
            }
        }
        return result;
    }
}
