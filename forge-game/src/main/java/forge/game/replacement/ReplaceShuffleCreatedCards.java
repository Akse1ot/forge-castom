package forge.game.replacement;

import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import java.util.Map;
import java.util.OptionalInt;

/** Replacement of one group of special cards being created and shuffled into a library. */
public class ReplaceShuffleCreatedCards extends ReplacementEffect {
    public ReplaceShuffleCreatedCards(Map<String, String> params, Card host, boolean intrinsic) {
        super(params, host, intrinsic);
    }

    @Override
    public boolean canReplace(Map<AbilityKey, Object> params) {
        return (int) params.get(AbilityKey.Amount) > 0
                && matchesValidParam("ValidPlayer", params.get(AbilityKey.Affected))
                && matchesValidParam("ValidInitiator", params.get(AbilityKey.Initiator))
                && matchesValidParam("ValidCard", params.get(AbilityKey.Card))
                && matchesValidParam("ValidCause", params.get(AbilityKey.Cause));
    }

    @Override
    public void setReplacingObjects(Map<AbilityKey, Object> params, SpellAbility sa) {
        sa.setReplacingObjectsFrom(params, AbilityKey.Initiator, AbilityKey.Card,
                AbilityKey.Amount, AbilityKey.Cause, AbilityKey.Destination);
        sa.setReplacingObject(AbilityKey.Player, params.get(AbilityKey.Affected));
    }

    /** An empty result means the group instruction was replaced. An updated zero still shuffles. */
    public static OptionalInt replaceAmount(Player initiator, Player recipient, Card prototype, int amount,
                                            SpellAbility cause) {
        Map<AbilityKey, Object> params = AbilityKey.mapFromAffected(recipient);
        params.put(AbilityKey.Initiator, initiator);
        params.put(AbilityKey.Card, prototype);
        params.put(AbilityKey.Amount, amount);
        params.put(AbilityKey.Cause, cause);
        params.put(AbilityKey.Destination, ZoneType.Library);
        return switch (recipient.getGame().getReplacementHandler().run(ReplacementType.ShuffleCreatedCards, params)) {
            case NotReplaced -> OptionalInt.of(amount);
            case Updated -> OptionalInt.of(Math.max(0, (int) params.get(AbilityKey.Amount)));
            default -> OptionalInt.empty();
        };
    }
}
