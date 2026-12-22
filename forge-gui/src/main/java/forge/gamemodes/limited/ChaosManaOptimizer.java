package forge.gamemodes.limited;

import forge.card.ColorSet;
import forge.card.MagicColor;
import forge.deck.Deck;
import forge.deck.DeckFormat;
import forge.deck.DeckSection;
import forge.item.PaperCard;
import forge.model.FModel;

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

import static forge.gamemodes.limited.ChaosReportFile.fields;

/** Last, optional stage of the non-Commander Full/Chaos deck builder. */
final class ChaosManaOptimizer {
    private static final long SEARCH_SEED = 0x4d414e4153454152L;
    private static final long REFINE_SEED = 0x4d414e4152454649L;
    private static final long VALIDATE_SEED = 0x4d414e4156414c49L;
    private static final int HORIZON = 8;
    private static final int MAX_TRIALS = 480;
    private static final int NODE_BUDGET = 2_000_000;
    private static final int SCENARIO_NODES = 8_000;
    private static final int MIN_GAIN = 3;
    private static final Set<String> BASICS = Set.of("Plains", "Island", "Swamp", "Mountain", "Forest", "Wastes");
    private static final double[][][] DRAW_ODDS = drawOdds();

    record Result(Deck deck, String status, int candidates, int evaluations, int cacheHits, int nodes,
                  ChaosManaDemand.Delta delta, Map<String, Object> evidence, boolean fallback) {
        Result withFallback() {
            return fallback ? this : new Result(deck, status, candidates, evaluations, cacheHits, nodes,
                    delta, evidence, true);
        }
    }

    private record Candidate(List<PaperCard> cards, ChaosManaPlan mana, double estimate, int lane) {}
    private record Scored(Candidate candidate, Measurements measurements) {}
    private record Demand(ChaosManaDemand.Probe probe, double value, ChaosManaDemand.Card self) {}
    private record Workload(List<Demand> demands, List<ChaosManaDemand.Probe> policy, double fixedValue) {}
    private record Measurements(double[] score, double[] early, double[] metrics) {
        double mean() {
            double sum = 0;
            for (double value : score) sum += value;
            return sum / score.length;
        }
    }

    private final ChaosRatings ratings;
    private final ChaosManaDemandReader reader = new ChaosManaDemandReader();
    private final Map<PaperCard, ChaosCardProfile> profiles = new IdentityHashMap<>();
    private final Map<PaperCard, ChaosManaPlan.Source> sources = new IdentityHashMap<>();
    private final Map<PaperCard, ChaosManaDemand.Card> resources = new IdentityHashMap<>();
    private final Map<PaperCard, Double> values = new IdentityHashMap<>();
    private final Map<PaperCard, Integer> available = new HashMap<>();
    private final Set<Map<PaperCard, Integer>> visited = new HashSet<>();
    private final Map<List<PaperCard>, Workload> workloads = new HashMap<>();
    private record EvaluationKey(List<ChaosManaDemand.Card> slots, Workload workload) {}

    private final Map<EvaluationKey, Measurements> evaluations = new HashMap<>();
    private final int budget;
    private final boolean report;
    private int trials, simulated, hits, nodes;
    private List<ChaosManaDemand.Card> reference;
    private Deck seed;
    private List<PaperCard> original;
    private ColorSet colors;
    private List<ChaosManaDemand.Probe> fixedEarly;
    private record Stage(Result result, Candidate candidate) {}

    ChaosManaOptimizer(ChaosRatings ratings, boolean report) {
        this(ratings, report, NODE_BUDGET);
    }

    ChaosManaOptimizer(ChaosRatings ratings, boolean report, int budget) {
        this.ratings = ratings;
        this.report = report;
        this.budget = budget;
    }

    Result improve(Deck originalDeck, List<PaperCard> stock, String landSetCode) {
        return improve(originalDeck, stock, landSetCode, false);
    }

    Result improveSources(Deck originalDeck, List<PaperCard> stock, String landSetCode) {
        return improve(originalDeck, stock, landSetCode, true);
    }

