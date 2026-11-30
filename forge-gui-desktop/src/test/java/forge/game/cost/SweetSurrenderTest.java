package forge.game.cost;

import forge.ai.AiCostDecision;
import forge.ai.ComputerUtil;
import forge.ai.ComputerUtilMana;
import forge.ai.PlayerControllerAi;
import forge.ai.SpellApiToAi;
import forge.ai.AITest;
import forge.card.CardRarity;
import forge.card.MagicColor;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.ability.TormentUtil;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.card.CardFactory;
import forge.game.mana.Mana;
import forge.game.mana.ManaConversionMatrix;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.phase.PhaseType;
import forge.game.player.DelayedReveal;
import forge.game.player.PlaySpellAbility;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.card.mana.ManaCost;
import forge.item.PaperCard;
import forge.model.FModel;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.Collection;
import java.util.List;

import static org.testng.Assert.*;

public class SweetSurrenderTest extends AITest {
    private SpellAbility spell(final Player player, final int x) {
        final Card card = addCardToZone("Sweet Surrender", player, ZoneType.Hand);
        final SpellAbility sa = card.getFirstSpellAbility();
        sa.setActivatingPlayer(player);
        sa.setXManaCostPaid(x);
        return sa;
    }

    private void mana(final SpellAbility sa, final int generic, final boolean red) {
        final Player player = sa.getActivatingPlayer();
        player.getManaPool().addMana(new Mana(MagicColor.BLACK, sa.getHostCard(), null, player));
        if (red) {
            player.getManaPool().addMana(new Mana(MagicColor.RED, sa.getHostCard(), null, player));
        }
        for (int i = 0; i < generic; i++) {
            player.getManaPool().addMana(new Mana(MagicColor.COLORLESS, sa.getHostCard(), null, player));
        }
    }

    private boolean payAi(final SpellAbility sa) {
        final CostPayment payment = new CostPayment(sa.getPayCosts(), sa);
        final boolean paid = payment.payComputerCosts(new AiCostDecision(sa.getActivatingPlayer(), sa, false));
        if (!paid) {
            payment.refundPayment();
        }
        return paid;
    }

    private static final class SplitController extends PlayerControllerAi {
        private final Player payer;
        private final Integer units;
        private int max = -1;

        private SplitController(final Player player, final Integer units) {
            super(player.getGame(), player, player.getOriginalLobbyPlayer());
            this.payer = player;
            this.units = units;
        }

        @Override
        public Integer chooseXPayment(final SpellAbility sa, final String title, final int maximum) {
            max = maximum;
            return units;
        }

        @Override
        public boolean payManaCost(final ManaCost toPay, final CostPartMana part, final SpellAbility sa,
                                   final String prompt, final ManaConversionMatrix matrix, final boolean effect) {
            return PlaySpellAbility.payManaCost(this, toPay, part, sa, payer, prompt, matrix, effect);
        }

        @Override
        public boolean applyManaToCost(final ManaCostBeingPaid toPay, final SpellAbility sa, final String prompt,
                                       final ManaConversionMatrix matrix, final boolean effect) {
            return payer.getManaPool().payManaCostFromPool(toPay, sa, false, sa.getPayingMana());
        }
    }

    private boolean payAsHuman(final SpellAbility sa, final SplitController controller, final boolean cancelExtraLife) {
        final Player payer = sa.getActivatingPlayer();
        final CostPayment payment = new CostPayment(sa.getPayCosts(), sa);
        final boolean[] paid = {false};
        payer.runWithController(() -> paid[0] = payment.payCost(new AiCostDecision(payer, sa, false) {
            @Override
            public PaymentDecision visit(final CostPayLife part) {
                return cancelExtraLife ? null : super.visit(part);
            }
        }), controller);
        if (!paid[0]) {
            payment.refundPayment();
        }
        return paid[0];
    }

    @DataProvider
    public Object[][] splits() {
        return new Object[][] {{0, 0}, {1, 0}, {1, 1}, {5, 0}, {5, 1}, {5, 2}, {5, 3}, {5, 4}, {5, 5}};
    }

