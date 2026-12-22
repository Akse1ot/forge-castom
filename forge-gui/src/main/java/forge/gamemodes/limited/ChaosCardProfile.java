package forge.gamemodes.limited;

import com.google.common.collect.Iterables;
import forge.StaticData;
import forge.card.CardType;
import forge.card.DeckHints;
import forge.card.ICardFace;
import forge.card.mana.ManaAtom;
import forge.card.mana.ManaCostShard;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.ability.AbilityFactory;
import forge.game.ability.ApiType;
import forge.game.card.sticker.StickerKind;
import forge.game.cost.Cost;
import forge.item.PaperCard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Limited heuristics over reachable script records, with no live Game or hidden draft data. */
final class ChaosCardProfile {
    private static final Set<String> GRANTED_RECORDS = Set.of("AddAbility", "AddTrigger", "AddStaticAbility",
            "AddReplacementEffect");
    private static final java.util.regex.Pattern SACRIFICE_DRAW_COST =
            java.util.regex.Pattern.compile("(?:(\\d{1,2}) )?(T )?Sac<1/CARDNAME>");
    private static final java.util.regex.Pattern SELECTIVE_SACRIFICE =
            java.util.regex.Pattern.compile("Sac<1/(?!CARDNAME[/>]|Creature[/>]|Permanent[/>])[^>]+>");
    private static final Set<String> COMBAT_KEYWORDS = Set.of("Flying", "Deathtouch", "First Strike",
            "Double Strike", "Menace", "Reach", "Trample", "Vigilance", "Haste", "Lifelink", "Defender");
    private static final int PAY_LIFE = 1;
    private static final int DISCARD = 2;
    private static final int SACRIFICE = 4;
    enum Support { INDEPENDENT, AVAILABLE, POTENTIAL, UNAVAILABLE, UNKNOWN }

    record Strength(Double value, Double external, String source, Support support, Double standalone,
                    double availableContribution, double unavailableContribution, String dependencyReason,
                    ChaosAiEvidence.Status aiSupport, String aiEvidence, boolean enhancedLand,
                    ChaosCardValuation.Base base) {}

    private record Effect(ApiType api, Map<String, String> params, boolean conditional, boolean mechanicalConditional,
                          boolean underSpell, ChaosAiEvidence.Assessment ai, ChaosManaAmount manaAmount, int damage) {}
    private record StickerOption(StickerKind kind, int tickets) {}
    private record Strategy(String reason, Support support, double standalone, double ceiling) {}

    static final class Context {
        private final List<ChaosCardProfile> picked;
        private final List<PaperCard> rawPicked;
        private final int attractions;
        private final int contraptions;
        private final List<StickerOption> stickers;
        private final boolean deckBuilding;
        private final boolean forAi;

        Context(List<ChaosCardProfile> picked, List<PaperCard> rawPicked, Deck deck, boolean deckBuilding, boolean forAi) {
            this.picked = picked;
            this.rawPicked = rawPicked;
            this.deckBuilding = deckBuilding;
            this.forAi = forAi;
            attractions = section(deck, DeckSection.Attractions).size();
            contraptions = section(deck, DeckSection.Contraptions).size();
            stickers = section(deck, DeckSection.Stickers).stream().limit(3)
                    .flatMap(sheet -> stickerOptions(sheet.getMainFace()).stream()).collect(Collectors.collectingAndThen(
                            Collectors.toList(), Collections::unmodifiableList));
        }

        private static List<PaperCard> section(Deck deck, DeckSection section) {
            return deck == null || !deck.has(section) ? List.of()
                    : deck.get(section).toFlatList().stream().filter(section::validate).collect(Collectors.collectingAndThen(
                            Collectors.toList(), Collections::unmodifiableList));
        }
    }

    private final PaperCard card;
    private final List<Effect> effects = new ArrayList<>();
    private final List<ChaosRequirement> requirements = new ArrayList<>();
    private final List<CardType> tokens = new ArrayList<>();
    private int disposableBodies;
    private boolean unresolvedToken;
    private int primarySpellRoots;
    private boolean rollsMatter;
    private boolean unknown;
    private ChaosManaPlan.Source manaSource;
    private Double standalone;
    private ChaosCardValuation.Base mechanicalBase;
    private int extraSpellCosts;
    private boolean combatRestriction;
    private boolean dependentSpell;
    private double tokenValue;
    private int recurringTriggers;
    private Map<String, String> recurringEffect;
    private int themeTriggers;
    private int mainTriggers;
    private int themeEvents;
    private int suppliedEvents;
    private boolean selectiveActivation;
    private int entryCounters;
    private boolean hasStaticOrReplacement;

    private ChaosCardProfile(PaperCard card) {
        this.card = card;
        unknown = card.getRules().isVariant();
    }

    ChaosManaPlan.Source manaSource() {
        if (manaSource == null) {
            manaSource = ChaosManaPlan.readSource(card);
        }
        return manaSource;
    }

    static ChaosCardProfile read(PaperCard card) {
        ChaosCardProfile profile = new ChaosCardProfile(card);
        for (ICardFace face : card.getAllFaces()) {
            boolean alternative = face != card.getMainFace();
            Map<String, String> variables = variables(face);
            for (String root : face.getAbilities()) {
                Map<String, String> params = AbilityFactory.getMapParams(root);
                if (!alternative && params.containsKey("SP")) {
                    profile.primarySpellRoots++;
                    if (hasExtraCost(params.get("Cost"))) {
                        profile.extraSpellCosts++;
                    }
                }
                if (!alternative && params.containsKey("AB")) {
                    profile.selectiveActivation |= SELECTIVE_SACRIFICE.matcher(params.getOrDefault("Cost", "")).find();
                }
                if (!alternative) {
                    profile.suppliedEvents |= costEvents(params.getOrDefault("Cost", ""));
                }
                ChaosRequirement requirement = alternative ? null : ChaosRequirement.fromSpell(params);
                if (requirement != null) {
                    profile.requirements.add(requirement);
                }
                profile.walk(root, variables, alternative, true, false, new HashSet<>(), 0);
            }
            for (String root : face.getTriggers()) {
                Map<String, String> trigger = AbilityFactory.getMapParams(root);
                String mode = trigger.get("Mode");
                profile.rollsMatter |= ("RolledDie".equals(mode) || "RolledDieOnce".equals(mode))
                        && !"Opponent".equals(trigger.get("ValidPlayer"));
                boolean selfEtb = "ChangesZone".equals(mode) && "Card.Self".equals(trigger.get("ValidCard"))
                        && "Battlefield".equals(trigger.get("Destination"));
                if (!alternative) {
                    profile.mainTriggers++;
                    int event = switch (trigger.getOrDefault("Mode", "")) {
                        case "PayLife" -> PAY_LIFE;
                        case "Discarded", "DiscardedAll" -> DISCARD;
                        case "Sacrificed", "SacrificedOnce" -> SACRIFICE;
                        default -> 0;
                    };
                    if (event != 0 && ("You".equals(trigger.get("ValidPlayer"))
                            || "Permanent.YouCtrl".equals(trigger.get("ValidCard")))) {
                        profile.themeTriggers++;
                        profile.themeEvents |= event;
                    }
                    profile.readRecurringEffect(trigger, variables);
                }
                profile.walk(root, variables, alternative || !selfEtb, trigger.containsKey("OptionalDecider"),
                        false, alternative || !selfEtb || !"Any".equals(trigger.getOrDefault("Origin", "Any")),
                        new HashSet<>(), 0);
            }
            for (String root : face.getReplacements()) {
                profile.hasStaticOrReplacement |= !alternative;
                ChaosRequirement requirement = ChaosRequirement.fromReplacement(AbilityFactory.getMapParams(root), variables);
                if (requirement != null) {
                    profile.requirements.add(requirement);
                }
                profile.walk(root, variables, true, false, false, new HashSet<>(), 0);
            }
            for (String root : face.getStaticAbilities()) {
                profile.hasStaticOrReplacement |= !alternative;
                Map<String, String> params = AbilityFactory.getMapParams(root);
                String mode = params.getOrDefault("Mode", "");
                profile.combatRestriction |= !alternative && "Card.Self".equals(params.get("ValidCard"))
                        && (mode.contains("CantAttack") || mode.contains("CantBlock"));
                ChaosRequirement requirement = ChaosRequirement.fromStatic(params);
                if (requirement != null) {
                    profile.requirements.add(requirement);
                }
                profile.walk(root, variables, true, false, false, new HashSet<>(), 0);
            }
            for (String keyword : face.getKeywords()) {
                if (!alternative && keyword.matches("etbCounter:P1P1:[1-5]")) {
                    profile.entryCounters += smallNumber(keyword.substring("etbCounter:P1P1:".length()));
                }
                if (keyword.startsWith("ETBReplacement:")) {
                    String[] parts = keyword.split(":", 4);
                    if (parts.length >= 3 && variables.containsKey(parts[2])) {
                        profile.walk(variables.get(parts[2]), variables, false, true, false, new HashSet<>(), 0);
                    }
                }
            }
        }
        profile.readTokens();
        profile.standalone = profile.readStandalone();
        profile.dependentSpell = profile.fullyDependentSpell();
        return profile;
    }