    private Result improve(Deck originalDeck, List<PaperCard> stock, String landSetCode, boolean fixedOnly) {
        seed = originalDeck;
        original = seed.getMain().toFlatList();
        Stage fixed = null;
        try {
            if (original.size() != 40 || stock.size() > 256) return result(seed, "unsupported_size", null, null, null);
            List<PaperCard> board = new ArrayList<>(seed.has(DeckSection.Sideboard)
                    ? seed.get(DeckSection.Sideboard).toFlatList() : List.of());
            original.forEach(c -> available.merge(c, 1, Integer::sum));
            board.forEach(c -> available.merge(c, 1, Integer::sum));
            reference = original.stream().map(this::resource).sorted(Comparator.comparing(ChaosManaDemand.Card::id)).collect(Collectors.toList());
            int mask = original.stream().filter(c -> !land(c)).mapToInt(ChaosManaPlan::demand).reduce(0, (a, b) -> a | b);
            colors = ColorSet.fromMask(mask & 31);
            var baseline = new Candidate(List.copyOf(original), new ChaosManaPlan(original, sources), 0, 0);
            if (original.stream().filter(ChaosManaOptimizer::land).filter(this::uncertainSource).count() > 2
                    || workload(baseline).demands().isEmpty()) {
                return result(seed, "insufficient_coverage", null, null, null);
            }
            fixedEarly = workload(baseline).demands().stream().filter(demand -> demand.self() == null)
                    .map(Demand::probe).filter(probe -> probe.cost().cmc() <= 4 && probe.deadline() <= 4)
                    .collect(Collectors.toList());
            var evaluator = evaluator(baseline);
            available.keySet().forEach(c -> values.put(c, value(c, evaluator)));
            List<PaperCard> basic = basics(landSetCode, mask);
            var guards = new ChaosDeckTuner(ratings, colors);
            var protection = guards.metrics(original, seed);
            visited.add(counts(original));
            fixed = search(baseline, baseline, seed, board, basic, stock, guards, protection, true);
            if (fixedOnly) return fixed.result();
            Result extended = search(fixed.candidate(), baseline, fixed.result().deck(), board, basic, stock,
                    guards, protection, false).result();
            return extended.deck() == fixed.result().deck() ? extended.withFallback() : extended;
        } catch (RuntimeException failure) {
            String status = "scenario_node_budget".equals(failure.getMessage()) ? "budget_exhausted"
                    : "failed_" + failure.getClass().getSimpleName();
            if (fixed != null && fixed.result().deck() != seed) {
                return new Result(fixed.result().deck(), status + "_fixed_kept", trials, simulated, hits, nodes,
                        fixed.result().delta(), fixed.result().evidence(), true);
            }
            return new Result(seed, status, trials, simulated, hits, nodes, null, Map.of(), true);
        }
    }

