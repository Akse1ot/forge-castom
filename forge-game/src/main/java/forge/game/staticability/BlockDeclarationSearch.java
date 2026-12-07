package forge.game.staticability;

import forge.game.Game;
import forge.game.GameObject;
import forge.game.IEntityMap;
import forge.game.card.Card;
import forge.game.combat.AttackingBand;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.player.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.function.Predicate;

final class BlockDeclarationSearch {
    private static final String LURE = "All creatures able to block CARDNAME do so.";
    private static final String MUST_BLOCK = "CARDNAME must be blocked if able.";
    private static final String EXACTLY_ONE = "CARDNAME must be blocked by exactly one creature if able.";
    private static final String AT_LEAST_TWO = "CARDNAME must be blocked by two or more creatures if able.";

    private record Band(Card attacker, List<Card> members, List<Card> candidates, int minimum, int maximum) {
    }

    private final Combat original;
    private final Player defending;
    private final Player fixedTeammates;
    private final List<StaticAbilityMustBlockAllBut.Requirement> requirements;
    private final List<Card> blockers = new ArrayList<>();
    private final List<Band> bands = new ArrayList<>();
    private final List<Predicate<Combat>> nativeRequirements = new ArrayList<>();
    private final Map<Band, Map<Card, Integer>> blockPairWeights = new HashMap<>();
    private final Map<Band, List<Integer>> blockCountThresholds = new HashMap<>();
    private final Set<Card> mustBlock = new HashSet<>();
    private final Combat trial;
    private final int turnLimit;
    private final Map<Player, Integer> playerLimits = new LinkedHashMap<>();
    private final boolean distinctBlockers;
    private int bestScore;
    private int ceiling;
    private Map<Card, List<Card>> best;

    BlockDeclarationSearch(final Combat combat, final Player defending,
                           final List<StaticAbilityMustBlockAllBut.Requirement> requirements, final Player fixedTeammates) {
        this.original = combat;
        this.defending = defending;
        this.requirements = requirements;
        this.fixedTeammates = fixedTeammates;
        final Game game = defending.getGame();
        turnLimit = StaticAbilityBlockRestrict.turnBlockLimit(game);
        for (final Player player : defending.getSharedTeam()) {
            playerLimits.put(player, StaticAbilityBlockRestrict.blockRestrictNum(player));
            player.getCreaturesInPlay().stream().filter(CombatUtil::canBlock).forEach(blockers::add);
        }
        distinctBlockers = blockers.stream().noneMatch(blocker -> blocker.canBlockAny() || blocker.canBlockAdditional() > 0);

        final Set<AttackingBand> seen = new HashSet<>();
        for (final Card attacker : combat.getAttackers()) {
            if (!defending.sharesTeamWith(combat.getDefenderPlayerByAttacker(attacker))) {
                continue;
            }
            final AttackingBand band = combat.getBandOfAttacker(attacker);
            if (!seen.add(band)) {
                continue;
            }
            final Player attacked = combat.getDefenderPlayerByAttacker(attacker);
            final List<Card> members = new ArrayList<>(band.getAttackers());
            final List<Card> candidates = blockers.stream().filter(blocker -> mayMove(blocker)
                    && members.stream().anyMatch(member -> CombatUtil.canBlock(member, blocker)
                    && CombatUtil.getBlockCost(game, blocker, member) == null)).collect(Collectors.toList());
            int minimum = 1;
            int maximum = candidates.size() + original.getBlockers(attacker).size();
            for (final Card member : members) {
                final var range = StaticAbilityCantAttackBlock.getMinMaxBlocker(member, attacked);
                minimum = Math.max(minimum, range.getLeft());
                maximum = Math.min(maximum, range.getRight());
            }
            bands.add(new Band(attacker, members, candidates, minimum, maximum));
        }
        collectNativeRequirements();
        bestScore = legal(combat) ? score(combat) : -1;
        ceiling = nativeRequirements.size() + requirements.stream()
                .mapToInt(StaticAbilityMustBlockAllBut.Requirement::quota).sum();
        trial = new Combat(combat, new IEntityMap() {
            @Override
            public Game getGame() {
                return game;
            }

            @Override
            public GameObject map(final GameObject object) {
                return object;
            }
        });
        for (final Card blocker : combat.getAllBlockers()) {
            if (blocker.getController().sharesTeamWith(defending) && mayMove(blocker)) {
                trial.undoBlockingAssignment(blocker);
            }
        }
    }

    private boolean mayMove(final Card blocker) {
        return fixedTeammates == null || blocker.getController().equals(fixedTeammates);
    }