    private static boolean hasExtraCost(String cost) {
        if (cost == null) {
            return false;
        }
        try {
            return !new Cost(cost, false).isOnlyManaCost();
        } catch (RuntimeException unrecognizedCost) {
            return true;
        }
    }

    private static int costEvents(String cost) {
        return (cost.contains("PayLife<") ? PAY_LIFE : 0)
                | (cost.contains("Discard<") ? DISCARD : 0)
                | (cost.contains("Sac<") ? SACRIFICE : 0);
    }

    private void readRecurringEffect(Map<String, String> trigger, Map<String, String> variables) {
        String mode = trigger.get("Mode");
        boolean landfall = "ChangesZone".equals(mode) && "Land.YouCtrl".equals(trigger.get("ValidCard"))
                && "Battlefield".equals(trigger.get("Destination")) && "Any".equals(trigger.getOrDefault("Origin", "Any"));
        boolean combat = "Attacks".equals(mode) && "Card.Self".equals(trigger.get("ValidCard"));
        boolean end = "Phase".equals(mode) && "You".equals(trigger.get("ValidPlayer"))
                && "End of Turn".equals(trigger.get("Phase"));
        if (!(landfall || combat || end) || trigger.keySet().stream().anyMatch(k -> k.startsWith("Check")
                || k.startsWith("IsPresent") || k.startsWith("Condition") || k.startsWith("Optional"))) {
            return;
        }
        String execute = variables.get(trigger.get("Execute"));
        if (execute == null) {
            return;
        }
        var params = AbilityFactory.getMapParams(execute);
        if (params.keySet().stream().anyMatch(k -> k.startsWith("Condition") || k.equals("UnlessCost")
                || k.startsWith("Check") || k.equals("ValidTgts"))) {
            return;
        }
        String api = params.getOrDefault("DB", "");
        int value = 0;
        if ("Self".equals(params.get("Defined")) && "P1P1".equals(params.get("CounterType"))) {
            if ("MultiplyCounter".equals(api)) {
                value = landfall ? 3 : 2;
            } else if ("PutCounter".equals(api)) {
                value = Math.min(2, smallNumber(params.getOrDefault("CounterNum", "1")));
            }
        } else if ("Draw".equals(api) && isOwnEffect(params) && smallNumber(params.getOrDefault("NumCards", "1")) > 0) {
            value = 4;
        }
        if (value > recurringTriggers) {
            recurringTriggers = value;
            recurringEffect = params;
        }
    }

    private void walk(String record, Map<String, String> variables, boolean conditional, boolean voluntary,
                      boolean underSpell, Set<String> chain, int depth) {
        walk(record, variables, conditional, voluntary, underSpell, conditional, chain, depth);
    }

    private void walk(String record, Map<String, String> variables, boolean conditional, boolean voluntary,
                      boolean underSpell, boolean mechanicalConditional, Set<String> chain, int depth) {
        if (depth >= 12 || effects.size() >= 64 || !chain.add(record)) {
            unknown = true;
            return;
        }
        Map<String, String> params = AbilityFactory.getMapParams(record);
        boolean spell = underSpell || params.containsKey("SP");
        boolean condition = params.keySet().stream().anyMatch(key -> key.startsWith("Condition"))
                || params.containsKey("CheckSVar") || params.containsKey("UnlessCost");
        boolean gated = conditional || condition;
        boolean mechanicalGated = mechanicalConditional || condition || params.containsKey("Activation")
                || params.containsKey("ValidHost") || params.containsKey("ValidSpell");
        for (String key : List.of("SP", "AB", "DB", "ST")) {
            String name = params.get(key);
            if (name != null) {
                ApiType api;
                try {
                    api = ApiType.smartValueOf(name);
                } catch (RuntimeException invalidApi) {
                    api = null;
                }
                if (api == null) {
                    unknown = true;
                } else {
                    boolean choice = voluntary || params.containsKey("AB") || params.containsKey("SP")
                            || params.containsKey("OptionalDecider");
                    effects.add(new Effect(api, params, gated, mechanicalGated, spell,
                            ChaosAiEvidence.assess(api, params, choice),
                            api == ApiType.Mana ? ChaosManaAmount.read(params, variables::get) : null,
                            api == ApiType.DealDamage ? minimumDamage(params.get("NumDmg"), variables) : 0));
                    if (!mechanicalGated && isOwnEffect(params)) {
                        suppliedEvents |= api == ApiType.Discard ? DISCARD : api == ApiType.Sacrifice ? SACRIFICE : 0;
                    }
                }
                break;
            }
        }
        for (String key : params.keySet()) {
            if (key.equals("SubAbility") || key.equals("ReplaceWith") || GRANTED_RECORDS.contains(key)
                    || AbilityFactory.additionalAbilityKeys.contains(key)
                    || (key.equals("Choices") && "Charm".equals(params.get("SP")))) {
                for (String name : params.get(key).split(GRANTED_RECORDS.contains(key) ? " & " : ",")) {
                    String child = variables.get(name.trim());
                    if (child == null) {
                        unknown = true;
                    } else {
                        boolean direct = key.equals("Execute") || key.equals("SubAbility");
                        boolean modal = key.equals("Choices") && "Charm".equals(params.get("SP"))
                                && "1".equals(params.getOrDefault("CharmNum", "1"))
                                && !params.containsKey("ChoiceRestriction") && !params.containsKey("MinCharmNum");
                        walk(child, variables, gated || !direct, voluntary, spell,
                                mechanicalGated || !(direct || modal) || params.containsKey("AB"), chain, depth + 1);
                    }
                }
            }
        }
        chain.remove(record);
    }

    Strength strength(ChaosRatings.Rating external, Context context) {
        return strength(ChaosCardValuation.rated(card, external), external, context);
    }

