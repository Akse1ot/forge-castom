package forge.ai;

import forge.card.GamePieceType;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerHandler;
import forge.game.zone.ZoneType;
import org.testng.annotations.Test;

import static org.testng.Assert.*;

public class MaskbornMuseTest extends AITest {
    @Test
    public void simultaneousFirstMovesGiveEachMuseOneTriggerPerOpponent() {
        Game game = initAndCreateThreePlayerGame();
        Player player = game.getPlayers().get(1);
        addCard("Maskborn Muse", player);
        addCard("Maskborn Muse", player);
        for (Player p : game.getPlayers()) {
            fillLibrary(p, 12);
        }

        resolveMill(player, "Opponent", 2);
        assertDraws(game, player, 4);
        resolveMill(player, "Opponent", 2);
        assertDraws(game, player, 0);
    }

    @Test
    public void historyBeforeTheMuseEntersIsIndependentAndClearsNextTurn() {
        Game game = initAndCreateThreePlayerGame();
        Player player = game.getPlayers().get(1);
        Player first = game.getPlayers().get(0);
        for (Player p : game.getPlayers()) {
            fillLibrary(p, 12);
        }
        resolveMill(player, "PlayerUID_" + first.getId(), 1);
        Card moved = first.getCardsIn(ZoneType.Graveyard).getFirst();
        addCard("Maskborn Muse", player);

        Card returned = game.getAction().moveTo(ZoneType.Library, moved, 0, null, null);
        assertNotEquals(returned.getGameTimestamp(), moved.getGameTimestamp());
        resolveMill(player, "Opponent", 2);
        assertDraws(game, player, 1);
        resolveMill(player, "Opponent", 1);
        assertDraws(game, player, 0);

        game.onCleanupPhase();
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, first);
        resolveMill(player, "Opponent", 2);
        assertDraws(game, player, 2);
    }

    @Test
    public void historyIgnoresOwnCardsTokensAndUnrelatedOriginsAndCauses() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        fillLibrary(player, 12);
        fillLibrary(opponent, 12);
        addCard("Maskborn Muse", player);
        Card watcher = addCard("Darksteel Relic", player);
        var trigger = TriggerHandler.parseTrigger("Mode$ ChangesZone | Origin$ Any | Destination$ Graveyard"
                + " | ExcludedOrigins$ Hand | ValidCause$ Spell | ValidCard$ Card.!token+OppOwn"
                + " | FirstTimePerOwner$ True | TriggerZones$ Battlefield", watcher, true);
        trigger.setOverridingAbility(AbilityFactory.getAbility("DB$ GainLife | Defined$ You | LifeAmount$ 1", watcher));
        watcher.addTrigger(trigger);
        resolveMill(player, "You", 1);
        assertDraws(game, player, 0);
        Card token = addCard("Runeclaw Bear", opponent);
        token.setGamePieceType(GamePieceType.TOKEN);
        game.copyLastState();
        game.getAction().moveToGraveyard(token, null);
        assertDraws(game, player, 0);

        Card fromHand = addCardToZone("Lightning Bolt", opponent, ZoneType.Hand);
        SpellAbility spellCause = addCardToZone("Thought Scour", player, ZoneType.Hand).getFirstSpellAbility().copy(player);
        game.getAction().moveToGraveyard(fromHand, spellCause);
        assertDraws(game, player, 1);
        resolveMill(player, "Opponent", 1);
        assertDraws(game, player, 0);
        assertEquals(player.getLife(), 20);
        game.getAction().moveToGraveyard(opponent.getCardsIn(ZoneType.Library).getFirst(), spellCause);
        putTriggersOnStack(game);
        assertEquals(game.getStack().size(), 1);
        game.getStack().resolveStack();
        assertEquals(player.getLife(), 21);
    }

    private void resolveMill(Player caster, String defined, int amount) {
        Game game = caster.getGame();
        Card source = addCard("Darksteel Relic", caster);
        SpellAbility mill = AbilityFactory.getAbility(
                "DB$ Mill | Defined$ " + defined + " | NumCards$ " + amount, source);
        mill.setActivatingPlayer(caster);
        game.copyLastState();
        game.getAction().checkStateEffects(true);
        game.getTriggerHandler().resetActiveTriggers();
        AbilityUtils.resolve(mill);
    }

    private static void assertDraws(Game game, Player player, int expected) {
        putTriggersOnStack(game);
        assertEquals(game.getStack().size(), expected);
        int hand = player.getCardsIn(ZoneType.Hand).size();
        while (!game.getStack().isEmpty()) {
            game.getStack().resolveStack();
        }
        assertEquals(player.getCardsIn(ZoneType.Hand).size() - hand, expected);
    }

    private static void putTriggersOnStack(Game game) {
        game.getAction().checkStateEffects(true);
        game.getTriggerHandler().runWaitingTriggers();
        game.getStack().addAllTriggeredAbilitiesToStack();
    }
}
