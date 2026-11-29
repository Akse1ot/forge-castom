package forge.game.trigger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.keyword.Keyword;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/** Carries the selected discard replacement's linked trigger through this exile event only. */
public final class MadnessTriggerContext {
    private MadnessTriggerContext() {
    }

    public static void capture(final Card exiled, final SpellAbility cause, final Map<AbilityKey, Object> event) {
        if (cause == null || !cause.isReplacementAbility() || !cause.isKeyword(Keyword.MADNESS)) {
            return;
        }
        // The key also suppresses other Madness instances if exile was replaced/prevented.
        event.put(AbilityKey.MadnessTrigger, null);
        if (exiled == null || !exiled.isInZone(ZoneType.Exile)) {
            return;
        }
        for (Trigger trigger : cause.getKeyword().getTriggers()) {
            if (trigger.getMode() == TriggerType.Exiled) {
                event.put(AbilityKey.MadnessTrigger, trigger.copy(exiled, false, true));
                return;
            }
        }
    }

    static Iterable<Trigger> candidates(final Iterable<Trigger> active, final Map<AbilityKey, Object> event) {
        final List<Trigger> result = new ArrayList<>();
        for (Trigger trigger : active) {
            if (!trigger.isKeyword(Keyword.MADNESS)) {
                result.add(trigger);
            }
        }
        if (event.get(AbilityKey.MadnessTrigger) instanceof Trigger selected) {
            result.add(selected);
        }
        return result;
    }
}