    Strength strength(ChaosCardValuation.Base rated, ChaosRatings.Rating external, Context context) {
        Double rating = rated == null ? null : rated.value();
        Double baseline = standalone;
        List<Map.Entry<String, Support>> dependencies = new ArrayList<>();
        Set<String> evidence = new java.util.LinkedHashSet<>();
        boolean uncertain = unknown;
        boolean missing = false;
        boolean possible = false;
        boolean supported = false;
        boolean aiBlocks = false;
        boolean aiPartial = false;
        boolean aiUnknown = false;
        boolean blockedActivation = false;
        double contribution = 0;
        double unavailable = 0;
        double selectorLoss = 0;
        Strategy strategy = strategy(context);
        ChaosCardValuation.Base base = rated == null ? mechanicalBase(strategy) : rated;
        for (Effect effect : effects) {
            Support state = support(effect, context);
            if (state != Support.INDEPENDENT) {
                dependencies.add(Map.entry(effect.api().name(), state));
            }
            double weight = switch (effect.api()) {
                case OpenAttraction, AssembleContraption -> 8;
                case RollDice, PutSticker -> 5;
                case PutCounter -> 2;
                default -> 0;
            };
            contribution += state == Support.AVAILABLE ? weight : 0;
            unavailable += state == Support.UNAVAILABLE || state == Support.POTENTIAL ? weight : 0;
            if (isVisit(effect) && context.picked.stream().anyMatch(profile -> profile.rollsMatter)) {
                contribution += 3;
            }
            ChaosAiEvidence.Assessment ai = effect.ai();
            boolean primaryPath = primarySpellRoots == 1 && effect.underSpell() && !effect.conditional();
            boolean auxiliaryVeto = primaryPath && state == Support.UNAVAILABLE
                    && (effect.api() == ApiType.OpenAttraction || effect.api() == ApiType.AssembleContraption);
            aiBlocks |= (ai.status() == ChaosAiEvidence.Status.UNSUPPORTED && primaryPath) || auxiliaryVeto;
            blockedActivation |= ai.status() == ChaosAiEvidence.Status.UNSUPPORTED && effect.params().containsKey("AB");
            aiPartial |= ai.status() == ChaosAiEvidence.Status.PARTIAL || ai.status() == ChaosAiEvidence.Status.UNSUPPORTED;
            aiUnknown |= ai.status() == ChaosAiEvidence.Status.UNKNOWN;
            evidence.add(auxiliaryVeto ? "auxiliary_deck_required_by_chkDrawback:" + effect.api() : ai.reason());
        }
        for (ChaosRequirement requirement : requirements) {
            Support state = support(requirement, context);
            dependencies.add(Map.entry(requirement.kind() + ":" + requirement.selector(), state));
            contribution += state == Support.AVAILABLE ? requirement.value() : 0;
            if (state == Support.UNAVAILABLE || state == Support.POTENTIAL) {
                unavailable += requirement.value();
                selectorLoss += state == Support.POTENTIAL ? requirement.value() * .5 : requirement.value();
            }
        }
        if (strategy != null) {
            dependencies.add(Map.entry(strategy.reason(), strategy.support()));
        }
        DeckHints needs = card.getRules().getAiHints().getDeckNeeds();
        boolean hasNeeds = needs != null && needs.isValid();
        boolean needsMatch = false;
        if (hasNeeds) {
            needsMatch = needs.filter(otherCards(context)).iterator().hasNext();
            dependencies.add(Map.entry("DeckNeeds", needsMatch ? Support.POTENTIAL : Support.UNKNOWN));
        }
        DeckHints hints = card.getRules().getAiHints().getDeckHints();
        boolean hintsMatch = hints != null && hints.isValid() && hints.filter(otherCards(context)).iterator().hasNext();
        if (hintsMatch) {
            dependencies.add(Map.entry("DeckHints", Support.POTENTIAL));
        }
        for (var dependency : dependencies) {
            Support state = dependency.getValue();
            uncertain |= state == Support.UNKNOWN;
            missing |= state == Support.UNAVAILABLE;
            possible |= state == Support.POTENTIAL;
            supported |= state == Support.AVAILABLE;
        }
        Support status = missing ? Support.UNAVAILABLE : supported ? Support.AVAILABLE : possible ? Support.POTENTIAL
                : uncertain ? Support.UNKNOWN : Support.INDEPENDENT;
        ChaosAiEvidence.Status ai = aiBlocks ? ChaosAiEvidence.Status.UNSUPPORTED
                : aiPartial ? ChaosAiEvidence.Status.PARTIAL : aiUnknown || unknown ? ChaosAiEvidence.Status.UNKNOWN
                : ChaosAiEvidence.Status.SUPPORTED;
        Double value = rating;
        if (baseline != null && (missing || (possible && unavailable > 0))) {
            value = Math.min(100, baseline + Math.min(15, contribution));
            if (rating != null && selectorLoss > 0) {
                value = Math.min(value, Math.max(0, rating - selectorLoss));
            }
        } else if (!uncertain && dependentSpell && (missing || rating == null)) {
            // These spells have no independent effect if all of their operations are unavailable.
            value = supported ? 35 + Math.min(15, contribution) : 0;
        }
        if (strategy != null) {
            baseline = Math.max(baseline == null ? 0 : baseline, strategy.standalone());
            value = external == null ? strategy.ceiling() : Math.min(rating, strategy.ceiling());
        }
        if (value == null && !dependentSpell && base.confidence() != ChaosCardValuation.Confidence.INSUFFICIENT) {
            value = Math.min(100, base.comparisonValue() + Math.min(15, contribution));
        }
        if (rating == null && dependentSpell && value != null && !missing && !uncertain) {
            value = Math.max(value, reanimationValue(context));
        }
        boolean resourceTheme = themeTriggers > 0 && themeTriggers == mainTriggers;
        if ((resourceTheme || selectiveActivation && hasNeeds) && value != null && strategy == null
                && "forge_rnk".equals(base.source())) {
            // A broad hint can match fodder or the opponent's resources without supplying the trigger event.
            boolean themeSupport = resourceTheme ? (suppliedEvents & themeEvents) != 0
                    || context.picked.stream().anyMatch(provider -> provider.card != card
                            && (provider.suppliedEvents & themeEvents) != 0)
                    : needsMatch || hintsMatch;
            if (!themeSupport) {
                var mechanical = mechanicalBase(null);
                boolean ownBody = card.getMainFace().getType().isCreature();
                double floor = ownBody || mechanical.coverage() == ChaosCardValuation.Coverage.COMPLETE
                        ? mechanical.comparisonValue() : 25;
                double weight = context.deckBuilding ? .75 : .50 + .20 * Math.min(1, context.rawPicked.size() / 16.0);
                value -= weight * Math.max(0, value - floor);
                dependencies.add(Map.entry("thematic_support_unobserved", Support.UNKNOWN));
                if (status == Support.INDEPENDENT) {
                    status = Support.UNKNOWN;
                }
            }
        }
        if (context.forAi && aiBlocks) {
            value = 0.0;
        } else if (context.forAi && blockedActivation && baseline != null && value != null) {
            value = Math.min(value, baseline + contribution);
        }
        if (unavailableMana()) {
            // The external rating also values mana that this format cannot produce.
            // Keep only demonstrated standalone utility, even if another effect exists.
            double ceiling = baseline == null ? 1 : baseline;
            value = value == null ? ceiling : Math.min(value, ceiling);
            status = baseline != null ? Support.UNAVAILABLE
                    : manaSource().traits().independentEffect() ? Support.UNKNOWN : Support.UNAVAILABLE;
            dependencies.add(Map.entry("format_mana_unavailable", Support.UNAVAILABLE));
        }
        if (value == null) {
            status = Support.UNKNOWN;
        } else if (rating == null && status == Support.INDEPENDENT
                && (base.coverage() == ChaosCardValuation.Coverage.UNRECOGNIZED
                        || base.coverage() == ChaosCardValuation.Coverage.PARTIAL)) {
            status = Support.UNKNOWN;
        }
        return new Strength(value, external == null ? null : external.value(), value == null ? "unrated" : base.source(),
                status, baseline, contribution, unavailable,
                dependencies.toString(), ai, String.join(",", evidence), strategy != null
                && card.getMainFace().getType().isLand() && strategy.support() == Support.POTENTIAL, base);
    }

