package forge.game.spellability;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.ComputerUtil;
import forge.ai.PlayerControllerAi;
import forge.ai.simulation.GameSimulator;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.card.mana.ManaCost;
import forge.game.Game;
import forge.game.GameActionUtil;
import forge.game.card.Card;
import forge.game.cost.Cost;
import forge.game.cost.CostDiscard;
import forge.game.cost.CostPart;
import forge.game.cost.CostPayLife;
import forge.game.player.Player;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;

import static org.testng.Assert.*;

/** Variants must start before post processing, including when their input has already been processed. */
public class AlternativeCostVariantTest extends AITest {
    private Game game;
    private Player player;
    private int fixtureNumber;

    private void newGame() {
        game = initAndCreateGame();
        player = game.getPlayers().get(1);
        ((PlayerControllerAi) player.getController()).getAi().setUseSimulation(null);
    }

    private Card fixture(final ZoneType zone, final String... lines) {
        final List<String> script = new ArrayList<>(List.of("Name:Alternative cost fixture " + ++fixtureNumber,
                "ManaCost:4 B", "Types:Creature", "PT:2/2", "Oracle:Test fixture."));
        script.addAll(List.of(lines));
        final Card card = Card.fromPaperCard(new PaperCard(CardRules.fromScript(script), "TEST", CardRarity.Common), player);
        card.setGameTimestamp(game.getNextTimestamp());
        player.getZone(zone).add(card);
        return card;
    }

    private void rule(final String params) {
        fixture(ZoneType.Battlefield, "S:Mode$ Continuous | EffectZone$ Battlefield | AltCost$ Flashback"
                + " | ValidPlayer$ You | " + params);
    }

    private SpellAbility candidate() {
        final SpellAbility sa = fixture(ZoneType.Hand).getFirstSpellAbility().copy(player);
        sa.setAlternativeCost(AlternativeCost.Flashback);
        sa.setActivatingPlayer(player);
        sa.setPayCosts(new Cost("4 B PayLife<1>", false));
        return sa;
    }

    private List<SpellAbility> expand(final SpellAbility sa) {
        return AlternativeCostVariantBuilder.expandAlternativeCosts(List.of(sa), sa.getHostCard(), player);
    }

    private SpellAbility derived(final SpellAbility sa) {
        return expand(sa).stream().filter(s -> s.hasParam("DerivedAltCostVariant")).findFirst().orElseThrow();
    }

    private int amount(final SpellAbility sa, final Class<? extends CostPart> type) {
        return sa.getPayCosts().getCostParts().stream().filter(type::isInstance).mapToInt(p -> p.getAbilityAmount(sa)).sum();
    }

    @Test
    public void repeatedExpansionDoesNotAccumulatePostReductionOrMutateInput() {
        newGame();
        final SpellAbility original = candidate();
        final Cost originalCost = original.getPayCosts();
        final Map<String, String> originalParams = new HashMap<>(original.getMapParams());
        final Map<String, String> originalScript = new HashMap<>(original.getOriginalMapParams());
        rule("AltCostReduce$ 1");
        rule("AltCostVariant$ True | VariantDescription$ discard | VariantAppendCost$ Discard<1/Card>");
        final SpellAbility first = derived(original);
        final SpellAbility second = derived(original);
        assertEquals(first.getParam("AltCostAdditionalReduce"), "1");
        assertEquals(second.getParam("AltCostAdditionalReduce"), "1");
        assertSame(original.getPayCosts(), originalCost);
        assertEquals(original.getMapParams(), originalParams);
        assertEquals(original.getOriginalMapParams(), originalScript);
        assertEquals(amount(original, CostDiscard.class), 0);
        assertNotSame(first.getPayCosts(), second.getPayCosts());
    }

