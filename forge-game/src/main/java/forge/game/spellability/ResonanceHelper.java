package forge.game.spellability;

import com.google.common.collect.Lists;
import com.google.common.primitives.Ints;
import forge.card.CardStateName;
import forge.card.ColorSet;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityFactory.AbilityRecordType;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardState;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.trigger.Trigger;
import forge.game.zone.ZoneType;

import java.util.*;
import java.util.function.Predicate;

public final class ResonanceHelper {

    private ResonanceHelper() {}

    // =====================================================================
    // SVars
    // =====================================================================
    private static final String SVAR_RESONANCE_COLORS = "ResonanceColors";
    static final String SVAR_RESONANCE_COLOR_TS = "ResonanceColorTS";
    private static final String SVAR_RESONANCE_COMMIT_IDS = "ResonanceCommitIds";
    private static final String SVAR_RESONANCE_PREPARED = "ResonancePrepared";
    private static final String SVAR_RESONANCE_EFFECT = "ResonanceEffect";
    private static final ThreadLocal<RememberedScope> REMEMBERED_SCOPE = new ThreadLocal<>();

    /** Owns only Resonance changes; the caller keeps the normal payment and stack lifecycle. */
    public static final class CastAttempt implements AutoCloseable {
        private final Game game;
        private final Player player;
        private final SpellAbility original;
        private boolean finished;

        private CastAttempt(Game game, Player player, SpellAbility original) {
            this.game = game;
            this.player = player;
            this.original = original;
        }

        public boolean isPrepared() {
            return !getCommitIds(original).isEmpty();
        }

        public boolean hasTransferredEffects() {
            for (AbilitySub part = original.getSubAbility(); part != null; part = part.getSubAbility()) {
                if (isTransferred(part)) {
                    return true;
                }
            }
            return false;
        }

        public void commit(SpellAbility current) {
            if (!finished) {
                commitOnCastSuccess(game, player, current);
                if (current != original) {
                    original.setSVar(SVAR_RESONANCE_COMMIT_IDS, "");
                }
                finished = true;
            }
        }

        public void rollback(SpellAbility current) {
            if (!finished) {
                clearMerge(current);
                if (current != original) {
                    clearMerge(original);
                }
                finished = true;
            }
        }

        @Override
        public void close() {
            rollback(original);
        }
    }

    public static CastAttempt prepareCast(Game game, Player player, SpellAbility root) {
        return prepareCast(game, player, root, null);
    }

    /** Whether this cast can reach Resonance preparation, including an alternate spell face. */
    public static boolean mayMergeOnCast(final Player activator, final SpellAbility root) {
        if (activator == null || activator.getPendingResonance().isEmpty()
                || root == null || !root.isSpell() || root.isCopied() || root.isCastFaceDown()) {
            return false;
        }
        final Card host = root.getHostCard();
        if (host == null) {
            return false;
        }
        final CardStateName state = root.getCardStateName();
        if (!host.isInPlay() && state != null && state != host.getCurrentStateName() && host.hasState(state)) {
            final var type = host.getState(state).getType();
            return type.isInstant() || type.isSorcery();
        }
        return host.isInstant() || host.isSorcery();
    }

    /** Remove a previous cast's additions before Splice or modes inspect a reused ability. */
    public static void resetForCast(SpellAbility root) {
        if (root != null && root.isSpell() && !root.isCopied()) {
            clearMerge(root);
        }
    }

    public static CastAttempt prepareCast(Game game, Player player, SpellAbility root,
            Predicate<SpellAbility> chooseEffects) {
        CastAttempt attempt = new CastAttempt(game, player, root);
        if (root == null || !root.isSpell() || root.isCopied()) {
            attempt.finished = true;
            return attempt;
        }
        // A new cast may reuse an SA whose previous cast already committed its effects.
        resetForCast(root);
        try {
            mergeOnCast(game, player, root, chooseEffects);
        } catch (RuntimeException | Error ex) {
            attempt.close();
            throw ex;
        }
        return attempt;
    }

    private static void clearMerge(SpellAbility root) {
        if (root == null || root.getSVar(SVAR_RESONANCE_PREPARED).isEmpty()) {
            return;
        }
        clearDirectColorOverrideForSpellCast(root);
        SpellAbility previous = root;
        for (AbilitySub sub = root.getSubAbility(); sub != null;) {
            AbilitySub next = sub.getSubAbility();
            if (isTransferred(sub)) {
                previous.setSubAbility(next);
            } else {
                previous = sub;
            }
            sub = next;
        }
        root.setSVar(SVAR_RESONANCE_COMMIT_IDS, "");
        root.setSVar(SVAR_RESONANCE_COLORS, "");
        root.setSVar(SVAR_RESONANCE_COLOR_TS, "");
        root.setSVar(SVAR_RESONANCE_PREPARED, "");
    }

