package forge.ai;

import forge.GuiDesktop;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.card.MagicColor;
import forge.card.mana.ManaCost;
import forge.game.card.Card;
import forge.game.cost.*;
import forge.game.mana.Mana;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import forge.gui.GuiBase;
import forge.gui.interfaces.IGuiBase;
import forge.player.HumanCostDecision;
import forge.util.FSerializableFunction;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Collection;

import static org.testng.Assert.*;

public class AlternativeCostAiTest extends AITest {
    private SpellAbility spell(String cost, int life) {
        Player player = initAndCreateGame().getPlayers().get(1);
        player.setLife(life, null);
        Card host = Card.fromPaperCard(new PaperCard(CardRules.fromScript(List.of(
                "Name:Alternative payment test", "ManaCost:W R", "Types:Instant",
                "A:SP$ Draw | Cost$ " + cost + " | Defined$ You | NumCards$ 1 | SpellDescription$ Draw a card.",
                "Oracle:Draw a card.")), "TEST", CardRarity.Common), player);
        player.getZone(ZoneType.Hand).add(host);
        SpellAbility ability = host.getFirstSpellAbility();
        ability.setActivatingPlayer(player);
        return ability;
    }

    private void mana(SpellAbility ability, byte... colors) {
        Player player = ability.getActivatingPlayer();
        for (byte color : colors) {
            player.getManaPool().addMana(new Mana(color, ability.getHostCard(), null, player));
        }
    }

    private CostOr alternative(SpellAbility ability) {
        return ability.getPayCosts().getCostPartByType(CostOr.class);
    }

    private boolean pay(SpellAbility ability, boolean deferred) {
        CostPayment payment = new CostPayment(ability.getPayCosts(), ability);
        AiCostDecision choices = new AiCostDecision(ability.getActivatingPlayer(), ability, false);
        return deferred ? payment.payComputerCosts(choices) : payment.payCost(choices);
    }

    @DataProvider
    public Object[][] payments() {
        List<Object[]> rows = new ArrayList<>();
        for (boolean reversed : List.of(false, true)) {
            for (boolean deferred : List.of(false, true)) {
                for (boolean baseMana : List.of(false, true)) {
                    for (int[] scenario : new int[][] {{20, 2, 1, 0}, {20, 1, 1, 5}, {5, 2, 1, 0}, {5, 1, 0, 0}}) {
                        rows.add(new Object[] {reversed, deferred, baseMana, scenario[0], scenario[1], scenario[2] == 1, scenario[3]});
                    }
                }
            }
        }
        return rows.toArray(Object[][]::new);
    }

    @Test(dataProvider = "payments")
    public void paysManaOrLifeInEitherOrder(boolean reversed, boolean deferred, boolean baseMana, int life, int generic,
                                           boolean succeeds, int lifePaid) {
        SpellAbility ability = spell((baseMana ? "W R " : "") + "Or(" + (reversed ? "2~PayLife<5>" : "PayLife<5>~2") + ")", life);
        if (baseMana) {
            mana(ability, MagicColor.WHITE, MagicColor.RED);
        }
        for (int i = 0; i < generic; i++) {
            mana(ability, MagicColor.COLORLESS);
        }
        PaymentDecision decision = new AiCostDecision(ability.getActivatingPlayer(), ability, false).visit(alternative(ability));
        if (succeeds) {
            assertNotNull(decision);
            assertEquals(decision.type, reversed == (lifePaid == 0) ? "Left" : "Right");
        } else {
            assertNull(decision);
        }
        assertEquals(pay(ability, deferred), succeeds);
        assertEquals(ability.getActivatingPlayer().getLife(), life - lifePaid);
        if (succeeds) {
            assertEquals(ability.getActivatingPlayer().getManaPool().totalMana(), lifePaid == 0 ? 0 : generic);
        }
    }

