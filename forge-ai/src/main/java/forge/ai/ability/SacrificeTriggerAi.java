package forge.ai.ability;

import forge.ai.ComputerUtil;
import forge.ai.ComputerUtilCard;
import forge.ai.ComputerUtilCombat;
import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.ability.effects.SacrificeInAPNAPEffect;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.card.CardZoneTable;
import forge.game.player.Player;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementLayer;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbilityDisableTriggers;
import forge.game.staticability.StaticAbilityPanharmonicon;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.trigger.TriggerWaiting;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A bounded, conservative forecast for optional sacrifice batches with additional triggers. */
public final class SacrificeTriggerAi {
    private static final int MAX_CANDIDATES = 16;
    private static final int SPELL_CARD_COST = 65;
    private static final int MANA_COST = 12;
    private static final int UNKNOWN_TRIGGER_RISK = 30;

    private final Player ai;
    private final SpellAbility cause;
    private final Game game;
    private final CardCollectionView battlefield;
    private final Map<TriggerType, List<Trigger>> triggers = new EnumMap<>(TriggerType.class);

    private SacrificeTriggerAi(final Player ai, final SpellAbility cause) {
        this.ai = ai;
        this.cause = cause;
        game = ai.getGame();
        battlefield = game.getCardsIn(ZoneType.Battlefield);
        for (TriggerType mode : List.of(TriggerType.Sacrificed, TriggerType.SacrificedOnce, TriggerType.ChangesZone,
                TriggerType.ChangesZoneAll, TriggerType.Exiled, TriggerType.Unattached)) {
            if (!game.getTriggerHandler().isTriggerSuppressed(mode)) {
                triggers.put(mode, new ArrayList<>());
            }
        }
        for (Card source : battlefield) {
            if (!source.isPhasedOut()) {
                for (Trigger trigger : source.getTriggers()) {
                    final List<Trigger> matchingMode = triggers.get(trigger.getMode());
                    if (matchingMode != null && !trigger.isStatic() && !trigger.isSuppressed()
                            && trigger.getSpawningAbility() == null && trigger.zonesCheck(source.getZone())
                            && trigger.phasesCheck(game)) {
                        matchingMode.add(trigger);
                    }
                }
            }
        }
    }

    public static boolean applies(final Player ai, final SpellAbility sa) {
        return sa.getApi() == ApiType.SacrificeInAPNAP && ai.equals(sa.getActivatingPlayer())
                && "You".equals(sa.getParam("Defined"))
                && Boolean.parseBoolean(sa.getParam("AnyNumber"))
                && Boolean.parseBoolean(sa.getParam("AdditionalTriggersForSacrifices"));
    }

    static boolean wantsToPlay(final Player ai, final SpellAbility sa) {
        final CardCollectionView legal = SacrificeInAPNAPEffect.candidates(sa, ai);
        final Plan plan = new SacrificeTriggerAi(ai, sa).plan(legal, legal.size());
        final int mana = sa.getPayCosts() == null ? 0 : sa.getPayCosts().getTotalMana().getCMC();
        return plan.score() > (sa.isSpell() ? SPELL_CARD_COST + MANA_COST * mana : 0);
    }

    public static CardCollectionView choose(final Player ai, final SpellAbility sa, final CardCollectionView legal, final int max) {
        return new SacrificeTriggerAi(ai, sa).plan(legal, max).cards();
    }

    private record Option(Card card, ZoneType destination, int cost, boolean protectsMana) {}
    private record Plan(CardCollection cards, int score) {}
    private record Estimate(int score, boolean lethal) {}
    private record Forecast(Map<Player, Integer> lifeLoss, Map<Player, Integer> draws) {
        private Forecast() {
            this(new HashMap<>(), new HashMap<>());
        }

        private void add(final Forecast other, final int count) {
            other.lifeLoss.forEach((player, loss) -> lifeLoss.merge(player, loss * count, Integer::sum));
            other.draws.forEach((player, drawn) -> draws.merge(player, drawn * count, Integer::sum));
        }
    }

