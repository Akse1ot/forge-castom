package forge.ai.ability;

import forge.ai.ComputerUtilCard;
import forge.ai.ComputerUtilCombat;
import forge.ai.ComputerUtilCost;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityBlockRestrict;
import forge.game.staticability.StaticAbilityMode;
import forge.game.staticability.StaticAbilityMustBlockAllBut;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

final class MustBlockAllButAi {
    private MustBlockAllButAi() {
    }

    static boolean shouldActivate(final Player player, final SpellAbility ability) {
        final Combat combat = player.getGame().getCombat();
        if (combat == null || !player.getGame().getPhaseHandler().is(PhaseType.COMBAT_DECLARE_ATTACKERS, player)
                || ability.getActivationsThisTurn() > 0 || !ability.hasParam("StaticAbilities")
                || StaticAbilityMustBlockAllBut.hasRequirement(player)) {
            return false;
        }
        final Card source = ability.getHostCard();
        final int mana = ability.getPayCosts().getTotalMana().getCMC();
        for (final String variable : ability.getParam("StaticAbilities").split(",")) {
            final StaticAbility rule = new StaticAbility(AbilityUtils.getSVar(ability, variable), source, source.getCurrentState());
            if (!rule.checkMode(StaticAbilityMode.MustBlockAllBut)) {
                continue;
            }
            final int except = Math.max(0, AbilityUtils.calculateAmount(source, rule.getParamOrDefault("ExceptAmount", "1"), rule));
            for (final Player opponent : player.getOpponents()) {
                if (favorsForcedBlocks(player, opponent, combat, rule, except, mana)) {
                    return ComputerUtilCost.canPayCost(ability, player, false);
                }
            }
        }
        return false;
    }

    private static boolean favorsForcedBlocks(final Player player, final Player opponent, final Combat combat,
                                              final StaticAbility rule, final int except, final int mana) {
        final List<Card> attackers = combat.getAttackers().stream()
                .filter(attacker -> opponent.equals(combat.getDefenderPlayerByAttacker(attacker)))
                .filter(attacker -> rule.matchesValidParam("ValidAttacker", attacker))
                .collect(Collectors.toList());
        if (attackers.size() <= except || !rule.matchesValidParam("ValidDefender", opponent)
                || opponent.getSharedTeam().size() > 1 || attackers.stream().anyMatch(attacker ->
                CombatUtil.getMinNumBlockersForAttacker(attacker, opponent) != 1
                        || combat.getBandOfAttacker(attacker).getAttackers().size() != 1)) {
            return false;
        }

        final Map<Card, List<Card>> possible = new LinkedHashMap<>();
        final Map<Card, List<Card>> safe = new LinkedHashMap<>();
        int lowestLoss = Integer.MAX_VALUE;
        for (final Card attacker : attackers) {
            final List<Card> allBlocks = new ArrayList<>();
            final List<Card> safeBlocks = new ArrayList<>();
            for (final Card blocker : opponent.getCreaturesInPlay()) {
                if (!CombatUtil.canBlock(attacker, blocker, combat)
                        || CombatUtil.getBlockCost(player.getGame(), blocker, attacker) != null) {
                    continue;
                }
                // A blocker that can cover several attackers makes the one-to-one estimate unreliable.
                if (blocker.canBlockAny() || blocker.canBlockAdditional() > 0) {
                    return false;
                }
                allBlocks.add(blocker);
                if (ComputerUtilCombat.canDestroyBlocker(player, blocker, attacker, combat, true)
                        && !ComputerUtilCombat.canDestroyAttacker(player, attacker, blocker, combat, true)) {
                    lowestLoss = Math.min(lowestLoss, ComputerUtilCard.evaluateCreature(blocker));
                } else {
                    safeBlocks.add(blocker);
                }
            }
            // A gang block can kill an attacker even when each individual block looks bad.
            if (allBlocks.size() > 1 && CombatUtil.canAttackerBeBlockedWithAmount(attacker, 2, combat)
                    && allBlocks.stream().mapToInt(Card::getNetPower).sum() >= attacker.getLethalDamage()) {
                safeBlocks.addAll(allBlocks);
            }
            possible.put(attacker, allBlocks);
            safe.put(attacker, safeBlocks);
        }

        final int cap = Math.min(StaticAbilityBlockRestrict.blockRestrictNum(opponent),
                StaticAbilityBlockRestrict.turnBlockLimit(player.getGame()));
        final int quota = Math.min(cap, Math.min(attackers.size() - except, matchingSize(possible)));
        final int requiredLosses = quota - matchingSize(safe);
        if (requiredLosses <= 0 || lowestLoss == Integer.MAX_VALUE) {
            return false;
        }
        return (long) requiredLosses * lowestLoss >= 65 + 12L * mana;
    }

    private static int matchingSize(final Map<Card, List<Card>> candidates) {
        final Map<Card, Card> assignments = new HashMap<>();
        for (final Card attacker : candidates.keySet()) {
            match(attacker, candidates, assignments, new HashSet<>());
        }
        return assignments.size();
    }

    private static boolean match(final Card attacker, final Map<Card, List<Card>> candidates,
                                 final Map<Card, Card> assignments, final Set<Card> visited) {
        for (final Card blocker : candidates.get(attacker)) {
            if (visited.add(blocker)
                    && (!assignments.containsKey(blocker) || match(assignments.get(blocker), candidates, assignments, visited))) {
                assignments.put(blocker, attacker);
                return true;
            }
        }
        return false;
    }
}
