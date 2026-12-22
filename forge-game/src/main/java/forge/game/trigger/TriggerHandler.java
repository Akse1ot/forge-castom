/*
 * Forge: Play Magic: the Gathering.
 * Copyright (C) 2011  Forge Team
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package forge.game.trigger;

import java.util.*;
import java.util.function.BiFunction;

import com.google.common.collect.*;

import forge.game.CardTraitBase;
import forge.game.CardTraitPredicates;
import forge.game.Game;
import forge.game.IHasSVars;
import forge.game.IEntityMap;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.card.*;
import forge.game.player.Player;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.FocusHelper;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbilityDisableTriggers;
import forge.game.staticability.StaticAbilityPanharmonicon;
import forge.game.zone.Zone;
import forge.game.zone.ZoneType;
import forge.util.FileSection;
import io.sentry.Breadcrumb;
import io.sentry.Sentry;

public class TriggerHandler {
    private final Set<TriggerType> suppressedModes = EnumSet.noneOf(TriggerType.class);
    private boolean allSuppressed = false;
    private final Object activeTriggersLock = new Object();
    private final List<Trigger> activeTriggers = new ArrayList<>();

    private final List<Trigger> delayedTriggers = new ArrayList<>();
    private final List<Trigger> thisTurnDelayedTriggers = new ArrayList<>();
    private final ListMultimap<Player, Trigger> playerDefinedDelayedTriggers = ArrayListMultimap.create();
    private final List<TriggerWaiting> waitingTriggers = new ArrayList<>();
    private final Game game;

    public TriggerHandler(final Game gameState) {
        game = gameState;
    }

    public final void registerDelayedTrigger(final Trigger trig) {
        delayedTriggers.add(trig);
    }

    public final void copyFocusDelayedTriggersTo(final TriggerHandler destination, final IEntityMap map) {
        for (final Trigger trigger : delayedTriggers) {
            final Trigger copied = FocusHelper.copyPendingTrigger(trigger, map);
            if (copied != null) {
                destination.registerDelayedTrigger(copied);
            }
        }
    }

    public final void clearDelayedTrigger() {
        delayedTriggers.clear();
    }

    public final void registerThisTurnDelayedTrigger(final Trigger trig) {
        thisTurnDelayedTriggers.add(trig);
        delayedTriggers.add(trig);
    }

    public final void clearThisTurnDelayedTrigger() {
        delayedTriggers.removeAll(thisTurnDelayedTriggers);
        thisTurnDelayedTriggers.clear();
    }

    public final void clearDelayedTrigger(final Card card) {
        final List<Trigger> deltrigs = new ArrayList<>(delayedTriggers);

        for (final Trigger trigger : deltrigs) {
            if (trigger.getHostCard().equals(card)) {
                delayedTriggers.remove(trigger);
            }
        }
    }

    public final void registerPlayerDefinedDelayedTrigger(final Player player, final Trigger trig) {
        playerDefinedDelayedTriggers.put(player, trig);
    }

    public final void clearPlayerDefinedDelayedTrigger() {
        playerDefinedDelayedTriggers.clear();
    }

    public final void handlePlayerDefinedDelTriggers(final Player player) {
        final List<Trigger> playerTriggers = playerDefinedDelayedTriggers.removeAll(player);
        playerTriggers.stream().filter(CardTraitPredicates.hasParam("ThisTurn")).forEach(thisTurnDelayedTriggers::add);
        delayedTriggers.addAll(playerTriggers);
    }

    public final void suppressMode(final TriggerType mode) {
        suppressedModes.add(mode);
    }

    public final void setSuppressAllTriggers(final boolean suppress) {
        allSuppressed = suppress;
    }

    public final void clearSuppression(final TriggerType mode) {
        suppressedModes.remove(mode);
    }
    public boolean isTriggerSuppressed(final TriggerType mode) {
        return allSuppressed || suppressedModes.contains(mode);
    }

    public static Trigger parseTrigger(final String trigParse, final Card host, final boolean intrinsic) {
        return parseTrigger(trigParse, host, intrinsic, host.getCurrentState());
    }

    public static Trigger parseTrigger(final String trigParse, final Card host, final boolean intrinsic, final IHasSVars sVarHolder) {
        try {
            final Map<String, String> mapParams = TriggerHandler.parseParams(trigParse);
            return TriggerHandler.parseTrigger(mapParams, host, intrinsic, sVarHolder);
        } catch (Exception e) {
            String msg = "TriggerHandler:parseTrigger failed to parse";

            Breadcrumb bread = new Breadcrumb(msg);
            bread.setData("Card", host.getName());
            bread.setData("Trigger", trigParse);
            Sentry.addBreadcrumb(bread);

            //rethrow
            throw new RuntimeException("Error in Trigger for Card: " + host.getName(), e);
        }
    }

    public static Trigger parseTrigger(final Map<String, String> mapParams, final Card host, final boolean intrinsic, final IHasSVars sVarHolder) {
        Trigger result;

        try {
            final TriggerType type = TriggerType.smartValueOf(mapParams.get("Mode"));
            result = type.createTrigger(mapParams, host, intrinsic);
            if (sVarHolder != null) {
                result.ensureAbility(sVarHolder);

                if (sVarHolder instanceof CardState) {
                    result.setCardState((CardState)sVarHolder);
                } else if (sVarHolder instanceof CardTraitBase) {
                    result.setCardState(((CardTraitBase)sVarHolder).getCardState());
                }
            }
        } catch (Exception e) {
            String msg = "TriggerHandler:parseTrigger failed to parse";

            Breadcrumb bread = new Breadcrumb(msg);
            bread.setData("Card", host.getName());
            bread.setData("Params", mapParams.toString());
            Sentry.addBreadcrumb(bread);

            //rethrow
            throw new RuntimeException("Error in Trigger for Card: " + host.getName(), e);
        }

        return result;
    }

    private static Map<String, String> parseParams(final String trigParse) {
        if (trigParse.length() == 0) {
            throw new RuntimeException("TriggerFactory : registerTrigger -- trigParse too short");
        }

        return FileSection.parseToMap(trigParse, FileSection.DOLLAR_SIGN_KV_SEPARATOR);
    }

    public void collectTriggerForWaiting() {
        collectTriggerForWaiting(false);
    }
    public void collectTriggerForWaiting(final boolean exceptEntering) {
        for (final TriggerWaiting wt : waitingTriggers) {
            if (wt.getTriggers() != null || wt.getSacrifice() != null)
                continue;

            // CR 603.6a what sees a permanent enter is decided once everything entering with it has
            if (exceptEntering && wt.getMode() == TriggerType.ChangesZone
                    && ZoneType.Battlefield.name().equals(wt.getParams().get(AbilityKey.Destination))) {
                continue;
            }

            // TODO we don't seem to handle Static ones from this,
            // so they shouldn't be checked for performance in the first place
            wt.setTriggers(getActiveTrigger(wt));

            // what they see and how often they trigger has to be determined now as well, not only when they are put on the stack
            for (final Trigger t : wt.getTriggers()) {
                wt.getTriggeringObjects(t);
                if (!t.isStatic()) {
                    wt.setAdditionalTriggers(t, StaticAbilityPanharmonicon.countPanharmonicon(game, t, wt.getParams()));
                }
            }
        }
    }

    /** Collect only the direct events of this sacrifice, once its simultaneous moves have completed. */
    public void collectSacrificeTriggers(final SacrificeTriggerContext sacrifice) {
        final Map<TriggerType, List<Trigger>> candidates = new EnumMap<>(TriggerType.class);
        for (final TriggerWaiting wt : waitingTriggers) {
            if (wt.getSacrifice() != sacrifice || wt.getTriggers() != null) {
                continue;
            }
            final List<Trigger> matches = new ArrayList<>();
            for (final Trigger t : candidates.computeIfAbsent(wt.getMode(), mode -> sacrifice.candidates(game, mode))) {
                // DisableTriggers can record a different filtered table for every individual candidate.
                final Map<AbilityKey, Object> params = AbilityKey.newMap(wt.getParams());
                params.put(AbilityKey.LastStateBattlefield, sacrifice.getBattlefield());
                final boolean looksBack = SacrificeTriggerContext.looksBack(t);
                if (canRunTrigger(t, wt, params, looksBack)) {
                    matches.add(t);
                    wt.getTriggeringObjects(t);
                    wt.setAdditionalTriggers(t, StaticAbilityPanharmonicon.countPanharmonicon(game, t, params, looksBack)
                            + sacrifice.additionalTriggers(t, params));
                }
            }
            wt.setTriggers(matches);
        }
    }

    public final void resetActiveTriggers() {
        resetActiveTriggers(true, null);
    }
    public final void resetActiveTriggers(boolean collect, CardCollectionView lastStateBattlefield) {
        if (collect) {
            collectTriggerForWaiting();
        }
        synchronized (activeTriggersLock) {
            activeTriggers.clear();
            game.forEachCardInGame(c -> {
                for (final Trigger t : c.getTriggers()) {
                    if (c.isInPlay() && lastStateBattlefield != null && !lastStateBattlefield.contains(c) && t.looksBackInTime()) {
                        continue;
                    }
                    if (isTriggerActive(t)) {
                        activeTriggers.add(t);
                    }
                }
                return true;
            });
        }
    }

    public final void clearActiveTriggers(final Card c, Zone zoneFrom) {
        synchronized (activeTriggersLock) {
            final List<Trigger> toBeRemoved = Lists.newArrayList();

            for (Trigger t : activeTriggers) {
                // Clear if no ZoneFrom, or not coming from the TriggerZone
                if (c.getId() == t.getHostCard().getId() && (!c.getTriggers().contains(t) || !t.zonesCheck(zoneFrom))) {
                    toBeRemoved.add(t);
                }
            }

            activeTriggers.removeAll(toBeRemoved);
        }
    }

    public final void registerActiveTrigger(final Card c, final boolean onlyExtrinsic) {
        for (final Trigger t : c.getTriggers()) {
            if (!onlyExtrinsic || c.isCloned() || !t.isIntrinsic() || TriggerType.Always.equals(t.getMode())) {
                registerOneTrigger(t);
            }
        }
    }

    public final void registerActiveLTBTrigger(final Card c) {
        for (final Trigger t : c.getTriggers()) {
            if (t.looksBackInTime()) {
                registerOneTrigger(t);
            }
        }
    }

    public final boolean registerOneTrigger(final Trigger t) {
        synchronized (activeTriggersLock) {
            if (isTriggerActive(t)) {
                activeTriggers.add(t);
                return true;
            }
            return false;
        }
    }

    public final void runTrigger(final TriggerType mode, final Map<AbilityKey, Object> runParams, boolean holdTrigger) {
        runTrigger(mode, runParams, holdTrigger, null);
    }

    public final void runTrigger(final TriggerType mode, final Map<AbilityKey, Object> runParams, boolean holdTrigger,
                                 final SacrificeTriggerContext sacrifice) {
        if (game.getTeslaJustice() != null) {
            game.getTeslaJustice().observeCombat(game, mode, runParams);
        }
        if (isTriggerSuppressed(mode)) {
            return;
        }
        game.getTrapTurnHistory().record(game, mode, runParams);

        // too many waiting triggers might cause OutOfMemory exception
        // such high amount usually happens from looping on one type:
        // e.g. Heroes' Bane counters ability
        // we can just run further triggers directly, side effects are highly unlikely
        // (could also make this depend on Runtime.getRuntime().freeMemory()
        // - but probably overkill)
        boolean canWait = waitingTriggers.size() < 9999;
        if (sacrifice != null) {
            waitingTriggers.add(new TriggerWaiting(mode, runParams, sacrifice));
        } else if (mode == TriggerType.Always) {
            runStateTrigger(runParams);
        } else if (canWait && (game.getStack().isFrozen() || holdTrigger) && mode != TriggerType.TapsForMana && mode != TriggerType.ManaAdded) {
            waitingTriggers.add(new TriggerWaiting(mode, runParams));
        } else {
            runWaitingTrigger(new TriggerWaiting(mode, runParams));
        }
    }

    private void runStateTrigger(final Map<AbilityKey, Object> runParams) {
        final TriggerWaiting wt = new TriggerWaiting(TriggerType.Always, runParams);
        for (final Trigger t : getActiveTriggersSnapshot()) {
            if (canRunTrigger(t, wt)) {
                runSingleTrigger(t, wt, null);
            }
        }
    }

    public final boolean runWaitingTriggers() {
        if (waitingTriggers.isEmpty()) {
            return false;
        }
        final List<TriggerWaiting> waiting = new ArrayList<>(waitingTriggers);
        waitingTriggers.clear();

        boolean haveWaiting = false;
        for (final TriggerWaiting wt : waiting) {
            haveWaiting |= runWaitingTrigger(wt);
        }

        return haveWaiting;
    }

    private boolean runWaitingTrigger(final TriggerWaiting wt) {
        final Player playerAP = game.getPhaseHandler().getPlayerTurn();
        if (playerAP == null) {
            // This should only happen outside of games, so it's safe to abort.
            return false;
        }

        final Map<AbilityKey, Object> runParams = wt.getParams();
        // Copy triggers here, so things can be modified just in case
        final List<Trigger> delayedTriggersWorkingCopy = new ArrayList<>(delayedTriggers);
        boolean checkStatics = false;

        // Static ones should happen first
        for (final Trigger t : eventCandidates(wt)) {
            if (t.isStatic() && canRunTrigger(t, wt)) {
                int trigAmt = 1 + StaticAbilityPanharmonicon.handlePanharmonicon(game, t, runParams);
                for (int i = 0; i < trigAmt; ++i) {
                    runSingleTrigger(t, wt, null);
                }
                checkStatics = true;
            }
        }

        if (runParams.containsKey(AbilityKey.Destination)) {
            // Check static abilities when a card enters the battlefield
            if (runParams.get(AbilityKey.Destination) instanceof String) {
                final String type = (String) runParams.get(AbilityKey.Destination);
                checkStatics |= type.equals("Battlefield");
            } else {
                final ZoneType zone = (ZoneType) runParams.get(AbilityKey.Destination);
                if (zone != null) {
                    checkStatics |= zone.equals(ZoneType.Battlefield);
                }
            }
        }

        final boolean wasCollected = wt.getTriggers() != null;
        final Iterable<Trigger> triggers = wasCollected ? wt.getTriggers() : eventCandidates(wt);

        // the trigger will be ordered later in MagicStack
        for (final Trigger t : triggers) {
            if (!t.isStatic() && (wasCollected || canRunTrigger(t, wt))) {
                // collected ones already know how often they trigger, it can't change until they are put on the stack
                int additional = wasCollected ? wt.getAdditionalTriggers(t) : StaticAbilityPanharmonicon.countPanharmonicon(game, t, runParams);
                int trigAmt = t.limitByActivations(1 + additional, wt.activationHost(t));
                for (int i = 0; i < trigAmt; ++i) {
                    runSingleTrigger(t, wt, wt.getController(t));
                }
                checkStatics = true;
            }
        }

        for (final Trigger deltrig : delayedTriggersWorkingCopy) {
            if (isTriggerActive(deltrig) && canRunTrigger(deltrig, wt)) {
                delayedTriggers.remove(deltrig);
                runSingleTrigger(deltrig, wt, null);
            }
        }

        return checkStatics;
    }

    public int getWaitingTriggerCount() {
        return waitingTriggers.size();
    }

    /** Clears the triggers that started waiting after {@code mark} (from {@link #getWaitingTriggerCount()}). */
    public void clearWaitingTriggersFrom(final int mark) {
        if (mark >= 0 && mark < waitingTriggers.size()) {
            waitingTriggers.subList(mark, waitingTriggers.size()).clear();
        }
    }

    public void clearWaitingTriggers() {
        waitingTriggers.clear();
    }

    private boolean isTriggerActive(final Trigger regtrig) {
        if (!regtrig.phasesCheck(game)) {
            return false; // It's not the right phase to go off.
        }

        if (regtrig.isSuppressed()) {
            return false; // Trigger removed by effect
        }

        if (TriggerType.Always.equals(regtrig.getMode()) && game.getStack().hasStateTrigger(regtrig.getId())) {
            return false; // State triggers that are already on the stack
            // don't trigger again.
        }

        // do not check delayed
        if (regtrig.getSpawningAbility() == null && !regtrig.zonesCheck(game.getZoneOf(regtrig.getHostCard()))) {
            return false; // Host card isn't where it needs to be.
        }

        synchronized (activeTriggersLock) {
            for (Trigger t : activeTriggers) {
                // If an ID that matches this ID is already active, don't add it
                if (regtrig.getId() == t.getId()) {
                    return false;
                }
            }
        }

        return true;
    }

    private boolean canRunTrigger(final Trigger regtrig, final TriggerWaiting wt) {
        return canRunTrigger(regtrig, wt, wt.getParams(), regtrig.looksBackInTime());
    }

    private boolean canRunTrigger(final Trigger regtrig, final TriggerWaiting wt, final Map<AbilityKey, Object> runParams,
                                  final boolean looksBack) {
        if (regtrig.getMode() != wt.getMode()) {
            return false; // Not the right mode.
        }
        if (regtrig.isSuppressed()) {
            return false; // Trigger removed by effect
        }

        /* this trigger can only be activated once per turn, verify it hasn't already run */
        if (regtrig.limitByActivations(1) == 0) {
            return false;
        }

        if (!regtrig.checkWith(wt, () -> regtrig.requirementsCheck(game)
                && regtrig.meetsRequirementsOnTriggeredObjects(game, runParams) && regtrig.performTest(runParams))) {
            return false;
        }

        if (TriggerType.Always.equals(regtrig.getMode()) && game.getStack().hasStateTrigger(regtrig.getId())) {
            return false; // State triggers that are already on the stack
            // don't trigger again.
        }

        // check if any static abilities are disabling the trigger (Torpor Orb and the like)
        if (!regtrig.isStatic() && StaticAbilityDisableTriggers.disabled(game, regtrig, runParams, looksBack)) {
            return false;
        }

        return true;
    }

    /** Triggers an existing chapter without a counter event. Other trigger restrictions still apply. */
    public void triggerChapter(final Trigger chapter) {
        if (!chapter.isChapter() || chapter.isStatic() || chapter.isSuppressed()
                || isTriggerSuppressed(chapter.getMode())
                || !chapter.getHostCard().isInPlay() || chapter.getHostCard().isPhasedOut()
                || !chapter.zonesCheck(game.getZoneOf(chapter.getHostCard()))
                || !chapter.phasesCheck(game) || chapter.limitByActivations(1) == 0) {
            return;
        }
        final Map<AbilityKey, Object> params = AbilityKey.mapFromCard(chapter.getHostCard());
        params.put(AbilityKey.Player, chapter.getHostCard().getController());
        final TriggerWaiting event = new TriggerWaiting(chapter.getMode(), params);
        // Deliberately skip performTest: no lore counter was added. Keep intervening-if checks.
        if (!chapter.checkWith(event, () -> chapter.requirementsCheck(game)
                && chapter.meetsRequirementsOnTriggeredObjects(game, params))
                || StaticAbilityDisableTriggers.disabled(game, chapter, params)) {
            return;
        }
        final int amount = chapter.limitByActivations(
                1 + StaticAbilityPanharmonicon.countPanharmonicon(game, chapter, params));
        for (int i = 0; i < amount; i++) {
            runSingleTrigger(chapter, event, null);
        }
    }

    public void runSingleTriggerWithWrapper(final Trigger regtrig,
                                            final Map<AbilityKey, Object> runParams,
                                            final BiFunction<SpellAbility, Player, WrappedAbility> wrapperFactory) {
        runSingleTrigger(regtrig, new TriggerWaiting(regtrig.getMode(), runParams), null, wrapperFactory);
    }

    private void runSingleTrigger(final Trigger regtrig, final TriggerWaiting wt, final Player controller) {
        runSingleTrigger(regtrig, wt, controller, (sa, decider) -> new WrappedAbility(regtrig, sa, decider));
    }

    private void runSingleTrigger(final Trigger regtrig, final TriggerWaiting wt, Player controller,
                                  final BiFunction<SpellAbility, Player, WrappedAbility> wrapperFactory) {
        if (controller == null) {
            controller = regtrig.getHostCard().getController();
        }
        final Map<AbilityKey, Object> runParams = wt.getParams();
        final Card activationHost = wt.activationHost(regtrig);
        // If the runParams contains MergedCards, it is called from GameAction.changeZone()
        if (runParams.get(AbilityKey.MergedCards) != null) {
            // Check if the trigger cares the origin is from battlefield
            Card original = (Card) runParams.get(AbilityKey.Card);
            CardCollection mergedCards = (CardCollection) runParams.get(AbilityKey.MergedCards);
            mergedCards.set(mergedCards.indexOf(original), original);
            Map<AbilityKey, Object> newParams = AbilityKey.newMap(runParams);
            if ("Battlefield".equals(regtrig.getParam("Origin"))) {
                // If yes, only trigger once
                newParams.put(AbilityKey.Card, mergedCards);
                runSingleTriggerInternal(regtrig, newParams, regtrig.buildTriggeringObjects(newParams), controller, activationHost, wrapperFactory);
            } else {
                // Else, trigger for each merged components
                for (final Card c : mergedCards) {
                    newParams.put(AbilityKey.Card, c);
                    runSingleTriggerInternal(regtrig, newParams, regtrig.buildTriggeringObjects(newParams), controller, activationHost, wrapperFactory);
                }
            }
        } else {
            runSingleTriggerInternal(regtrig, runParams, wt.getTriggeringObjects(regtrig), controller, activationHost, wrapperFactory);
        }
    }

    // Checks if the conditions are right for a single trigger to go off, and
    // runs it if so.
    // Return true if the trigger went off, false otherwise.
    private void runSingleTriggerInternal(final Trigger regtrig, final Map<AbilityKey, Object> runParams, final Map<AbilityKey, Object> triggeringObjects, Player controller,
                                          final Card activationHost,
                                          final BiFunction<SpellAbility, Player, WrappedAbility> wrapperFactory) {
        // All tests passed, execute ability.

        adjustUndoStack(regtrig, runParams);

        Card host = regtrig.getHostCard();
        SpellAbility sa = regtrig.getOverridingAbility();
        if (sa == null) {
            if (!regtrig.hasParam("Execute")) {
                sa = new SpellAbility.EmptySa(host);
            } else {
                String name = regtrig.getParam("Execute");
                if (!host.getCurrentState().hasSVar(name)) {
                    System.err.println("Warning: tried to run a trigger for card " + host + " referencing a SVar " + name + " not present on the current state " + host.getCurrentState() + ". Aborting trigger execution to prevent a crash.");
                    return;
                }

                sa = AbilityFactory.getAbility(host, name);
                // need to set as Overriding Ability so it can be copied better
                regtrig.setOverridingAbility(sa);
            }
            sa.setActivatingPlayer(controller);

            if (regtrig.isIntrinsic()) {
                sa.setIntrinsic(true);
                sa.changeText();
            }
        } else {
            if (regtrig.getSpawningAbility() != null) {
                controller = regtrig.getSpawningAbility().getActivatingPlayer();
            }
            // need to copy the SA because of TriggeringObjects
            sa = sa.copy(host, controller, false, true);
        }

        sa.setTrigger(regtrig);
        sa.setTriggeringObjects(triggeringObjects);
        if (regtrig instanceof TriggerBecomesMartyr martyr) {
            martyr.prepareTriggeredAbility(sa);
        }

        if (regtrig.hasParam("TriggerController")) {
            Player p = AbilityUtils.getDefinedPlayers(host, regtrig.getParam("TriggerController"), sa).get(0);
            sa.setActivatingPlayer(p);
        }

        if (!sa.getActivatingPlayer().isInGame()) {
            return;
        }

        sa.setStackDescription(sa.toString());

        Player decider = null;
        boolean isMandatory = false;
        if (regtrig.hasParam("OptionalDecider")) {
            sa.setOptionalTrigger(true);
            decider = AbilityUtils.getDefinedPlayers(host, regtrig.getParam("OptionalDecider"), sa).get(0);
        }
        else if (sa instanceof AbilitySub || !sa.hasParam("Cost") || (sa.getPayCosts() != null && sa.getPayCosts().isMandatory()) || sa.getParam("Cost").equals("0")) {
            isMandatory = true;
        } else { // triggers with a cost can't be mandatory
            sa.setOptionalTrigger(true);
            decider = sa.getActivatingPlayer();
        }

        final WrappedAbility wrapperAbility = wrapperFactory.apply(sa, decider);
        //wrapperAbility.setDescription(wrapperAbility.getStackDescription());
        //wrapperAbility.setDescription(wrapperAbility.toUnsuppressedString());

        if (regtrig.isStatic()) {
            if (wrapperAbility.getActivatingPlayer().getController().playTrigger(host, wrapperAbility, isMandatory)) {
                final Map<AbilityKey, Object> staticParams = AbilityKey.mapFromCard(host);
                staticParams.put(AbilityKey.SpellAbility, sa);
                game.getTriggerHandler().runTrigger(TriggerType.AbilityResolves, staticParams, false);
            }
        } else {
            game.getStack().addSimultaneousStackEntry(wrapperAbility);
            game.getTriggerHandler().runTrigger(TriggerType.AbilityTriggered, TriggerAbilityTriggered.getRunParams(regtrig, wrapperAbility, runParams), false);
        }

        regtrig.triggerRun(activationHost);

        boolean removeBoon = host.isBoon();
        if (regtrig.hasParam("BoonAmount")) {
            int x = AbilityUtils.calculateAmount(host, regtrig.getParam("BoonAmount"), wrapperAbility);
            int y = host.getAbilityActivatedThisGame(regtrig.getOverridingAbility());
            if (y < x) removeBoon = false;
        }
        if (regtrig.hasParam("OneOff") && host.isImmutable() || removeBoon) {
            host.getController().getZone(ZoneType.Command).remove(host);
        }
    }

    private void adjustUndoStack(Trigger regtrig, Map<AbilityKey, Object> runParams) {
        if (regtrig.getMode() == TriggerType.TapsForMana || regtrig.getMode() == TriggerType.ManaAdded) {
            final SpellAbility abMana = (SpellAbility) runParams.get(AbilityKey.AbilityMana);
            if (null != abMana && null != abMana.getManaPart()) {
                abMana.setUndoable(false);
            }
        }
        else if (regtrig.getMode() == TriggerType.AbilityCast || regtrig instanceof TriggerAbilityResolves) {
            final SpellAbility abMana = (SpellAbility) runParams.get(AbilityKey.SpellAbility);
            if (null != abMana && null != abMana.getManaPart()) {
                abMana.setUndoable(false);
            }
        }
        else if (regtrig.getMode() == TriggerType.Taps || regtrig.getMode() == TriggerType.Untaps) {
            final Card c = (Card) runParams.get(AbilityKey.Card);
            for (SpellAbility sa : game.getStack().filterUndoStackByHost(c)) {
                sa.setUndoable(false);
            }
        }  
        else if (regtrig.getMode() == TriggerType.TapAll) {
            final Iterable<Card> cards = (Iterable<Card>) runParams.get(AbilityKey.Cards);
            for (Card c : cards) {
                for (SpellAbility sa : game.getStack().filterUndoStackByHost(c)) {
                    sa.setUndoable(false);
                }
            }
        }
        else if (regtrig.getMode() == TriggerType.UntapAll) {
            final Map<Player, CardCollection> map = (Map<Player, CardCollection>) runParams.get(AbilityKey.Map);
            for (Card c : Iterables.concat(map.values())) {
                for (SpellAbility sa : game.getStack().filterUndoStackByHost(c)) {
                    sa.setUndoable(false);
                }
            }
        } 
    }

    public List<Trigger> getActiveTrigger(final TriggerType mode, final Map<AbilityKey, Object> runParams) {
        return getActiveTrigger(new TriggerWaiting(mode, runParams));
    }
    private Iterable<Trigger> eventCandidates(final TriggerWaiting wt) {
        final List<Trigger> snapshot = getActiveTriggersSnapshot();
        final TriggerType mode = wt.getMode();
        if (mode == TriggerType.Exiled && wt.getParams().containsKey(AbilityKey.MadnessTrigger)) {
            return MadnessTriggerContext.candidates(snapshot, wt.getParams());
        }
        if ((mode != TriggerType.Sacrificed && mode != TriggerType.SacrificedOnce)
                || !(wt.getParams().get(AbilityKey.LastStateBattlefield) instanceof CardCollectionView battlefield)) {
            return snapshot;
        }

        final Set<Trigger> candidates = new LinkedHashSet<>();
        for (Trigger trigger : snapshot) {
            Card host = trigger.getHostCard();
            if (trigger.getMode() == mode && !host.isInPlay() && !battlefield.contains(host)) {
                candidates.add(trigger);
            }
        }
        // Battlefield triggers are evaluated using the ability set from before the entire sacrifice.
        for (Card lki : battlefield) {
            if (lki.isPhasedOut()) {
                continue;
            }
            for (Trigger trigger : lki.getTriggers()) {
                if (trigger.getMode() == mode && trigger.zonesCheck(lki.getLastKnownZone())
                        && trigger.phasesCheck(game)) {
                    candidates.add(trigger);
                }
            }
        }
        return candidates;
    }

    private List<Trigger> getActiveTriggersSnapshot() {
        synchronized (activeTriggersLock) {
            return new ArrayList<>(activeTriggers);
        }
    }

    private List<Trigger> getActiveTrigger(final TriggerWaiting wt) {
        List<Trigger> trigger = Lists.newArrayList();
        for (final Trigger t : eventCandidates(wt)) {
            if (canRunTrigger(t, wt)) {
                trigger.add(t);
            }
        }
        return trigger;
    }

    public void onPlayerLost(Player p) {
        // CR 800.4d trigger controller lost game
        delayedTriggers.removeIf(t -> p.equals(t.getSpawningAbility().getActivatingPlayer()));
        // run all ChangesZone
        runWaitingTriggers();
    }
}