    private Stage search(Candidate parent, Candidate baseline, Deck fallback, List<PaperCard> board,
                         List<PaperCard> basic, List<PaperCard> stock, ChaosDeckTuner guards,
                         ChaosDeckTuner.Metrics protection, boolean fixed) {
        String fallbackStatus = fallback == seed ? "no_gain" : "accepted";
        long salt = fixed ? 0 : 0x5345434f4e445354L;
        var first = shortlist(parent, board, basic, fixed);
        if (first.isEmpty()) return new Stage(result(fallback, fallbackStatus, null, null, null), parent);
        evaluations.clear();
        var search = ChaosManaDemand.scenarios(24, 40, SEARCH_SEED ^ salt);
        var ranking = score(first, search);
        var second = new ArrayList<Candidate>();
        for (var row : ranking.subList(0, Math.min(2, ranking.size()))) {
            second.addAll(shortlist(row.candidate(), board, basic, fixed));
        }
        ranking.addAll(score(second, search));
        ranking.sort(Comparator.comparingDouble((Scored row) -> row.measurements().mean()).reversed());
        var start = evaluate(parent, search);
        var finalists = ranking.stream()
                .filter(row -> row.measurements().mean() > start.mean() && mean(row.measurements().early()) + .04 >= mean(start.early()))
                .filter(row -> validDemands(row.candidate(), baseline)
                        && ChaosDeckTuner.protect(guards.metrics(row.candidate().cards(), seed), protection, protection,
                        row.candidate().mana().lands() == baseline.mana().lands()) == null)
                .limit(3).map(Scored::candidate).collect(Collectors.toList());
        if (finalists.isEmpty()) return new Stage(result(fallback, fallbackStatus, null, null, null), parent);

        evaluations.clear();
        var refine = ChaosManaDemand.scenarios(64, 40, REFINE_SEED ^ salt);
        var refinedBaseline = evaluate(parent, refine);
        var best = score(finalists, refine).stream().filter(row -> row.measurements().mean() > refinedBaseline.mean()
                && mean(row.measurements().early()) + .035 >= mean(refinedBaseline.early())).findFirst().orElse(null);
        if (best == null) return new Stage(result(fallback, fallbackStatus, null, null, null), parent);

        evaluations.clear();
        var validation = ChaosManaDemand.scenarios(192, 40, VALIDATE_SEED ^ salt);
        var before = evaluate(parent, validation);
        var after = evaluate(best.candidate(), validation);
        var delta = difference(before.score(), after.score());
        var stability = difference(before.early(), after.early());
        var originalStability = parent == baseline ? stability : difference(evaluate(baseline, validation).early(), after.early());
        if (delta.low() <= MIN_GAIN || stability.low() < -.045 || originalStability.low() < -.045) {
            return new Stage(result(fallback, fallbackStatus, delta, before, after), parent);
        }
        Deck improved = (Deck) seed.copyTo(seed.getName());
        improved.getMain().clear();
        improved.getMain().add(best.candidate().cards());
        ChaosDeckTuner.reconcile(improved, stock);
        if (DeckFormat.Limited.getDeckConformanceProblem(improved) != null) {
            return new Stage(result(fallback, "invalid_candidate", delta, before, after), parent);
        }
        return new Stage(result(improved, "accepted", delta, before, after), best.candidate());
    }

    private static double mean(double[] values) {
        return java.util.Arrays.stream(values).average().orElse(0);
    }

    private static boolean validDemands(Candidate candidate, Candidate baseline) {
        return candidate.cards().stream().filter(card -> !land(card)).allMatch(card ->
                candidate.mana().castability(card) > 0
                        || baseline.cards().contains(card) && baseline.mana().castability(card) == 0);
    }

    private Result result(Deck deck, String status, ChaosManaDemand.Delta delta, Measurements before, Measurements after) {
        return new Result(deck, status, trials, simulated, hits, nodes, delta, !report ? Map.of() : fields(
                "beforeMana", original.stream().filter(c -> land(c) || accelerator(c)).map(ChaosDraftReport::printing).collect(Collectors.toList()),
                "afterMana", deck.getMain().toFlatList().stream().filter(c -> land(c) || accelerator(c)).map(ChaosDraftReport::printing).collect(Collectors.toList()),
                "removed", removed(original, deck.getMain().toFlatList()).stream().map(ChaosDraftReport::printing).collect(Collectors.toList()),
                "added", removed(deck.getMain().toFlatList(), original).stream().map(ChaosDraftReport::printing).collect(Collectors.toList()),
                "unmodeled", original.stream().filter(this::uncertainSource).distinct().map(c -> fields(
                        "printing", ChaosDraftReport.printing(c), "paths", reader.read(c).unknown())).collect(Collectors.toList()),
                "beforeMetrics", before == null ? null : metrics(before),
                "candidateMetrics", after == null ? null : metrics(after)), deck == seed);
    }

    private static Map<String, Object> metrics(Measurements result) {
        return fields("score", result.mean(), "landsByTurn2", result.metrics()[0], "landsByTurn3", result.metrics()[1],
                "landsByTurn4", result.metrics()[2], "freeFiveManaOnTurn5", result.metrics()[3],
                "freeSixManaOnTurn6", result.metrics()[4], "floodAtTurn6", result.metrics()[5],
                "onTime", result.metrics()[6], "byOneLate", result.metrics()[7], "byTwoLate", result.metrics()[8],
                "fixedEarlyByOneLate", mean(result.early()));
    }