    @Test
    public void processedInputDoesNotAppendTheSameDiscardTwice() {
        newGame();
        final SpellAbility original = candidate();
        rule("AltCostAppend$ Discard<1/Card>");
        rule("AltCostVariant$ True | VariantDescription$ raised | VariantRaiseMana$ 1");
        AlternativeCostCastProcessor.process(original);
        final String before = original.getPayCosts().toString();
        assertEquals(amount(derived(original), CostDiscard.class), 1);
        assertEquals(original.getPayCosts().toString(), before);
        assertEquals(amount(original, CostDiscard.class), 1);
    }

    @DataProvider
    public Object[][] operations() {
        final List<Object[]> rows = new ArrayList<>();
        for (boolean processed : List.of(false, true)) {
            for (boolean self : List.of(false, true)) {
                for (String variant : List.of("ReplaceCost", "ReplaceMana", "AppendCost", "ReduceMana", "RaiseMana")) {
                    for (String post : List.of("Replace", "ReplaceMana", "Append", "Reduce", "Raise", "Set")) {
                        rows.add(new Object[] {processed, self, variant, post});
                    }
                }
            }
        }
        return rows.toArray(Object[][]::new);
    }

    @Test(dataProvider = "operations")
    public void variantActionsPrecedeEachPostRuleExactlyOnce(final boolean processed, final boolean self,
                                                            final String variant, final String post) {
        newGame();
        final SpellAbility original = candidate();
        final String variantCost = switch (variant) {
            case "ReplaceCost" -> "3 U PayLife<2>";
            case "ReplaceMana" -> "3 U";
            case "AppendCost" -> "1 PayLife<2>";
            default -> "1";
        };
        final String postCost = switch (post) {
            case "Replace" -> "2 R PayLife<4>";
            case "ReplaceMana", "Set" -> "2 R";
            case "Append" -> "2 PayLife<3> Discard<1/Card>";
            default -> "2";
        };
        if (self) {
            original.putParam("SelfAltCost", "Flashback");
            original.putParam("SelfAltCost" + post, postCost);
        } else {
            rule("AltCost" + post + "$ " + postCost);
        }
        rule("AltCostVariant$ True | VariantDescription$ matrix | Variant" + variant + "$ " + variantCost);
        if (processed) {
            AlternativeCostCastProcessor.process(original);
        }
        final String before = original.getPayCosts().toString();
        final Map<String, String> paramsBefore = new HashMap<>(original.getMapParams());
        final SpellAbility result = derived(original);

        int generic = variant.equals("ReplaceCost") || variant.equals("ReplaceMana") ? 3 : variant.equals("AppendCost") ? 5 : 4;
        String color = variant.equals("ReplaceCost") || variant.equals("ReplaceMana") ? "U" : "B";
        int life = variant.equals("ReplaceCost") ? 2 : variant.equals("AppendCost") ? 3 : 1;
        if (post.equals("Replace") || post.equals("ReplaceMana") || post.equals("Set")) {
            generic = 2;
            color = "R";
            if (post.equals("Replace")) {
                life = 4;
            }
        } else if (post.equals("Append")) {
            generic += 2;
            life += 3;
        }
        final int reduction = (variant.equals("ReduceMana") ? 1 : 0) + (post.equals("Reduce") ? 2 : 0);
        final int raise = (variant.equals("RaiseMana") ? 1 : 0) + (post.equals("Raise") ? 2 : 0);
        assertEquals(result.getPayCosts().getTotalMana(), new ManaCost(generic + " " + color));
        assertEquals(amount(result, CostPayLife.class), life);
        assertEquals(amount(result, CostDiscard.class), post.equals("Append") ? 1 : 0);
        assertEquals(result.getParam("AltCostAdditionalReduce"), reduction == 0 ? null : Integer.toString(reduction));
        assertEquals(result.getParam("AltCostAdditionalRaise"), raise == 0 ? null : Integer.toString(raise));
        final String cost = result.getPayCosts().toString();
        AlternativeCostCastProcessor.process(result);
        assertEquals(result.getPayCosts().toString(), cost);
        assertEquals(original.getPayCosts().toString(), before);
        assertEquals(original.getMapParams(), paramsBefore);
    }