    @Test
    public void baseManaCannotBeSpentTwice() {
        SpellAbility ability = spell("W R Or(PayLife<5>~2)", 20);
        mana(ability, MagicColor.WHITE, MagicColor.RED);
        assertTrue(pay(ability, true));
        assertEquals(ability.getActivatingPlayer().getLife(), 15);
    }

    @Test
    public void restrictedSourcesDoNotPayForAnInstant() {
        SpellAbility ability = spell("W R Or(PayLife<5>~2)", 20);
        mana(ability, MagicColor.WHITE, MagicColor.RED);
        addCards("Ancient Ziggurat", 2, ability.getActivatingPlayer());
        assertTrue(pay(ability, true));
        assertEquals(ability.getActivatingPlayer().getLife(), 15);
    }

    @Test
    public void activatedLandSourcesActuallyPay() {
        SpellAbility ability = spell("W R Or(PayLife<5>~2)", 20);
        addCard("Plains", ability.getActivatingPlayer());
        addCards("Mountain", 3, ability.getActivatingPlayer());
        assertTrue(pay(ability, true));
        assertEquals(ability.getActivatingPlayer().getLife(), 20);
        assertTrue(ability.getActivatingPlayer().getLandsInPlay().stream().allMatch(Card::isTapped));
    }

    @Test
    public void raisedCostIsNotAppliedAgainToEachBranch() {
        SpellAbility ability = spell("W R Or(PayLife<5>~2)", 20);
        ability.getMapParams().put("RaiseCost", "1");
        mana(ability, MagicColor.WHITE, MagicColor.RED, MagicColor.COLORLESS, MagicColor.COLORLESS, MagicColor.COLORLESS);
        assertTrue(pay(ability, true));
        assertEquals(ability.getActivatingPlayer().getLife(), 20);
        assertEquals(ability.getActivatingPlayer().getManaPool().totalMana(), 0);
    }

    @Test
    public void reductionMatchesSeparateManaPayments() {
        SpellAbility ability = spell("1 W R Or(PayLife<5>~2)", 20);
        addCard("Ruby Medallion", ability.getActivatingPlayer());
        ability.getHostCard().getGame().getAction().checkStaticAbilities();
        mana(ability, MagicColor.WHITE, MagicColor.RED, MagicColor.COLORLESS);
        assertTrue(pay(ability, true));
        assertEquals(ability.getActivatingPlayer().getLife(), 20);
        assertEquals(ability.getActivatingPlayer().getManaPool().totalMana(), 0);
    }

    @Test
    public void nestedAlternativesShareTheBudget() {
        SpellAbility ability = spell("W R", 20);
        // The script parser currently splits a nested '~'; exercise the supported CostOr object tree directly.
        Cost nested = new Cost("0", false);
        nested.getCostParts().clear();
        nested.getCostParts().add(new CostOr(new Cost("PayLife<5>", false), new Cost("2", false)));
        ability.getPayCosts().getCostParts().add(new CostOr(nested, new Cost("PayLife<6>", false)));
        mana(ability, MagicColor.WHITE, MagicColor.RED, MagicColor.COLORLESS, MagicColor.COLORLESS);
        assertTrue(pay(ability, true));
        assertEquals(ability.getActivatingPlayer().getLife(), 20);
    }

    @Test
    public void multipleAlternativesDoNotReuseMana() {
        SpellAbility ability = spell("W R Or(PayLife<5>~2) Or(PayLife<5>~2)", 20);
        mana(ability, MagicColor.WHITE, MagicColor.RED, MagicColor.COLORLESS, MagicColor.COLORLESS);
        assertTrue(pay(ability, true));
        assertEquals(ability.getActivatingPlayer().getLife(), 15);
    }

    @Test
    public void mandatoryLifeIsReserved() {
        SpellAbility ability = spell("W R PayLife<3> Or(PayLife<5>~2)", 8);
        mana(ability, MagicColor.WHITE, MagicColor.RED);
        assertFalse(pay(ability, true));
        assertEquals(ability.getActivatingPlayer().getLife(), 8);
    }