    private static List<PaperCard> removed(List<PaperCard> before, List<PaperCard> after) {
        List<PaperCard> remaining = new ArrayList<>(after);
        return before.stream().filter(c -> !remaining.remove(c)).collect(Collectors.toList());
    }

    private List<Candidate> shortlist(Candidate parent, List<PaperCard> board, List<PaperCard> basic, boolean fixed) {
        var counts = counts(parent.cards());
        var pool = new ArrayList<>(board);
        pool.addAll(removed(original, parent.cards()));
        List<PaperCard> incoming = new ArrayList<>(basic);
        for (int kind = 0; kind < (fixed ? 1 : 3); kind++) {
            final int lane = kind;
            pool.stream().distinct().filter(c -> DeckSection.matchingSection(c) == DeckSection.Main)
                    .filter(c -> !uncertainSource(c) && (land(c) || changeableSpell(c)))
                    .filter(c -> kind(c) == lane && counts.getOrDefault(c, 0) < available.getOrDefault(c, 0))
                    .sorted(Comparator.comparingDouble((PaperCard c) -> parent.mana().castability(c)
                            * values.getOrDefault(c, 0d)).reversed()).limit(lane == 0 ? 6 : 3)
                    .forEach(incoming::add);
        }
        List<PaperCard> incomingCards = incoming.stream().distinct().collect(Collectors.toList());
        int[] indexes = java.util.stream.IntStream.range(0, parent.cards().size()).boxed()
                .sorted(Comparator.comparingDouble(i -> values.getOrDefault(parent.cards().get(i), 0d)))
                .mapToInt(Integer::intValue).toArray();
        var proposed = new ArrayList<Candidate>();
        Set<PaperCard> tested = new HashSet<>();
        int seedLands = originalLandCount();
        int spells = 0;
        for (int index : indexes) {
            PaperCard out = parent.cards().get(index);
            if (fixed && !land(out) || !tested.add(out) || uncertainSource(out) || !land(out) && !changeableSpell(out)) continue;
            if (kind(out) == 2 && ++spells > 4) continue;
            for (PaperCard in : incomingCards) {
                if (trials == MAX_TRIALS) break;
                if (out.equals(in) || !land(out) && !land(in) && kind(out) == kind(in)) continue;
                var cards = new ArrayList<>(parent.cards());
                cards.set(index, in);
                if (!visited.add(counts(cards))) continue;
                trials++;
                var mana = new ChaosManaPlan(cards, sources);
                if (mana.lands() < Math.min(15, seedLands) || mana.lands() > Math.max(20, seedLands)) continue;
                if (!fixed && !landFloor(mana.lands(), seedLands)) continue;
                if (land(out) && !land(in) && sources.computeIfAbsent(out, ChaosManaPlan::readSource).traits().independentEffect()) continue;
                if (!ChaosAiEvidence.deckAllowed(in, cards)) continue;
                int lane = land(out) && land(in) ? 0 : land(in) ? 1 : land(out) ? 2 : 3;
                proposed.add(new Candidate(List.copyOf(cards), mana, estimate(cards, mana), lane));
            }
        }
        proposed.sort(Comparator.comparingDouble(Candidate::estimate).reversed());
        var result = new ArrayList<Candidate>();
        for (int lane = 0; lane < 4; lane++) {
            final int selected = lane;
            proposed.stream().filter(c -> c.lane() == selected).limit(lane == 0 ? 4 : 2).forEach(result::add);
        }
        return result;
    }

    private int originalLandCount() {
        return (int) original.stream().filter(ChaosManaOptimizer::land).count();
    }