    @Test
    public void independentVariantsAndCopiesRetainContextAndExistingModifiers() {
        newGame();
        final SpellAbility original = candidate();
        original.setXManaCostPaid(3);
        original.setSVar("AuditContext", "Number$7");
        original.putParam("AuditContext", "keep current params");
        original.putParam("AltCostAdditionalReduce", "2");
        original.getOriginalMapParams().put("AltCostAdditionalReduce", "1");
        original.putParam("AltCostAdditionalRaise", "3");
        original.getOriginalMapParams().put("AltCostAdditionalRaise", "2");
        rule("AltCostAppend$ PayLife<2> | AltCostReduce$ 1 | AltCostRaise$ 1");
        rule("AltCostVariant$ True | VariantDescription$ first | VariantAppendCost$ Discard<1/Card>");
        rule("AltCostVariant$ True | VariantDescription$ second | VariantAppendCost$ PayLife<4>");
        AlternativeCostCastProcessor.process(original);
        final List<SpellAbility> results = expand(original.copy(original.getHostCard(), player, false, true));
        assertEquals(results.size(), 3);
        for (SpellAbility result : results) {
            assertSame(result.getHostCard(), original.getHostCard());
            assertSame(result.getActivatingPlayer(), player);
            assertEquals(result.getXManaCostPaid(), Integer.valueOf(3));
            assertEquals(result.getSVar("AuditContext"), "Number$7");
            assertEquals(result.getParam("AuditContext"), "keep current params");
            assertEquals(result.getParam("AltCostAdditionalReduce"), "3");
            assertEquals(result.getParam("AltCostAdditionalRaise"), "4");
        }
        assertEquals(amount(results.get(1), CostDiscard.class), 1);
        assertEquals(amount(results.get(2), CostDiscard.class), 0);
        assertEquals(amount(results.get(1), CostPayLife.class), 3);
        assertEquals(amount(results.get(2), CostPayLife.class), 7);
        results.get(1).getPayCosts().add(new Cost("PayLife<9>", false));
        assertEquals(amount(results.get(2), CostPayLife.class), 7);
        assertEquals(amount(original, CostPayLife.class), 3);
        assertEquals(amount(derived(original), CostPayLife.class), 3);
    }

    @Test
    public void flashbackWithoutCustomRulesKeepsItsOriginalCost() {
        newGame();
        final Card card = addCardToZone("Think Twice", player, ZoneType.Graveyard);
        final List<SpellAbility> choices = GameActionUtil.getAlternativeCosts(card.getFirstSpellAbility(), player, true);
        assertEquals(choices.size(), 1);
        assertTrue(choices.get(0).isAlternativeCost(AlternativeCost.Flashback));
        assertEquals(choices.get(0).getPayCosts().getTotalMana(), new ManaCost("2 U"));
        assertEquals(card.getManaCost(), new ManaCost("1 U"));
    }

