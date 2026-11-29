package forge.game.spellability;

import forge.game.card.Card;
import forge.game.ability.AbilityUtils;
import forge.game.cost.Cost;
import forge.game.keyword.Keyword;
import forge.util.IterableUtil;
import org.apache.commons.lang3.StringUtils;
import java.util.List;

/** Establishes the effect's casting permission before alternative variants are constructed or evaluated. */
public final class PlayEffectCostHelper {
    private PlayEffectCostHelper() {
    }

    public static List<SpellAbility> prepareVariants(final SpellAbility original, final SpellAbility permission) {
        final SpellAbility prepared = prepare(original, permission);
        return CostPartVariantBuilder.expand(AlternativeCostVariantBuilder.expandAlternativeCosts(
                prepared, prepared.getActivatingPlayer()), prepared.getActivatingPlayer());
    }

    private static SpellAbility prepare(final SpellAbility original, final SpellAbility permission) {
        if (!original.isSpell()) {
            return original;
        }
        final Card card = original.getHostCard();
        SpellAbility spell = original.copy(original.getActivatingPlayer());
        if (permission.hasParam("WithoutManaCost")) {
            spell = spell.copyWithNoManaCost();
        } else if (permission.hasParam("PlayCost")) {
            String cost = permission.getParam("PlayCost");
            final Cost replacement;
            if ("ManaCost".equals(cost)) {
                replacement = new Cost(spell.getCardState().getManaCost(), false);
            } else if ("SuspendCost".equals(cost)) {
                replacement = IterableUtil.find(card.getNonManaAbilities(), s -> s.isKeyword(Keyword.SUSPEND)).getPayCosts();
            } else {
                cost = cost.replace("ConvertedManaCost", Integer.toString(card.getCMC()));
                replacement = new Cost(cost, false);
            }
            if ("ManaCost".equals(cost) && permission.hasParam("PlayBaseReduceCost")) {
                // Initial definition, not a reduction of the eventual total payment.
                final int reduction = AbilityUtils.calculateAmount(permission.getHostCard(),
                        permission.getParam("PlayBaseReduceCost"), permission);
                spell.setPayCosts(spell.getPayCosts().copyForDefinition().copyWithDefinedMana(
                        AlternativeCostDefinition.reduceGeneric(spell.getCardState().getManaCost(), reduction)));
            } else {
                spell = spell.copyWithManaCostReplaced(spell.getActivatingPlayer(), replacement);
            }
        }
        if (permission.hasParam("PlayReduceCost")) {
            // For Kefnet, ReduceCost only reduces generic mana.
            final String reduce = permission.getParam("PlayReduceCost");
            spell.putParam("ReduceCost", reduce);
            if (!StringUtils.isNumeric(reduce)) {
                spell.setSVar(reduce, permission.getSVar(reduce));
            }
        }
        if (permission.hasParam("PlayRaiseCost")) {
            spell.putParam("RaiseCost", permission.getParam("PlayRaiseCost"));
        }
        if (permission.isKeyword(Keyword.MADNESS)) {
            spell.setAlternativeCost(AlternativeCost.Madness);
        }
        if (permission.hasParam("Focus") || permission.hasParam("FocusIfHasFocus") && card.hasKeyword(Keyword.FOCUS)) {
            spell.setFocused(true);
        }
        if (permission.hasParam("CastTransformed")) {
            spell.putParam("CastTransformed", "True");
        }
        if (permission.hasParam("ManaConversion")) {
            spell.putParam("ManaConversion", permission.getParam("ManaConversion"));
        }
        if (permission.hasParam("Named")) {
            spell.setName(permission.getName());
        }
        return spell;
    }
}