    private boolean landFloor(int lands, int baseline) {
        if (lands >= baseline) return true;
        long heavier = fixedEarly.stream().filter(probe -> probe.cost().cmc() >= 3).count();
        int turn = heavier * 3 >= fixedEarly.size() ? 3 : 2;
        double drop = (DRAW_ODDS[turn + 6][baseline][turn] + DRAW_ODDS[turn + 7][baseline][turn]
                - DRAW_ODDS[turn + 6][lands][turn] - DRAW_ODDS[turn + 7][lands][turn]) / 2;
        return drop <= (turn == 3 ? .045 : .055);
    }

    private double estimate(List<PaperCard> cards, ChaosManaPlan mana) {
        var lands = cards.stream().filter(ChaosManaOptimizer::land).map(this::resource).collect(Collectors.toList());
        int[] represented = new int[64];
        java.util.Arrays.fill(represented, -1);
        double score = -25 * DRAW_ODDS[12][mana.lands()][9];
        for (PaperCard card : cards) {
            double value = values.getOrDefault(card, 0d);
            if (value == 0) continue;
            if (land(card)) {
                score += value;
                continue;
            }
            var cost = reader.read(card).castingCost();
            if (!cost.known()) {
                score += value * .65;
                continue;
            }
            int turn = Math.min(7, Math.max(1, profiles.get(card).manaDeadline(cost.cmc(), accelerator(card))));
            int draws = turn + 6;
            double access = DRAW_ODDS[draws][mana.lands()][Math.min(10, cost.generic() + cost.pips().size())];
            for (int pip : cost.pips().stream().distinct().collect(Collectors.toList())) {
                if (represented[pip] < 0) {
                    represented[pip] = (int) lands.stream().filter(c -> c.source() != null
                            && c.source().units().stream().anyMatch(unit -> (pip & unit) != 0)).count();
                }
                int count = (int) cost.pips().stream().filter(p -> p == pip).count();
                access = Math.min(access, DRAW_ODDS[draws][represented[pip]][Math.min(10, count)]);
            }
            // The analytic screen ignores activation and competition among different pip masks.
            score += value * (.15 + .85 * (.8 * access + .2 * mana.castability(card)));
        }
        score += .2 * lands.stream()
                .filter(c -> c.source() != null && !c.tapped()).mapToInt(c -> c.source().units().size()).sum();
        return score;
    }

    private static double[][][] drawOdds() {
        double[][][] odds = new double[14][41][11];
        for (int draws = 0; draws < odds.length; draws++) {
            for (int sources = 0; sources <= 40; sources++) {
                for (int needed = 0; needed <= 10; needed++) {
                    double probability = 0;
                    for (int have = needed; have <= draws; have++) {
                        probability += choose(sources, have) * choose(40 - sources, draws - have) / choose(40, draws);
                    }
                    odds[draws][sources][needed] = probability;
                }
            }
        }
        return odds;
    }

    private static double choose(int all, int selected) {
        if (selected < 0 || selected > all) return 0;
        double result = 1;
        for (int i = 1; i <= selected; i++) result *= (all - i + 1.0) / i;
        return result;
    }

    private List<PaperCard> basics(String landSetCode, int mask) {
        return basics(landSetCode, mask, original);
    }

    static List<PaperCard> basics(String landSetCode, int mask, List<PaperCard> original) {
        String edition = landSetCode;
        if (edition == null) {
            edition = original.stream().filter(c -> BASICS.contains(c.getName()) && !c.getName().equals("Wastes"))
                    .map(PaperCard::getEdition).findFirst().orElse(null);
        }
        var db = FModel.getMagicDb().getCommonCards();
        List<PaperCard> basics = new ArrayList<>();
        for (int i = 0; i <= 5; i++) {
            if ((mask & (1 << i)) == 0 && !(i == 5 && mask == 0)) continue;
            String name = i == 5 ? "Wastes" : MagicColor.Constant.BASIC_LANDS.get(i);
            PaperCard card = edition == null ? db.getCard(name) : db.getCard(name, edition);
            if (card == null && name.equals("Wastes")) card = db.getCard(name);
            if (card != null && card.getMainFace().getType().isBasicLand() && !card.getMainFace().getType().isSnow()) {
                basics.add(card);
            }
        }
        return basics;
    }

