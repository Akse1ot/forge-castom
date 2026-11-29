package forge.game.spellability;

import java.util.Map;

import forge.game.cost.Cost;

/** Privately owned definition, never used for payment; spell copies may share this snapshot. */
final class AlternativeCostPostState {
    private final Cost cost;
    private final String reduction;
    private final String originalReduction;
    private final String raise;
    private final String originalRaise;

    AlternativeCostPostState(final SpellAbility ability) {
        cost = ability.getPayCosts().copyForDefinition();
        reduction = ability.getParam(AlternativeCostRuleUtil.PARAM_ADDITIONAL_REDUCE);
        originalReduction = ability.getOriginalParam(AlternativeCostRuleUtil.PARAM_ADDITIONAL_REDUCE);
        raise = ability.getParam(AlternativeCostRuleUtil.PARAM_ADDITIONAL_RAISE);
        originalRaise = ability.getOriginalParam(AlternativeCostRuleUtil.PARAM_ADDITIONAL_RAISE);
    }

    void restore(final SpellAbility ability) {
        ability.setPayCosts(cost.copyForDefinition());
        restoreParam(ability.getMapParams(), AlternativeCostRuleUtil.PARAM_ADDITIONAL_REDUCE, reduction);
        restoreParam(ability.getOriginalMapParams(), AlternativeCostRuleUtil.PARAM_ADDITIONAL_REDUCE, originalReduction);
        restoreParam(ability.getMapParams(), AlternativeCostRuleUtil.PARAM_ADDITIONAL_RAISE, raise);
        restoreParam(ability.getOriginalMapParams(), AlternativeCostRuleUtil.PARAM_ADDITIONAL_RAISE, originalRaise);
    }

    private static void restoreParam(final Map<String, String> params, final String key, final String value) {
        if (value == null) {
            params.remove(key);
        } else {
            params.put(key, value);
        }
    }
}