    @Test
    public void revealIsPreferredToMana() {
        SpellAbility ability = spell("Or(2~Reveal<1/Card>)", 20);
        addCardToZone("Island", ability.getActivatingPlayer(), ZoneType.Hand);
        mana(ability, MagicColor.COLORLESS, MagicColor.COLORLESS);
        assertTrue(pay(ability, true));
        assertEquals(ability.getActivatingPlayer().getManaPool().totalMana(), 2);
    }

    @Test
    public void probingDiscardDoesNotReserveTheSameCardTwice() {
        SpellAbility ability = spell("Or(Discard<1/Land>~Discard<1/Creature>) Discard<1/Creature>", 20);
        Card discarded = addCardToZone("Island", ability.getActivatingPlayer(), ZoneType.Hand);
        Card creature = addCardToZone("Raging Goblin", ability.getActivatingPlayer(), ZoneType.Hand);
        assertTrue(pay(ability, true));
        assertTrue(ability.getHostCard().getGame().findById(discarded.getId()).isInZone(ZoneType.Graveyard));
        assertTrue(ability.getHostCard().getGame().findById(creature.getId()).isInZone(ZoneType.Graveyard));
    }

    @Test
    public void bothSacrificeTrialsCanChooseTheSameFodder() {
        SpellAbility ability = spell("Or(Sac<1/Creature>~Sac<1/Creature>)", 20);
        Card fodder = addCard("Raging Goblin", ability.getActivatingPlayer());
        PaymentDecision decision = new AiCostDecision(ability.getActivatingPlayer(), ability, false).visit(alternative(ability));
        assertNotNull(decision);
        assertEquals(decision.type, "Right", "Keep the legacy sacrifice preference when both trials are available");
        assertTrue(pay(ability, true));
        assertTrue(ability.getHostCard().getGame().findById(fodder.getId()).isInZone(ZoneType.Graveyard));
    }

    @Test
    public void exileAlternativeActuallyPays() {
        SpellAbility ability = spell("Or(ExileFromGrave<1/Land>~PayLife<5>)", 20);
        Card material = addCardToZone("Island", ability.getActivatingPlayer(), ZoneType.Graveyard);
        assertTrue(pay(ability, true));
        assertEquals(ability.getActivatingPlayer().getLife(), 20);
        assertTrue(ability.getHostCard().getGame().findById(material.getId()).isInZone(ZoneType.Exile));
    }

    @Test
    public void returnAlternativeActuallyPays() {
        SpellAbility ability = spell("Or(Return<1/Land>~PayLife<5>)", 20);
        Card land = addCard("Island", ability.getActivatingPlayer());
        assertTrue(pay(ability, true));
        assertEquals(ability.getActivatingPlayer().getLife(), 20);
        assertTrue(ability.getHostCard().getGame().findById(land.getId()).isInZone(ZoneType.Hand));
    }

    @Test
    public void lifeThresholdDoesNotBlockAManaOnlyPayment() {
        SpellAbility ability = spell("Or(PayLife<5>~2)", 4);
        ability.getMapParams().put("AILifeThreshold", "6");
        mana(ability, MagicColor.COLORLESS, MagicColor.COLORLESS);
        assertTrue(pay(ability, true));
        assertEquals(ability.getActivatingPlayer().getLife(), 4);
    }

    @Test
    public void trialsRestoreManaReservations() {
        SpellAbility ability = spell("Or(PayLife<5>~2)", 20);
        Card reserved = addCard("Forest", ability.getActivatingPlayer());
        mana(ability, MagicColor.COLORLESS, MagicColor.COLORLESS);
        AiCardMemory.rememberCard(ability.getActivatingPlayer(), reserved, AiCardMemory.MemorySet.PAYS_TAP_COST);
        new AiCostDecision(ability.getActivatingPlayer(), ability, false).visit(alternative(ability));
        assertTrue(AiCardMemory.isRememberedCard(ability.getActivatingPlayer(), reserved, AiCardMemory.MemorySet.PAYS_TAP_COST));
        assertFalse(reserved.isTapped());
        assertEquals(ability.getActivatingPlayer().getManaPool().totalMana(), 2);
    }