    private boolean changeableSpell(PaperCard card) {
        return !card.hasBackFace() && reader.read(card).castingCost().known();
    }

    private int kind(PaperCard card) {
        return land(card) ? 0 : accelerator(card) ? 1 : 2;
    }

    private boolean accelerator(PaperCard card) {
        return !land(card) && (resource(card).source() != null || resource(card).fetch());
    }

    private boolean uncertainSource(PaperCard card) {
        var profile = reader.read(card);
        var source = sources.computeIfAbsent(card, ChaosManaPlan::readSource);
        if (resource(card).fetch() || resource(card).singleUse()) return false;
        if (land(card) && (card.hasBackFace() || card.getMainFace().getType().isSnow() || source.fetchesBasic())) return true;
        if (source.traits().kind() == ChaosManaTraits.Kind.FORMAT_UNAVAILABLE) return false;
        return (land(card) || profile.potentialMana() || source.output() > 0)
                && (resource(card).source() == null || !profile.unknown().isEmpty());
    }

    private ChaosManaDemand.Card resource(PaperCard card) {
        return resources.computeIfAbsent(card, this::readResource);
    }

    private ChaosManaDemand.Card readResource(PaperCard card) {
        var profile = reader.read(card);
        var special = ChaosManaSources.read(card, profile);
        if (special != null) return special;
        var source = sources.computeIfAbsent(card, ChaosManaPlan::readSource);
        var resource = profile.resource();
        boolean safe = source.traits().kind() == ChaosManaTraits.Kind.ORDINARY && !source.fetchesBasic()
                && !card.hasBackFace() && !card.getMainFace().getType().isSnow();
        if (safe && resource.source() != null) {
            return card.getMainFace().getType().isBasicLand() ? ChaosManaSources.basic(resource) : resource;
        }
        if (!land(card)) return ChaosManaDemand.BLANK;
        return ChaosManaDemand.resource(ChaosManaDemand.BLANK.cost(), true, false, false, null);
    }

    private static boolean land(PaperCard card) {
        return card.getMainFace().getType().isLand();
    }

    private static Map<PaperCard, Integer> counts(List<PaperCard> cards) {
        var result = new HashMap<PaperCard, Integer>();
        cards.forEach(c -> result.merge(c, 1, Integer::sum));
        return result;
    }

    private ChaosDraftEvaluator evaluator(Candidate candidate) {
        return new ChaosDraftEvaluator(ratings, candidate.cards(), colors, seed, true, true, candidate.mana(), profiles);
    }

    private double value(PaperCard card, ChaosDraftEvaluator evaluator) {
        var strength = evaluator.strength(card);
        if (strength.aiSupport() == ChaosAiEvidence.Status.UNSUPPORTED) return 0;
        if (land(card)) {
            return sources.computeIfAbsent(card, ChaosManaPlan::readSource).traits().independentEffect()
                    ? Math.max(0, evaluator.poolValue(card, strength) - ChaosCardValuation.UNKNOWN.value()) * .25 : 0;
        }
        if (evaluator.profile(card).manaOnly() || resource(card).singleUse() || resource(card).fetch()) return 0;
        double value = evaluator.poolValue(card, strength);
        if (strength.base().confidence() == ChaosCardValuation.Confidence.INSUFFICIENT) value *= .85;
        return accelerator(card) ? value * .5 : value;
    }