    private Plan plan(final CardCollectionView legal, final int max) {
        final CardCollection chosen = new CardCollection();
        if (triggers.values().stream().allMatch(List::isEmpty)) {
            return new Plan(chosen, 0);
        }
        final List<Option> options = new ArrayList<>();
        for (Card card : legal) {
            // Compound permanents can produce several distinct zone-change events.
            if (card.hasMergedCard() || card.getMeldedWith() != null) {
                continue;
            }
            final ZoneType destination = destination(card);
            if (destination == null) {
                continue;
            }
            final boolean threatened = ComputerUtil.shouldSacrificeThreatenedCard(ai, card, cause);
            final boolean manaSource = card.isLand() || !card.getManaAbilities().isEmpty();
            int cost = SacrificeWorth.cost(ai, card);
            if (card.isCreature() && !card.isToken()) {
                cost = Math.max(cost, ComputerUtilCard.evaluateCreature(card) / 2);
            }
            if (manaSource) {
                cost = Math.max(cost, 140);
            }
            options.add(new Option(card, destination, threatened ? Math.max(5, cost / 4) : cost, manaSource && !threatened));
        }
        options.sort(Comparator.comparingInt(Option::cost));
        final List<Option> remaining = new ArrayList<>(options.subList(0, Math.min(MAX_CANDIDATES, options.size())));
        final List<Option> selected = new ArrayList<>();
        int score = 0;
        boolean lethal = false;
        while (selected.size() < max) {
            Option best = null;
            Estimate bestEstimate = new Estimate(score, false);
            for (Option option : remaining) {
                selected.add(option);
                final Estimate estimate = estimate(selected);
                selected.remove(selected.size() - 1);
                if (estimate.score() > bestEstimate.score() && (!option.protectsMana() || estimate.lethal())) {
                    best = option;
                    bestEstimate = estimate;
                }
            }
            if (best == null) {
                break;
            }
            selected.add(best);
            chosen.add(best.card());
            remaining.remove(best);
            score = bestEstimate.score();
            lethal = bestEstimate.lethal();
            if (lethal) {
                break;
            }
        }
        if (!lethal && selected.size() < 2 && max >= 2) {
            // A pair can cross a lethal or grouped threshold even when each card alone is a loss.
            for (int i = 0; i < remaining.size(); i++) {
                final Option first = remaining.get(i);
                for (int j = i + 1; j < remaining.size(); j++) {
                    final Option second = remaining.get(j);
                    final Estimate estimate = estimate(List.of(first, second));
                    if (estimate.score() > score && (estimate.lethal() || (!first.protectsMana() && !second.protectsMana()))) {
                        chosen.clear();
                        chosen.add(first.card());
                        chosen.add(second.card());
                        score = estimate.score();
                    }
                }
            }
        }
        return new Plan(chosen, score);
    }

    /** Only predict an unconditional, direct redirect with no competing replacement. */
    private ZoneType destination(final Card card) {
        final Map<AbilityKey, Object> event = AbilityKey.mapFromAffected(card);
        event.put(AbilityKey.CardLKI, card);
        event.put(AbilityKey.Origin, ZoneType.Battlefield);
        event.put(AbilityKey.Destination, ZoneType.Graveyard);
        event.put(AbilityKey.Cause, cause);
        final List<ReplacementEffect> replacements = moveReplacements(event);
        if (replacements.isEmpty()) {
            return ZoneType.Graveyard;
        }
        if (replacements.size() != 1) {
            return null;
        }
        final ReplacementEffect replacement = replacements.get(0);
        final SpellAbility redirect = replacement.ensureAbility();
        if (replacement.getLayer() == ReplacementLayer.CantHappen || replacement.hasParam("Optional")
                || redirect == null || redirect.getApi() != ApiType.ChangeZone || redirect.getSubAbility() != null
                || !"ReplacedCard".equals(redirect.getParam("Defined")) || redirect.hasParam("UnlessCost")
                || redirect.getMapParams().keySet().stream().anyMatch(k -> k.startsWith("Condition"))) {
            return null;
        }
        final ZoneType destination = ZoneType.smartValueOf(redirect.getParam("Destination"));
        if (destination != ZoneType.Exile && destination != ZoneType.Hand && destination != ZoneType.Library) {
            return null;
        }
        event.put(AbilityKey.Destination, destination);
        return moveReplacements(event).stream().allMatch(replacement::equals) ? destination : null;
    }