    @Test(dataProvider = "splits")
    public void humanPaymentPathKeepsAnnouncedX(final int x, final int lifeUnits) {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        final SpellAbility sa = spell(player, x);
        mana(sa, x - lifeUnits, true);
        final SplitController controller = new SplitController(player, lifeUnits);
        assertTrue(payAsHuman(sa, controller, false));
        assertEquals(player.getLife(), 20 - 3 * lifeUnits);
        assertEquals(sa.getXManaCostPaid().intValue(), x);
        assertEquals(player.getManaPool().totalMana(), 0);
        assertEquals(controller.max, x == 0 ? -1 : x);
    }

    @Test
    public void standardCardLoaderFindsMythicAndPrintedCost() {
        final PaperCard card = FModel.getMagicDb().getCommonCards().getCard("Sweet Surrender", "TWDS", "565");
        assertNotNull(card);
        assertEquals(card.getEdition(), "TWDS");
        assertEquals(card.getCollectorNumber(), "565");
        assertEquals(card.getRarity(), CardRarity.MythicRare);
        assertEquals(card.getRules().getManaCost().toString(), "{X}{B}{R}");
    }

    @Test
    public void reservesOnlyTheAvailableSharedBudgetAndCancelsWithoutPayingLife() {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        player.setLife(7, null);
        final SpellAbility sa = spell(player, 2);
        sa.setPayCosts(sa.getPayCosts().copy().add(new Cost("PayLife<4>", false)));
        mana(sa, 1, true);
        final SplitController cancelled = new SplitController(player, 1);
        assertFalse(payAsHuman(sa, cancelled, true));
        assertEquals(cancelled.max, 1);
        assertEquals(player.getLife(), 7);
        assertEquals(player.getManaPool().totalMana(), 3);
        assertTrue(payAsHuman(sa, new SplitController(player, 1), false));
        assertEquals(player.getLife(), 0);
        assertEquals(sa.getAmountLifePaid(), 7);
    }

    @Test
    public void canCancelTheSplitPromptAndRetryAnotherSpell() {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        final SpellAbility first = spell(player, 1);
        mana(first, 0, true);
        assertFalse(payAsHuman(first, new SplitController(player, null), false));
        assertEquals(player.getLife(), 20);
        assertTrue(payAsHuman(spell(player, 1), new SplitController(player, 1), false));
        assertEquals(player.getLife(), 17);
    }

    @DataProvider
    public Object[][] modifiers() {
        return new Object[][] {{0, 0, 1}, {2, 0, 3}, {0, 1, 0}, {2, 3, 0}, {2, 1, 2}};
    }

    @Test(dataProvider = "modifiers")
    public void decreasesConsumeFixedGenericBeforeRemovingX(final int tax, final int discount, final int generic) {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        final SpellAbility sa = spell(player, 2);
        if (tax > 0) {
            sa.putParam("RaiseCost", Integer.toString(tax));
        }
        if (discount > 0) {
            sa.putParam("ReduceCost", Integer.toString(discount));
        }
        mana(sa, generic, true);
        assertTrue(payAsHuman(sa, new SplitController(player, 1), false));
        assertEquals(player.getLife(), 17);
        assertEquals(player.getManaPool().totalMana(), 0);
    }

    @Test
    public void keepsBaseXDistinctFromAdditionalXThroughDefinitionCopies() {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        final SpellAbility sa = spell(player, 2);
        final Cost base = sa.getPayCosts().copyWithDefinedMana("X X B R");
        final Cost cost = base.add(new Cost("X", false)).copyForDefinition();
        assertEquals(cost.getCostMana().getBaseXSymbols(), 2);
        assertEquals(cost.getCostMana().getAmountOfX(), 3);
        sa.setPayCosts(cost);
        mana(sa, 2, true);
        final SplitController controller = new SplitController(player, 4);
        assertTrue(payAsHuman(sa, controller, false));
        assertEquals(controller.max, 4);
        assertEquals(player.getLife(), 8);
    }