    private double reanimationValue(Context context) {
        if (requirements.size() != 1 || !"Graveyard".equals(requirements.get(0).zone())
                || effects.isEmpty() || !"Battlefield".equals(effects.get(0).params().get("Destination"))) {
            return 0;
        }
        var target = requirements.get(0);
        int cost = card.getMainFace().getManaCost().getCMC();
        int payoffs = 0;
        for (PaperCard candidate : otherCards(context)) {
            var face = candidate.getMainFace();
            if (target.matches(face.getType(), false) && face.getType().isCreature()
                    && (face.getManaCost().getCMC() > cost || face.getIntPower() >= 4)) {
                payoffs++;
            }
        }
        // Even a suitable creature in the pool still has to reach the graveyard.
        return payoffs == 0 ? 28 : 43 + 4 * Math.min(4, payoffs);
    }

    private Strategy strategy(Context context) {
        if (effects.isEmpty()) {
            return null;
        }
        if (card.getMainFace().getType().isPermanent() && effects.stream().allMatch(effect -> effect.api() == ApiType.Mana)) {
            for (Effect effect : effects) {
                var amount = effect.manaAmount();
                if (amount.variable() && amount.recognized() && !effect.conditional()
                        && effect.params().getOrDefault("Cost", "").matches("(?:[0-9] )?T")) {
                    // The candidate can complete an assembly whose other pieces are not eligible on their own.
                    int potential = amount.potential(card, amount.needsUrzaLands() ? context.rawPicked : otherCards(context));
                    int payment = "T".equals(effect.params().get("Cost")) ? 0 : effect.params().get("Cost").charAt(0) - '0';
                    int guaranteed = amount.guaranteed(card);
                    boolean supported = potential > Math.max(payment, guaranteed);
                    var source = manaSource();
                    Double body = standalone;
                    double floor = (body == null ? 0 : body) + (source.output() > source.activation()
                            ? source.land() ? 26 + 10 * Math.max(0, Integer.bitCount(source.produces() & 63) - 1) : 7 : 0);
                    return new Strategy("ManaAmount:" + amount.condition() + ":" + guaranteed + "->" + potential,
                            supported ? Support.POTENTIAL : Support.UNAVAILABLE, floor,
                            supported ? (amount.needsUrzaLands() ? 100 : Math.max(floor, Math.min(72, 28 + potential * 4))) : floor);
                }
            }
        }
        if (primarySpellRoots != 1 || card.getMainFace().getType().isPermanent()) {
            return null;
        }
        if (effects.size() == 1) {
            Effect effect = effects.get(0);
            int mill = opponentMill(effect);
            if (mill > 0 && effect.underSpell() && !effect.conditional()) {
                int providers = 0;
                int output = 0;
                boolean skipSelf = context.deckBuilding;
                for (ChaosCardProfile profile : context.picked) {
                    if (skipSelf && profile.card.equals(card)) {
                        skipSelf = false;
                        continue;
                    }
                    int repeat = profile.effects.stream().mapToInt(ChaosCardProfile::opponentMill).max().orElse(0);
                    if (repeat > 0) {
                        providers++;
                        output += Math.min(12, repeat);
                    }
                }
                double floor = Math.min(70, 14 + 3 * mill);
                boolean supported = providers >= 3 && output >= 15;
                return new Strategy("OpponentMill:" + providers + "/" + output, supported ? Support.POTENTIAL : Support.UNAVAILABLE,
                        floor, supported ? Math.min(90, floor + 25 + output / 2.0) : floor);
            }
            if (effect.api() == ApiType.Mana && effect.underSpell() && !effect.conditional()) {
                var params = effect.params();
                String produced = params.getOrDefault("Produced", "");
                int cost = card.getMainFace().getManaCost().getCMC();
                int output = effect.manaAmount().minimum();
                if (output > cost && cost > 0 && produced.matches("[WUBRGC]")
                        && !params.containsKey("RestrictValid") && !params.containsKey("ManaRestriction")) {
                    int payoffs = 0;
                    byte color = ManaAtom.fromName(produced);
                    int gain = output - cost;
                    for (PaperCard payoff : otherCards(context)) {
                        var mana = payoff.getMainFace().getManaCost();
                        int earlierLands = Math.max(cost, mana.getCMC() - gain);
                        if (!payoff.getMainFace().getType().isLand() && payoff.getMainFace().getType().isPermanent()
                                && mana.getCMC() >= 4 && mana.getCMC() <= 6 && mana.countX() == 0
                                && earlierLands < mana.getCMC() && nonRitualPips(mana, color) <= earlierLands - cost) {
                            payoffs++;
                        }
                    }
                    double floor = 18 + gain * 3;
                    return new Strategy("TemporaryMana:" + payoffs, payoffs >= 4 ? Support.POTENTIAL : Support.UNAVAILABLE,
                            floor, floor + Math.min(12, Math.max(0, payoffs - 2) * 2));
                }
            }
        }
        if (effects.get(0).api() == ApiType.Discard && effects.get(0).params().containsKey("RememberDiscarded")
                && effects.stream().allMatch(effect -> Set.of(ApiType.Discard, ApiType.ChangeZone, ApiType.Cleanup).contains(effect.api()))
                && effects.stream().anyMatch(effect -> effect.api() == ApiType.ChangeZone
                        && "Library".equals(effect.params().get("Origin")) && "Hand".equals(effect.params().get("Destination"))
                        && "Land.Basic".equals(effect.params().get("ChangeType")))) {
            int fuel = 0;
            for (PaperCard item : otherCards(context)) {
                for (String keyword : item.getMainFace().getKeywords()) {
                    if (keyword.startsWith("Flashback") || keyword.startsWith("Madness") || keyword.startsWith("Dredge")
                            || keyword.startsWith("Retrace") || keyword.startsWith("Unearth")) {
                        fuel++;
                        break;
                    }
                }
            }
            return new Strategy("DiscardForBasicLands:" + fuel, fuel >= 3 ? Support.POTENTIAL : Support.UNAVAILABLE,
                    22, 22 + Math.min(16, fuel * 4));
        }
        return null;
    }

    private static int nonRitualPips(forge.card.mana.ManaCost mana, byte color) {
        int count = 0;
        for (ManaCostShard shard : mana) {
            if (!shard.isPhyrexian() && !shard.isOr2Generic()
                    && (shard.isSnow() || (shard.isColorless() ? color != ManaAtom.COLORLESS
                    : !shard.canBePaidWithManaOfColor(color)))) {
                count++;
            }
        }
        return count;
    }