    private Workload workload(Candidate candidate) {
        return workloads.computeIfAbsent(candidate.cards(), unused -> {
            var evaluator = evaluator(candidate);
            var demands = new LinkedHashMap<Demand, Double>();
            var policy = new LinkedHashMap<ChaosManaDemand.Probe, Integer>();
            double fixed = 0;
            for (PaperCard card : candidate.cards()) {
                double value = value(card, evaluator);
                if (land(card)) {
                    fixed += value;
                    continue;
                }
                var cost = reader.read(card).castingCost();
                boolean ramp = accelerator(card);
                if (!cost.known() || cost.cmc() == 0 || cost.cmc() > HORIZON || cost.pips().size() > 10) {
                    fixed += value * (cost.known() && cost.cmc() == 0 ? 1 : .65);
                    continue;
                }
                int deadline = Math.min(HORIZON - 2, evaluator.profile(card).manaDeadline(cost.cmc(), ramp));
                var probe = new ChaosManaDemand.Probe(cost, deadline, 1);
                policy.merge(probe, Math.max(ramp ? 1 : 0, (int) Math.round(value / 10)), Integer::sum);
                if (value > 0) demands.merge(new Demand(probe, 0, ramp ? resource(card) : null), value, Double::sum);
            }
            List<Demand> queries = demands.entrySet().stream()
                    .map(e -> new Demand(e.getKey().probe(), e.getValue(), e.getKey().self())).collect(Collectors.toList());
            var weights = policy.entrySet().stream().map(e ->
                    new ChaosManaDemand.Probe(e.getKey().cost(), e.getKey().deadline(), e.getValue())).collect(Collectors.toList());
            return new Workload(queries, weights, fixed);
        });
    }

    // A fresh instance per finalist keeps the reference slots, workload and scenario bank local.
    double[] constructionScores(Deck deck, int[][] scenarios) {
        seed = deck;
        original = deck.getMain().toFlatList();
        int mask = original.stream().filter(c -> !land(c)).mapToInt(ChaosManaPlan::demand).reduce(0, (a, b) -> a | b);
        colors = ColorSet.fromMask(mask & 31);
        fixedEarly = List.of();
        reference = original.stream().map(this::resource).sorted(Comparator.comparing(ChaosManaDemand.Card::id)).collect(Collectors.toList());
        var candidate = new Candidate(original, new ChaosManaPlan(original, sources), 0, 0);
        return evaluate(candidate, scenarios).score();
    }

    int constructionNodes() {
        return nodes;
    }

    int constructionScenarioLimit() {
        return Math.min(SCENARIO_NODES, budget - nodes);
    }

    private List<Scored> score(List<Candidate> candidates, int[][] scenarios) {
        var rows = new ArrayList<Scored>();
        for (Candidate candidate : candidates) rows.add(new Scored(candidate, evaluate(candidate, scenarios)));
        rows.sort(Comparator.comparingDouble((Scored row) -> row.measurements().mean()).reversed());
        return rows;
    }

    private List<ChaosManaDemand.Card> slots(List<PaperCard> cards) {
        var remaining = new ArrayList<>(cards.stream().map(this::resource).collect(Collectors.toList()));
        var slots = new ArrayList<ChaosManaDemand.Card>();
        for (var card : reference) slots.add(remaining.remove(card) ? card : null);
        remaining.sort(Comparator.comparing(ChaosManaDemand.Card::id));
        int next = 0;
        for (int i = 0; i < slots.size(); i++) if (slots.get(i) == null) slots.set(i, remaining.get(next++));
        return List.copyOf(slots);
    }

    private Measurements evaluate(Candidate candidate, int[][] scenarios) {
        var workload = workload(candidate);
        var slots = slots(candidate.cards());
        var key = new EvaluationKey(slots, workload);
        var cached = evaluations.get(key);
        if (cached != null) {
            hits++;
            return cached;
        }
        double[] scores = new double[scenarios.length];
        double[] early = new double[scenarios.length];
        double[] metrics = new double[9];
        for (int i = 0; i < scenarios.length; i++) {
            var sample = new Sample(workload, fixedEarly, metrics, report);
            int remaining = budget - nodes;
            if (remaining <= 0) throw new IllegalStateException("scenario_node_budget");
            nodes += ChaosManaDemand.develop(slots, scenarios[i], (i & 1) != 0, HORIZON,
                    Math.min(SCENARIO_NODES, remaining), workload.policy(), List.of(), null, sample);
            scores[i] = sample.score();
            early[i] = sample.early();
        }
        simulated++;
        for (int j = 0; j < metrics.length; j++) metrics[j] /= scenarios.length;
        var result = new Measurements(scores, early, metrics);
        evaluations.put(key, result);
        return result;
    }

