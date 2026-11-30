package forge.ai.ability;

import forge.ai.AITest;
import forge.ai.ComputerUtil;
import forge.ai.PlayerControllerAi;
import forge.ai.SpellApiToAi;
import forge.card.CardRarity;
import forge.game.Game;
import forge.game.ability.ApiType;
import forge.game.ability.effects.SacrificeInAPNAPEffect;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import forge.model.FModel;
import org.testng.annotations.Test;

import static org.testng.Assert.*;

public class SurrenderAiTest extends AITest {
    @Test
    public void loadsTheActualMythicRareTwdsInstant() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPhaseHandler().getPlayerTurn();
        final PaperCard paper = FModel.getMagicDb().getCommonCards().getCard("Surrender", "TWDS");
        assertNotNull(paper);
        assertEquals(paper.getEdition(), "TWDS");
        assertEquals(paper.getRarity(), CardRarity.MythicRare);
        assertTrue(paper.getRules().getAiHints().getDeckHas().isValid());
        assertTrue(paper.getRules().getAiHints().getDeckHints().isValid());
        final SpellAbility spell = surrender(ai);
        assertEquals(spell.getApi(), ApiType.SacrificeInAPNAP);
        assertEquals(spell.getPayCosts().getTotalMana().getCMC(), 3);
        assertTrue(spell.getHostCard().isInstant());
        assertFalse(spell.usesTargeting());
        assertTrue(SacrificeTriggerAi.applies(ai, spell));
    }

    @Test
    public void castsAndResolvesForTwoCardsWhilePreservingValuablePermanents() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPhaseHandler().getPlayerTurn();
        mana(ai);
        fillLibrary(ai, 15);
        final Card prophecy = addCard("Dark Prophecy", ai);
        final Card angel = addCard("Serra Angel", ai);
        final Card solRing = addCard("Sol Ring", ai);
        final Card token = addToken("w_1_1_soldier", ai);
        final SpellAbility spell = surrender(ai);
        assertTrue(wantsToPlay(ai, spell));
        assertEquals(choices(ai, spell).size(), 1);
        assertTrue(choices(ai, spell).contains(token));

        assertTrue(ComputerUtil.playStack(spell, ai, game));
        drain(game);

        assertFalse(token.isInPlay());
        assertTrue(prophecy.isInPlay() && angel.isInPlay() && solRing.isInPlay());
        assertEquals(ai.getCardsIn(ZoneType.Battlefield).stream().filter(Card::isLand).count(), 3L);
        assertEquals(ai.getCardsIn(ZoneType.Hand).size(), 2);
        assertEquals(ai.getLife(), 18);
    }

    @Test
    public void declinesWithoutAPayoffAndChoosesZeroWhenResolutionIsForced() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPhaseHandler().getPlayerTurn();
        mana(ai);
        final Card angel = addCard("Serra Angel", ai);
        final Card food = addToken("c_a_food_sac", ai);
        final SpellAbility spell = surrender(ai);

        assertFalse(wantsToPlay(ai, spell));
        assertTrue(choices(ai, spell).isEmpty());
        resolve(game, spell);
        assertTrue(angel.isInPlay() && food.isInPlay());
        assertTrue(ai.getSacrificedThisTurn().isEmpty());
    }

    @Test
    public void seesLethalFromSacrificingTheTriggerSourceItself() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPhaseHandler().getPlayerTurn();
        final Player foe = ai.getOpponents().get(0);
        foe.setLife(2, null);
        mana(ai);
        final Card cutthroat = addCard("Zulaport Cutthroat", ai);
        final SpellAbility spell = surrender(ai);

        assertTrue(wantsToPlay(ai, spell));
        assertTrue(choices(ai, spell).contains(cutthroat));
        resolve(game, spell);

        assertFalse(cutthroat.isInPlay());
        assertEquals(foe.getLife(), 0);
    }

    @Test
    public void groupedPayoffBuysOneFoodAndCastingCostStillMatters() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPhaseHandler().getPlayerTurn();
        mana(ai);
        addCard("Camellia, the Seedmiser", ai);
        final Card first = addToken("c_a_food_sac", ai);
        final Card second = addToken("c_a_food_sac", ai);
        final SpellAbility spell = surrender(ai);

        assertEquals(choices(ai, spell).size(), 1, "One batch earns the grouped reward once, before doubling");
        assertFalse(wantsToPlay(ai, spell), "The grouped reward does not cover the spell and its mana");
        addCard("Mayhem Devil", ai);
        assertTrue(wantsToPlay(ai, spell), "The additional individual reward covers the difference");
        assertEquals(choices(ai, spell).size(), 1);
        resolve(game, spell);

        assertTrue(first.isInPlay() ^ second.isInPlay());
        assertEquals(ai.getCardsIn(ZoneType.Battlefield).stream().filter(Card::isToken)
                .filter(c -> c.getType().hasCreatureType("Squirrel")).count(), 2L);
    }

    @Test
    public void redirectAndSuppressionRemoveTheDeathPayoff() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPhaseHandler().getPlayerTurn();
        final Player foe = ai.getOpponents().get(0);
        mana(ai);
        fillLibrary(ai, 15);
        addCard("Dark Prophecy", ai);
        addToken("w_1_1_soldier", ai);
        final SpellAbility spell = surrender(ai);
        assertTrue(wantsToPlay(ai, spell));

        final Card replacement = addCard("Rest in Peace", foe);
        assertFalse(wantsToPlay(ai, spell));
        assertTrue(choices(ai, spell).isEmpty());
        game.getAction().moveToHand(replacement, spell);
        addCard("Hushbringer", foe);
        assertFalse(wantsToPlay(ai, spell));
    }

    @Test
    public void accountsForTheOpponentsOrdinaryTrigger() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPhaseHandler().getPlayerTurn();
        ai.setLife(1, null);
        mana(ai);
        fillLibrary(ai, 15);
        addCards("Grim Haruspex", 2, ai);
        addCard("Ornithopter", ai);
        final SpellAbility spell = surrender(ai);
        assertTrue(wantsToPlay(ai, spell));

        addCard("Mayhem Devil", ai.getOpponents().get(0));
        assertFalse(wantsToPlay(ai, spell));
        assertTrue(choices(ai, spell).isEmpty());
    }

    @Test
    public void findsLethalWithTwoChoicesThatAreUnprofitableIndividually() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPhaseHandler().getPlayerTurn();
        ai.getOpponents().get(0).setLife(4, null);
        mana(ai);
        addCard("Mayhem Devil", ai);
        final Card first = addToken("c_a_food_sac", ai);
        final Card second = addToken("c_a_food_sac", ai);
        final SpellAbility spell = surrender(ai);

        assertTrue(wantsToPlay(ai, spell));
        assertEquals(choices(ai, spell).size(), 2);
        assertTrue(choices(ai, spell).contains(first) && choices(ai, spell).contains(second));
    }

    @Test
    public void excludesTriggersThatHaveReachedTheirActivationLimit() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPhaseHandler().getPlayerTurn();
        mana(ai);
        final Card teysa = addCard("Teysa, Opulent Oligarch", ai);
        final Card clue = addToken("c_a_clue_draw", ai);
        final SpellAbility spell = surrender(ai);
        assertTrue(choices(ai, spell).contains(clue));

        final var trigger = teysa.getTriggers().stream().filter(t -> t.getMode() == TriggerType.ChangesZone)
                .findFirst().orElseThrow();
        trigger.ensureAbility().setActivatingPlayer(ai);
        trigger.triggerRun();

        assertTrue(choices(ai, spell).isEmpty());
    }

    @Test
    public void ordinaryRuthlessCollectorKeepsItsBatchAi() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPhaseHandler().getPlayerTurn();
        final Card collector = addCard("Ruthless Collector", ai);
        final Card enemy = addCard("Serra Angel", ai.getOpponents().get(0));
        final SpellAbility sacrifice = collector.getTriggers().get(0).ensureAbility().getSubAbility();
        sacrifice.getRootAbility().setActivatingPlayer(ai);
        sacrifice.setActivatingPlayer(ai);
        assertEquals(sacrifice.getApi(), ApiType.SacrificeInAPNAP);
        assertFalse(SacrificeTriggerAi.applies(ai, sacrifice));
        assertTrue(SpellApiToAi.Converter.get(sacrifice).canPlayWithSubs(ai, sacrifice).willingToPlay());
        game.getAction().checkStaticAbilities();
        game.copyLastState();
        sacrifice.getApi().getSpellEffect().resolve(sacrifice);
        assertFalse(collector.isInPlay() || enemy.isInPlay());
    }

    private void mana(final Player ai) {
        addCard("Swamp", ai);
        addCards("Plains", 2, ai);
    }

    private SpellAbility surrender(final Player ai) {
        final SpellAbility spell = addCardToZone("Surrender", ai, ZoneType.Hand).getFirstSpellAbility();
        spell.setActivatingPlayer(ai);
        return spell;
    }

    private static PlayerControllerAi controller(final Player ai) {
        return (PlayerControllerAi) ai.getController();
    }

    private static boolean wantsToPlay(final Player ai, final SpellAbility spell) {
        ai.getGame().getAction().checkStaticAbilities();
        return SpellApiToAi.Converter.get(spell).canPlayWithSubs(ai, spell).willingToPlay();
    }

    private static CardCollectionView choices(final Player ai, final SpellAbility spell) {
        final CardCollectionView legal = SacrificeInAPNAPEffect.candidates(spell, ai);
        return controller(ai).choosePermanentsToSacrifice(spell, 0, legal.size(), legal, "permanents");
    }

    private static void resolve(final Game game, final SpellAbility spell) {
        game.getAction().checkStaticAbilities();
        game.copyLastState();
        game.getTriggerHandler().resetActiveTriggers();
        game.getStack().add(spell);
        drain(game);
    }

    private static void drain(final Game game) {
        while (!game.getStack().isEmpty()) {
            game.getStack().resolveStack();
            game.getStack().unfreezeStack();
            game.getStack().addAllTriggeredAbilitiesToStack();
        }
    }
}