    private List<ReplacementEffect> moveReplacements(final Map<AbilityKey, Object> event) {
        final List<ReplacementEffect> result = new ArrayList<>();
        for (ReplacementLayer layer : ReplacementLayer.values()) {
            result.addAll(game.getReplacementHandler().getReplacementList(ReplacementType.Moved, event, layer));
        }
        return result;
    }

    private Estimate estimate(final List<Option> batch) {
        final CardCollection sacrificed = new CardCollection();
        final CardZoneTable moves = new CardZoneTable(battlefield, null);
        final Map<Trigger, Integer> occurrences = new HashMap<>();
        final Forecast forecast = new Forecast();
        int score = 0;
        for (Option option : batch) {
            sacrificed.add(option.card());
            moves.put(ZoneType.Battlefield, option.destination(), option.card());
            score -= option.cost();
        }
        for (Option option : batch) {
            final Map<AbilityKey, Object> event = AbilityKey.mapFromCard(option.card());
            event.put(AbilityKey.Player, ai);
            event.put(AbilityKey.Cause, cause);
            score += scoreEvent(TriggerType.Sacrificed, event, sacrificed, occurrences, forecast);
            event.put(AbilityKey.CardLKI, option.card());
            event.put(AbilityKey.Origin, ZoneType.Battlefield.name());
            event.put(AbilityKey.Destination, option.destination().name());
            event.put(AbilityKey.InternalTriggerTable, moves);
            score += scoreEvent(TriggerType.ChangesZone, event, sacrificed, occurrences, forecast);
            if (option.destination() == ZoneType.Exile) {
                score += scoreEvent(TriggerType.Exiled, event, sacrificed, occurrences, forecast);
            }
        }
        final Map<AbilityKey, Object> batchEvent = AbilityKey.mapFromPlayer(ai);
        batchEvent.put(AbilityKey.Cause, cause);
        batchEvent.put(AbilityKey.Cards, sacrificed);
        score += scoreEvent(TriggerType.SacrificedOnce, batchEvent, sacrificed, occurrences, forecast);
        batchEvent.put(AbilityKey.Cards, moves);
        score += scoreEvent(TriggerType.ChangesZoneAll, batchEvent, sacrificed, occurrences, forecast);
        for (Card attachment : battlefield) {
            final var attachedTo = attachment.getEntityAttachedTo();
            if (attachedTo != null && (sacrificed.contains(attachment)
                    || (attachedTo instanceof Card permanent && sacrificed.contains(permanent)))) {
                final Map<AbilityKey, Object> event = AbilityKey.newMap();
                event.put(AbilityKey.AttachSource, attachment);
                event.put(AbilityKey.Object, attachedTo);
                score += scoreEvent(TriggerType.Unattached, event, sacrificed, occurrences, forecast);
            }
        }
        if (losesFromForecast(ai, forecast.lifeLoss())
                || forecast.draws().getOrDefault(ai, 0) > ai.getCardsIn(ZoneType.Library).size()) {
            return new Estimate(Integer.MIN_VALUE, false);
        }
        final boolean lethal = ai.getOpponents().size() == 1
                && losesFromForecast(ai.getOpponents().get(0), forecast.lifeLoss());
        return new Estimate(lethal ? score + 400 : score, lethal);
    }

    private static boolean losesFromForecast(final Player player, final Map<Player, Integer> losses) {
        return !player.cantLoseForZeroOrLessLife() && losses.getOrDefault(player, 0) >= player.getLife();
    }