    private static int opponentMill(Effect effect) {
        var params = effect.params();
        String target = params.getOrDefault("ValidTgts", "");
        String defined = params.getOrDefault("Defined", "");
        String amount = params.getOrDefault("NumCards", "1");
        return effect.api() == ApiType.Mill && (Set.of("Player", "Opponent").contains(target)
                || Set.of("Opponent", "Opponents", "EachOpponent").contains(defined)) && amount.matches("[1-9][0-9]?")
                ? Integer.parseInt(amount) : 0;
    }

    private List<PaperCard> otherCards(Context context) {
        List<PaperCard> cards = new ArrayList<>(context.picked.stream().map(profile -> profile.card).collect(Collectors.toList()));
        if (context.deckBuilding) {
            cards.remove(card);
        }
        return cards;
    }

    private Support support(ChaosRequirement requirement, Context context) {
        if (!requirement.isRecognized()) {
            return Support.UNKNOWN;
        }
        if (requirement.kind() == ChaosRequirement.Kind.ASSEMBLY) {
            boolean assembler = context.picked.stream().anyMatch(profile ->
                    requirement.matches(profile.card.getMainFace().getType(), false) && profile.hasAssembler());
            return context.contraptions >= 2 && assembler ? Support.AVAILABLE
                    : (context.contraptions > 0 || assembler) && !context.deckBuilding ? Support.POTENTIAL : Support.UNAVAILABLE;
        }
        if (requirement.needsSticker()) {
            if (context.stickers.isEmpty()) {
                return Support.UNAVAILABLE;
            }
            for (ChaosCardProfile profile : context.picked) {
                if (profile.effects.stream().anyMatch(effect -> effect.api() == ApiType.PutSticker
                        && profile.stickerSupport(effect, context) == Support.AVAILABLE)) {
                    return Support.AVAILABLE;
                }
            }
            return context.picked.stream().anyMatch(ChaosCardProfile::hasStickerEffect) ? Support.POTENTIAL
                    : Support.UNAVAILABLE;
        }
        if (!requirement.other() && ChaosRequirement.fitsZones(card, requirement.zone())
                && requirement.matches(card.getMainFace().getType(), false)) {
            return "Battlefield".equals(requirement.zone()) ? Support.AVAILABLE : Support.POTENTIAL;
        }
        for (PaperCard provider : otherCards(context)) {
            if (ChaosRequirement.fitsZones(provider, requirement.zone())
                    && requirement.matches(provider.getMainFace().getType(), false)) {
                return "Battlefield".equals(requirement.zone()) ? Support.AVAILABLE : Support.POTENTIAL;
            }
        }
        boolean token = "Battlefield".equals(requirement.zone()) && context.picked.stream().anyMatch(profile ->
                profile.tokens.stream().anyMatch(type -> requirement.matches(type, true)));
        if (token) {
            return Support.POTENTIAL;
        }
        return context.picked.stream().anyMatch(profile -> profile.unresolvedToken) ? Support.UNKNOWN : Support.UNAVAILABLE;
    }

    private void readTokens() {
        StaticData data = StaticData.instance();
        for (Effect effect : effects) {
            if (effect.api() != ApiType.Token || effect.conditional() && effect.mechanicalConditional()
                    || !isOwnEffect(effect.params())
                    || !"You".equals(effect.params().getOrDefault("TokenOwner", "You"))) {
                continue;
            }
            String script = effect.params().get("TokenScript");
            var token = script == null || data == null || data.getAllTokens() == null ? null
                    : data.getAllTokens().getToken(script);
            if (!effect.conditional()) {
                if (token == null) {
                    unresolvedToken = true;
                } else {
                    tokens.add(token.getRules().getType());
                    if (token.getRules().getType().isCreature() && !effect.mechanicalConditional()
                            && !effect.params().containsKey("AtEOT")) {
                        disposableBodies += Math.max(0, smallNumber(effect.params().getOrDefault("TokenAmount", "1")));
                    }
                    if (!effect.mechanicalConditional()) {
                        for (String ability : token.getRules().getMainPart().getAbilities()) {
                            suppliedEvents |= costEvents(AbilityFactory.getMapParams(ability).getOrDefault("Cost", ""));
                        }
                    }
                }
            }
            var params = effect.params();
            if (token != null && !effect.mechanicalConditional() && !params.containsKey("AB")
                    && !params.containsKey("AtEOT") && !params.containsKey("TokenAttacking")
                    && !params.containsKey("TokenBlocking") && !params.containsKey("TokenToughness")
                    && !params.containsKey("TokenPower")) {
                var face = token.getRules().getMainPart();
                int count = smallNumber(params.getOrDefault("TokenAmount", "1"));
                Double body = bodyValue(face);
                if (count > 0 && body != null && face.getIntToughness() > 0) {
                    int mv = card.getMainFace().getManaCost().getCMC();
                    // A simple token spell buys combined stats and extra bodies for the host's casting cost.
                    double stats = Math.min(20, face.getIntPower() + face.getIntToughness());
                    double value = 33 + 3 * (count * stats - 2 * mv) + 5 * (count - 1);
                    tokenValue = Math.max(tokenValue, Math.min(70, value));
                }
            }
        }
    }

    private boolean hasAssembler() {
        return effects.stream().anyMatch(effect -> effect.api() == ApiType.AssembleContraption
                && !effect.conditional() && !effect.params().containsKey("DefinedContraption")
                && "Self".equals(effect.params().getOrDefault("DefinedAssembler", "Self")));
    }

    boolean interaction() {
        return effects.stream().anyMatch(effect -> switch (effect.api()) {
            case Destroy, DestroyAll, Counter, DamageAll -> true;
            case DealDamage, ChangeZone -> effect.params().getOrDefault("ValidTgts", "").contains("Creature");
            default -> false;
        });
    }

    List<ChaosRequirement> constructionRequirements() {
        return List.copyOf(requirements);
    }

    List<CardType> constructionTokens() {
        return List.copyOf(tokens);
    }

    int disposableBodies() {
        return disposableBodies;
    }

    boolean supplies(ApiType api) {
        return effects.stream().anyMatch(effect -> effect.api() == api && !effect.mechanicalConditional()
                && effect.ai().status() != ChaosAiEvidence.Status.UNSUPPORTED && isOwnEffect(effect.params()));
    }

    int manaDeadline(int manaValue, boolean accelerator) {
        if (accelerator && manaValue <= 3) return Math.max(1, manaValue);
        if (effects.stream().anyMatch(effect -> effect.api() == ApiType.Counter)) return Math.max(2, manaValue);
        if (interaction() || effects.stream().anyMatch(effect -> effect.api() == ApiType.Draw)) {
            return Math.max(3, manaValue + 1);
        }
        return manaValue <= 4 && card.getMainFace().getType().isCreature()
                ? Math.max(1, manaValue) : Math.max(2, manaValue + 1);
    }

    boolean manaOnly() {
        return !card.getRules().getType().isCreature() && !effects.isEmpty()
                && effects.stream().anyMatch(effect -> effect.api() == ApiType.Mana)
                && effects.stream().allMatch(effect -> effect.api() == ApiType.Mana
                        || effect.api() == ApiType.Tap && "Self".equals(effect.params().get("Defined"))
                                && "True".equalsIgnoreCase(effect.params().get("ETB"))
                        || effect.api() == ApiType.DealDamage && "You".equals(effect.params().get("Defined")));
    }