    boolean findBetterDeclaration() {
        if (bestScore >= ceiling) {
            return false;
        }
        if (canUseMatching()) {
            matchSingleBlocks();
        } else {
            // Menace and other group restrictions require assigning a complete group before moving on.
            bands.sort(Comparator.comparingInt(band -> band.candidates().size() - band.minimum()));
            ceiling = Math.min(ceiling, upperBound(0));
            search(0);
        }
        return best != null;
    }

    private boolean canUseMatching() {
        return nativeRequirements.isEmpty() && requirements.size() == 1 && fixedTeammates == null && distinctBlockers
                && turnLimit == Integer.MAX_VALUE && (playerLimits.size() == 1
                || playerLimits.values().stream().allMatch(n -> n == Integer.MAX_VALUE))
                && bands.stream().allMatch(band -> band.members().size() == 1 && band.minimum() == 1)
                && blockers.stream().noneMatch(blocker -> blocker.hasKeyword("CARDNAME can't attack or block alone.")
                || blocker.hasKeyword("CARDNAME can't block alone.")
                || blocker.hasKeyword("CARDNAME can't block unless at least two other creatures block.")
                || blocker.hasKeyword("CARDNAME can't block unless a creature with greater power also blocks."));
    }

    private void matchSingleBlocks() {
        final Set<Card> requiredAttackers = new HashSet<>(requirements.get(0).attackers());
        final Map<Card, Band> matched = new LinkedHashMap<>();
        final Set<Band> assigned = new HashSet<>();
        final int playerLimit = playerLimits.get(defending);
        final int quota = Math.min(ceiling, playerLimit);
        for (final Band band : bands) {
            if (matched.size() >= quota) {
                break;
            }
            if (!requiredAttackers.contains(band.attacker()) || band.maximum() == 0) {
                continue;
            }
            for (final Card blocker : original.getBlockers(band.attacker())) {
                if (band.candidates().contains(blocker) && !matched.containsKey(blocker)) {
                    matched.put(blocker, band);
                    assigned.add(band);
                    break;
                }
            }
        }
        for (final Band band : bands) {
            if (matched.size() >= quota) {
                break;
            }
            if (requiredAttackers.contains(band.attacker()) && band.maximum() > 0 && !assigned.contains(band)) {
                augment(band, matched, new HashSet<>());
            }
        }
        if (matched.size() <= bestScore) {
            return;
        }
        matched.forEach((blocker, band) -> trial.addBlocker(band.attacker(), blocker));
        // Retain original voluntary blocks that do not use a blocker needed by the improved assignment.
        for (final Band band : bands) {
            for (final Card blocker : original.getBlockers(band.attacker())) {
                if (!matched.containsKey(blocker) && trial.getBlockers(band.attacker()).size() < band.maximum()
                        && trial.getAllBlockers().size() < playerLimit) {
                    trial.addBlocker(band.attacker(), blocker);
                }
            }
        }
        saveIfBetter();
    }

    private boolean augment(final Band band, final Map<Card, Band> matched, final Set<Card> seen) {
        for (final Card blocker : band.candidates()) {
            if (!seen.add(blocker)) {
                continue;
            }
            final Band occupied = matched.get(blocker);
            if (occupied == null || augment(occupied, matched, seen)) {
                matched.put(blocker, band);
                return true;
            }
        }
        return false;
    }

    private void search(final int index) {
        if (bestScore >= ceiling || upperBound(index) <= bestScore) {
            return;
        }
        if (index == bands.size()) {
            saveIfBetter();
            return;
        }
        final Band band = bands.get(index);
        final var preferred = original.getBlockers(band.attacker());
        final List<Card> ordered = new ArrayList<>(band.candidates());
        ordered.sort(Comparator.comparing(blocker -> !preferred.contains(blocker)));
        assignGroup(index, band, ordered, 0);
    }

    private void assignGroup(final int index, final Band band, final List<Card> candidates, final int start) {
        final int count = trial.getBlockers(band.attacker()).size();
        if (count >= band.minimum()) {
            search(index + 1);
            if (bestScore >= ceiling) {
                return;
            }
        }
        if (count < band.maximum()) {
            for (int i = start; i < candidates.size() && bestScore < ceiling; i++) {
                final Card blocker = candidates.get(i);
                if (canAdd(blocker)) {
                    trial.addBlocker(band.attacker(), blocker);
                    assignGroup(index, band, candidates, i + 1);
                    trial.removeBlockAssignment(band.attacker(), blocker);
                }
            }
        }
        if (start == 0 && count == 0) {
            search(index + 1);
        }
    }

