package forge.ai.ability;

import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.player.GameLossReason;
import forge.game.player.Player;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementLayer;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Evaluates losing life in place of shuffling a group of special cards into a library. */
public final class ShuffleCreatedCardsAi {
    private ShuffleCreatedCardsAi() {
    }

    public static boolean confirmLifeLoss(Player ai, Player recipient, SpellAbility loss) {
        final int count = (int) loss.getReplacingObject(AbilityKey.Amount);
        if (count <= 0 || !recipient.isInGame() || !recipient.isOpponentOf(ai)) {
            return false;
        }

        final int library = recipient.getCardsIn(ZoneType.Library).size();
        if (library == 0 && recipient.canDraw() && canLoseGame(recipient, GameLossReason.Milled)) {
            // Even ineffective life loss keeps an opponent from getting more cards to draw.
            return true;
        }
        if (!recipient.canLoseLife()) {
            return false;
        }
        final int amount = AbilityUtils.calculateAmount(loss.getHostCard(), loss.getParam("LifeAmount"), loss);
        final int projected = projectedLoss(recipient, amount);
        if (projected <= 0) {
            return false;
        }
        if (projected >= recipient.getLife()) {
            return canLoseGame(recipient, GameLossReason.LifeReachedZero);
        }

        final Card prototype = (Card) loss.getReplacingObject(AbilityKey.Card);
        final double drawChance = count / ((double) library + count);
        final double lifePressure = projected / (double) recipient.getLife();
        return lifePressure > drawChance * discardPayoff(ai, recipient, prototype);
    }

    private static boolean canLoseGame(Player player, GameLossReason reason) {
        final var handler = player.getGame().getReplacementHandler();
        for (Player teammate : player.getSharedTeam()) {
            final Map<AbilityKey, Object> params = AbilityKey.mapFromAffected(teammate);
            params.put(AbilityKey.LoseReason, reason);
            if (!handler.getReplacementList(ReplacementType.GameLoss, params, null).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static double discardPayoff(Player ai, Player recipient, Card prototype) {
        final Map<AbilityKey, Object> discard = AbilityKey.mapFromPlayer(recipient);
        discard.put(AbilityKey.Card, prototype);
        boolean payoffInHand = false;
        for (Card card : ai.getCardsIn(ZoneType.Battlefield, ZoneType.Graveyard, ZoneType.Hand)) {
            final var zone = card.getZone();
            final boolean inHand = card.isInZone(ZoneType.Hand);
            if (card.isPhasedOut() || card.getController() != ai) {
                continue;
            }
            if (card.getTriggers().stream().anyMatch(t -> t.getMode() == TriggerType.Discarded
                    && (inHand ? t.zonesCheck(ai.getZone(ZoneType.Battlefield)) : t.zonesCheck(zone))
                    && t.performTest(discard))) {
                if (!inHand) {
                    return 3;
                }
                payoffInHand = true;
            }
        }
        return payoffInHand ? 2 : 1;
    }

    private static int projectedLoss(Player recipient, int amount) {
        final var handler = recipient.getGame().getReplacementHandler();
        final Map<AbilityKey, Object> params = AbilityKey.mapFromAffected(recipient);
        params.put(AbilityKey.IsDamage, false);
        final Set<ReplacementEffect> considered = new HashSet<>();
        while (amount > 0) {
            params.put(AbilityKey.Amount, amount);
            final List<ReplacementEffect> pending = handler.getReplacementList(ReplacementType.LifeReduced, params, null);
            pending.removeAll(considered);
            if (pending.isEmpty()) {
                return amount;
            }
            final ReplacementEffect next = pending.stream()
                    .min(Comparator.comparing(ReplacementEffect::getLayer)).orElseThrow();
            // Avoid predicting lethal when the choice of order or a state-changing replacement is unknown.
            if (pending.stream().filter(re -> re.getLayer() == next.getLayer()).count() > 1
                    || next.getLayer() == ReplacementLayer.CantHappen || next.hasParam("Prevent")
                    || next.hasParam("Skip")) {
                return 0;
            }
            final SpellAbility modifier = next.getOverridingAbility();
            if (modifier == null || modifier.getApi() != ApiType.ReplaceEffect || modifier.getSubAbility() != null
                    || !"Amount".equals(modifier.getParam("VarName"))
                    || !"amount".equals(modifier.getParamOrDefault("VarType", "amount"))
                    || !"Updated".equals(next.getParamOrDefault("ReplacementResult", "Updated"))) {
                return 0;
            }
            final Card host = next.getHostCard();
            final SpellAbility preview = modifier.copy(host, host.getController(), false);
            next.setReplacingObjects(params, preview);
            final int updated = AbilityUtils.calculateAmount(host, preview.getParam("VarValue"), preview);
            amount = next.hasParam("Optional") ? Math.min(amount, updated) : updated;
            considered.add(next);
        }
        return 0;
    }
}
