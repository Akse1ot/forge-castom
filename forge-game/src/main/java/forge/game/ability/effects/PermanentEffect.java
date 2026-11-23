package forge.game.ability.effects;

import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import com.google.common.collect.Lists;

import forge.game.Game;
import forge.game.GameEntity;
import forge.game.ability.AbilityKey;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CardZoneTable;
import forge.game.keyword.KeywordInterface;
import forge.game.event.GameEventCombatChanged;
import forge.game.spellability.SpellAbility;

public class PermanentEffect extends SpellAbilityEffect {

    /*
     * (non-Javadoc)
     *
     * @see
     * forge.card.abilityfactory.SpellEffect#resolve(forge.card.spellability.
     * SpellAbility)
     */
    @Override
    public void resolve(SpellAbility sa) {
        final Card host = sa.getHostCard();
        final Game game = host.getGame();
        final Map<AbilityKey, Object> moveParams = AbilityKey.newMap();
        final CardZoneTable table = AbilityKey.addCardZoneTableParams(moveParams, sa);
        // CR 608.3g checks the ability on the spell, before its zone changes.
        final boolean delayedKeyword = (sa.isDash() || sa.isBlitz() || sa.isWarp())
                && hasPaidKeyword(sa);

        if ((sa.isIntrinsic() || host.wasCast()) && sa.isSneak()) {
            host.setTapped(true);
        }

        final Card c = game.getAction().moveToPlay(host, sa, moveParams);
        sa.setHostCard(c);

        // CR 608.3g
        if ((sa.isIntrinsic() || c.wasCast()) && c.isInPlay()) {
            if (sa.isDash() && delayedKeyword) {
                registerDelayedTrigger(sa, "Hand", Lists.newArrayList(c));
                // add AI hint
                c.addChangedSVars(Collections.singletonMap("EndOfTurnLeavePlay", "Dash"), c.getGame().getNextTimestamp(), 0);
            }
            if (sa.isBlitz() && delayedKeyword) {
                registerDelayedTrigger(sa, "Sacrifice", Lists.newArrayList(c));
                c.addChangedSVars(Collections.singletonMap("EndOfTurnLeavePlay", "Blitz"), c.getGame().getNextTimestamp(), 0);
            }
            if (sa.isWarp() && delayedKeyword) {
                registerDelayedTrigger(sa, "Exile", Lists.newArrayList(c));
                c.addChangedSVars(Collections.singletonMap("EndOfTurnLeavePlay", "Warp"), c.getGame().getNextTimestamp(), 0);
            }
            if (sa.isSneak() && c.isCreature()) {
                final Card returned = sa.getPaidList("Returned", true).getFirst();
                final GameEntity defender = game.getCombat().getDefenderByAttacker(returned);
                game.getCombat().addAttacker(c, defender);
                game.getCombat().getBandOfAttacker(c).setBlocked(false);

                game.updateCombatForView();
                game.fireEvent(new GameEventCombatChanged());
            }
        }

        table.triggerChangesZoneAll(game, sa);
    }

    private static boolean hasPaidKeyword(final SpellAbility sa) {
        final KeywordInterface paid = sa.getKeyword();
        if (paid == null) {
            return false;
        }
        final Card host = sa.getHostCard();
        if (host.getKeywords(paid.getKeyword()).contains(paid)) {
            return true;
        }
        // Casting rebuilds the card in the stack zone. Map a printed keyword by
        // its occurrence in the original face, not to any newly granted keyword
        // with the same name or cost. Text-box replacements are not that instance.
        if (paid.isIntrinsic() && paid.getStatic() == null && sa.getCardState() != null
                && host.getCurrentStateName() == sa.getCardStateName()) {
            KeywordInterface originalPaid = paid;
            if (sa.isCopied()) {
                // The copied keyword trait is distinct, but the source spell
                // retains the exact instance whose alternative cost was paid.
                final Set<Card> visited = new HashSet<>();
                Card original = host;
                while (original != null && visited.add(original)) {
                    final SpellAbility cast = original.getCastSA();
                    if (cast != null && cast.getKeyword() != null
                            && cast.getKeyword().getOriginal().equals(paid.getOriginal())
                            && sa.getCardState().getIntrinsicKeywords().contains(cast.getKeyword())) {
                        originalPaid = cast.getKeyword();
                        break;
                    }
                    original = original.getCopiedPermanent();
                }
            }
            int occurrence = 0;
            boolean found = false;
            for (final KeywordInterface keyword : sa.getCardState().getIntrinsicKeywords()) {
                if (keyword == originalPaid) {
                    found = true;
                    break;
                }
                if (keyword.getOriginal().equals(paid.getOriginal())) {
                    occurrence++;
                }
            }
            if (!found) {
                return false;
            }
            for (final KeywordInterface keyword : host.getCurrentState().getIntrinsicKeywords()) {
                if (keyword.getOriginal().equals(paid.getOriginal()) && occurrence-- == 0) {
                    return host.getKeywords(paid.getKeyword()).contains(keyword);
                }
            }
        }
        return false;
    }
}