    @Test
    public void unknownExiledCreatureManaDoesNotCountAsPayable() {
        SpellAbility ability = spell("0", 20);
        Cost unknown = new Cost("0", false);
        unknown.getCostParts().clear();
        unknown.getCostParts().add(new CostPartMana(ManaCost.get(2), "Exiled"));
        ability.getPayCosts().getCostParts().add(new CostOr(unknown, new Cost("PayLife<5>", false)));
        mana(ability, MagicColor.COLORLESS, MagicColor.COLORLESS);
        PaymentDecision decision = new AiCostDecision(ability.getActivatingPlayer(), ability, false).visit(alternative(ability));
        assertNotNull(decision);
        assertEquals(decision.type, "Right");
        assertTrue(pay(ability, true));
        assertEquals(ability.getActivatingPlayer().getLife(), 15);
        assertEquals(ability.getActivatingPlayer().getManaPool().totalMana(), 2);
    }

    @Test
    public void delveMaterialCannotReduceTwoSeparateManaPayments() {
        SpellAbility ability = spell("2 W R Or(PayLife<5>~2)", 20);
        ability.getHostCard().addIntrinsicKeyword("Delve");
        addCardToZone("Island", ability.getActivatingPlayer(), ZoneType.Graveyard);
        addCardToZone("Island", ability.getActivatingPlayer(), ZoneType.Graveyard);
        mana(ability, MagicColor.WHITE, MagicColor.RED);
        assertTrue(pay(ability, true));
        assertEquals(ability.getActivatingPlayer().getLife(), 15);
        assertEquals(ability.getActivatingPlayer().getManaPool().totalMana(), 0);
    }

    @Test
    public void explicitChoiceStillPaysLifeEvenWithManaAvailable() {
        SpellAbility ability = spell("Or(PayLife<5>~2)", 20);
        mana(ability, MagicColor.COLORLESS, MagicColor.COLORLESS);
        assertTrue(alternative(ability).payAsDecided(ability.getActivatingPlayer(),
                PaymentDecision.orBranch("Left", List.of(PaymentDecision.number(5))), ability, false));
        assertEquals(ability.getActivatingPlayer().getLife(), 15);
        assertEquals(ability.getActivatingPlayer().getManaPool().totalMana(), 2);
    }

    @Test
    public void humanCanChooseEitherBranchOrCancel() {
        SpellAbility ability = spell("Or(PayLife<5>~2)", 20);
        mana(ability, MagicColor.COLORLESS, MagicColor.COLORLESS);
        ability.getPayCosts().setMandatory(true);
        IGuiBase previous = GuiBase.getInterface();
        try {
            for (int index : new int[] {0, 1, -1}) {
                final int selection = index;
                GuiBase.setInterface(new GuiDesktop() {
                    @Override
                    public <T> List<T> getChoices(String message, int min, int max, Collection<T> choices,
                                                 Collection<T> selected, FSerializableFunction<T, String> display) {
                        assertEquals(choices.size(), 2);
                        return selection < 0 ? List.of() : List.of(new ArrayList<>(choices).get(selection));
                    }
                });
                PaymentDecision decision = new HumanCostDecision(null, ability.getActivatingPlayer(), ability,
                        false, "").visit(alternative(ability));
                if (selection < 0) {
                    assertNull(decision);
                } else {
                    assertEquals(decision.type, selection == 0 ? "Left" : "Right");
                }
            }
        } finally {
            GuiBase.setInterface(previous);
        }
    }
}