    private static final class Sample implements ChaosManaDemand.DevelopmentObserver {
        private final Workload workload;
        private final int[] paid;
        private final List<ChaosManaDemand.Probe> fixed;
        private final boolean[] fixedPaid;
        private final double[] metrics;
        private final boolean report;
        private double flood;

        Sample(Workload workload, List<ChaosManaDemand.Probe> fixed, double[] metrics, boolean report) {
            this.workload = workload;
            this.paid = new int[workload.demands().size()];
            this.fixed = fixed;
            this.fixedPaid = new boolean[fixed.size()];
            this.metrics = metrics;
            this.report = report;
        }

        @Override
        public void observe(ChaosManaDemand.Development board, int landsDrawn, int landsPlayed, int draws, boolean beforeRamp) {
            int turn = board.turn;
            var free = board.free();
            // A transient source spent in development counts there. It cannot satisfy a series of independent probes.
            if (free.stream().anyMatch(unit -> unit.parent() >= 0 && board.cards.get(unit.parent()).singleUse())) {
                free = free.stream().filter(unit -> unit.parent() < 0 || !board.cards.get(unit.parent()).singleUse())
                        .collect(Collectors.toList());
            }
            var activated = board.activated();
            if (beforeRamp) {
                if (turn >= 2 && turn <= 4 && landsPlayed >= turn) metrics[turn - 2]++;
                if (turn == 6 && landsDrawn >= draws - 3) {
                    metrics[5]++;
                    flood = 25;
                }
            }
            for (int i = 0; i < fixed.size(); i++) {
                var probe = fixed.get(i);
                if (!fixedPaid[i] && turn <= probe.deadline() + 1
                        && ChaosManaDemand.canFund(board, probe.cost(), workload.policy(), free, activated)) {
                    fixedPaid[i] = true;
                }
            }
            for (int i = 0; i < paid.length; i++) {
                var demand = workload.demands().get(i);
                if (paid[i] != 0 || turn > demand.probe().deadline() + 2) continue;
                var units = free;
                var filters = activated;
                if (demand.self() != null) {
                    if (!beforeRamp) continue;
                    units = free.stream().filter(u -> u.parent() >= 0 && !board.cards.get(u.parent()).equals(demand.self())).collect(Collectors.toList());
                    filters = activated.stream().filter(slot -> !board.cards.get(slot).equals(demand.self())).collect(Collectors.toList());
                }
                if (ChaosManaDemand.canFund(board, demand.probe().cost(), workload.policy(), units, filters)) paid[i] = turn;
            }
            // Optional diagnostics use a separate cheap lower bound so logging cannot consume search fuel.
            if (report && beforeRamp && (turn == 5 || turn == 6) && free.size() >= turn) metrics[turn - 2]++;
        }

        double score() {
            double score = workload.fixedValue() - flood;
            for (int i = 0; i < paid.length; i++) {
                var demand = workload.demands().get(i);
                int late = paid[i] - demand.probe().deadline();
                double access = paid[i] == 0 ? 0 : late <= 0 ? 1 : late == 1 ? .78 : .55;
                score += demand.value() * (.15 + .85 * access);
                if (paid[i] != 0) {
                    double weight = 1.0 / paid.length;
                    if (late <= 0) metrics[6] += weight;
                    if (late <= 1) metrics[7] += weight;
                    metrics[8] += weight;
                }
            }
            return score;
        }

        double early() {
            int count = 0;
            for (boolean funded : fixedPaid) if (funded) count++;
            return fixedPaid.length == 0 ? 1 : (double) count / fixedPaid.length;
        }
    }

    static ChaosManaDemand.Delta difference(double[] before, double[] after) {
        double sum = 0, squares = 0;
        for (int i = 0; i < before.length; i++) {
            double delta = after[i] - before[i];
            sum += delta;
            squares += delta * delta;
        }
        double mean = sum / before.length;
        double se = Math.sqrt(Math.max(0, squares - sum * mean) / (before.length * (before.length - 1.0)));
        return new ChaosManaDemand.Delta(mean, se, mean - 1.96 * se, mean + 1.96 * se);
    }
}
