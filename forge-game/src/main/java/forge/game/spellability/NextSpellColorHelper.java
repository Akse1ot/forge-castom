package forge.game.spellability;

import forge.card.ColorSet;
import forge.game.card.Card;
import forge.game.player.Player;

public final class NextSpellColorHelper {
    private NextSpellColorHelper() {}

    private static final String SVAR_NEXT_COLOR_MASK = "_NextSpellAddColorMask";
    private static final String SVAR_NEXT_COLOR_TS = "_NextSpellAddColorTS";

    private static boolean hasValue(final SpellAbility sa, final String key) {
        final String value = sa == null ? null : sa.getSVar(key);
        return value != null && !value.isEmpty();
    }

    /**
     * Prepare the next spell color effect before target selection.
     *
     * This does NOT consume the player's pending effect. The pending effect is
     * consumed only after the spell was successfully cast.
     */
    public static void prepareSpellColor(final Player caster, final SpellAbility sa) {
        if (caster == null || sa == null || !sa.isSpell() || sa.isCopied()) {
            return;
        }
        if (!caster.hasNextSpellAddColors()) {
            return;
        }
        if (hasValue(sa, SVAR_NEXT_COLOR_TS)) {
            return;
        }

        final ColorSet colors = caster.getNextSpellAddColors();
        if (colors == null || colors.isColorless()) {
            return;
        }

        if (applyColorOverride(sa, colors, SVAR_NEXT_COLOR_TS)) {
            sa.setSVar(SVAR_NEXT_COLOR_MASK, Integer.toString(colors.getColor()));
        }
    }

    /**
     * Commit the prepared next-spell color effect after successful casting.
     *
     * The color remains on the spell while it is on the stack. Only the pending
     * player effect is cleared here.
     */
    public static void commitPreparedSpellColor(final Player caster, final SpellAbility sa) {
        if (caster == null || sa == null) {
            return;
        }
        if (!hasPreparedSpellColor(sa)) {
            return;
        }

        caster.clearNextSpellAddColors();
    }

    public static boolean hasPreparedSpellColor(SpellAbility spell) {
        return hasValue(spell, SVAR_NEXT_COLOR_MASK);
    }

    /**
     * Roll back a prepared color effect when casting fails or is cancelled.
     *
     * This does NOT clear the player's pending effect, because the spell was not
     * successfully cast.
     */
    public static void rollbackPreparedSpellColor(final SpellAbility sa) {
        clearDirectColorOverrideForSpellCast(sa);
    }

    static boolean applyColorOverride(SpellAbility sa, ColorSet colors, String marker) {
        final Card host = sa.getHostCard();
        if (!sa.isSpell() || host == null || host.getGame() == null || hasValue(sa, marker)) {
            return false;
        }
        long timestamp = host.getGame().getNextTimestamp();
        host.addColor(colors, true, timestamp, null);
        sa.setSVar(marker, Long.toString(timestamp));
        return true;
    }

    /** Recheck selected objects when either custom cast effect changed the spell's colors. */
    public static boolean hasLegalPreparedTargets(SpellAbility spell) {
        if (!hasValue(spell, SVAR_NEXT_COLOR_TS) && !hasValue(spell, ResonanceHelper.SVAR_RESONANCE_COLOR_TS)) {
            return true;
        }
        for (SpellAbility part = spell; part != null; part = part.getSubAbility()) {
            if (part.usesTargeting()) {
                for (var target : part.getTargets()) {
                    if (!part.canTarget(target, true)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    public static void clearDirectColorOverrideForSpellCast(final SpellAbility sa) {
        if (sa != null) {
            clearColorOverride(sa, SVAR_NEXT_COLOR_TS);
            sa.setSVar(SVAR_NEXT_COLOR_MASK, null);
        }
    }

    static void clearColorOverride(SpellAbility sa, String marker) {
        if (!hasValue(sa, marker)) {
            return;
        }
        final Card host = sa.getHostCard();
        if (host != null) {
            try {
                host.removeColor(Long.parseLong(sa.getSVar(marker)), 0L);
            } catch (NumberFormatException ignored) {
                // There is no timestamped color effect to remove for an invalid marker.
            }
        }
        sa.setSVar(marker, "");
    }
}
