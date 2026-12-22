package forge.gamemodes.limited;

import forge.card.ColorSet;
import forge.deck.Deck;
import forge.deck.DeckFormat;
import forge.deck.DeckSection;
import forge.item.PaperCard;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Single-seat bounded search. Only a validated copy may replace the production deck. */
final class ChaosDeckOptimizer {
    record Options(int proposals, int nodes, int maxSize, double synergy, boolean global) {}
    static final Options DEFAULT = new Options(240, 450000, 42, 6, true);
    record Result(Deck deck, String status, int candidates, int nodes, int masks, int linkedProposals, double gain) {}
    record Shape(int early, int pressure, int interaction, int ramp, int draw, int finishers) {
        double balance(int size) {
            // Missing functions at three draw horizons. Pressure and answers can substitute for each other.
            return -30 * (miss(early, size, 9) + miss(pressure + interaction, size, 11)
                    + miss(finishers + pressure + draw, size, 14));
        }
    }

    private record Plan(int mask, List<PaperCard> spells, double merit) {}
    private record Candidate(List<PaperCard> main, int mask, double estimate, double adjustment) {}
    private final ChaosRatings ratings;
    private final Options options;
    private final Map<PaperCard, ChaosCardProfile> profiles = new IdentityHashMap<>();
    private final Map<PaperCard, ChaosManaPlan.Source> sources = new IdentityHashMap<>();
    private final Map<PaperCard, ChaosDeckSynergy.Facts> facts = new IdentityHashMap<>();
    private final Map<PaperCard, Double> values = new IdentityHashMap<>();
    private final Map<PaperCard, ChaosManaDemand.Cost> costs = new IdentityHashMap<>();
    private final Set<Map<PaperCard, Integer>> seen = new HashSet<>();
    private final List<Candidate> beam = new ArrayList<>();
    private final List<PaperCard> spells = new ArrayList<>();
    private final List<PaperCard> lands = new ArrayList<>();
    private final Map<Integer, PaperCard> basics = new LinkedHashMap<>();
    private int nodes, attempts, masks, linkedProposals;
    private boolean started;

    ChaosDeckOptimizer(ChaosRatings ratings) {
        this(ratings, DEFAULT);
    }

    ChaosDeckOptimizer(ChaosRatings ratings, Options options) {
        this.ratings = ratings;
        this.options = options;
    }

    static double miss(int copies, int size, int draws) {
        double p = 1;
        for (int i = 0; i < Math.min(size, draws); i++) {
            p *= Math.max(0, size - copies - i) / (double) (size - i);
        }
        return p;
    }

    static boolean fits(ChaosManaDemand.Cost cost, int mask) {
        for (int pip : cost.pips()) {
            if ((pip & (mask | 32)) == 0) return false;
        }
        return true;
    }

    private static boolean land(PaperCard c) {
        return c.getMainFace().getType().isLand();
    }

    private ChaosDeckSynergy.Facts facts(PaperCard c) {
        return facts.computeIfAbsent(c, card -> ChaosDeckSynergy.read(card,
                profiles.computeIfAbsent(card, ChaosCardProfile::read)));
    }

    Shape shape(List<PaperCard> main) {
        int early = 0, pressure = 0, answers = 0, ramp = 0, draw = 0, finish = 0;
        for (var c : main) {
            if (land(c)) continue;
            var f = facts(c);
            boolean body = c.getMainFace().getType().isCreature() || f.fodder() > 0;
            boolean acceleration = f.profile().manaSource().output() > 0;
            if (f.turn() <= 2 && (body || acceleration || f.profile().interaction())) early++;
            if (body && f.turn() <= 3) pressure++;
            else if (f.profile().interaction()) answers++;
            if (acceleration) ramp++;
            if (f.provides().contains(ChaosDeckSynergy.Event.DRAW)) draw++;
            if (body && f.turn() >= 4) finish++;
        }
        return new Shape(early, pressure, answers, ramp, draw, finish);
    }

    private double adjustment(List<PaperCard> main) {
        double synergy = options.synergy() == 0 ? 0 : ChaosDeckSynergy.measure(
                main.stream().map(this::facts).collect(Collectors.toList()), main.size()).density();
        return shape(main).balance(main.size()) + synergy * options.synergy();
    }

