package forge.ai;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import forge.ai.simulation.GameSimulator;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.card.mana.ManaCost;
import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.AlternativeCost;
import forge.game.spellability.SpellAbility;
import forge.game.cost.Cost;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;

import static org.testng.Assert.*;

/** The AI must evaluate and actually pay the same alternative, including mandatory nonmana costs. */
public class AlternativeCostPostRulesAiTest extends AITest {
    private Game game;
    private Player player;
    private int fixtureNumber;

    private void newGame() {
        game = initAndCreateGame();
        player = game.getPlayers().get(1);
        ((PlayerControllerAi) player.getController()).getAi().setUseSimulation(null);
    }

    private Card scripted(final ZoneType zone, final String type, final String... extra) {
        final List<String> lines = new ArrayList<>(List.of("Name:Post cost AI fixture " + ++fixtureNumber,
                "ManaCost:4 B", "Types:" + type, "Oracle:Test fixture."));
        if (type.equals("Creature")) {
            lines.add("PT:2/2");
        }
        lines.addAll(List.of(extra));
        final Card card = Card.fromPaperCard(new PaperCard(CardRules.fromScript(lines), "TEST", CardRarity.Common), player);
        card.setGameTimestamp(game.getNextTimestamp());
        player.getZone(zone).add(card);
        return card;
    }

    private void external(final AlternativeCost kind, final String operation, final String value) {
        scripted(ZoneType.Battlefield, "Enchantment", "S:Mode$ Continuous | EffectZone$ Battlefield"
                + " | AltCost$ " + kind + " | ValidPlayer$ You | AltCost" + operation + "$ " + value);
    }

    private SpellAbility candidate(final String path, final boolean self, final String operation, final String value) {
        final boolean effect = path.equals("effect");
        final Card card = scripted(effect ? ZoneType.Exile : ZoneType.Hand, "Creature");
        final SpellAbility sa = card.getFirstSpellAbility().copy(player);
        sa.setAlternativeCost(effect ? AlternativeCost.Madness : AlternativeCost.Evoke);
        sa.setPayCosts(new Cost("4 B PayLife<1>", false));
        if (effect) {
            sa.getRestrictions().setZone(null);
            sa.setCastFromPlayEffect(true);
        }
        if (self) {
            sa.putParam("SelfAltCost", sa.getAlternativeCost().name());
            sa.putParam("SelfAltCost" + operation, value);
            sa.getOriginalMapParams().putAll(sa.getMapParams());
        } else {
            external(sa.getAlternativeCost(), operation, value);
        }
        return sa;
    }

    private boolean cast(final String path, final SpellAbility sa) {
        if (path.equals("effect")) {
            return player.getController().playSaFromPlayEffect(sa);
        }
        if (path.equals("normal")) {
            return ComputerUtil.handlePlayingSpellAbility(player, sa, null);
        }
        if (path.equals("noStack")) {
            return ComputerUtil.playNoStack(player, sa, game, false);
        }
        return ComputerUtil.playStack(sa, player, game);
    }

    @DataProvider
    public Object[][] operations() {
        final Object[][] costs = {
                {"Replace", "2 B PayLife<3> Discard<1/Card>", 3, 3, 1},
                {"ReplaceMana", "1 B", 2, 1, 0},
                {"Append", "1 PayLife<2> Discard<1/Card>", 6, 3, 1},
                {"Reduce", "2", 3, 1, 0},
                {"Raise", "2", 7, 1, 0},
                {"Set", "1 B", 2, 1, 0}
        };
        final List<Object[]> rows = new ArrayList<>();
        for (String path : List.of("normal", "effect", "stack", "noStack")) {
            for (boolean self : List.of(false, true)) {
                for (boolean enough : List.of(false, true)) {
                    for (Object[] cost : costs) {
                        rows.add(new Object[] {path, self, enough, cost[0], cost[1], cost[2], cost[3], cost[4]});
                    }
                }
            }
        }
        return rows.toArray(Object[][]::new);
    }