    private static boolean chooseEffects(SpellAbility root, SpellAbility first,
            Predicate<SpellAbility> chooser) {
        Map<SpellAbility, TargetChoices> targets = new IdentityHashMap<>();
        for (SpellAbility part = root; part != first; part = part.getSubAbility()) {
            targets.put(part, part.getTargets().clone());
        }
        Integer x = root.getXManaCostPaid();
        List<AbilitySub> modes = root.getChosenList() == null ? null : new ArrayList<>(root.getChosenList());
        try {
            return chooser.test(first) && root.getHostCard().getGame().getStack().hasLegalTargeting(first);
        } finally {
            targets.forEach(SpellAbility::setTargets);
            root.setXManaCostPaid(x);
            root.setChosenList(modes);
        }
    }

    private static void appendTargetPromptContext(final SpellAbility sa, final String context) {
        if (sa == null) {
            return;
        }

        final String suffix = " for " + context;

        for (SpellAbility cur = sa; cur != null; cur = cur.getSubAbility()) {
            final TargetRestrictions tgt = cur.getTargetRestrictions();
            if (tgt == null) {
                continue;
            }

            final String current = tgt.getVTSelection();
            if (current == null || current.isEmpty()) {
                tgt.setVTSelection("Select target" + suffix);
            } else if (!current.contains(suffix)) {
                tgt.setVTSelection(current + suffix);
            }
        }
    }

    private static void markForCommit(final SpellAbility root, final Card resCard) {
        if (root == null || resCard == null) {
            return;
        }

        final String id = Integer.toString(resCard.getId());
        final String existing = root.getSVar(SVAR_RESONANCE_COMMIT_IDS);

        if (existing == null || existing.isEmpty()) {
            root.setSVar(SVAR_RESONANCE_COMMIT_IDS, id);
            return;
        }

        for (final String part : existing.split(",")) {
            if (id.equals(part)) {
                return;
            }
        }

        root.setSVar(SVAR_RESONANCE_COMMIT_IDS, existing + "," + id);
    }

    private static Set<Integer> getCommitIds(final SpellAbility root) {
        final Set<Integer> result = new HashSet<>();
        if (root == null) {
            return result;
        }

        final String raw = root.getSVar(SVAR_RESONANCE_COMMIT_IDS);
        if (raw == null || raw.isEmpty()) {
            return result;
        }

        for (final String part : raw.split(",")) {
            try {
                result.add(Integer.parseInt(part));
            } catch (NumberFormatException ignored) {
            }
        }

        return result;
    }

    public static void commitOnCastSuccess(final Game game, final Player activator, final SpellAbility root) {
        if (game == null || activator == null || root == null) {
            return;
        }

        final Set<Integer> ids = getCommitIds(root);
        if (ids.isEmpty()) {
            return;
        }

        for (final Card resCard : new ArrayList<>(activator.getPendingResonance())) {
            if (!ids.contains(resCard.getId())) {
                continue;
            }

            activator.removePendingResonance(resCard);

            if (resCard.isInZone(ZoneType.Exile)) {
                game.getAction().moveTo(ZoneType.Graveyard, resCard, -1, root, null);
            }
        }

        root.setSVar(SVAR_RESONANCE_COMMIT_IDS, "");
    }

    public static void rollbackUncommittedMerge(final SpellAbility root, final SpellAbility originalTail) {
        if (root == null) {
            return;
        }

        if (getCommitIds(root).isEmpty()) {
            return;
        }

        clearMerge(root);
        if (originalTail != null && originalTail.getRootAbility() != root) {
            clearMerge(originalTail.getRootAbility());
        }
    }

    // =====================================================================
    // COMPAT HELPER
    // =====================================================================
    public static void maybeMerge(Game game, Player activator, SpellAbility root) {
        mergeOnCast(game, activator, root);
    }

    // =====================================================================
    // MAIN MERGE FUNCTION
    // =====================================================================
    public static SpellAbility mergeOnCast(Game game, Player activator, SpellAbility root) {
        return mergeOnCast(game, activator, root, null);
    }