    private Support support(Effect effect, Context context) {
        Map<String, String> params = effect.params();
        switch (effect.api()) {
            case Mana:
                if (effect.manaAmount().variable() && !effect.manaAmount().recognized()) {
                    return Support.UNKNOWN;
                }
                break;
            case OpenAttraction:
                return effect.conditional() || !isOwnEffect(params) ? Support.UNKNOWN : available(context.attractions >= 3);
            case RollDice:
                if (isVisit(effect)) {
                    if (effect.conditional() || !isOwnEffect(params)) {
                        return Support.UNKNOWN;
                    }
                    boolean opener = hasOpener() || context.picked.stream().anyMatch(ChaosCardProfile::hasOpener);
                    return available(context.attractions >= 3 && opener);
                }
                break;
            case AssembleContraption:
                if ("ReplacedCause".equals(params.get("DefinedAssembler"))
                        && requirements.stream().anyMatch(requirement -> requirement.kind() == ChaosRequirement.Kind.ASSEMBLY)) {
                    return Support.INDEPENDENT;
                }
                if (effect.conditional() || params.containsKey("Reassemble") || params.containsKey("DefinedContraption")
                        || params.getOrDefault("Cost", "").contains("<") || !isOwnEffect(params)
                        || !Set.of("Self", "You").contains(params.getOrDefault("DefinedAssembler", "Self"))
                        || !params.getOrDefault("Amount", "1").matches("[1-9][0-9]?")) {
                    return Support.UNKNOWN;
                }
                return available(context.contraptions > 0);
            case PutSticker:
                return stickerSupport(effect, context);
            case PutCounter:
                if ("TICKET".equals(params.get("CounterType"))) {
                    if (effect.conditional() || !isOwnEffect(params) || ticketCount(effect) == 0) {
                        return Support.UNKNOWN;
                    }
                    return available(!context.stickers.isEmpty() && (hasStickerEffect()
                            || context.picked.stream().anyMatch(ChaosCardProfile::hasStickerEffect)));
                }
                break;
            default:
                break;
        }
        return Support.INDEPENDENT;
    }

    private Support stickerSupport(Effect effect, Context context) {
        Map<String, String> params = effect.params();
        if (context.stickers.isEmpty()) {
            return Support.UNAVAILABLE;
        }
        if (effect.conditional() || params.containsKey("ChoiceZone") || params.containsKey("MaxTickets")) {
            return Support.UNKNOWN;
        }
        boolean self = "Self".equals(params.get("Defined")) && card.getRules().getType().isPermanent();
        boolean ownPermanent = "Permanent.nonLand+YouOwn".equals(params.get("Choices"))
                && (isStickerTarget() || context.picked.stream().anyMatch(ChaosCardProfile::isStickerTarget));
        if (!self && !ownPermanent) {
            return Support.UNKNOWN;
        }
        StickerKind kind = StickerKind.smartValueOf(params.get("Kind"));
        if (kind == null && params.containsKey("Kind")) {
            return Support.UNKNOWN;
        }
        int ownTickets = context.deckBuilding && context.picked.contains(this) ? 0 : ticketBudget();
        int tickets = params.containsKey("NoTicketCost") ? Integer.MAX_VALUE
                : ownTickets + context.picked.stream().mapToInt(ChaosCardProfile::ticketBudget).sum();
        return available(context.stickers.stream().anyMatch(option -> (kind == null
                ? option.kind() == StickerKind.PT || option.kind() == StickerKind.ABILITY
                : kind == option.kind()) && option.tickets() <= tickets));
    }

    private static Support available(boolean available) {
        return available ? Support.AVAILABLE : Support.UNAVAILABLE;
    }

    private static boolean isOwnEffect(Map<String, String> params) {
        return !params.containsKey("ValidTgts") && "You".equals(params.getOrDefault("Defined", "You"));
    }

    private boolean hasOpener() {
        return effects.stream().anyMatch(effect -> effect.api() == ApiType.OpenAttraction
                && !effect.conditional() && isOwnEffect(effect.params()));
    }

    private boolean hasStickerEffect() {
        return effects.stream().anyMatch(effect -> effect.api() == ApiType.PutSticker);
    }

    private boolean isStickerTarget() {
        return card.getRules().getType().isPermanent() && !card.getRules().getType().isLand();
    }

    private int ticketBudget() {
        return effects.stream().filter(effect -> !effect.conditional() && isOwnEffect(effect.params()))
                .mapToInt(ChaosCardProfile::ticketCount).sum();
    }

    private static int ticketCount(Effect effect) {
        if (effect.api() != ApiType.PutCounter || !"TICKET".equals(effect.params().get("CounterType"))) {
            return 0;
        }
        String amount = effect.params().getOrDefault("CounterNum", "1");
        return amount.matches("[1-9]") ? Integer.parseInt(amount) : 0;
    }

    private static boolean isVisit(Effect effect) {
        return effect.api() == ApiType.RollDice && effect.params().containsKey("ToVisitYourAttractions");
    }

    private boolean fullyDependentSpell() {
        ICardFace face = card.getMainFace();
        return card.getOtherFace() == null && (face.getType().isInstant() || face.getType().isSorcery())
                && !face.getKeywords().iterator().hasNext() && !face.getTriggers().iterator().hasNext()
                && !face.getReplacements().iterator().hasNext() && !face.getStaticAbilities().iterator().hasNext()
                && !effects.isEmpty() && effects.stream().allMatch(effect -> switch (effect.api()) {
                    case OpenAttraction, AssembleContraption, PutSticker -> true;
                    case PutCounter -> "TICKET".equals(effect.params().get("CounterType"));
                    case ChangeZone -> ChaosRequirement.fromSpell(effect.params()) != null;
                    default -> false;
                });
    }

    private Double readStandalone() {
        ICardFace face = card.getMainFace();
        if (face.getManaCost().isNoCost() || face.getManaCost().countX() > 0 || card.getRules().isVariant()) {
            return null;
        }
        Double body = bodyValue(face);
        double value = body == null ? 0 : body;
        int manaValue = face.getManaCost().getCMC();
        for (Effect effect : effects) {
            value = Math.max(value, independentValue(effect, manaValue));
            if (unavailableMana()) {
                value = Math.max(value, sacrificeDrawValue(effect, manaValue));
            }
        }
        return value == 0 ? null : Math.max(12, Math.min(85, value));
    }

    private static Double bodyValue(ICardFace face) {
        if (!face.getType().isCreature() || !Objects.toString(face.getPower(), "").matches("[0-9]+")
                || !Objects.toString(face.getToughness(), "").matches("[0-9]+")) {
            return null;
        }
        double value = 42 + 4 * (face.getIntPower() + face.getIntToughness() - 2 * face.getManaCost().getCMC());
        for (String keyword : face.getKeywords()) {
            value += switch (keyword) {
                case "Flying", "Deathtouch", "First Strike" -> 5;
                case "Reach", "Trample", "Vigilance", "Haste", "Lifelink" -> 2;
                case "Defender" -> -7;
                default -> 0;
            };
        }
        return value;
    }

    private ChaosCardValuation.Base mechanicalBase(Strategy strategy) {
        if (mechanicalBase == null) {
            if (strategy != null || dependentSpell && !unknown) {
                // Strategy.standalone describes the same guaranteed output in every pool.
                double floor = strategy == null ? 0 : strategy.standalone();
                mechanicalBase = new ChaosCardValuation.Base(floor, "estimated", ChaosCardValuation.Confidence.DEMONSTRATED);
            } else {
                mechanicalBase = readMechanicalBase();
            }
        }
        return mechanicalBase;
    }