    @Test
    public void combinedSelfAndExternalOperationsKeepTheirOrder() {
        newGame();
        final SpellAbility original = candidate();
        original.putParam("SelfAltCost", "Flashback");
        original.putParam("SelfAltCostReplace", "3 U PayLife<2>");
        original.putParam("SelfAltCostReplaceMana", "5 W");
        original.putParam("SelfAltCostAppend", "1 B PayLife<2>");
        original.putParam("SelfAltCostReduce", "1");
        original.putParam("SelfAltCostRaise", "2");
        original.putParam("SelfAltCostSet", "4 U");
        AlternativeCostRuleUtil.putPersistentParam(original, "AltCostAdditionalReduce", "1");
        AlternativeCostRuleUtil.putPersistentParam(original, "AltCostAdditionalRaise", "1");
        rule("AltCostReplace$ 7 G PayLife<3> | AltCostReplaceMana$ 6 R"
                + " | AltCostAppend$ 2 R Discard<1/Card> | AltCostReduce$ 2 | AltCostRaise$ 1 | AltCostSet$ 3 G");
        rule("AltCostVariant$ True | VariantDescription$ combined | VariantAppendCost$ PayLife<4>"
                + " | VariantReduceMana$ 2 | VariantRaiseMana$ 1");
        AlternativeCostCastProcessor.process(original);
        for (int i = 0; i < 3; i++) {
            final SpellAbility result = derived(original);
            assertEquals(result.getPayCosts().getTotalMana(), new ManaCost("3 G"));
            assertEquals(amount(result, CostPayLife.class), 5, "the post replacement precedes post appends");
            assertEquals(amount(result, CostDiscard.class), 1);
            assertEquals(result.getParam("AltCostAdditionalReduce"), "6");
            assertEquals(result.getParam("AltCostAdditionalRaise"), "5");
        }
        assertEquals(original.getParam("AltCostAdditionalReduce"), "4");
        assertEquals(original.getParam("AltCostAdditionalRaise"), "4");
    }

    @Test
    public void processedVariantPreservesManaRestrictions() {
        newGame();
        final SpellAbility original = candidate();
        original.setPayCosts(new Cost("XMin2 X B PayLife<1>", false));
        original.getPayCosts().setMandatory(true);
        original.getPayCosts().getCostMana().setMaxWaterbend("4");
        rule("AltCostReplaceMana$ 3 U");
        rule("AltCostVariant$ True | VariantDescription$ restricted | VariantAppendCost$ Discard<1/Card>");
        AlternativeCostCastProcessor.process(original);
        final SpellAbility result = derived(original);
        assertTrue(result.getPayCosts().isMandatory());
        assertEquals(result.getPayCosts().getCostMana().getXMin(), 2);
        assertEquals(result.getPayCosts().getCostMana().getMaxWaterbend(), "4");
        assertEquals(result.getPayCosts().getTotalMana(), new ManaCost("3 U"));
        assertEquals(amount(result, CostPayLife.class), 1);
        assertEquals(amount(result, CostDiscard.class), 1);
    }

    @Test
    public void processedVariantKeepsTargetsWithoutSharingTheirSelection() {
        newGame();
        final Card host = addCardToZone("Lightning Bolt", player, ZoneType.Hand);
        final Card target = fixture(ZoneType.Battlefield);
        final SpellAbility original = host.getFirstSpellAbility().copy(player);
        original.setAlternativeCost(AlternativeCost.Flashback);
        original.getTargets().add(target);
        rule("AltCostAppend$ PayLife<2>");
        rule("AltCostVariant$ True | VariantDescription$ targeted | VariantRaiseMana$ 1");
        AlternativeCostCastProcessor.process(original);
        final SpellAbility result = derived(original);
        assertSame(result.getCardState(), original.getCardState());
        assertSame(result.getTargets().getFirstTargetedCard(), target);
        result.resetTargets();
        assertSame(original.getTargets().getFirstTargetedCard(), target);
    }

    @Test
    public void previouslyProcessedFlashbackVariantPaysOnceAndActuallyResolves() {
        newGame();
        final Card spell = addCardToZone("Think Twice", player, ZoneType.Graveyard);
        final Card fodder = fixture(ZoneType.Hand, "SVar:DiscardMe:True");
        addCardToZone("Forest", player, ZoneType.Library);
        addCards("Island", 4, player);
        rule("AltCostAppend$ Discard<1/Card> PayLife<2>");
        rule("AltCostVariant$ True | VariantDescription$ raised | VariantRaiseMana$ 1");
        final SpellAbility processed = GameActionUtil.getAlternativeCosts(spell.getFirstSpellAbility(), player, true)
                .stream().filter(s -> !s.hasParam("DerivedAltCostVariant")).findFirst().orElseThrow();
        final SpellAbility selected = derived(processed);
        assertTrue(ComputerUtil.playStack(selected, player, game), "one discard, two life and four mana must pay for the selected variant");
        assertEquals(player.getLife(), 18);
        assertTrue(game.getCardState(fodder).isInZone(ZoneType.Graveyard));
        assertEquals(player.getLandsInPlay().stream().filter(Card::isTapped).count(), 4L);
        GameSimulator.resolveStack(game, player.getOpponents().getFirst());
        assertTrue(game.getCardState(spell).isInZone(ZoneType.Exile), "the original Flashback replacement still applies");
        assertEquals(player.getCardsIn(ZoneType.Hand).size(), 1, "Think Twice actually draws its card");
    }