    @Test
    public void selectedAlternativeManaCostSuppliesItsOwnEligibleX() {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        final SpellAbility original = spell(player, 1);
        final SpellAbility alternative = original.copyWithManaCostReplaced(player, new Cost("X B R", false));
        alternative.setXManaCostPaid(1);
        mana(alternative, 0, true);
        assertTrue(payAi(alternative));
        assertEquals(player.getLife(), 17);
        assertEquals(original.getPayCosts().getCostMana().getBaseXSymbols(), 1);
    }

    @Test
    public void trinisphereAddsMandatoryManaOnlyWhenTotalBeforePaymentIsBelowThree() {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        addCard("Trinisphere", player);
        game.getAction().checkStaticAbilities();
        final SpellAbility zero = spell(player, 0);
        mana(zero, 0, true);
        assertFalse(payAsHuman(zero, new SplitController(player, 0), false));
        final SpellAbility one = spell(player, 1);
        assertTrue(payAsHuman(one, new SplitController(player, 1), false));
        assertEquals(player.getLife(), 17);
    }

    @Test
    public void fullReductionAndFreeCastDoNotOfferLifePayment() {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        final SpellAbility reduced = spell(player, 2);
        reduced.putParam("ReduceCost", "2");
        mana(reduced, 0, true);
        final SplitController noPrompt = new SplitController(player, null);
        assertTrue(payAsHuman(reduced, noPrompt, false));
        assertEquals(noPrompt.max, -1);
        assertEquals(reduced.getXManaCostPaid().intValue(), 2);

        final SpellAbility free = spell(player, 0).copyWithNoManaCost(player);
        final SplitController freeController = new SplitController(player, null);
        assertTrue(payAsHuman(free, freeController, false));
        assertEquals(freeController.max, -1);
        SpellApiToAi.Converter.get(free).canPlayWithSubs(player, free);
        assertEquals(free.getXManaCostPaid().intValue(), 0);
        assertEquals(player.getLife(), 20);
    }

    @Test
    public void aiUsesAvailableGenericManaForTheTaxBeforeReplacingX() {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        final SpellAbility sa = spell(player, 1);
        sa.putParam("RaiseCost", "1");
        mana(sa, 1, true);
        assertTrue(payAi(sa));
        assertEquals(player.getLife(), 17);
    }

    @DataProvider
    public Object[][] otherPayments() {
        return new Object[][] {{"Convoke", "Runeclaw Bear"}, {"Delve", null}, {"Improvise", "Darksteel Relic"}, {"Coalesce", null}};
    }