    private ChaosCardValuation.Base readMechanicalBase() {
        var face = card.getMainFace();
        var mana = manaSource();
        if (card.getRules().isVariant() || card.getRules().isUnsupported()) {
            return ChaosCardValuation.UNKNOWN;
        }
        if (mana.fetchesBasic()) {
            return estimate(54, false);
        }
        if (mana.land() || manaOnly()) {
            if (mana.output() > mana.activation() && mana.produces() != 0) {
                // The pool applies the existing fixing, acceleration and format ceilings.
                double value = mana.land() ? 32 + 7 * (Integer.bitCount(mana.produces() & 63) - 1)
                        : 48 + 8 * Math.min(2, mana.output() - mana.activation() - 1);
                return estimate(value, false);
            }
        }
        if (face.getManaCost().isNoCost() || face.getManaCost().countX() > 0) {
            return ChaosCardValuation.UNKNOWN;
        }
        int mv = face.getManaCost().getCMC();
        Double body = bodyValue(face);
        double effect = tokenValue;
        int drawback = 0;
        int selection = 0;
        boolean recognized = tokenValue > 0 || recurringTriggers > 0 || entryCounters > 0 || combatRestriction;
        boolean unresolved = unknown || card.getOtherFace() != null || hasStaticOrReplacement && !combatRestriction;
        for (String keyword : face.getKeywords()) {
            boolean known = COMBAT_KEYWORDS.contains(keyword) || keyword.matches("etbCounter:P1P1:[1-5]");
            recognized |= known;
            unresolved |= !known;
        }
        for (Effect ability : effects) {
            double component = effectValue(ability, mv);
            effect = Math.max(effect, component);
            if (ability.api() == ApiType.Scry && !ability.conditional() && !ability.mechanicalConditional()
                    && !ability.params().containsKey("AB") && isOwnEffect(ability.params())) {
                selection = Math.max(selection, 3 * smallNumber(ability.params().getOrDefault("ScryNum", "1")));
            }
            var params = ability.params();
            int lifeCost = 0;
            if (!ability.conditional() && !ability.mechanicalConditional()
                    && !params.containsKey("AB") && "You".equals(params.get("Defined"))) {
                lifeCost = switch (ability.api()) {
                    case DealDamage -> smallNumber(params.get("NumDmg"));
                    case LoseLife -> smallNumber(params.get("LifeAmount"));
                    default -> 0;
                };
                drawback = Math.max(drawback, lifeCost);
            }
            boolean modeled = component > 0 || lifeCost > 0 || params.equals(recurringEffect)
                    || ability.api() == ApiType.Token && tokenValue > 0
                    || ability.api() == ApiType.Scry && selection > 0;
            recognized |= modeled;
            unresolved |= !modeled && ability.api() != ApiType.Charm && ability.api() != ApiType.Cleanup;
        }
        var coverage = unresolved ? recognized ? ChaosCardValuation.Coverage.PARTIAL
                : ChaosCardValuation.Coverage.UNRECOGNIZED
                : recognized ? ChaosCardValuation.Coverage.COMPLETE : ChaosCardValuation.Coverage.NONE;
        boolean mandatoryExtraCost = extraSpellCosts > 0 && extraSpellCosts == primarySpellRoots;
        double costs = Math.min(10, 2 * drawback) + (mandatoryExtraCost ? 12 : 0);
        if (body != null) {
            // Early play and the top end have stronger peers than the crowded four-mana slot.
            int anchor = mv <= 2 ? 52 : mv == 3 ? 49 : mv == 4 ? 45 : 48;
            double combat = Math.max(-18, Math.min(22, body - 42 + Math.min(18, 8 * entryCounters)));
            if (unresolved) {
                combat *= .75;
            }
            double value = anchor + combat + Math.min(17, effect * .25) - (combatRestriction ? 9 : 0);
            value += Iterables.contains(face.getKeywords(), "Double Strike") ? 6
                    : Iterables.contains(face.getKeywords(), "Menace") ? 3 : 0;
            if (Iterables.contains(face.getKeywords(), "Defender")) {
                value -= 8;
            }
            if (face.getIntToughness() + entryCounters == 0) {
                value = Math.min(value, unresolved ? 32 : 16);
            }
            if (face.getIntPower() + entryCounters == 0 && !Iterables.contains(face.getKeywords(), "Deathtouch")) {
                value -= 5;
            }
            int growth = recurringTriggers;
            if (growth > 0 && "MultiplyCounter".equals(recurringEffect.get("DB")) && entryCounters == 0) {
                growth = 0;
            }
            value += Math.min(24, growth * 8);
            if (selectiveActivation && card.getRules().getAiHints().getDeckNeeds() != null) {
                value -= Math.min(8, Math.max(0, value - 40));
            }
            if (unresolved && Integer.bitCount(face.getManaCost().getColorProfile()) > 1) {
                value -= 3;
            }
            return estimate(value - costs, false, coverage);
        }
        if (face.getType().isCreature() && face.getPower() != null) {
            // A variable body with a real script gets a modest comparator until its scaling is understood.
            return estimate(43 + Math.min(12, effect * .25) - costs, false,
                    effect > 0 ? ChaosCardValuation.Coverage.PARTIAL : ChaosCardValuation.Coverage.UNRECOGNIZED);
        }
        if (selection > 0) {
            effect = effect == 0 ? Math.min(35, 24 + selection) : effect + Math.min(6, selection);
        }
        if (effect > 0) {
            double prior = face.getType().isInstant() && mv >= 4 ? 56 : 70;
            return estimate(.80 * effect + .20 * prior - costs, !unresolved && effects.size() == 1 && costs == 0
                    && !face.getKeywords().iterator().hasNext() && independentValue(effects.get(0), mv) > 0, coverage);
        }
        if (!unknown && !dependentSpell) {
            double prior = unresolvedSpellPrior(face, mv);
            if (prior > 0) {
                return estimate(prior - costs, false, ChaosCardValuation.Coverage.UNRECOGNIZED);
            }
        }
        return ChaosCardValuation.UNKNOWN;
    }

    private double unresolvedSpellPrior(ICardFace face, int mv) {
        if (face.getType().isPlaneswalker() && effects.stream().anyMatch(e -> e.params().containsKey("AB"))) {
            return 60 - 2 * Math.max(0, mv - 4);
        }
        // Coarse sign of a payoff, even when its amount or targets cannot be estimated.
        boolean plausible = effects.stream().anyMatch(e -> e.underSpell() && !e.mechanicalConditional()
                && switch (e.api()) {
                    case Draw, ChangeZone, ChangeZoneAll, GainControl, Destroy, DestroyAll, DamageAll, Token, Dig -> true;
                    default -> false;
                });
        if (plausible) {
            return (face.getType().isSorcery() ? 48 : 43) - 2 * Math.max(0, mv - 3);
        }
        return 0;
    }

    private static ChaosCardValuation.Base estimate(double value, boolean demonstrated) {
        return estimate(value, demonstrated, ChaosCardValuation.Coverage.COMPLETE);
    }

    private static ChaosCardValuation.Base estimate(double value, boolean demonstrated, ChaosCardValuation.Coverage coverage) {
        return new ChaosCardValuation.Base(Math.max(12, Math.min(85, value)), demonstrated ? "estimated" : "mechanical_approximation",
                demonstrated ? ChaosCardValuation.Confidence.DEMONSTRATED : ChaosCardValuation.Confidence.APPROXIMATE, coverage);
    }

