package forge.game.trigger;

import forge.game.Game;
import forge.game.GameEntity;
import forge.game.ability.AbilityKey;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.card.CardZoneTable;
import forge.game.player.Player;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Provenance of the direct events from one simultaneous sacrifice instruction. */
public final class SacrificeTriggerContext {
    private final SpellAbility cause;
    private final Player controller;
    private final CardCollectionView battlefield;
    private final CardZoneTable zoneTable;
    private final Set<Transition> departures = new HashSet<>();

    public SacrificeTriggerContext(final SpellAbility cause, final CardZoneTable table) {
        this.cause = cause;
        controller = cause.getActivatingPlayer();
        battlefield = table.getLastStateBattlefield();
        zoneTable = table;
    }

    public CardCollectionView getBattlefield() {
        return battlefield;
    }

    public boolean hasDepartures() {
        return !departures.isEmpty();
    }

    public Move beginMove(final Card original) {
        return new Move(this, original);
    }

    static boolean looksBack(final Trigger trigger) {
        return trigger.looksBackInTime() || trigger.getMode() == TriggerType.Unattached
                || (trigger.getMode() == TriggerType.Exiled && "Battlefield".equals(trigger.getParam("Origin")));
    }

    List<Trigger> candidates(final Game game, final TriggerType mode) {
        final List<Trigger> candidates = new ArrayList<>();
        game.forEachCardInGame(card -> {
            for (Trigger trigger : card.getTriggers()) {
                if (trigger.getMode() == mode && !trigger.isStatic() && !card.isPhasedOut()
                        && !(looksBack(trigger) && (card.isInPlay() || battlefield.contains(card)))
                        && trigger.zonesCheck(card.getLastKnownZone()) && trigger.phasesCheck(game)) {
                    candidates.add(trigger);
                }
            }
            return true;
        });
        for (Card card : battlefield) {
            if (card.isPhasedOut()) {
                continue;
            }
            for (Trigger trigger : card.getTriggers()) {
                if (trigger.getMode() == mode && !trigger.isStatic() && looksBack(trigger)
                        && trigger.zonesCheck(card.getLastKnownZone()) && trigger.phasesCheck(game)) {
                    candidates.add(trigger);
                }
            }
        }
        return candidates;
    }

    int additionalTriggers(final Trigger trigger, final Map<AbilityKey, Object> event) {
        if (!trigger.getHostCard().isInPlay() || !controller.equals(trigger.getHostCard().getController())
                || trigger.getSpawningAbility() != null || trigger.isStatic()) {
            return 0;
        }
        if (trigger instanceof TriggerChangesZoneAll group) {
            CardZoneTable effective = (CardZoneTable) event.getOrDefault(AbilityKey.CardsFiltered, event.get(AbilityKey.Cards));
            CardZoneTable direct = new CardZoneTable(battlefield, zoneTable.getLastStateGraveyard());
            effective.row(ZoneType.Battlefield).forEach((destination, cards) -> {
                for (Card card : cards) {
                    if (departures.contains(new Transition(card, destination))) {
                        direct.put(ZoneType.Battlefield, destination, card);
                    }
                }
            });
            return group.filterCards(direct).isEmpty() ? 0 : 1;
        }
        return 1;
    }

    private GameEntity before(final GameEntity entity) {
        if (entity instanceof Card card && battlefield.contains(card)) {
            final Card snapshot = battlefield.get(card);
            if (snapshot.equalsWithGameTimestamp(card)
                    || departures.stream().anyMatch(departure -> departure.matches(card))) {
                return snapshot;
            }
        }
        return entity;
    }

    private record Transition(int cardId, long timestamp, ZoneType destination) {
        private Transition(final Card card, final ZoneType destination) {
            this(card.getId(), card.getGameTimestamp(), destination);
        }

        private boolean matches(final Card card) {
            return card != null && cardId == card.getId() && timestamp == card.getGameTimestamp();
        }
    }

    /** One attempted move. A Moved replacement may redirect the same battlefield object once. */
    public static final class Move {
        private SacrificeTriggerContext context;
        private Card original;
        private Transition departure;

        private Move(final SacrificeTriggerContext context, final Card original) {
            this.context = context;
            this.original = original;
        }

        public static Move find(final Card card, final SpellAbility cause, final Map<AbilityKey, Object> params) {
            if (cause == null) {
                return null;
            }
            if (params != null && params.get(AbilityKey.SacrificeMove) instanceof Move move
                    && move.isPendingFor(card) && cause == move.context.cause) {
                return move;
            }
            if ((cause.getApi() == ApiType.ChangeZone || cause.getApi() == ApiType.ChangeZoneAll)
                    && "ReplacedCard".equals(cause.getParam("Defined"))
                    && cause.isReplacementAbility() && cause.getReplacementEffect().getMode() == ReplacementType.Moved
                    && cause.getReplacingObject(AbilityKey.OriginalParams) instanceof Map<?, ?> originalParams
                    && originalParams.get(AbilityKey.SacrificeMove) instanceof Move move
                    && move.isPendingFor(card)) {
                return move;
            }
            return null;
        }

        private boolean isPendingFor(final Card card) {
            return context != null && departure == null && original.equalsWithGameTimestamp(card);
        }

        public void addZoneTableParams(final Map<AbilityKey, Object> params) {
            AbilityKey.addCardZoneTableParams(params, context.zoneTable);
        }

        public void recordComponent(final Card card, final ZoneType destination) {
            context.departures.add(new Transition(card, destination));
        }

        public void complete(final Card card, final ZoneType destination) {
            departure = new Transition(card, destination);
            context.departures.add(departure);
        }

        public boolean succeeded() {
            return departure != null;
        }

        public void close() {
            // A cached replacement ability can still hold its OriginalParams after it resolves.
            context = null;
            original = null;
        }

        public SacrificeTriggerContext context() {
            return context;
        }

        public SacrificeTriggerContext exiled(final Card result) {
            return departure != null && departure.destination() == ZoneType.Exile && departure.matches(result)
                    ? context : null;
        }

        public void runUnattached(final Game game, final Card attachment, final GameEntity object) {
            final Map<AbilityKey, Object> event = AbilityKey.newMap();
            event.put(AbilityKey.AttachSource, context.before(attachment));
            event.put(AbilityKey.Object, context.before(object));
            game.getTriggerHandler().runTrigger(TriggerType.Unattached, event, false, context);
        }
    }
}