    @Test(dataProvider = "otherPayments")
    public void aiUsesNonManaPaymentAndLifeForDistinctXUnits(final String keyword, final String permanent) {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, player);
        final SpellAbility sa = spell(player, 2);
        sa.getHostCard().addIntrinsicKeyword(keyword);
        final Card resource = permanent == null ? null : addCard(permanent, player);
        if ("Delve".equals(keyword)) {
            addCardToZone("Forest", player, ZoneType.Graveyard);
        } else if ("Coalesce".equals(keyword)) {
            addCardToZone("Forest", player, ZoneType.Exile);
            addCardToZone("Island", player, ZoneType.Exile);
        }
        game.getAction().checkStaticAbilities();
        mana(sa, 0, true);
        assertTrue(payAi(sa));
        assertEquals(player.getLife(), 17);
        if (resource != null) {
            assertTrue(resource.isTapped());
        } else if ("Delve".equals(keyword)) {
            assertEquals(player.getCardsIn(ZoneType.Exile).size(), 1);
        } else {
            assertEquals(player.getCardsIn(ZoneType.Graveyard).size(), 2);
        }
    }

    @DataProvider
    public Object[][] illegalPayments() {
        return new Object[][] {{20, false, false}, {2, true, false}, {20, true, true}};
    }

    @Test(dataProvider = "illegalPayments")
    public void aiRejectsMissingColorsLifeOrPermission(final int life, final boolean red, final boolean forbidden) {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        player.setLife(life, null);
        if (forbidden) {
            addCard("Karn's Sylex", player);
            game.getAction().checkStaticAbilities();
        }
        final SpellAbility sa = spell(player, 1);
        mana(sa, 0, red);
        assertEquals(ComputerUtilMana.estimateXPaymentLife(sa, player), -1);
        assertFalse(payAi(sa));
        assertEquals(player.getLife(), life);
    }

    @Test
    public void aiSelectsAndPaysALethalSplitUsingOnlyTheNeededLife() {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        final Player opponent = player.getOpponents().getFirst();
        fillLibrary(player, 10);
        fillLibrary(opponent, 10);
        moveToMain2(game, player);
        opponent.setLife(6, null);
        final SpellAbility sa = spell(player, 0);
        mana(sa, 1, true);
        SpellApiToAi.Converter.get(sa).canPlayWithSubs(player, sa);
        assertEquals(sa.getXManaCostPaid().intValue(), 2);
        assertEquals(ComputerUtilMana.estimateXPaymentLife(sa, player), 3);
        assertTrue(ComputerUtil.playStack(sa, player, game));
        assertEquals(player.getLife(), 17);
        final SpellAbility cast = game.getStack().peekAbility();
        assertEquals(cast.getXManaCostPaid().intValue(), 2);
        assertTrue(cast.getStackDescription().contains("X = 2"));
        final SpellAbility copy = CardFactory.copySpellAbilityAndPossiblyHost(cast, cast, player);
        assertTrue(copy.isCopied());
        assertEquals(copy.getXManaCostPaid().intValue(), 2);
        game.getStack().add(copy);
        assertSame(game.getStack().peekAbility(), copy);
        assertEquals(player.getLife(), 17);
        game.getStack().resolveStack();
        assertEquals(opponent.getLife(), 0);
    }

    @Test
    public void aiSharesLifeWithAdditionalAndPhyrexianCosts() {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        player.setLife(8, null);
        final SpellAbility sa = spell(player, 1);
        sa.setPayCosts(sa.getPayCosts().copy().add(new Cost("UP PayLife<2>", false)));
        mana(sa, 0, true);
        assertTrue(payAi(sa));
        assertEquals(player.getLife(), 1);
    }

    @Test
    public void aiSharesLifeWithTheSelectedCostOrBranch() {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        player.setLife(6, null);
        final SpellAbility sa = spell(player, 1);
        sa.setPayCosts(sa.getPayCosts().copy().add(new Cost("Or(PayLife<2>~Sac<1/Creature/creature>)", false)));
        mana(sa, 0, true);
        assertEquals(ComputerUtilMana.estimateXPaymentLife(sa, player), 5);
        assertTrue(payAi(sa));
        assertEquals(player.getLife(), 1);
    }

    @DataProvider
    public Object[][] tormentChoices() {
        return new Object[][] {{TormentUtil.CHOICE_DISCARD, "Forest"}, {TormentUtil.CHOICE_SACRIFICE, "Runeclaw Bear"},
                {TormentUtil.CHOICE_SACRIFICE, "Sol Ring"}};
    }

    @Test(dataProvider = "tormentChoices")
    public void tormentResolvesTheChosenDiscardOrSacrifice(final String mode, final String name) {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        final Player opponent = player.getOpponents().getFirst();
        final boolean discard = mode.equals(TormentUtil.CHOICE_DISCARD);
        final Card resource = addCardToZone(name, opponent, discard ? ZoneType.Hand : ZoneType.Battlefield);
        final SpellAbility sa = spell(player, 1);
        final PlayerControllerAi chooser = new PlayerControllerAi(game, opponent, opponent.getOriginalLobbyPlayer()) {
            @Override
            public String chooseSomeType(final String kind, final SpellAbility cause,
                                         final Collection<String> choices, final boolean optional) {
                assertTrue(choices.contains(mode));
                return mode;
            }

            @Override
            public CardCollectionView choosePermanentsToSacrifice(final SpellAbility cause, final int min, final int max,
                                                                  final CardCollectionView valid, final String message) {
                return new CardCollection(resource);
            }

            @Override
            public CardCollection chooseCardsToDiscardFrom(final Player who, final SpellAbility cause,
                    final CardCollection valid, final int min, final int max, final DelayedReveal delayedReveal) {
                return new CardCollection(resource);
            }
        };
        opponent.runWithController(() -> AbilityUtils.resolve(sa), chooser);
        assertEquals(opponent.getLife(), 20);
        assertTrue(opponent.getCardsIn(ZoneType.Graveyard).contains(resource));
    }

    @Test
    public void zeroAndStaticRestrictionsPreserveExistingTormentSemantics() {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        final Player opponent = player.getOpponents().getFirst();
        final Card land = addCard("Forest", opponent);
        final Card sigarda = addCard("Sigarda, Host of Herons", opponent);
        game.getAction().checkStaticAbilities();
        AbilityUtils.resolve(spell(player, 0));
        assertEquals(opponent.getLife(), 20);
        AbilityUtils.resolve(spell(player, 1));
        assertEquals(opponent.getLife(), 17);
        assertTrue(land.isInPlay() && sigarda.isInPlay());

        addCard("Platinum Emperion", opponent);
        game.getAction().checkStaticAbilities();
        AbilityUtils.resolve(spell(player, 2));
        assertEquals(opponent.getLife(), 17);
        assertTrue(land.isInPlay() && sigarda.isInPlay());
    }

    @Test
    public void tormentUsesLifeLossReplacementAndHailfireStillCannotTakeLand() {
        final Game game = initAndCreateGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        final Player opponent = player.getOpponents().getFirst();
        addCard("Bloodletter of Aclazotz", player);
        final Card land = addCard("Forest", opponent);
        game.getAction().checkStaticAbilities();
        final SpellAbility hailfire = addCardToZone("Torment of Hailfire", player, ZoneType.Hand).getFirstSpellAbility();
        hailfire.setActivatingPlayer(player);
        hailfire.setXManaCostPaid(1);
        AbilityUtils.resolve(hailfire);
        assertEquals(opponent.getLife(), 14);
        assertTrue(land.isInPlay());

        opponent.getZone(ZoneType.Battlefield).remove(land);
        AbilityUtils.resolve(spell(player, 2));
        assertEquals(opponent.getLife(), 2);
    }

    @Test
    public void tormentOffersLandAndProcessesOpponentsInExistingOrder() {
        final Game game = initAndCreateThreePlayerGame();
        final Player player = game.getPhaseHandler().getPlayerTurn();
        final SpellAbility sa = spell(player, 2);
        final List<Player> opponents = player.getOpponents();
        final Player first = opponents.get(0);
        final Player second = opponents.get(1);
        final Card land = addCard("Forest", first);
        final PlayerControllerAi sacrificeFirst = new PlayerControllerAi(game, first, first.getOriginalLobbyPlayer()) {
            @Override
            public String chooseSomeType(final String kind, final SpellAbility reason,
                                         final Collection<String> choices, final boolean optional) {
                return choices.contains(TormentUtil.CHOICE_SACRIFICE)
                        ? TormentUtil.CHOICE_SACRIFICE : TormentUtil.CHOICE_LOSE_LIFE;
            }

            @Override
            public CardCollectionView choosePermanentsToSacrifice(final SpellAbility reason, final int min,
                    final int max, final CardCollectionView valid, final String message) {
                assertEquals(second.getLife(), 20);
                assertTrue(valid.contains(land));
                return new CardCollection(land);
            }
        };
        first.runWithController(() -> AbilityUtils.resolve(sa), sacrificeFirst);
        assertTrue(land.isInZone(ZoneType.Graveyard) || first.getCardsIn(ZoneType.Graveyard).contains(land));
        assertEquals(first.getLife(), 17);
        assertEquals(second.getLife(), 14);
        assertEquals(player.getLife(), 20);
    }
}