    private boolean canAdd(final Card blocker) {
        final var current = trial.getAttackersBlockedBy(blocker);
        final Player controller = blocker.getController();
        final int limit = playerLimits.get(controller);
        return CombatUtil.canBlockMoreCreatures(blocker, current)
                && (!current.isEmpty() || limit == Integer.MAX_VALUE
                || trial.getAllBlockers().stream().filter(card -> card.getController().equals(controller)).count() < limit)
                && (turnLimit == Integer.MAX_VALUE || CombatUtil.allowsTurnBlockers(trial, controller, List.of(blocker)));
    }

    private int upperBound(final int index) {
        if (!nativeRequirements.isEmpty()) {
            return distinctBlockers && fixedTeammates == null
                    && bands.stream().allMatch(band -> band.members().size() == 1)
                    ? assignmentUpperBound(index) : ceiling;
        }
        int upper = 0;
        final Set<Card> used = distinctBlockers ? new HashSet<>(trial.getAllBlockers()) : Set.of();
        for (final var requirement : requirements) {
            int blocked = 0;
            int remaining = 0;
            int minSize = Integer.MAX_VALUE;
            final Set<Card> available = new HashSet<>();
            for (int i = 0; i < bands.size(); i++) {
                final Band band = bands.get(i);
                final int current = trial.getBlockers(band.attacker()).size();
                final int affected = (int) band.members().stream().filter(requirement.attackers()::contains).count();
                if (current > 0) {
                    blocked += affected;
                } else if (affected > 0 && i >= index && band.candidates().size() >= band.minimum()) {
                    remaining += affected;
                    minSize = Math.min(minSize, band.minimum());
                    available.addAll(band.candidates());
                }
            }
            if (distinctBlockers && fixedTeammates == null && remaining > 0
                    && bands.stream().allMatch(band -> band.members().size() == 1)) {
                available.removeAll(used);
                remaining = Math.min(remaining, available.size() / minSize);
            }
            upper += Math.min(blocked + remaining, requirement.quota());
        }
        return upper;
    }

    private int assignmentUpperBound(final int index) {
        // Relax the eligible assignments across competing attackers, but charge each
        // group for its blockers. In particular a Lure cannot get all the blockers
        // and also spend those same creatures on the remaining attackers.
        final Set<Card> used = new HashSet<>(trial.getAllBlockers()
                .filter(blocker -> blocker.getController().sharesTeamWith(defending)));
        final int combatLimit = playerLimits.size() == 1 ? playerLimits.get(defending) : Integer.MAX_VALUE;
        final int budget = Math.max(0, Math.min(blockers.size(), Math.min(combatLimit, turnLimit)) - used.size());
        final int[] bestBySize = new int[budget + 1];
        Arrays.fill(bestBySize, -1);
        bestBySize[0] = 0;
        for (int i = index; i < bands.size(); i++) {
            final Band band = bands.get(i);
            final Map<Card, Integer> weights = blockPairWeights.getOrDefault(band, Map.of());
            final List<Integer> thresholds = blockCountThresholds.getOrDefault(band, List.of());
            final var unitWeights = band.candidates().stream().filter(card -> !used.contains(card))
                    .mapToInt(card -> weights.getOrDefault(card, 0) + (mustBlock.contains(card) ? 1 : 0))
                    .boxed().sorted(Comparator.reverseOrder()).collect(Collectors.toList());
            final int max = Math.min(band.maximum(), unitWeights.size());
            final int targetWeight = (int) requirements.stream()
                    .filter(requirement -> requirement.attackers().contains(band.attacker())).count();
            final int[] groupWeights = new int[max + 1];
            for (int size = 1; size <= max; size++) {
                groupWeights[size] = groupWeights[size - 1] + unitWeights.get(size - 1);
            }
            for (int size = budget; size >= band.minimum(); size--) {
                for (int count = band.minimum(); count <= Math.min(size, max); count++) {
                    if (bestBySize[size - count] < 0) {
                        continue;
                    }
                    int weight = groupWeights[count] + targetWeight;
                    for (final int threshold : thresholds) {
                        if (threshold == -count || (threshold > 0 && count >= threshold)) {
                            weight++;
                        }
                    }
                    bestBySize[size] = Math.max(bestBySize[size], bestBySize[size - count] + weight);
                }
            }
        }
        return score(trial) + Arrays.stream(bestBySize).max().orElse(0);
    }