    private int scoreEvent(final TriggerType mode, final Map<AbilityKey, Object> event, final CardCollection sacrificed,
                           final Map<Trigger, Integer> occurrences, final Forecast forecast) {
        int score = 0;
        for (Trigger trigger : triggers.getOrDefault(mode, List.of())) {
            final Card source = trigger.getHostCard();
            final boolean looksBack = trigger.looksBackInTime() || mode == TriggerType.Unattached
                    || (mode == TriggerType.Exiled && "Battlefield".equals(trigger.getParam("Origin")));
            if ((!looksBack && sacrificed.contains(source)) || trigger.hasParam("TriggerController")
                    || trigger.limitByActivations(1) == 0) {
                continue;
            }
            final Map<AbilityKey, Object> params = AbilityKey.newMap(event);
            params.put(AbilityKey.LastStateBattlefield, battlefield);
            final TriggerWaiting waiting = new TriggerWaiting(mode, params);
            if (!trigger.checkWith(waiting, () -> trigger.performTest(params) && trigger.requirementsCheck(game)
                    && trigger.meetsRequirementsOnTriggeredObjects(game, params))
                    || StaticAbilityDisableTriggers.disabled(game, trigger, params, looksBack)) {
                continue;
            }
            final Player actor = source.getController();
            final int used = occurrences.getOrDefault(trigger, 0);
            final int requested = (actor.equals(ai) ? 2 : 1)
                    + StaticAbilityPanharmonicon.countPanharmonicon(game, trigger, params, looksBack);
            final int count = trigger.limitByActivations(used + requested) - used;
            if (count > 0) {
                occurrences.put(trigger, used + count);
                score += scoreTrigger(trigger, waiting, actor, sacrificed, count, forecast);
            }
        }
        return score;
    }

    private int scoreTrigger(final Trigger trigger, final TriggerWaiting waiting, final Player actor,
                             final CardCollection sacrificed, final int count, final Forecast forecast) {
        final SpellAbility effect = trigger.ensureAbility();
        if (effect == null || (effect.getPayCosts() != null && !effect.getPayCosts().isFree())) {
            return actor.isOpponentOf(ai) ? -UNKNOWN_TRIGGER_RISK * count : 0;
        }
        final SpellAbility preview = effect.copy(trigger.getHostCard(), actor, false, true);
        preview.setTrigger(trigger);
        preview.setTriggeringObjects(waiting.getTriggeringObjects(trigger));
        final Forecast outcome = new Forecast();
        int score = 0;
        for (SpellAbility step = preview; step != null; step = step.getSubAbility()) {
            if (step.hasParam("UnlessCost") || (step.getConditions() != null && !step.metConditions())) {
                break;
            }
            score += scoreStep(step, actor, sacrificed, outcome);
        }
        if (trigger.hasParam("OptionalDecider")) {
            final var deciders = AbilityUtils.getDefinedPlayers(trigger.getHostCard(), trigger.getParam("OptionalDecider"), preview);
            if (deciders.size() != 1) {
                return Math.min(0, score) * count;
            }
            if (deciders.get(0).isOpponentOf(ai) ? score >= 0 : score <= 0) {
                return 0;
            }
        }
        forecast.add(outcome, count);
        return count * score;
    }

    private int scoreStep(final SpellAbility step, final Player actor, final CardCollection sacrificed,
                          final Forecast forecast) {
        final int sign = actor.isOpponentOf(ai) ? -1 : 1;
        if (step.getApi() == null) {
            return -UNKNOWN_TRIGGER_RISK;
        }
        return switch (step.getApi()) {
            case Draw -> valueForPlayers(step, SacrificeWorth.CARD, "NumCards", forecast);
            case GainLife -> valueForPlayers(step, SacrificeWorth.LIFE, "LifeAmount", forecast);
            case Discard -> valueForPlayers(step, -SacrificeWorth.CARD / 2, "NumCards", forecast);
            case LoseLife, DealDamage -> scoreLifeLoss(step, actor, forecast.lifeLoss());
            case Token -> step.usesTargeting() || !"You".equals(step.getParamOrDefault("TokenOwner", "You"))
                    ? -UNKNOWN_TRIGGER_RISK : sign * (SacrificeWorth.TOKEN * 2 / 3) * amount(step, "TokenAmount");
            case PutCounter -> "P1P1".equals(step.getParam("CounterType")) && "Self".equals(step.getParam("Defined"))
                    && !sacrificed.contains(step.getHostCard()) ? sign * (SacrificeWorth.COUNTER_P1P1 / 2)
                            * amount(step, "CounterNum") : 0;
            case Sacrifice, SacrificeAll -> step.getTriggeringObject(AbilityKey.Object) instanceof Card attachment
                    && sacrificed.contains(attachment) ? 0 : -SacrificeWorth.CARD;
            case Cleanup, Bookkeeping, Nothing -> 0;
            default -> -UNKNOWN_TRIGGER_RISK;
        };
    }