    private SpellAbility definitionCandidate(final String cost) {
        final Card host = addCardToZone("Think Twice", player, ZoneType.Graveyard);
        final SpellAbility result = host.getFirstSpellAbility().copy(player);
        result.setActivatingPlayer(player);
        result.setAlternativeCost(AlternativeCost.Flashback);
        result.getRestrictions().setZone(ZoneType.Graveyard);
        result.setPayCosts(new Cost(cost, false));
        result.putParam("SelfAltCost", "Flashback");
        result.putParam("SelfAltCostAppend", "PayLife<2>");
        result.getOriginalMapParams().putAll(result.getMapParams());
        return result;
    }

    private SpellAbility restoreDefinition(final SpellAbility source) {
        final SpellAbility result = source.copy(source.getHostCard(), source.getActivatingPlayer(), false, true);
        assertNotNull(source.getAlternativeCostPostState());
        source.getAlternativeCostPostState().restore(result);
        return result;
    }

    private void assertNoWorldInDefinition(final Object value, final java.util.Set<Object> visited) throws Exception {
        if (value == null || !visited.add(value)) {
            return;
        }
        assertFalse(value instanceof Card || value instanceof Player || value instanceof Game
                || value instanceof SpellAbility || value instanceof forge.game.trigger.Trigger,
                "Saved definition retained a world object: " + value.getClass().getName());
        if (value.getClass().isEnum()) {
            return;
        }
        if (value instanceof forge.game.card.CardZoneTable table) {
            assertTrue(table.isEmpty());
            assertTrue(table.getLastStateBattlefield().isEmpty());
            assertTrue(table.getLastStateGraveyard().isEmpty());
        } else if (value instanceof forge.game.GameEntityCounterTable table) {
            assertTrue(table.isEmpty());
            assertNull(table.getLastResult());
        } else if (value instanceof Iterable<?> values) {
            for (final Object entry : values) {
                assertNoWorldInDefinition(entry, visited);
            }
        } else if (value.getClass().getName().startsWith("forge.")) {
            for (Class<?> type = value.getClass(); type != Object.class; type = type.getSuperclass()) {
                for (final java.lang.reflect.Field field : type.getDeclaredFields()) {
                    if (!java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                        field.setAccessible(true);
                        assertNoWorldInDefinition(field.get(value), visited);
                    }
                }
            }
        }
    }

