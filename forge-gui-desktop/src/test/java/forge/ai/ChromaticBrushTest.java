package forge.ai;

import forge.card.ColorSet;
import forge.game.Game;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.player.PlaySpellAbility;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.ArrayDeque;
import java.util.List;

import static org.testng.Assert.*;

public class ChromaticBrushTest extends AITest {
    public enum CastPath {
        AI, AI_PLAY_STACK, HUMAN
    }

    @Test
    public void multipleActivationsAccumulateAndTheNextSpellConsumesThem() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        addCard("Lifesong Flutist", player);
        addCards("Forest", 2, player);
        fillLibrary(player, 8);
        var choices = colorChoices(player, ColorSet.B, ColorSet.U, ColorSet.G);
        var firstBrush = brush(player);
        var secondBrush = brush(player);
        var thirdBrush = brush(player);
        player.runWithController(() -> {
            assertTrue(cast(player, firstBrush));
            resolvePending(game);
            assertEquals(player.getNextSpellAddColors(), ColorSet.B);
            assertTrue(cast(player, secondBrush));
            resolvePending(game);
            assertEquals(player.getNextSpellAddColors(), ColorSet.UB);

            var bauble = spell(player, "Scapeforger Bauble");
            assertTrue(cast(player, bauble));
            assertEquals(game.getStack().peekAbility().getHostCard().getColor(), ColorSet.UB);
            assertFalse(player.hasNextSpellAddColors());
            resolvePending(game);
            assertEquals(player.getLife(), 22);
            assertTrue(game.getCardState(bauble.getHostCard()).getColor().isColorless());

            assertTrue(cast(player, thirdBrush));
            resolvePending(game);
            assertEquals(player.getNextSpellAddColors(), ColorSet.G);
            game.onCleanupPhase();
            assertFalse(player.hasNextSpellAddColors());
        }, choices);
    }

    @Test
    public void combinesBrushAndResonanceBeforeVirtuoso() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        addCard("Lifesong Flutist", player);
        addCards("Forest", 2, player);
        fillLibrary(player, 8);
        var donor = pending(player, "Ethereal Chord");
        var brush = brush(player);
        player.runWithController(() -> {
            assertTrue(cast(player, brush));
            resolvePending(game);
        }, colorChoices(player, ColorSet.B));

        assertTrue(cast(player, spell(player, "Nourish")));
        assertEquals(game.getStack().peekAbility().getHostCard().getColor(), ColorSet.fromNames("U", "B", "G"));
        assertFalse(player.hasNextSpellAddColors());
        assertTrue(player.getPendingResonance().isEmpty());
        assertTrue(game.getCardState(donor).isInZone(ZoneType.Graveyard));
        resolvePending(game);
        assertEquals(player.getLife(), 28);
        assertEquals(player.getCardsIn(ZoneType.Library).size(), 7);
    }

    @DataProvider
    public Object[][] colorTargetCases() {
        return new Object[][] {
                {CastPath.AI, true, false}, {CastPath.AI, false, true}, {CastPath.AI, true, true},
                {CastPath.AI_PLAY_STACK, true, false}, {CastPath.AI_PLAY_STACK, false, true},
                {CastPath.AI_PLAY_STACK, true, true},
                {CastPath.HUMAN, true, false}, {CastPath.HUMAN, false, true}, {CastPath.HUMAN, true, true}
        };
    }

    @Test(dataProvider = "colorTargetCases")
    public void rejectsProtectedTargetsAndKeepsBothPendingEffectsForRetry(
            CastPath path, boolean useBrush, boolean useResonance) {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        Card knight = addCard("Black Knight", opponent);
        Card mountain = addCard("Mountain", player);
        Card donor = useResonance ? pending(player, "Inspiring March") : null;
        if (useBrush) {
            var activation = brush(player);
            ColorSet chosen = useResonance ? ColorSet.U : ColorSet.fromNames("W", "U");
            player.runWithController(() -> {
                assertTrue(cast(player, activation));
                resolvePending(game);
            }, colorChoices(player, chosen));
        }
        SpellAbility bolt = spell(player, "Lightning Bolt");
        assertTrue(bolt.canTarget(knight));
        bolt.getTargets().add(knight);
        assertFalse(castByPath(player, bolt, path));
        assertTrue(game.getStack().isEmpty());
        assertFalse(mountain.isTapped());
        assertEquals(player.hasNextSpellAddColors(), useBrush);
        assertTrue(bolt.getHostCard().isInZone(ZoneType.Hand));
        assertEquals(bolt.getHostCard().getColor(), ColorSet.R);
        assertNull(bolt.getSubAbility());
        if (useResonance) {
            assertSame(player.getPendingResonance().get(0), donor);
            assertTrue(donor.isInZone(ZoneType.Exile));
        }

        bolt.clearTargets();
        bolt.getTargets().add(opponent);
        assertTrue(castByPath(player, bolt, path));
        var played = game.getStack().peekAbility();
        assertTrue(played.canTarget(opponent));
        assertEquals(played.getHostCard().getColor(), useBrush
                ? ColorSet.fromNames("W", "U", "R") : ColorSet.fromNames("W", "R"));
        assertFalse(player.hasNextSpellAddColors());
        assertTrue(player.getPendingResonance().isEmpty());
        resolvePending(game);
        assertEquals(opponent.getLife(), 17);
    }

    @Test
    public void colorsAreVisibleDuringHumanTargetSelectionAndSurviveCancellation() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        Card protectedFromWhite = addCard("Black Knight", opponent);
        Card protectedFromBlack = addCard("White Knight", opponent);
        Card mountain = addCard("Mountain", player);
        pending(player, "Inspiring March");
        pending(player, "Chant of the Damned");
        SpellAbility bolt = spell(player, "Lightning Bolt");
        boolean[] prompted = {false};
        var cancel = new PlayerControllerAi(game, player, player.getLobbyPlayer()) {
            @Override
            public boolean chooseTargetsFor(SpellAbility spell) {
                prompted[0] = true;
                assertFalse(spell.canTarget(protectedFromWhite));
                assertFalse(spell.canTarget(protectedFromBlack));
                assertTrue(spell.canTarget(opponent));
                return false;
            }
        };
        player.runWithController(() -> assertFalse(new PlaySpellAbility(player.getController(), bolt)
                .playAbility(true, false, false)), cancel);
        assertTrue(prompted[0]);
        assertFalse(mountain.isTapped());
        assertEquals(player.getPendingResonance().size(), 2);
        assertEquals(bolt.getHostCard().getColor(), ColorSet.R);
        assertNull(bolt.getSubAbility());
    }

    @Test
    public void aiTargetCallbackUsesBothAcceptedDonorColors() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        Card blackKnight = addCard("Black Knight", opponent);
        Card whiteKnight = addCard("White Knight", opponent);
        addCard("Mountain", player);
        pending(player, "Inspiring March");
        pending(player, "Chant of the Damned");
        SpellAbility bolt = spell(player, "Lightning Bolt");
        assertTrue(ComputerUtil.handlePlayingSpellAbility(player, bolt, spell -> {
            assertFalse(spell.canTarget(blackKnight));
            assertFalse(spell.canTarget(whiteKnight));
            assertTrue(spell.canTarget(opponent));
            spell.getTargets().add(opponent);
        }));
        assertEquals(game.getStack().peekAbility().getHostCard().getColor(), ColorSet.fromNames("W", "B", "R"));
        assertTrue(player.getPendingResonance().isEmpty());
    }

    @DataProvider
    public Object[][] aiCastPaths() {
        return new Object[][] {{false}, {true}};
    }

    @Test(dataProvider = "aiCastPaths")
    public void brushSurvivesFailedAiPaymentAndIsSpentOnRetry(boolean playStack) {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Card firstForest = addCard("Forest", player);
        SpellAbility brush = brush(player);
        player.runWithController(() -> {
            assertTrue(cast(player, brush));
            resolvePending(game);
        }, colorChoices(player, ColorSet.U));
        SpellAbility nourish = spell(player, "Nourish");
        assertFalse(playStack ? ComputerUtil.playStack(nourish, player, game) : cast(player, nourish));
        assertFalse(firstForest.isTapped());
        assertTrue(nourish.getHostCard().isInZone(ZoneType.Hand));
        assertEquals(player.getNextSpellAddColors(), ColorSet.U);
        addCard("Forest", player);
        assertTrue(playStack ? ComputerUtil.playStack(nourish, player, game) : cast(player, nourish));
        assertEquals(game.getStack().peekAbility().getHostCard().getColor(), ColorSet.fromNames("U", "G"));
        assertFalse(player.hasNextSpellAddColors());
    }

    @Test
    public void stockAiChoosesTheColorActivationBeforeItsAffordableSpell() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        addCard("Lifesong Flutist", player);
        addCards("Forest", 2, player);
        fillLibrary(player, 8);
        SpellAbility activation = brush(player);
        SpellAbility bauble = spell(player, "Scapeforger Bauble");
        var controller = (PlayerControllerAi) player.getController();
        assertEquals(controller.getAi().canPlaySa(activation), AiPlayDecision.WillPlay);
        List<SpellAbility> choices = controller.chooseSpellAbilityToPlay();
        assertNotNull(choices);
        assertFalse(choices.isEmpty());
        assertEquals(choices.get(0).getApi(), ApiType.ChooseColorsForNextSpell);
        assertTrue(cast(player, choices.get(0)));
        resolvePending(game);
        assertTrue(player.getNextSpellAddColors().isMulticolor());
        assertTrue(cast(player, bauble));
        resolvePending(game);
        assertEquals(player.getLife(), 22);
    }

    @Test
    public void stockAiKeepsBrushManaWhenNeededAndSkipsColorWithoutPayoff() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        fillLibrary(player, 8);
        addCard("Forest", player);
        Card spareLand = addCard("Forest", player);
        SpellAbility activation = brush(player);
        SpellAbility bauble = spell(player, "Scapeforger Bauble");
        var ai = ((PlayerControllerAi) player.getController()).getAi();
        assertNotEquals(ai.canPlaySa(activation), AiPlayDecision.WillPlay);
        spareLand.setTapped(true);
        addCard("Lifesong Flutist", player);
        assertNotEquals(ai.canPlaySa(activation), AiPlayDecision.WillPlay);
        assertTrue(cast(player, bauble));
        assertTrue(activation.getHostCard().isTapped());
        assertFalse(player.hasNextSpellAddColors());
    }

    private SpellAbility brush(Player player) {
        return addCard("Chromatic Brush", player).getSpellAbilities().stream()
                .filter(sa -> sa.getApi() == ApiType.ChooseColorsForNextSpell).findFirst().orElseThrow().copy(player);
    }

    private SpellAbility spell(Player player, String name) {
        return addCardToZone(name, player, ZoneType.Hand).getFirstSpellAbility().copy(player);
    }

    private Card pending(Player player, String name) {
        Card card = addCardToZone(name, player, ZoneType.Exile);
        player.addPendingResonance(card);
        return card;
    }

    private static PlayerControllerAi colorChoices(Player player, ColorSet... colors) {
        var remaining = new ArrayDeque<>(List.of(colors));
        return new PlayerControllerAi(player.getGame(), player, player.getLobbyPlayer()) {
            @Override
            public ColorSet chooseColors(String message, SpellAbility ability, int min, int max, ColorSet options) {
                return remaining.removeFirst();
            }
        };
    }

    private static boolean castByPath(Player player, SpellAbility ability, CastPath path) {
        return switch (path) {
            case AI -> cast(player, ability);
            case AI_PLAY_STACK -> ComputerUtil.playStack(ability, player, player.getGame());
            case HUMAN -> new PlaySpellAbility(player.getController(), ability).playAbility(false, false, false);
        };
    }

    private static boolean cast(Player player, SpellAbility ability) {
        Game game = player.getGame();
        game.copyLastState();
        game.getAction().checkStateEffects(true);
        return ComputerUtil.handlePlayingSpellAbility(player, ability, null);
    }

    private static void resolvePending(Game game) {
        for (int i = 0; i < 10; i++) {
            game.getAction().checkStateEffects(true);
            game.getTriggerHandler().runWaitingTriggers();
            game.getStack().addAllTriggeredAbilitiesToStack();
            if (game.getStack().isEmpty()) {
                return;
            }
            game.getStack().resolveStack();
        }
        fail("The stack did not clear");
    }
}