    private static SpellAbility mergeOnCast(Game game, Player activator, SpellAbility root,
            Predicate<SpellAbility> chooseEffects) {

        if (!mayMergeOnCast(activator, root)) return root;
        if (!root.getSVar(SVAR_RESONANCE_PREPARED).isEmpty()) return root;

        final Card host = root.getHostCard();
        List<Card> pending = new ArrayList<>(activator.getPendingResonance());
        root.setSVar(SVAR_RESONANCE_PREPARED, "True");

        boolean originalTargetPromptAdjusted = false;

        System.out.println("[Resonance] mergeOnCast for " + host.getName());

        for (Card resCard : pending) {

            if (!resCard.isInZone(ZoneType.Exile)) {
                activator.removePendingResonance(resCard);
                continue;
            }

            List<SpellAbility> allSA = AbilityUtils.getBasicSpellsFromPlayEffect(resCard, activator);

            if (allSA.isEmpty()) {
                markForCommit(root, resCard);
                continue;
            }

            boolean apply = activator.getController().confirmAction(
                    root,
                    PlayerActionConfirmMode.OptionalChoose,
                    "Apply Resonance from " + resCard.getName() + "?",
                    Collections.emptyList(),
                    resCard,
                    null
            );

            if (!apply) {
                markForCommit(root, resCard);
                continue;
            }

            if (!originalTargetPromptAdjusted) {
                appendTargetPromptContext(root, host.getName() + " (original spell)");
                originalTargetPromptAdjusted = true;
            }

            final CardState hostState = host.getCurrentState();
            final SpellAbility originalTail = root.getTailAbility();

            // === MERGE EFFECTS ===
            for (SpellAbility saA : allSA) {

                final Map<String, String> params = new HashMap<>(saA.getMapParams());
                final AbilitySub sub = (AbilitySub) AbilityFactory.getAbility(
                        AbilityRecordType.SubAbility, saA.getApi(), params, null, hostState, saA);
                // Query each effective value before rebinding the graph to the recipient.
                final Map<String, String> definitions = new HashMap<>();
                saA.getSVars().keySet().forEach(name -> definitions.put(name, saA.getSVar(name)));
                bindDonorDefinitions(sub, hostState, definitions, Long.toString(game.getNextTimestamp()));
                sub.setActivatingPlayer(activator);
                appendTargetPromptContext(sub, "Resonance from " + resCard.getName());
                root.appendSubAbility(sub);
            }

            final String previousColors = root.getSVar(SVAR_RESONANCE_COLORS);
            final int previousMask = previousColors.isEmpty() ? 0 : Integer.parseInt(previousColors);
            final int colors = previousMask | resCard.getColor().getColor();
            if (colors != previousMask) {
                root.setSVar(SVAR_RESONANCE_COLORS, Integer.toString(colors));
                if (chooseEffects != null) {
                    clearDirectColorOverrideForSpellCast(root);
                    applyDirectColorOverrideForSpellCast(root);
                }
            }

            // A declined or untargetable optional contribution still waits for a successful cast.
            if (chooseEffects != null && originalTail.getSubAbility() != null
                    && !chooseEffects(root, originalTail.getSubAbility(), chooseEffects)) {
                originalTail.setSubAbility(null);
                if (colors != previousMask) {
                    clearDirectColorOverrideForSpellCast(root);
                    root.setSVar(SVAR_RESONANCE_COLORS, previousColors);
                    applyDirectColorOverrideForSpellCast(root);
                }
            }
            markForCommit(root, resCard);
        }

        return root;
    }

    private static void bindDonorDefinitions(SpellAbility part, CardState hostState,
            Map<String, String> definitions, String graph) {
        part.setCardState(hostState);
        part.setSVars(definitions);
        part.setSVar(SVAR_RESONANCE_EFFECT, graph);
        if (part.getSubAbility() != null) {
            bindDonorDefinitions(part.getSubAbility(), hostState, definitions, graph);
        }
        part.getAdditionalAbilities().values().forEach(child -> bindDonorDefinitions(child, hostState, definitions, graph));
        part.getAdditionalAbilityLists().values().forEach(children ->
                children.forEach(child -> bindDonorDefinitions(child, hostState, definitions, graph)));
    }

    public static boolean needsRememberedScope(SpellAbility part) {
        return REMEMBERED_SCOPE.get() != null || isTransferred(part);
    }