    @Test(dataProvider = "operations")
    public void previewSelectionAndActualPaymentAgree(final String path, final boolean self, final boolean enough,
                                                     final String operation, final String value,
                                                     final int mana, final int life, final int discards) {
        newGame();
        final SpellAbility raw = candidate(path, self, operation, value);
        final Card host = raw.getHostCard();
        final Card fodder = scripted(ZoneType.Hand, "Creature", "SVar:DiscardMe:True");
        addCards("Swamp", enough ? mana : mana - 1, player);
        final Cost before = raw.getPayCosts();
        final Map<String, String> params = new HashMap<>(raw.getMapParams());
        for (int i = 0; i < 3; i++) {
            assertEquals(ComputerUtilCost.canPayCost(raw, player, false), enough, "preview must use the post cost");
            assertEquals(ComputerUtilMana.calculateManaCost(raw.getPayCosts(), raw, player, true, 0, false)
                    .getConvertedManaCost(), mana, "standalone mana preview must use the same price");
            assertSame(raw.getPayCosts(), before, "a preview must not rewrite the raw candidate");
            assertEquals(raw.getMapParams(), params);
        }
        final SpellAbility selected = path.equals("normal")
                ? ComputerUtilAbility.getOriginalAndAltCostAbilities(List.of(raw), player).get(0) : raw;
        assertEquals(cast(path, selected), enough);
        assertEquals(player.getLife(), enough ? 20 - life : 20);
        assertEquals(player.getLandsInPlay().stream().filter(Card::isTapped).count(), enough ? (long) mana : 0L);
        assertEquals(game.getCardState(fodder).isInZone(ZoneType.Graveyard), enough && discards == 1);
        if (enough) {
            if (!path.equals("noStack")) {
                assertFalse(game.getStack().isEmpty(), "the chosen spell must actually be cast");
                GameSimulator.resolveStack(game, player.getOpponents().getFirst());
            }
            assertTrue(game.getCardState(host).isInZone(ZoneType.Battlefield));
        } else {
            assertTrue(game.getStack().isEmpty());
            assertTrue(game.getCardState(host).isInZone(path.equals("effect") ? ZoneType.Exile : ZoneType.Hand));
        }
    }

    @DataProvider
    public Object[][] missingResources() {
        return new Object[][] {{"effect", "life"}, {"effect", "discard"}, {"normal", "life"},
                {"normal", "discard"}, {"stack", "life"}, {"stack", "discard"},
                {"noStack", "life"}, {"noStack", "discard"}};
    }

    @Test(dataProvider = "missingResources")
    public void mandatoryNonmanaPaymentCannotBeSkipped(final String path, final String missing) {
        newGame();
        final SpellAbility raw = candidate(path, false, "Append", "PayLife<3> Discard<1/Card>");
        if (missing.equals("life")) {
            player.setLife(2, null);
            scripted(ZoneType.Hand, "Creature", "SVar:DiscardMe:True");
        }
        addCards("Swamp", 8, player);
        final int before = player.getLife();
        assertFalse(ComputerUtilCost.canPayCost(raw, player, false));
        final SpellAbility selected = path.equals("normal")
                ? ComputerUtilAbility.getOriginalAndAltCostAbilities(List.of(raw), player).get(0) : raw;
        assertFalse(cast(path, selected));
        assertEquals(player.getLife(), before);
        assertTrue(game.getStack().isEmpty());
        assertEquals(player.getLandsInPlay().stream().filter(Card::isTapped).count(), 0L);
    }

    @Test
    public void nativeEvokeIsPreparedBeforeAiSelectionAndActuallyPays() {
        newGame();
        final Card host = addCardToZone("Mulldrifter", player, ZoneType.Hand);
        addCardToZone("Forest", player, ZoneType.Library);
        addCardToZone("Forest", player, ZoneType.Library);
        external(AlternativeCost.Evoke, "ReplaceMana", "0");
        external(AlternativeCost.Evoke, "Append", "PayLife<3>");
        final SpellAbility original = host.getSpellAbilities().stream()
                .filter(s -> s.isAlternativeCost(AlternativeCost.Evoke)).findFirst().orElseThrow();
        original.setActivatingPlayer(player);
        for (int i = 0; i < 3; i++) {
            final SpellAbility selected = ComputerUtilAbility.getOriginalAndAltCostAbilities(List.of(original), player).get(0);
            assertEquals(selected.getPayCosts().getTotalMana(), ManaCost.ZERO);
        }
        assertEquals(original.getPayCosts().getTotalMana(), new ManaCost("2 U"));
        final SpellAbility selected = ComputerUtilAbility.getOriginalAndAltCostAbilities(List.of(original), player).get(0);
        assertTrue(ComputerUtil.handlePlayingSpellAbility(player, selected, null));
        assertEquals(player.getLife(), 17);
        GameSimulator.resolveStack(game, player.getOpponents().getFirst());
        assertEquals(player.getCardsIn(ZoneType.Hand).size(), 2);
        assertTrue(game.getCardState(host).isInZone(ZoneType.Graveyard), "the original evoke sacrifice still resolves");
    }

    @Test
    public void wholeMadnessChainSeesTheReducedCostBeforeChoosingTheCard() {
        newGame();
        final Card card = addCardToZone("Grave Scrabbler", player, ZoneType.Hand);
        external(AlternativeCost.Madness, "ReplaceMana", "0");
        external(AlternativeCost.Madness, "Append", "PayLife<3>");
        game.getAction().checkStaticAbilities();
        player.discard(card, null, true, AbilityKey.newMap());
        game.getStack().addAllTriggeredAbilitiesToStack();
        GameSimulator.resolveStack(game, player.getOpponents().getFirst());
        assertTrue(game.getCardState(card).isInZone(ZoneType.Battlefield), "the AI must see the payable zero-mana Madness cast");
        assertEquals(player.getLife(), 17);
    }