    private void collectNativeRequirements() {
        for (final Band band : bands) {
            final List<Card> available = new ArrayList<>(band.candidates());
            for (final Card blocker : original.getBlockers(band.attacker())) {
                if (!mayMove(blocker) && !available.contains(blocker)) {
                    available.add(blocker);
                }
            }
            if (available.size() < band.minimum()) {
                continue;
            }
            for (final Card attacker : band.members()) {
                if (attacker.hasStartOfKeyword(MUST_BLOCK)) {
                    nativeRequirements.add(c -> !c.getBlockers(attacker).isEmpty());
                    addCountThreshold(band, 1);
                }
                if (attacker.hasStartOfKeyword(EXACTLY_ONE)) {
                    nativeRequirements.add(c -> c.getBlockers(attacker).size() == 1);
                    addCountThreshold(band, -1);
                }
                if (attacker.hasStartOfKeyword(AT_LEAST_TWO) && available.size() >= 2) {
                    nativeRequirements.add(c -> c.getBlockers(attacker).size() >= 2);
                    addCountThreshold(band, 2);
                }
                for (final Card blocker : available) {
                    if (attacker.hasStartOfKeyword(LURE)) {
                        addBlockPair(band, attacker, blocker);
                    }
                    if (blocker.getMustBlockCards().contains(attacker)) {
                        addBlockPair(band, attacker, blocker);
                    }
                }
                attacker.getKeywords().forEach(keyword -> {
                    final String text = keyword.getOriginal();
                    if (text.startsWith("MustBeBlockedBy ")) {
                        final String valid = text.substring("MustBeBlockedBy ".length());
                        final List<Card> matching = available.stream()
                                .filter(blocker -> blocker.isValid(valid, null, null, null)).collect(Collectors.toList());
                        if (!matching.isEmpty()) {
                            nativeRequirements.add(c -> matching.stream().anyMatch(c.getBlockers(attacker)::contains));
                            addCountThreshold(band, 1);
                        }
                    } else if (text.startsWith("MustBeBlockedByAll:")) {
                        final String valid = text.substring("MustBeBlockedByAll:".length());
                        available.stream().filter(blocker -> blocker.isValid(valid, null, null, null))
                                .forEach(blocker -> addBlockPair(band, attacker, blocker));
                    }
                });
            }
        }
        for (final Card blocker : blockers) {
            if (StaticAbilityMustBlock.blocksEachCombatIfAble(blocker)
                    && bands.stream().anyMatch(band -> band.candidates().contains(blocker))) {
                nativeRequirements.add(c -> !c.getAttackersBlockedBy(blocker).isEmpty());
                mustBlock.add(blocker);
            }
        }
    }

    private void addBlockPair(final Band band, final Card attacker, final Card blocker) {
        nativeRequirements.add(combat -> combat.getBlockers(attacker).contains(blocker));
        blockPairWeights.computeIfAbsent(band, unused -> new HashMap<>()).merge(blocker, 1, Integer::sum);
    }

    private void addCountThreshold(final Band band, final int threshold) {
        blockCountThresholds.computeIfAbsent(band, unused -> new ArrayList<>()).add(threshold);
    }

    private int score(final Combat combat) {
        int score = 0;
        for (final var requirement : requirements) {
            int blocked = 0;
            for (final Card attacker : requirement.attackers()) {
                if (!combat.getBlockers(attacker).isEmpty()) {
                    blocked++;
                }
            }
            score += Math.min(blocked, requirement.quota());
        }
        for (final Predicate<Combat> requirement : nativeRequirements) {
            if (requirement.test(combat)) {
                score++;
            }
        }
        return score;
    }

    private boolean legal(final Combat combat) {
        for (final Map.Entry<Player, Integer> entry : playerLimits.entrySet()) {
            if (combat.getAllBlockers().stream().filter(card -> card.getController().equals(entry.getKey())).count()
                    > entry.getValue()) {
                return false;
            }
        }
        return CombatUtil.validateBlockRestrictions(combat, defending,
                combat.getAllBlockers().filter(blocker -> blocker.getController().sharesTeamWith(defending))) == null;
    }

    private void saveIfBetter() {
        final int score = score(trial);
        if (score <= bestScore || !legal(trial)) {
            return;
        }
        bestScore = score;
        best = new LinkedHashMap<>();
        for (final Band band : bands) {
            best.put(band.attacker(), List.copyOf(trial.getBlockers(band.attacker())));
        }
    }

    void applyTo(final Combat combat) {
        for (final Map.Entry<Card, List<Card>> entry : best.entrySet()) {
            final Card attacker = entry.getKey();
            for (final Card blocker : combat.getBlockers(attacker)) {
                if (mayMove(blocker) && !entry.getValue().contains(blocker)) {
                    combat.removeBlockAssignment(attacker, blocker);
                }
            }
            for (final Card blocker : entry.getValue()) {
                if (mayMove(blocker) && !combat.getBlockers(attacker).contains(blocker)) {
                    combat.addBlocker(attacker, blocker);
                }
            }
        }
    }
}