    private void assertSnapshotWorldFree(final SpellAbility ability) throws Exception {
        assertNoWorldInDefinition(ability.getAlternativeCostPostState(),
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
    }

    /** Permanent reproduction of the first own stage-D failure, using the original actual discard. */
    @Test
    public void snapshotIsUnaffectedByLiveCostPartPaymentBookkeeping() throws Exception {
        newGame();
        final SpellAbility source = definitionCandidate("0 Discard<1/Card>");
        final Card fodder = fixture(ZoneType.Hand);
        AlternativeCostCastProcessor.process(source);
        final CostDiscard live = source.getPayCosts().getCostPartByType(CostDiscard.class);
        assertTrue(live.payAsDecided(player, forge.game.cost.PaymentDecision.card(fodder), source, false));
        assertTrue(game.getCardState(fodder).isInZone(ZoneType.Graveyard));
        final CostDiscard restored = restoreDefinition(source).getPayCosts().getCostPartByType(CostDiscard.class);
        assertEquals(restored.getCardList().size(), 0, "Saved input must not acquire live payment records");
        assertNotSame(restored.getCardList(), live.getCardList());
        assertSnapshotWorldFree(source);
    }

    /** Permanent reproduction of the second own stage-D failure after whole payment cleanup. */
    @Test
    public void successfulPaymentSnapshotDoesNotAcquireSourceGameLastStateCards() throws Exception {
        newGame();
        final SpellAbility source = definitionCandidate("0 Discard<1/Card>");
        fixture(ZoneType.Hand, "SVar:DiscardMe:True");
        fixture(ZoneType.Battlefield);
        addCardToZone("Forest", player, ZoneType.Library);
        game.getAction().checkStaticAbilities();
        game.copyLastState();
        AlternativeCostCastProcessor.process(source);
        assertTrue(ComputerUtil.playStack(source, player, game));
        assertEquals(player.getLife(), 18);
        final CostDiscard input = restoreDefinition(source).getPayCosts().getCostPartByType(CostDiscard.class);
        final java.lang.reflect.Field field = forge.game.cost.CostPartWithList.class.getDeclaredField("table");
        field.setAccessible(true);
        final forge.game.card.CardZoneTable table = (forge.game.card.CardZoneTable) field.get(input);
        assertTrue(table.getLastStateBattlefield().isEmpty(), "Saved input must not acquire source-game LKI");
        assertTrue(table.getLastStateGraveyard().isEmpty());
        assertSnapshotWorldFree(source);
    }

    @DataProvider
    public Object[][] definitionPayments() {
        return new Object[][] {{"Discard<1/Card>", "discard"}, {"Sac<1/Creature>", "sacrifice"},
                {"Reveal<1/Card>", "reveal"}, {"AddCounter<1/P1P1/Creature.YouCtrl>", "counter"},
                {"ExileFromHand<1/Card>", "exile"}, {"Return<1/Creature.YouCtrl>", "return"},
                {"tapXType<1/Creature.YouCtrl>", "tap"}, {"untapYType<1/Creature.YouCtrl>", "untap"},
                {"PayEnergy<2>", "energy"}};
    }

    @Test(dataProvider = "definitionPayments")
    public void restoredDefinitionPaysRealResourcesWithoutContaminatingOtherInstances(final String part,
                                                                                      final String operation) throws Exception {
        newGame();
        final SpellAbility source = definitionCandidate("1 U PayLife<1> " + part);
        final Card hand = addCardToZone("Forest", player, ZoneType.Hand);
        final Card creature = addCardToZone("Grizzly Bears", player, ZoneType.Battlefield);
        player.setCounters(forge.game.card.CounterEnumType.ENERGY, 3);
        if (operation.equals("untap")) {
            creature.setTapped(true);
        }
        addCardToZone("Forest", player, ZoneType.Library);
        addCards("Island", 2, player);
        final AlternativeCostPostState snapshot = new AlternativeCostPostState(source);
        final SpellAbility first = source.copy(player), second = source.copy(player);
        snapshot.restore(first);
        snapshot.restore(second);
        first.setActivatingPlayer(player);
        AlternativeCostCastProcessor.process(first);
        assertTrue(ComputerUtil.playStack(first, player, game), "Real " + operation + " cost must be paid");
        assertEquals(player.getLife(), 17, "One base life and one post payment of two life");
        assertEquals(player.getLandsInPlay().stream().filter(Card::isTapped).count(), 2L, "Exactly two mana paid");
        switch (operation) {
            case "discard" -> assertTrue(game.getCardState(hand).isInZone(ZoneType.Graveyard));
            case "sacrifice" -> assertTrue(game.getCardState(creature).isInZone(ZoneType.Graveyard));
            case "reveal" -> {
                assertTrue(hand.isInZone(ZoneType.Hand));
                assertFalse(first.getPaidList("Revealed", true).isEmpty(), "Reveal must report the paid card");
            }
            case "counter" -> assertEquals(creature.getCounters(forge.game.card.CounterEnumType.P1P1), 1);
            case "exile" -> assertTrue(game.getCardState(hand).isInZone(ZoneType.Exile));
            case "return" -> assertTrue(game.getCardState(creature).isInZone(ZoneType.Hand));
            case "tap" -> assertTrue(creature.isTapped());
            case "untap" -> assertFalse(creature.isTapped());
            case "energy" -> assertEquals(player.getCounters(forge.game.card.CounterEnumType.ENERGY), 1);
            default -> fail("Unknown payment fixture: " + operation);
        }
        assertEquals(amount(second, CostPayLife.class), 1);
        for (final Cost untouched : List.of(source.getPayCosts(), second.getPayCosts())) {
            for (final CostPart component : untouched.getCostParts()) {
                if (component instanceof forge.game.cost.CostPartWithList list) {
                    assertTrue(list.getCardList().isEmpty(), operation + " contaminated another instance");
                    assertTrue(list.getLKIList().isEmpty());
                }
            }
        }
        assertNoWorldInDefinition(snapshot, java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
        assertSnapshotWorldFree(first);
        final SpellAbility third = source.copy(player);
        snapshot.restore(third);
        assertEquals(amount(third, CostPayLife.class), 1);
        GameSimulator.resolveStack(game, player.getOpponents().getFirst());
        assertTrue(game.getCardState(source.getHostCard()).isInZone(ZoneType.Exile));
    }

    @Test
    public void repeatedEvaluationAndProcessedSiblingVariantsHaveIndependentDefinitions() throws Exception {
        newGame();
        final SpellAbility source = definitionCandidate("0 Discard<1/Card>");
        fixture(ZoneType.Hand, "SVar:DiscardMe:True");
        source.putParam("SelfAltCostVariant", "True");
        source.putParam("VariantDescription", "self raise");
        source.putParam("VariantRaiseMana", "1");
        source.getOriginalMapParams().putAll(source.getMapParams());
        rule("AltCostVariant$ True | VariantDescription$ external raise | VariantRaiseMana$ 2");
        for (int i = 0; i < 12; i++) {
            assertTrue(forge.ai.ComputerUtilCost.canPayCost(source, player, false));
            assertEquals(player.getLife(), 20);
            assertEquals(player.getCardsIn(ZoneType.Hand).size(), 1);
        }
        AlternativeCostCastProcessor.process(source);
        final List<SpellAbility> siblings = expand(source);
        assertEquals(siblings.size(), 3);
        final java.util.Set<Object> buffers = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        assertTrue(buffers.add(source.getPayCosts().getCostPartByType(CostDiscard.class).getCardList()));
        for (final SpellAbility sibling : siblings) {
            assertTrue(buffers.add(sibling.getPayCosts().getCostPartByType(CostDiscard.class).getCardList()),
                    "Returned sibling or processed base shared its payment buffer");
            assertSnapshotWorldFree(sibling);
        }
        assertTrue(siblings.get(0).getPayCosts().getCostPartByType(CostDiscard.class)
                .payAsDecided(player, forge.game.cost.PaymentDecision.card(player.getCardsIn(ZoneType.Hand).getFirst()), siblings.get(0), false));
        assertTrue(source.getPayCosts().getCostPartByType(CostDiscard.class).getCardList().isEmpty());
        assertTrue(siblings.get(1).getPayCosts().getCostPartByType(CostDiscard.class).getCardList().isEmpty());
        assertTrue(siblings.get(2).getPayCosts().getCostPartByType(CostDiscard.class).getCardList().isEmpty());
        assertSnapshotWorldFree(source);
    }

    @Test
    public void preparedAbilitySnapshotCanRestoreAndPayInAnotherGame() throws Exception {
        newGame();
        final SpellAbility source = definitionCandidate("0 Discard<1/Card>");
        final Card fodder = fixture(ZoneType.Hand, "SVar:DiscardMe:True");
        addCardToZone("Forest", player, ZoneType.Library);
        AlternativeCostCastProcessor.process(source);
        final forge.ai.simulation.GameCopier copier = new forge.ai.simulation.GameCopier(game).withStack(false);
        final Game copied = copier.makeCopy();
        final Player payer = copier.find(player);
        final SpellAbility clone = source.copy(copier.find(source.getHostCard()), payer, false, true);
        assertSame(clone.getAlternativeCostPostState(), source.getAlternativeCostPostState());
        // The native SA.copy payment-context contract is unchanged; explicitly restore a fresh definition.
        clone.getAlternativeCostPostState().restore(clone);
        AlternativeCostRuleUtil.removePersistentParam(clone, AlternativeCostRuleUtil.MARK_POST_PROCESSED);
        AlternativeCostCastProcessor.process(clone);
        assertTrue(ComputerUtil.playStack(clone, payer, copied));
        assertEquals(payer.getLife(), 18);
        assertEquals(player.getLife(), 20);
        assertTrue(fodder.isInZone(ZoneType.Hand));
        assertEquals(player.getCardsIn(ZoneType.Hand).size(), 1);
        assertTrue(source.getPayCosts().getCostPartByType(CostDiscard.class).getCardList().isEmpty());
        assertSnapshotWorldFree(source);
        assertSnapshotWorldFree(clone);
        GameSimulator.resolveStack(copied, payer.getOpponents().getFirst());
        assertTrue(copied.getCardState(clone.getHostCard()).isInZone(ZoneType.Exile));
        assertTrue(source.getHostCard().isInZone(ZoneType.Graveyard));
    }

    @Test
    public void costPartChoicesOfAPreparedAlternativeDoNotSharePaymentBuffers() throws Exception {
        newGame();
        player.dangerouslySetController(new PlayerControllerAi(game, player, player.getLobbyPlayer()) {
            @Override
            public boolean isAI() {
                return false;
            }
        });
        final SpellAbility source = definitionCandidate("0 Traverse Discard<1/Card>");
        source.getHostCard().addIntrinsicKeyword("Traverse");
        final Card land = addCardToZone("Forest", player, ZoneType.Hand);
        fixture(ZoneType.Hand);
        fixture(ZoneType.Battlefield, "S:Mode$ ReplaceCostPart | EffectZone$ Battlefield | CostPart$ Traverse"
                + " | AltCost$ Flashback | Cost$ PayLife<2>");
        AlternativeCostCastProcessor.process(source);
        final List<SpellAbility> choices = CostPartVariantBuilder.expand(List.of(source), player);
        assertEquals(choices.size(), 2, "Both native Traverse and its replacement remain available");
        final java.util.Set<Object> buffers = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (final SpellAbility ability : List.of(source, choices.get(0), choices.get(1))) {
            assertTrue(buffers.add(ability.getPayCosts().getCostPartByType(CostDiscard.class).getCardList()));
            assertTrue(buffers.add(ability.getPayCosts().getCostPartByType(forge.game.cost.CostTraverse.class).getCardList()));
        }
        assertTrue(choices.get(0).getPayCosts().getCostPartByType(forge.game.cost.CostTraverse.class)
                .payAsDecided(player, forge.game.cost.PaymentDecision.card(land), choices.get(0), false));
        assertTrue(game.getCardState(land).isInZone(ZoneType.Battlefield));
        assertTrue(game.getCardState(land).isTapped());
        assertTrue(source.getPayCosts().getCostPartByType(forge.game.cost.CostTraverse.class).getCardList().isEmpty());
        assertTrue(choices.get(1).getPayCosts().getCostPartByType(forge.game.cost.CostTraverse.class).getCardList().isEmpty());
        assertSnapshotWorldFree(source);
    }
}