    @DataProvider
    public Object[][] madnessModifiers() {
        return new Object[][] {{"Reduce", "1", 1, true}, {"Reduce", "1", 0, false},
                {"Raise", "1", 3, true}, {"Raise", "1", 2, false}};
    }

    @Test(dataProvider = "madnessModifiers")
    public void madnessPreviewAndPaymentIncludeDeferredModifiers(final String operation, final String value,
                                                                 final int mana, final boolean enough) {
        newGame();
        final Card card = addCardToZone("Grave Scrabbler", player, ZoneType.Hand);
        addCards("Swamp", mana, player);
        external(AlternativeCost.Madness, operation, value);
        external(AlternativeCost.Madness, "Append", "PayLife<3>");
        game.getAction().checkStaticAbilities();
        player.discard(card, null, true, AbilityKey.newMap());
        game.getStack().addAllTriggeredAbilitiesToStack();
        GameSimulator.resolveStack(game, player.getOpponents().getFirst());
        assertTrue(game.getCardState(card).isInZone(enough ? ZoneType.Battlefield : ZoneType.Graveyard));
        assertEquals(player.getLife(), enough ? 17 : 20);
        assertEquals(player.getLandsInPlay().stream().filter(Card::isTapped).count(), enough ? (long) mana : 0L);
    }

    @DataProvider
    public Object[][] decisions() {
        return new Object[][] {{"normal"}, {"effect"}};
    }

    @Test(dataProvider = "decisions")
    public void repeatedControllerDecisionsDoNotAccumulateSelfAndExternalRules(final String path) {
        newGame();
        // Avoid the ordinary strategy of holding a vanilla creature until the second main phase.
        game.getPhaseHandler().devModeSet(forge.game.phase.PhaseType.MAIN2, player);
        final SpellAbility sa = candidate(path, true, "Append", "1 PayLife<2>");
        external(sa.getAlternativeCost(), "Reduce", "2");
        addCards("Swamp", 4, player);
        final AiController controller = ((PlayerControllerAi) player.getController()).getAi();
        for (int i = 0; i < 3; i++) {
            if (path.equals("normal")) {
                assertEquals(controller.canPlaySa(sa), AiPlayDecision.WillPlay);
            } else {
                assertEquals(controller.canPlayFromEffectAI((forge.game.spellability.Spell) sa, false, false),
                        AiPlayDecision.WillPlay);
            }
            assertTrue(ComputerUtilCost.canPayCost(sa, player, false));
            assertEquals(ComputerUtilMana.calculateManaCost(sa.getPayCosts(), sa, player, true, 0, false)
                    .getConvertedManaCost(), 4);
        }
        assertTrue(cast(path, sa));
        assertEquals(player.getLife(), 17);
        assertEquals(player.getLandsInPlay().stream().filter(Card::isTapped).count(), 4L);
        GameSimulator.resolveStack(game, player.getOpponents().getFirst());
        assertTrue(game.getCardState(sa.getHostCard()).isInZone(ZoneType.Battlefield));
    }

    @DataProvider
    public Object[][] targetedResources() {
        return new Object[][] {{true}, {false}};
    }

    @Test(dataProvider = "targetedResources")
    public void targetedMadnessActuallyPaysOrDeclines(final boolean enough) {
        newGame();
        final Card card = addCardToZone("Fiery Temper", player, ZoneType.Hand);
        external(AlternativeCost.Madness, "ReplaceMana", "0");
        external(AlternativeCost.Madness, "Append", "PayLife<3>");
        if (!enough) {
            player.setLife(2, null);
        }
        game.getAction().checkStaticAbilities();
        player.discard(card, null, true, AbilityKey.newMap());
        game.getStack().addAllTriggeredAbilitiesToStack();
        GameSimulator.resolveStack(game, player.getOpponents().getFirst());
        assertTrue(game.getCardState(card).isInZone(ZoneType.Graveyard));
        assertEquals(player.getLife(), enough ? 17 : 2);
        assertEquals(player.getOpponents().getFirst().getLife(), enough ? 17 : 20);
    }

    @Test
    public void explicitOtherCostIsNotReplacedByTheSpellsPostRules() {
        newGame();
        final SpellAbility sa = candidate("stack", false, "ReplaceMana", "0");
        assertFalse(ComputerUtilCost.canPayCost(new Cost("2", false), sa, player, false),
                "a separate payment, such as a tax, is not the spell's alternative cost");
    }

    @Test
    public void officialAlternativeWithoutCustomRulesStillPaysItsMana() {
        newGame();
        final Card card = addCardToZone("Mulldrifter", player, ZoneType.Hand);
        final SpellAbility sa = card.getSpellAbilities().stream()
                .filter(s -> s.isAlternativeCost(AlternativeCost.Evoke)).findFirst().orElseThrow();
        sa.setActivatingPlayer(player);
        addCards("Island", 3, player);
        assertTrue(ComputerUtil.handlePlayingSpellAbility(player, sa, null));
        assertEquals(player.getLife(), 20);
        assertEquals(player.getLandsInPlay().stream().filter(Card::isTapped).count(), 3L);
    }
}