    Result optimize(Deck control, List<PaperCard> stock, String edition) {
        if (started) {
            return new ChaosDeckOptimizer(ratings, options).optimize(control, stock, edition);
        }
        started = true;
        try {
            if (stock.size() > 256 || !options.global()) return result(control, "control", 0);
            var original = control.getMain().toFlatList();
            var evaluator = new ChaosDraftEvaluator(ratings, stock, ColorSet.fromMask(31), control,
                    true, true, null, profiles);
            for (var c : stock) {
                if (DeckSection.matchingSection(c) != DeckSection.Main || !ChaosAiEvidence.deckAllowed(c, stock)) continue;
                if (land(c)) {
                    lands.add(c);
                } else {
                    var strength = evaluator.strength(c);
                    if (strength.aiSupport() == ChaosAiEvidence.Status.UNSUPPORTED) continue;
                    costs.put(c, ChaosManaDemandReader.castingCost(c));
                    values.put(c, evaluator.poolValue(c, strength));
                    spells.add(c);
                }
            }
            for (var basic : ChaosManaOptimizer.basics(edition, 63, original)) {
                basics.put(ChaosManaPlan.readSource(basic).produces() & 63, basic);
            }
            spells.sort(Comparator.comparingDouble((PaperCard c) -> values.get(c)).reversed());
            List<Plan> plans = new ArrayList<>();
            for (int mask = 0; mask < 32; mask++) {
                masks++;
                List<PaperCard> pool = new ArrayList<>();
                for (var c : spells) if (fits(costs.get(c), mask)) pool.add(c);
                if (pool.size() < 18) continue;
                var top = pool.subList(0, Math.min(23, pool.size()));
                double merit = top.stream().mapToDouble(values::get).sum() + shape(top).balance(40);
                plans.add(new Plan(mask, pool, merit));
            }
            plans.sort(Comparator.comparingDouble(Plan::merit).reversed());
            Set<List<PaperCard>> seeds = new HashSet<>();
            for (var plan : plans) {
                if (!seeds.add(plan.spells().subList(0, Math.min(25, plan.spells().size())))) continue;
                seed(plan);
                if (seeds.size() >= 6) break;
            }
            if (attempts >= options.proposals()) return result(control, "proposal_budget", 0);
            for (var parent : best(4)) expand(parent);
            if (attempts >= options.proposals()) return result(control, "proposal_budget", 0);
            if (beam.isEmpty()) return result(control, "no_candidate", 0);
            var finalists = new ArrayList<>(best(4));
            for (int size = 40; size <= options.maxSize() && size <= stock.size() + 40; size++) {
                int target = size;
                beam.stream().filter(c -> c.main().size() == target && !finalists.contains(c))
                        .max(Comparator.comparingDouble(Candidate::estimate)).ifPresent(finalists::add);
            }
            var before = scores(control, adjustment(original), 48, 17311);
            double best = 0;
            Deck winner = null;
            double offset = 0;
            for (var candidate : finalists) {
                Deck copy = (Deck) control.copyTo(control.getName());
                copy.getMain().clear();
                copy.getMain().add(candidate.main());
                ChaosDeckTuner.reconcile(copy, stock, candidate.main().size());
                if (DeckFormat.Limited.getDeckConformanceProblem(copy) != null) continue;
                var delta = ChaosManaOptimizer.difference(before, scores(copy, candidate.adjustment(), 48, 17311));
                if (delta.mean() > best) {
                    best = delta.mean();
                    winner = copy;
                    offset = candidate.adjustment();
                }
            }
            if (winner == null) return result(control, "no_gain", 0);
            var gain = ChaosManaOptimizer.difference(scores(control, adjustment(original), 160, 83917),
                    scores(winner, offset, 160, 83917));
            return gain.low() > 0 ? result(winner, "accepted", gain.mean()) : result(control, "uncertain", gain.mean());
        } catch (RuntimeException error) {
            if ("scenario_node_budget".equals(error.getMessage())) return result(control, "node_budget", 0);
            System.err.println("ChaosDeckOptimizer kept control: " + error);
            return result(control, "failed_" + error.getClass().getSimpleName(), 0);
        }
    }

    private Result result(Deck deck, String status, double gain) {
        return new Result(deck, status, seen.size(), nodes, masks, linkedProposals, gain);
    }

    private double[] scores(Deck deck, double adjustment, int samples, long seed) {
        int size = deck.getMain().countAll();
        var engine = new ChaosManaOptimizer(ratings, false, options.nodes() - nodes);
        double[] scores;
        try {
            scores = engine.constructionScores(deck, ChaosManaDemand.scenarios(samples, size, seed));
        } catch (IllegalStateException error) {
            if ("scenario_node_budget".equals(error.getMessage())) {
                // develop() throws before returning the final scenario's node count.
                nodes += engine.constructionNodes() + engine.constructionScenarioLimit();
            }
            throw error;
        }
        nodes += engine.constructionNodes();
        for (int i = 0; i < scores.length; i++) scores[i] = scores[i] * 40 / size + adjustment;
        return scores;
    }

    private List<Candidate> best(int limit) {
        return beam.stream().sorted(Comparator.comparingDouble(Candidate::estimate).reversed())
                .limit(limit).collect(Collectors.toList());
    }