    private int valueForPlayers(final SpellAbility step, final int value, final String amountParam, final Forecast forecast) {
        if (step.usesTargeting()) {
            return -UNKNOWN_TRIGGER_RISK;
        }
        int score = 0;
        final int quantity = amount(step, amountParam);
        for (Player recipient : AbilityUtils.getDefinedPlayers(step.getHostCard(), step.getParamOrDefault("Defined", "You"), step)) {
            if (step.getApi() == ApiType.Draw) {
                forecast.draws().merge(recipient, quantity, Integer::sum);
            } else if (step.getApi() == ApiType.GainLife) {
                if (!recipient.canGainLife()) {
                    continue;
                }
                if (recipient.isOpponentOf(ai)) {
                    // Do not claim lethal through known opposing life gain.
                    forecast.lifeLoss().merge(recipient, -quantity, Integer::sum);
                }
            }
            final int applied = step.getApi() == ApiType.Draw ? Math.min(quantity, recipient.getCardsIn(ZoneType.Library).size())
                    : step.getApi() == ApiType.Discard ? Math.min(quantity, recipient.getCardsIn(ZoneType.Hand).size()) : quantity;
            score += (recipient.isOpponentOf(ai) ? -1 : 1) * value * applied;
        }
        return score;
    }

    private int scoreLifeLoss(final SpellAbility step, final Player actor, final Map<Player, Integer> lifeLoss) {
        final boolean damage = step.getApi() == ApiType.DealDamage;
        final int quantity = amount(step, damage ? "NumDmg" : "LifeAmount");
        final Iterable<Player> recipients;
        if (step.usesTargeting()) {
            if (step.getTargetRestrictions().getMinTargets(step.getHostCard(), step) != 1) {
                return -UNKNOWN_TRIGGER_RISK;
            }
            final Player target = actor.getOpponents().stream().filter(p -> p.canLoseLife() && step.canTarget(p))
                    .min(Comparator.comparingInt(Player::getLife)).orElse(null);
            if (target == null) {
                return -UNKNOWN_TRIGGER_RISK;
            }
            recipients = List.of(target);
        } else {
            recipients = AbilityUtils.getDefinedPlayers(step.getHostCard(), step.getParamOrDefault("Defined", "You"), step);
        }
        int score = 0;
        for (Player recipient : recipients) {
            if (recipient.canLoseLife()) {
                final int loss = damage ? ComputerUtilCombat.predictDamageTo(recipient, quantity, step.getHostCard(), false) : quantity;
                lifeLoss.merge(recipient, loss, Integer::sum);
                score += (recipient.isOpponentOf(ai) ? 1 : -1) * SacrificeWorth.DAMAGE * loss;
            }
        }
        return score;
    }

    private static int amount(final SpellAbility step, final String param) {
        final String value = step.getParamOrDefault(param, "1");
        // These amounts are available in a forecast. Other expressions can depend on a later resolution or choice.
        if (value.matches("\\d+") || step.getSVar(value).startsWith("TriggerCount$")) {
            return Math.min(20, Math.max(0, AbilityUtils.calculateAmount(step.getHostCard(), value, step)));
        }
        return 0;
    }
}