    public static void resolveWithRememberedScope(SpellAbility part, Runnable resolve) {
        RememberedScope outer = REMEMBERED_SCOPE.get();
        Card host = part.getHostCard();
        String graph = part.getSVar(SVAR_RESONANCE_EFFECT);
        if (outer != null && outer.host == host && outer.graph.equals(graph)
                && outer.root == part.getRootAbility()) {
            resolve.run();
            return;
        }
        List<Object> suspended = outer == null ? null : outer.suspend();
        RememberedScope current = isTransferred(part) ? new RememberedScope(host, graph, part.getRootAbility()) : null;
        if (current == null) {
            REMEMBERED_SCOPE.remove();
        } else {
            REMEMBERED_SCOPE.set(current);
        }
        try {
            resolve.run();
        } finally {
            if (current != null) {
                current.restore();
            }
            if (outer == null) {
                REMEMBERED_SCOPE.remove();
            } else {
                outer.resume(suspended);
                REMEMBERED_SCOPE.set(outer);
            }
        }
    }

    private static final class RememberedScope {
        private final Card host;
        private final String graph;
        private final SpellAbility root;
        private List<Object> hostMemory;

        private RememberedScope(Card host, String graph, SpellAbility root) {
            this.host = host;
            this.graph = graph;
            this.root = root;
            hostMemory = Lists.newArrayList(host.getRemembered());
            host.clearRemembered();
        }

        private List<Object> suspend() {
            List<Object> memory = Lists.newArrayList(host.getRemembered());
            restore();
            return memory;
        }

        private void resume(List<Object> memory) {
            // An intervening ordinary ability can have legitimately changed the recipient's memory.
            hostMemory = Lists.newArrayList(host.getRemembered());
            setRemembered(memory);
        }

        private void restore() {
            setRemembered(hostMemory);
        }

        private void setRemembered(List<Object> memory) {
            host.clearRemembered();
            host.addRemembered(memory);
        }
    }

    public static void rememberTransferredTargets(SpellAbility part) {
        // The stack only handles RememberTargets on its root.
        if (part.hasParam("RememberTargets") && isTransferred(part)) {
            AbilityUtils.handleRemembering(part);
        }
    }

    /** A delayed contribution can outlive the recipient and other donors can replace its remembered objects. */
    public static void inheritDelayedContext(SpellAbility source, Trigger trigger, SpellAbility execution) {
        if (!isTransferred(source)) {
            return;
        }
        trigger.setSVars(source.getSVars());
        if (execution != null && !source.hasParam("RememberObjects") && useDelayedRemembered(execution)) {
            source.getHostCard().getRemembered().forEach(trigger::addRemembered);
            clearDelayedHostCleanup(execution);
        }
    }

    private static boolean useDelayedRemembered(SpellAbility part) {
        String defined = part.getParam("Defined");
        boolean usesRemembered = "Remembered".equals(defined) || "RememberedCard".equals(defined);
        if (usesRemembered) {
            part.putParam("Defined", "DelayTriggerRemembered");
            part.getOriginalMapParams().put("Defined", "DelayTriggerRemembered");
        }
        if (part.getSubAbility() != null) {
            usesRemembered |= useDelayedRemembered(part.getSubAbility());
        }
        for (SpellAbility child : part.getAdditionalAbilities().values()) {
            usesRemembered |= useDelayedRemembered(child);
        }
        for (var choices : part.getAdditionalAbilityLists().values()) {
            for (SpellAbility child : choices) {
                usesRemembered |= useDelayedRemembered(child);
            }
        }
        return usesRemembered;
    }

    private static void clearDelayedHostCleanup(SpellAbility execution) {
        for (SpellAbility part = execution; part != null; part = part.getSubAbility()) {
            if (part.hasParam("ClearRemembered")) {
                // The delayed copy owns its remembered list; the recipient's list belongs to its other effects.
                part.removeParam("ClearRemembered");
                part.getOriginalMapParams().remove("ClearRemembered");
            }
        }
    }

    private static boolean isTransferred(SpellAbility part) {
        String graph = part.getSVar(SVAR_RESONANCE_EFFECT);
        return graph != null && !graph.isEmpty();
    }

    public static void applyDirectColorOverrideForSpellCast(final SpellAbility spell) {
        if (spell == null) {
            return;
        }
        final String colors = spell.getSVar(SVAR_RESONANCE_COLORS);
        final Integer mask = colors == null ? null : Ints.tryParse(colors);
        if (mask != null) {
            NextSpellColorHelper.applyColorOverride(spell, ColorSet.fromMask(mask), SVAR_RESONANCE_COLOR_TS);
        }
    }

    public static void clearDirectColorOverrideForSpellCast(final SpellAbility spell) {
        NextSpellColorHelper.clearColorOverride(spell, SVAR_RESONANCE_COLOR_TS);
    }
}