    private void seed(Plan plan) {
        var pool = plan.spells();
        double average = pool.stream().limit(23).mapToInt(c -> costs.get(c).cmc()).average().orElse(3);
        var shape = shape(pool.subList(0, Math.min(23, pool.size())));
        int target = (int) Math.round(14 + average - Math.min(2, shape.ramp() / 3.0));
        for (int size = 40; size <= options.maxSize() && attempts < options.proposals(); size++) {
            for (int count = target - 2; count <= target + 2; count++) {
                int n = size - count;
                if (n > 0 && n <= pool.size()) propose(pool.subList(0, n), plan.mask(), count, 0);
            }
        }
    }

    private void expand(Candidate parent) {
        var core = parent.main().stream().filter(c -> !land(c)).collect(Collectors.toList());
        int count = parent.main().size() - core.size();
        var board = new ArrayList<>(spells);
        core.forEach(board::remove);
        if (options.synergy() > 0) {
            // Search explicit payoff/enabler pairs even when neither is near the rating cutoff.
            int pairs = 0;
            for (var payoff : board) {
                var f = facts(payoff);
                if (f.watches().isEmpty() && !f.outlet()) continue;
                for (var enabler : board) {
                    if (payoff == enabler) continue;
                    var g = facts(enabler);
                    if (java.util.Collections.disjoint(f.watches(), g.provides()) && !(f.outlet() && g.fodder() > 0)) continue;
                    if (attempts >= options.proposals()) return;
                    linkedProposals++;
                    var next = new ArrayList<>(core.subList(0, core.size() - 2));
                    next.add(payoff);
                    next.add(enabler);
                    propose(next, parent.mask() | ((ChaosManaPlan.demand(payoff) | ChaosManaPlan.demand(enabler)) & 31), count, 0);
                    if (++pairs >= 4) break;
                }
                if (pairs >= 4) break;
            }
        }
        for (int shift : new int[]{-1, 1}) propose(core, parent.mask(), count, shift);
        for (int i = 0; i < Math.min(8, board.size()); i++) {
            for (int width = 1; width <= 2 && i + width <= board.size(); width++) {
                if (attempts >= options.proposals()) return;
                var next = new ArrayList<>(core);
                var additions = board.subList(i, i + width);
                next.subList(next.size() - width, next.size()).clear();
                next.addAll(additions);
                int mask = parent.mask();
                for (var c : additions) mask |= ChaosManaPlan.demand(c) & 31;
                propose(next, mask, count, 0);
            }
        }
    }

    private void propose(List<PaperCard> core, int mask, int count, int shift) {
        if (attempts >= options.proposals() || count < 0) return;
        attempts++;
        double[] need = new double[6];
        for (var spell : core) {
            for (int pip : costs.get(spell).pips()) {
                int allowed = pip & (mask | 32);
                if (allowed == 0) return;
                for (int i = 0; i < 6; i++) {
                    if ((allowed & (1 << i)) != 0) need[i] += 1.0 / Integer.bitCount(allowed);
                }
            }
        }
        var main = new ArrayList<>(core);
        int[] have = new int[6];
        for (var land : lands) {
            if (main.size() == core.size() + count) break;
            var source = sources.computeIfAbsent(land, ChaosManaPlan::readSource);
            int hits = 0;
            for (int i = 0; i < 6; i++) if (need[i] > 0 && (source.produces() & (1 << i)) != 0) hits++;
            if (hits < 2 && !source.fetchesBasic() && !(hits > 0 && source.traits().independentEffect())) continue;
            main.add(land);
            for (int i = 0; i < 6; i++) if ((source.produces() & (1 << i)) != 0) have[i]++;
        }
        while (main.size() < core.size() + count) {
            double best = -1;
            int color = -1;
            for (int i = 0; i < 6; i++) {
                if (!basics.containsKey(1 << i)) continue;
                double weight = Math.sqrt(need[i]) / (1 + have[i]);
                if (weight > best || weight == best && i == 5) {
                    color = i;
                    best = weight;
                }
            }
            if (color < 0) return;
            if (shift != 0 && main.size() == core.size() + count - 1) {
                for (int j = 1; j < 6; j++) {
                    int other = Math.floorMod(color + shift * j, 6);
                    if (need[other] > 0 && basics.containsKey(1 << other)) {
                        color = other;
                        break;
                    }
                }
            }
            main.add(basics.get(1 << color));
            have[color]++;
        }
        Map<PaperCard, Integer> key = new HashMap<>();
        main.forEach(c -> key.merge(c, 1, Integer::sum));
        if (!seen.add(key) || main.stream().anyMatch(c -> !ChaosAiEvidence.deckAllowed(c, main))) return;
        var mana = new ChaosManaPlan(main, sources);
        double total = 0;
        for (var card : core) {
            double access = mana.castability(card);
            if (access == 0 && costs.get(card).known()) return;
            total += values.get(card) * access;
        }
        double adjustment = adjustment(main);
        double early = 1 - miss(count, main.size(), 9) - count * 9.0 / main.size() * miss(count - 1, main.size() - 1, 8);
        beam.add(new Candidate(main, mask, total * 40 / main.size() * early + adjustment, adjustment));
    }
}
