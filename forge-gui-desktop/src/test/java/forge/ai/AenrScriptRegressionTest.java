package forge.ai;

import forge.card.MagicColor;
import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.cost.Cost;
import forge.game.cost.CostPayment;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.DelayedReveal;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbilityBlockRestrict;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.util.collect.FCollectionView;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.testng.Assert.*;

public class AenrScriptRegressionTest extends AITest {
    @DataProvider
    public Object[][] displacedFlickerTargets() {
        return new Object[][] {{false, false}, {false, true}, {true, false}, {true, true}};
    }

    @Test
    public void decreeEntersWithAnExplicitNameAndCountersTheChosenSpell() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        addCards("Island", 3, player);
        addCard("Plains", player);
        addCard("Mountain", opponent);
        var chooser = new PlayerControllerAi(game, player, player.getLobbyPlayer()) {
            @Override
            public String chooseCardName(SpellAbility spell, java.util.function.Predicate<forge.card.ICardFace> face,
                    String valid, String message) {
                return "Lightning Bolt";
            }
        };
        player.runWithController(() -> {
            assertTrue(cast(player, spell(player, "The Senate of Censures")));
            resolvePending(game);
        }, chooser);

        Card decree = player.getCardsIn(ZoneType.Battlefield).stream()
                .filter(card -> "Decree".equals(card.getName())).findFirst().orElseThrow();
        assertTrue(decree.isToken());
        assertTrue(decree.getType().isArtifact());
        assertTrue(decree.getType().getSubtypes().isEmpty());
        assertEquals(decree.getNamedCards(), List.of("Lightning Bolt"));
        SpellAbility bolt = spell(opponent, "Lightning Bolt");
        bolt.getTargets().add(player);
        assertTrue(cast(opponent, bolt));
        SpellAbility counter = decree.getSpellAbilities().stream().filter(sa -> sa.getApi() == ApiType.Counter)
                .findFirst().orElseThrow();
        counter.setActivatingPlayer(player);
        counter.getTargets().add(game.getStack().peekAbility());
        assertTrue(cast(player, counter));
        resolvePending(game);
        assertEquals(player.getLife(), 20);
        assertFalse(decree.isInZone(ZoneType.Battlefield));
    }

    @Test(dataProvider = "displacedFlickerTargets")
    public void evanescingChordDoesNotReturnAnObjectThatLeftExile(boolean resonance, boolean reexile) {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Card bear = addCard("Runeclaw Bear", player);
        addCards("Plains", 2, player);
        if (resonance) {
            addCards("Forest", 2, player);
            player.addPendingResonance(addCardToZone("Evanescing Chord", player, ZoneType.Exile));
            var chooser = new PlayerControllerAi(game, player, player.getLobbyPlayer()) {
                @Override
                public boolean chooseTargetsFor(SpellAbility spell) {
                    assertTrue(spell.canTarget(bear));
                    spell.getTargets().add(bear);
                    return true;
                }
            };
            player.runWithController(() -> assertTrue(cast(player, spell(player, "Nourish"))), chooser);
        } else {
            SpellAbility chord = spell(player, "Evanescing Chord");
            chord.getTargets().add(bear);
            assertTrue(cast(player, chord));
        }
        resolvePending(game);
        Card exiled = game.getCardState(bear);
        assertTrue(exiled.isInZone(ZoneType.Exile));
        SpellAbility pull = spell(player, "Pull from Eternity");
        pull.getTargets().add(exiled);
        assertTrue(cast(player, pull));
        resolvePending(game);
        Card expected = game.getCardState(bear);
        assertTrue(expected.isInZone(ZoneType.Graveyard));
        if (reexile) {
            expected = game.getAction().moveTo(ZoneType.Exile, expected, -1, null, null);
            assertNotEquals(expected.getGameTimestamp(), exiled.getGameTimestamp());
        }
        game.getPhaseHandler().devModeSet(PhaseType.END_OF_TURN, player);
        game.getTriggerHandler().runTrigger(TriggerType.Phase, AbilityKey.mapFromPlayer(player), false);
        resolvePending(game);
        assertSame(game.getCardState(bear), expected);
        assertTrue(expected.isInZone(reexile ? ZoneType.Exile : ZoneType.Graveyard));
    }

    @DataProvider
    public Object[][] drinkerCases() {
        return new Object[][] {{1, true}, {2, true}, {1, false}};
    }

    @Test(dataProvider = "drinkerCases")
    public void dreamDrinkerUsesItsInitialXEvenWhenTheGraveyardOrMillCountDiffers(
            int colors, boolean selfMill) {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        addCardToZone("Grizzly Bears", player, ZoneType.Graveyard);
        if (colors == 2) {
            addCardToZone("Swords to Plowshares", player, ZoneType.Graveyard);
        }
        Player miller = selfMill ? player : opponent;
        addCardToZone("Lightning Bolt", miller, ZoneType.Library);
        addCards("Swamp", 5, player);
        Runnable play = () -> {
            assertTrue(cast(player, spell(player, "Dream Drinker")));
            resolvePending(game);
        };
        if (selfMill) {
            player.runWithController(play, new PlayerControllerAi(game, player, player.getLobbyPlayer()) {
                @Override
                public boolean chooseTargetsFor(SpellAbility spell) {
                    if (spell.getApi() == ApiType.Mill) {
                        assertTrue(spell.canTarget(player));
                        spell.getTargets().add(player);
                        return true;
                    }
                    return super.chooseTargetsFor(spell);
                }
            });
        } else {
            play.run();
        }
        assertTrue(miller.getCardsIn(ZoneType.Library).isEmpty());
        assertEquals(player.getLife(), 20 + colors);
    }

    @Test
    public void ashiokGrantsFreeSpellsButNoLandPlayIncludingTheBackFace() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        Card ashiok = addCard("Ashiok, Harbinger of Fear", player);
        Card land = addCardToZone("Forest", opponent, ZoneType.Exile);
        Card bolt = addCardToZone("Lightning Bolt", opponent, ZoneType.Exile);
        Card modal = addCardToZone("Bala Ged Recovery", opponent, ZoneType.Exile);
        addCardToZone("Grizzly Bears", player, ZoneType.Graveyard);
        ashiok.addImprintedCards(List.of(land, bolt, modal));
        resolveUltimate(ashiok, player);
        assertTrue(land.getAllPossibleAbilities(player, true).stream().noneMatch(SpellAbility::isLandAbility));
        assertTrue(modal.getAllPossibleAbilities(player, true).stream().noneMatch(SpellAbility::isLandAbility));
        assertTrue(modal.getAllPossibleAbilities(player, true).stream().anyMatch(SpellAbility::isSpell));
        SpellAbility freeBolt = bolt.getAllPossibleAbilities(player, true).stream()
                .filter(SpellAbility::isSpell).findFirst().orElseThrow();
        assertTrue(freeBolt.getPayCosts().getTotalMana().isZero());
        freeBolt.getTargets().add(opponent);
        assertTrue(cast(player, freeBolt));
        resolvePending(game);
        assertEquals(opponent.getLife(), 17);
    }

    @Test(dataProvider = "librarianCases")
    public void veilaUsesOneRealSearchPerCreatureThenShuffles(boolean librarian) {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        Card veila = addCard("Veila Lokan", player);
        addCard("Runeclaw Bear", player);
        addCard("Llanowar Elves", player);
        addCard("Ornithopter", player);
        if (librarian) {
            addCard("Restless Librarian", opponent);
        }
        Card one = addCardToZone("Sol Ring", player, ZoneType.Library);
        Card two = addCardToZone("Grizzly Bears", player, ZoneType.Library);
        Card zero = addCardToZone("Forest", player, ZoneType.Library);
        Card instant = addCardToZone("Lightning Bolt", player, ZoneType.Library);
        Card sorcery = addCardToZone("Divination", player, ZoneType.Library);
        var shuffles = new AtomicInteger();
        var countingController = new PlayerControllerAi(game, player, player.getLobbyPlayer()) {
            @Override
            public Card chooseSingleCardForZoneChange(ZoneType destination, List<ZoneType> origin,
                    SpellAbility ability, CardCollection candidates, DelayedReveal reveal,
                    String prompt, boolean optional, Player decider) {
                int manaValue = ((Card) veila.getFirstRemembered()).getCMC();
                assertTrue(candidates.stream().allMatch(card -> card.getCMC() == manaValue));
                if (manaValue == 1) {
                    assertTrue(candidates.contains(instant), "An instant with the matching mana value is eligible");
                    return one;
                }
                return candidates.getFirst();
            }

            @Override
            public CardCollectionView cheatShuffle(CardCollectionView library) {
                shuffles.incrementAndGet();
                return library;
            }
        };
        player.runWithController(() -> resolveUltimate(veila, player), countingController);
        assertEquals(shuffles.get(), 1);
        assertEquals(player.getLibrarySearched(), librarian ? 0 : 3);
        assertEquals(player.getCardsIn(ZoneType.Hand).size(), librarian ? 3 : 0);
        assertEquals(game.getCardState(one).isInZone(ZoneType.Battlefield), !librarian);
        assertEquals(game.getCardState(two).isInZone(ZoneType.Battlefield), !librarian);
        assertEquals(game.getCardState(zero).isInZone(ZoneType.Battlefield), !librarian);
        assertFalse(game.getCardState(sorcery).isInZone(ZoneType.Battlefield));
    }

    @DataProvider
    public Object[][] librarianCases() {
        return new Object[][] {{false}, {true}};
    }

    @Test
    public void steelbornLimitsBothOpponentsAcrossDefendersButNotItsController() {
        Game game = initAndCreateThreePlayerGame();
        Player owner = game.getPlayers().get(0);
        Player firstOpponent = game.getPlayers().get(1);
        Player secondOpponent = game.getPlayers().get(2);
        addCard("Steelborn Muse", owner);
        Card walker = addCard("Roselyn Valvidia", owner);
        for (Player attacker : game.getPlayers()) {
            game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, attacker);
            Card first = addCard("Runeclaw Bear", attacker);
            Card second = addCard("Runeclaw Bear", attacker);
            first.setSickness(false);
            second.setSickness(false);
            Player other = attacker == firstOpponent ? secondOpponent : firstOpponent;
            Combat combat = new Combat(attacker);
            combat.addAttacker(first, other);
            assertTrue(CombatUtil.validateAttackers(combat));
            combat.addAttacker(second, attacker == owner ? other : walker);
            assertEquals(CombatUtil.validateAttackers(combat), attacker == owner);
        }
        assertEquals(StaticAbilityBlockRestrict.blockRestrictNum(firstOpponent), 1);
        assertEquals(StaticAbilityBlockRestrict.blockRestrictNum(secondOpponent), 1);
        assertEquals(StaticAbilityBlockRestrict.blockRestrictNum(owner), Integer.MAX_VALUE);
    }

    @Test
    public void lostInEternityDoublesDrawLifeAndLandManaOnlyInTheGrantedTurn() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        fillLibrary(player, 24);
        fillLibrary(opponent, 24);
        Card forest = addCard("Forest", player);
        addCards("Forest", 3, player);
        addCards("Island", 4, player);
        SpellAbility lost = spell(player, "Lost in Eternity");
        assertTrue(cast(player, lost));
        resolvePending(game);
        assertTrue(game.getCardState(lost.getHostCard()).isInZone(ZoneType.Exile));
        assertEquals(game.getPhaseHandler().getExtraTurnForPlayer(player), 1);
        assertTurnEffect(player, forest, lost, 1);
        advanceTurn(game);
        assertSame(game.getPhaseHandler().getPlayerTurn(), player);
        assertTrue(player.isExtraTurn());
        assertTurnEffect(player, forest, lost, 2);
        advanceTurn(game);
        assertSame(game.getPhaseHandler().getPlayerTurn(), opponent);
        assertTurnEffect(player, forest, lost, 1);
    }

    @DataProvider
    public Object[][] refuteCases() {
        return new Object[][] {{0, true}, {2, true}, {2, false}};
    }

    @Test(dataProvider = "refuteCases")
    public void refuteOffersTheExactFixedCostAndCountersOnlyIfUnpaid(int colors, boolean pay) {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        if (colors > 0) {
            addCardToZone("Grizzly Bears", player, ZoneType.Graveyard);
            addCardToZone("Lightning Bolt", player, ZoneType.Graveyard);
        }
        addCard("Mountain", opponent);
        SpellAbility bolt = spell(opponent, "Lightning Bolt");
        bolt.getTargets().add(player);
        assertTrue(cast(opponent, bolt));
        if (colors > 0) {
            addCards("Mountain", colors, opponent);
        }
        addCards("Island", 2, player);
        SpellAbility refute = spell(player, "Refute I");
        refute.getTargets().add(game.getStack().peekAbility());
        var called = new AtomicInteger();
        var recorder = new PlayerControllerAi(game, opponent, opponent.getLobbyPlayer()) {
            @Override
            public boolean payCostToPreventEffect(Cost cost, SpellAbility ability, boolean alreadyPaid,
                    FCollectionView<Player> payers) {
                called.incrementAndGet();
                assertEquals(cost.getTotalMana().countX(), 0);
                assertEquals(cost.getTotalMana().getCMC(), colors);
                return pay && new CostPayment(cost, ability).payComputerCosts(new AiCostDecision(opponent, ability, true));
            }
        };
        opponent.runWithController(() -> {
            assertTrue(cast(player, refute));
            resolvePending(game);
        }, recorder);
        assertEquals(called.get(), 1);
        assertEquals(player.getLife(), pay ? 17 : 20);
    }

    private static void advanceTurn(Game game) {
        int turn = game.getPhaseHandler().getTurn();
        for (int i = 0; i < 200 && game.getPhaseHandler().getTurn() == turn; i++) {
            game.getPhaseHandler().mainLoopStep();
        }
        assertEquals(game.getPhaseHandler().getTurn(), turn + 1);
    }

    private static void assertTurnEffect(Player player, Card forest, SpellAbility lost, int multiplier) {
        int hand = player.getCardsIn(ZoneType.Hand).size();
        int life = player.getLife();
        player.drawCards(1);
        player.gainLife(1, lost.getHostCard(), lost);
        assertEquals(player.getCardsIn(ZoneType.Hand).size() - hand, multiplier);
        assertEquals(player.getLife() - life, multiplier);
        forest.setTapped(false);
        SpellAbility mana = forest.getSpellAbilities().stream().filter(sa -> sa.getApi() == ApiType.Mana)
                .findFirst().orElseThrow().copy(player);
        int green = player.getManaPool().getAmountOfColor(MagicColor.GREEN);
        assertTrue(cast(player, mana));
        assertEquals(player.getManaPool().getAmountOfColor(MagicColor.GREEN) - green, multiplier);
    }

    private static void resolveUltimate(Card planeswalker, Player player) {
        Game game = player.getGame();
        SpellAbility ability = planeswalker.getSpellAbilities().stream().filter(sa -> sa.hasParam("Ultimate"))
                .findFirst().orElseThrow().copy(player);
        AbilityUtils.resolve(ability);
        resolvePending(game);
    }

    private SpellAbility spell(Player player, String name) {
        return addCardToZone(name, player, ZoneType.Hand).getFirstSpellAbility().copy(player);
    }

    private static boolean cast(Player player, SpellAbility spell) {
        Game game = player.getGame();
        game.copyLastState();
        game.getAction().checkStateEffects(true);
        return ComputerUtil.handlePlayingSpellAbility(player, spell, null);
    }

    private static void resolvePending(Game game) {
        for (int i = 0; i < 15; i++) {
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
