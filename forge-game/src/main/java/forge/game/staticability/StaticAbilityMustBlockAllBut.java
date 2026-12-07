package forge.game.staticability;

import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.player.Player;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.List;

public final class StaticAbilityMustBlockAllBut {
    private static final String REQUIRED_BLOCKS = "More attacking creatures must be blocked if able.";

    private StaticAbilityMustBlockAllBut() {
    }

    public record Validation(boolean active, String error) {
    }

    record Requirement(List<Card> attackers, int quota) {
    }

    public static Validation validateBlocks(final Combat combat, final Player defending, final boolean teamDeclaration) {
        final List<Requirement> requirements = getRequirements(combat, defending);
        if (requirements.isEmpty()) {
            return new Validation(false, null);
        }
        if (!teamDeclaration && defending.getGame().getRules().hasSharedTeamTurns()) {
            return new Validation(true, null);
        }
        final String restriction = CombatUtil.validateBlockRestrictions(combat, defending,
                combat.getAllBlockers().filter(card -> card.getController().sharesTeamWith(defending)));
        if (restriction != null) {
            return new Validation(true, restriction);
        }
        final BlockDeclarationSearch search = new BlockDeclarationSearch(combat, defending, requirements, null);
        return new Validation(true, search.findBetterDeclaration() ? REQUIRED_BLOCKS : null);
    }

    public static void completeBlocks(final Combat combat, final Player defending) {
        final List<Requirement> requirements = getRequirements(combat, defending);
        if (requirements.isEmpty()) {
            return;
        }

        // A combined declaration can be reassigned by the AI only when it controls the whole defense.
        final Player fixedTeammates = defending.getSharedTeam().stream().allMatch(p -> p.getController().isAI())
                ? null : defending;
        final BlockDeclarationSearch search = new BlockDeclarationSearch(combat, defending, requirements, fixedTeammates);
        if (search.findBetterDeclaration()) {
            search.applyTo(combat);
        }
    }

    public static boolean hasRequirement(final Player attacking) {
        return attacking.getGame().getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES).stream()
                .flatMap(card -> card.getStaticAbilities().stream())
                .anyMatch(ability -> ability.getHostCard().getController().equals(attacking)
                        && ability.checkConditions(StaticAbilityMode.MustBlockAllBut));
    }

    public static boolean affectsDeclaration(final Combat combat, final Player defending) {
        return !getRequirements(combat, defending).isEmpty();
    }

    private static List<Requirement> getRequirements(final Combat combat, final Player defending) {
        final List<Requirement> result = new ArrayList<>();
        if (combat == null || defending == null || combat.getAttackers().isEmpty()) {
            return result;
        }
        final List<Card> attackers = combat.getAttackers();
        for (final Card source : defending.getGame().getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES)) {
            for (final StaticAbility ability : source.getStaticAbilities()) {
                if (!ability.checkConditions(StaticAbilityMode.MustBlockAllBut)) {
                    continue;
                }
                final List<Card> affected = new ArrayList<>();
                for (final Card attacker : attackers) {
                    final Player attacked = combat.getDefenderPlayerByAttacker(attacker);
                    if (defending.sharesTeamWith(attacked)
                            && (!ability.hasParam("ValidDefender") || ability.matchesValidParam("ValidDefender", attacked))
                            && ability.matchesValidParam("ValidAttacker", attacker)) {
                        affected.add(attacker);
                    }
                }
                final int except = Math.max(0, AbilityUtils.calculateAmount(source,
                        ability.getParamOrDefault("ExceptAmount", "1"), ability));
                if (affected.size() > except) {
                    result.add(new Requirement(affected, affected.size() - except));
                }
            }
        }
        return result;
    }
}