    private static double effectValue(Effect effect, int mv) {
        var params = effect.params();
        if (effect.mechanicalConditional() || params.containsKey("TargetMin") && !"1".equals(params.get("TargetMin"))) {
            return 0;
        }
        if (params.containsKey("AB")) {
            // Only recognize repeatable tap abilities with a small fixed generic payment.
            String cost = params.getOrDefault("Cost", "");
            if (!cost.matches("(?:[1-5] )?T") || effect.api() != ApiType.Draw || !isOwnEffect(params)
                    || params.containsKey("GameActivationLimit") || params.containsKey("ActivationLimit")
                    || !"1".equals(params.getOrDefault("NumCards", "1"))) {
                return 0;
            }
            int payment = cost.equals("T") ? 0 : cost.charAt(0) - '0';
            return 58 - 3 * mv - 4 * payment;
        }
        double recognized = intrinsicEffectValue(effect, mv);
        String target = params.getOrDefault("ValidTgts", "");
        int targets = smallNumber(params.getOrDefault("TargetMax", "1"));
        boolean creature = target.equals("Creature") || target.equals("Creature.OppCtrl");
        boolean restrictedCreature = target.matches("Creature\\.(nonblack|nonArtifact|attacking|blocking|tapped|power(LE|GE)[1-5])(?:\\+OppCtrl)?");
        int damage = effect.damage();
        double removal = 67 - 4 * mv + 6 * Math.max(0, targets - 1);
        double value = switch (effect.api()) {
            case Destroy -> creature ? removal : restrictedCreature ? removal - 14
                    : target.equals("Artifact") || target.equals("Enchantment") ? 36 - 3 * mv : 0;
            case DealDamage -> damage > 0 && (creature || target.equals("Any"))
                    ? 38 + 6 * damage - 4 * mv + (target.equals("Any") ? 5 : 0) : 0;
            case ChangeZone -> (creature || restrictedCreature || target.equals("Permanent.nonLand+OppCtrl"))
                    && "Battlefield".equals(params.get("Origin")) && "Exile".equals(params.get("Destination"))
                    ? removal - (params.containsKey("Duration") ? 7 : 0) - (restrictedCreature && !creature ? 10 : 0) : 0;
            case Counter -> target.equals("Spell") ? 57 - 4 * mv : 0;
            case DestroyAll -> "Creature".equals(params.get("ValidCards")) ? 82 - 4 * Math.max(0, mv - 4) : 0;
            case GainControl -> "Creature.YouDontCtrl".equals(params.get("AllValid"))
                    && "True".equals(params.get("Untap")) && "Haste".equals(params.get("AddKWs"))
                    ? 75 - 3 * Math.max(0, mv - 5) : 0;
            case Draw -> isOwnEffect(params) && smallNumber(params.getOrDefault("NumCards", "1")) > 1
                    ? 35 + 12 * (smallNumber(params.get("NumCards")) - 1) - 3 * (mv - 2) : 0;
            case Pump -> "Creature.YouCtrl".equals(target) && "1".equals(params.getOrDefault("TargetMax", "1"))
                    ? 30 + 2 * smallNumber(params.getOrDefault("NumAtt", "0").replaceFirst("^\\+", "")) - 3 * (mv - 1) : 0;
            default -> 0;
        };
        return Math.max(value, recognized);
    }

    private static int smallNumber(String value) {
        return value != null && value.length() == 1 && value.charAt(0) >= '1' && value.charAt(0) <= '5'
                ? value.charAt(0) - '0' : 0;
    }

    private static int minimumDamage(String value, Map<String, String> variables) {
        String sVar = variables.get(value);
        if (sVar != null && sVar.matches("Count\\$Kicked\\.[1-5]\\.[1-5]")) {
            return Math.min(sVar.charAt(sVar.length() - 3), sVar.charAt(sVar.length() - 1)) - '0';
        }
        return smallNumber(value);
    }

    private boolean unavailableMana() {
        var source = manaSource();
        return source.traits().kind() == ChaosManaTraits.Kind.FORMAT_UNAVAILABLE && source.produces() == 0;
    }

    private static double sacrificeDrawValue(Effect effect, int manaValue) {
        var params = effect.params();
        if (effect.api() != ApiType.Draw || effect.conditional() || !params.containsKey("AB")
                || !isOwnEffect(params) || !params.keySet().stream().allMatch(
                        Set.of("AB", "Cost", "NumCards", "Defined", "SpellDescription", "Description")::contains)) {
            return 0;
        }
        String amount = params.getOrDefault("NumCards", "1");
        var cost = SACRIFICE_DRAW_COST.matcher(params.getOrDefault("Cost", ""));
        if (!amount.matches("[1-5]") || !cost.matches()) {
            return 0;
        }
        int activation = cost.group(1) == null ? 0 : Integer.parseInt(cost.group(1));
        // Sacrificing the permanent makes this a one-use draw spell. Use the same
        // draw scale as independentValue, paying both casting and activation mana.
        return 37 + 6 * (Integer.parseInt(amount) - 1) - 2 * (manaValue + activation - 2)
                - (cost.group(2) == null ? 0 : 2);
    }

    private static double independentValue(Effect effect, int manaValue) {
        return effect.conditional() || effect.params().containsKey("AB") || effect.params().containsKey("Cost")
                ? 0 : intrinsicEffectValue(effect, manaValue);
    }

    private static double intrinsicEffectValue(Effect effect, int manaValue) {
        Map<String, String> params = effect.params();
        if (effect.api() == ApiType.ChangeZone && "Library".equals(params.get("Origin"))
                && "Battlefield".equals(params.get("Destination")) && "Land.Basic".equals(params.get("ChangeType"))) {
            return 48 - 2 * (manaValue - 3);
        }
        if (effect.api() == ApiType.Draw && isOwnEffect(params)) {
            String amount = params.getOrDefault("NumCards", "1");
            if (amount.matches("[1-5]")) {
                return 37 + 6 * (Integer.parseInt(amount) - 1) - 2 * (manaValue - 2);
            }
        }
        if (effect.api() == ApiType.Destroy && "Creature".equals(params.get("ValidTgts"))) {
            return 60 - 3 * (manaValue - 2);
        }
        return 0;
    }

    private static Map<String, String> variables(ICardFace face) {
        Map<String, String> result = new HashMap<>();
        face.getVariables().forEach(entry -> result.put(entry.getKey(), entry.getValue()));
        return result;
    }

    private static List<StickerOption> stickerOptions(ICardFace face) {
        Map<String, String> variables = variables(face);
        List<StickerOption> result = new ArrayList<>();
        for (String keyword : face.getKeywords()) {
            if (!keyword.startsWith("StickerSheet:")) {
                continue;
            }
            for (String slot : keyword.substring("StickerSheet:".length()).split(",")) {
                String record = variables.get(slot.trim());
                if (record != null) {
                    Map<String, String> params = AbilityFactory.getMapParams(record);
                    StickerKind kind = StickerKind.smartValueOf(params.get("Kind"));
                    String tickets = params.getOrDefault("Tickets", "0");
                    if (kind != null && tickets.matches("[0-9]{1,2}") && (kind != StickerKind.ABILITY
                            || Set.of("Ability", "Keywords", "Triggers", "Statics").stream().anyMatch(params::containsKey))) {
                        result.add(new StickerOption(kind, Integer.parseInt(tickets)));
                    }
                }
            }
        }
        return result;
    }
}
