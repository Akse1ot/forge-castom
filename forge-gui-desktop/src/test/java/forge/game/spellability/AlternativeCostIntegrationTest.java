package forge.game.spellability;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.ComputerUtil;
import forge.ai.ComputerUtilAbility;
import forge.ai.ComputerUtilCost;
import forge.ai.ComputerUtilMana;
import forge.ai.PlayerControllerAi;
import forge.ai.simulation.GameSimulator;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.card.CardStateName;
import forge.game.Game;
import forge.game.GameActionUtil;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.cost.Cost;
import forge.game.player.Player;
import forge.game.player.PlaySpellAbility;
import forge.game.zone.ZoneType;
import forge.util.ITriggerEvent;
import forge.item.PaperCard;

import static org.testng.Assert.*;

/** The menu, cost preview and actual cast must use the same finite alternative-cost pool. */
public class AlternativeCostIntegrationTest extends AITest {
    private Game game;
    private Player player;
    private ChoiceController controller;
    private int serial;

    private final class ChoiceController extends PlayerControllerAi {
        private final boolean human;
        private String choice = "derived";
        private CardStateName face;
        private final List<List<SpellAbility>> menus = new ArrayList<>();
        private final List<SpellAbility> casts = new ArrayList<>();

        private ChoiceController(final Game game, final Player player, final boolean human) {
            super(game, player, player.getLobbyPlayer());
            this.human = human;
        }

        @Override
        public SpellAbility getAbilityToPlay(Card host, List<SpellAbility> options, ITriggerEvent event) {
            if (options.size() > 1 && options.stream().anyMatch(AlternativeCostVariantBuilder::isDerivedVariant)) {
                menus.add(new ArrayList<>(options));
            }
            if (choice.equals("auto")) {
                return super.getAbilityToPlay(host, options, event);
            }
            if (choice.equals("decline")) {
                return null;
            }
            if (options.size() == 1) {
                return options.get(0);
            }
            final boolean derived = choice.equals("derived") && !host.getName().equals("Blazing Rootwalla");
            return options.stream().filter(s -> face == null || s.getCardStateName() == face)
                    .filter(s -> AlternativeCostVariantBuilder.isDerivedVariant(s) == derived)
                    .findFirst().orElseThrow();
        }

        @Override
        public boolean playSaFromPlayEffect(SpellAbility sa) {
            final boolean played = human ? PlaySpellAbility.playSpellAbility(this, player, sa)
                    : super.playSaFromPlayEffect(sa);
            if (played) {
                casts.add(sa);
            }
            return played;
        }
    }

    private void fresh(final boolean human) {
        game = initAndCreateGame();
        player = game.getPlayers().get(1);
        // Cost integration tests must not depend on the vanilla-creature heuristic to wait until main two.
        game.getPhaseHandler().devModeSet(forge.game.phase.PhaseType.MAIN2, player);
        controller = new ChoiceController(game, player, human);
        player.dangerouslySetController(controller);
        controller.getAi().setUseSimulation(null);
    }

    private Card fixture(final ZoneType zone, final String... extra) {
        final List<String> lines = new ArrayList<>(List.of("Name:Variant integration " + ++serial,
                "ManaCost:4 B", "Types:Creature", "PT:2/2", "Oracle:Test fixture."));
        lines.addAll(List.of(extra));
        final Card card = Card.fromPaperCard(new PaperCard(CardRules.fromScript(lines), "TEST", CardRarity.Common), player);
        card.setGameTimestamp(game.getNextTimestamp());
        player.getZone(zone).add(card);
        return card;
    }

    private void rule(final AlternativeCost kind, final String params) {
        fixture(ZoneType.Battlefield, "S:Mode$ Continuous | EffectZone$ Battlefield | AltCost$ " + kind
                + " | ValidPlayer$ You | " + params);
    }

    private SpellAbility derived(final List<SpellAbility> pool) {
        assertEquals(pool.size(), 2);
        assertEquals(pool.stream().filter(AlternativeCostVariantBuilder::isDerivedVariant).count(), 1L);
        return pool.stream().filter(AlternativeCostVariantBuilder::isDerivedVariant).findFirst().orElseThrow();
    }

    private long tapped() {
        return player.getLandsInPlay().stream().filter(Card::isTapped).count();
    }

    private void resolve() {
        game.getStack().addAllTriggeredAbilitiesToStack();
        GameSimulator.resolveStack(game, player.getOpponents().getFirst());
    }

    @DataProvider
    public Object[][] actionsAndPosts() {
        final List<Object[]> rows = new ArrayList<>();
        for (boolean human : List.of(false, true)) {
            for (boolean self : List.of(false, true)) {
                for (boolean processed : List.of(false, true)) {
                    for (String action : List.of("ReplaceCost", "ReplaceMana", "AppendCost", "ReduceMana", "RaiseMana")) {
                        for (String post : List.of("Replace", "ReplaceMana", "Append", "Reduce", "Raise", "Set")) {
                            rows.add(new Object[] {human, self, processed, action, post});
                        }
                    }
                }
            }
        }
        return rows.toArray(Object[][]::new);
    }

    @Test(dataProvider = "actionsAndPosts")
    public void integratedVariantsActuallyPayOnce(final boolean human, final boolean self, final boolean processed,
                                                  final String action, final String post) {
        fresh(human);
        final Card card = fixture(ZoneType.Hand);
        final Card fodder = fixture(ZoneType.Hand, "SVar:DiscardMe:2");
        final SpellAbility raw = card.getFirstSpellAbility().copy(player);
        raw.setAlternativeCost(AlternativeCost.Evoke);
        raw.setPayCosts(new Cost("4 B PayLife<1>", false));
        final String variantValue = switch (action) {
            case "ReplaceCost" -> "2 B PayLife<2>";
            case "ReplaceMana" -> "1 B";
            case "AppendCost" -> "1 PayLife<2> Discard<1/Card>";
            default -> "2";
        };
        final String postValue = switch (post) {
            case "Replace" -> "2 B PayLife<3>";
            case "ReplaceMana", "Set" -> "1 B";
            case "Append" -> "1 PayLife<2>";
            default -> "1";
        };
        if (self) {
            raw.putParam("SelfAltCost", "Evoke");
            raw.putParam("SelfAltCostVariant", "True");
            raw.putParam("VariantDescription", "test variant");
            raw.putParam("Variant" + action, variantValue);
            raw.putParam("SelfAltCost" + post, postValue);
            raw.getOriginalMapParams().putAll(raw.getMapParams());
        } else {
            rule(AlternativeCost.Evoke, "AltCostVariant$ True | VariantDescription$ test variant | Variant" + action + "$ " + variantValue);
            rule(AlternativeCost.Evoke, "AltCost" + post + "$ " + postValue);
        }
        if (processed) {
            AlternativeCostCastProcessor.process(raw);
        }
        final Cost before = raw.getPayCosts();
        final Map<String, String> params = new HashMap<>(raw.getMapParams());
        List<SpellAbility> pool = null;
        for (int i = 0; i < 3; i++) {
            pool = ComputerUtilAbility.getOriginalAndAltCostAbilities(List.of(raw), player);
            derived(pool);
            assertSame(raw.getPayCosts(), before);
            assertEquals(raw.getMapParams(), params);
        }
        for (int i = 0; i < 3; i++) {
            pool = ComputerUtilAbility.getOriginalAndAltCostAbilities(pool, player);
            derived(pool);
        }
        final int initialMana = switch (action) {
            case "ReplaceCost" -> 3;
            case "ReplaceMana" -> 2;
            case "AppendCost" -> 6;
            default -> 5;
        };
        final int variantAdjustment = action.equals("ReduceMana") ? -2 : action.equals("RaiseMana") ? 2 : 0;
        final int postMana = switch (post) {
            case "Replace" -> 3;
            case "ReplaceMana", "Set" -> 2;
            case "Append" -> initialMana + 1;
            default -> initialMana;
        };
        final int postAdjustment = post.equals("Reduce") ? -1 : post.equals("Raise") ? 1 : 0;
        final int mana = Math.max(1, postMana + variantAdjustment + postAdjustment);
        final int initialLife = action.equals("ReplaceCost") ? 2 : action.equals("AppendCost") ? 3 : 1;
        final int life = post.equals("Replace") ? 3 : post.equals("Append") ? initialLife + 2 : initialLife;
        addCards("Swamp", 10, player);
        final SpellAbility selected = derived(pool);
        assertEquals(ComputerUtilMana.calculateManaCost(selected.getPayCosts(), selected, player, true, 0, false)
                .getConvertedManaCost(), mana);
        assertTrue(ComputerUtilCost.canPayCost(selected, player, false));
        assertTrue(human ? PlaySpellAbility.playSpellAbility(controller, player, raw)
                : ComputerUtil.handlePlayingSpellAbility(player, selected, null));
        assertEquals(player.getLife(), 20 - life);
        assertEquals(tapped(), (long) mana);
        assertEquals(game.getCardState(fodder).isInZone(ZoneType.Graveyard),
                action.equals("AppendCost") && !post.equals("Replace"));
        assertEquals(game.getStack().peekAbility().getAlternativeCost(), AlternativeCost.Evoke);
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Battlefield));
        if (human) {
            derived(controller.menus.get(0));
            assertEquals(controller.menus.size(), 1);
        }
    }

    @DataProvider
    public Object[][] shabririCases() {
        // CR 118.7b: the unused B in Shabriri's reduction also reduces generic mana, so 2R becomes 0.
        return new Object[][] {{true, "base", 3, true, true, 3}, {true, "derived", 0, true, true, 0},
                {true, "decline", 3, true, false, 0}, {true, "base", 1, true, false, 0},
                {true, "derived", 0, false, false, 0}, {false, "auto", 0, true, true, 0},
                {false, "auto", 3, false, true, 3}, {false, "auto", 1, false, false, 0}};
    }

    @Test(dataProvider = "shabririCases")
    public void realShabririDiscardChain(final boolean human, final String choice, final int lands,
                                         final boolean hasFodder, final boolean cast, final int mana) {
        fresh(human);
        controller.choice = choice;
        final Card shabriri = addCard("Shabriri Chaos Incarnate", player);
        final Card card = addCardToZone("Reckless Wurm", player, ZoneType.Hand);
        final Card fodder = hasFodder ? fixture(ZoneType.Hand, "SVar:DiscardMe:2") : null;
        addCards("Mountain", lands, player);
        game.getAction().checkStaticAbilities();
        player.discard(card, null, true, AbilityKey.newMap());
        assertTrue(game.getCardState(card).isInZone(ZoneType.Exile));
        resolve();
        assertTrue(game.getCardState(card).isInZone(cast ? ZoneType.Battlefield : ZoneType.Graveyard));
        assertEquals(tapped(), (long) mana);
        assertEquals(player.getLife(), 20);
        assertTrue(game.getCardState(shabriri).isInZone(ZoneType.Battlefield));
        final boolean usedVariant = cast && mana == 0;
        if (fodder != null) {
            assertTrue(game.getCardState(fodder).isInZone(usedVariant ? ZoneType.Graveyard : ZoneType.Hand));
        }
        for (List<SpellAbility> menu : controller.menus) {
            derived(menu);
            assertTrue(menu.stream().allMatch(s -> s.isMadness() && s.isCastFromPlayEffect()));
        }
        assertEquals(controller.casts.size(), cast ? 1 : 0);
    }

    @Test(dataProvider = "players")
    public void madnessDiscardedToPayShabririCreatesOneNewCast(final boolean human) {
        fresh(human);
        controller.choice = human ? "derived" : "auto";
        addCard("Shabriri Chaos Incarnate", player);
        final Card outer = addCardToZone("Reckless Wurm", player, ZoneType.Hand);
        final Card inner = addCardToZone("Blazing Rootwalla", player, ZoneType.Hand);
        addCards("Mountain", 1, player);
        game.getAction().checkStaticAbilities();
        player.discard(outer, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(outer).isInZone(ZoneType.Battlefield));
        assertTrue(game.getCardState(inner).isInZone(ZoneType.Battlefield));
        assertTrue(player.getCardsIn(ZoneType.Exile).isEmpty());
        assertTrue(player.getCardsIn(ZoneType.Hand).isEmpty());
        assertTrue(player.getCardsIn(ZoneType.Graveyard).isEmpty());
        assertEquals(tapped(), 0L);
        assertEquals(controller.casts.size(), 2);
        assertEquals(controller.casts.get(0).getHostCard().getName(), "Reckless Wurm");
        assertEquals(controller.casts.get(1).getHostCard().getName(), "Blazing Rootwalla");
        assertEquals(controller.menus.size(), 2);
        controller.menus.forEach(this::derived);
    }

    @DataProvider
    public Object[][] players() {
        return new Object[][] {{false}, {true}};
    }

    @DataProvider
    public Object[][] nativeAlternatives() {
        final List<Object[]> rows = new ArrayList<>();
        for (boolean human : List.of(false, true)) {
            rows.add(new Object[] {human, "Mulldrifter", AlternativeCost.Evoke, "Island", 3});
            rows.add(new Object[] {human, "Mardu Scout", AlternativeCost.Dash, "Mountain", 2});
            rows.add(new Object[] {human, "Tenacious Underdog", AlternativeCost.Blitz, "Swamp", 4});
            rows.add(new Object[] {human, "Skewer the Critics", AlternativeCost.Spectacle, "Mountain", 1});
        }
        return rows.toArray(Object[][]::new);
    }

    @Test(dataProvider = "nativeAlternatives")
    public void nativeAlternativesReachHumanAndAiPoolsAndPay(final boolean human, final String name,
                                                            final AlternativeCost kind, final String land, final int mana) {
        fresh(human);
        final Card card = addCardToZone(name, player, ZoneType.Hand);
        addCards(land, mana, player);
        addCardToZone("Forest", player, ZoneType.Library);
        addCardToZone("Forest", player, ZoneType.Library);
        player.getOpponents().getFirst().loseLife(1, false, false, null);
        rule(kind, "AltCostVariant$ True | VariantDescription$ pay life | VariantAppendCost$ PayLife<2>");
        game.getAction().checkStaticAbilities();
        final List<SpellAbility> all = card.getAllPossibleAbilities(player, false);
        assertEquals(all.stream().filter(s -> s.isAlternativeCost(kind)).count(), 2L);
        final SpellAbility raw = card.getSpellAbilities().stream().filter(s -> s.isAlternativeCost(kind)).findFirst().orElseThrow();
        raw.setActivatingPlayer(player);
        final SpellAbility selected = derived(ComputerUtilAbility.getOriginalAndAltCostAbilities(List.of(raw), player));
        if (selected.usesTargeting()) {
            selected.getTargets().add(player.getOpponents().getFirst());
            raw.getTargets().add(player.getOpponents().getFirst());
        }
        assertTrue(human ? PlaySpellAbility.playSpellAbility(controller, player, raw)
                : ComputerUtil.handlePlayingSpellAbility(player, selected, null));
        assertEquals(tapped(), (long) mana);
        assertEquals(player.getLife(), kind == AlternativeCost.Blitz ? 16 : 18);
        assertEquals(game.getStack().peekAbility().getAlternativeCost(), kind);
        resolve();
        assertTrue(game.getCardState(card).isInZone(kind == AlternativeCost.Evoke || kind == AlternativeCost.Spectacle
                ? ZoneType.Graveyard : ZoneType.Battlefield));
    }

    @Test(dataProvider = "players")
    public void flashbackRemainsAWorkingControlWithoutDuplicateOptions(final boolean human) {
        fresh(human);
        final Card card = addCardToZone("Think Twice", player, ZoneType.Graveyard);
        final Card fodder = fixture(ZoneType.Hand, "SVar:DiscardMe:2");
        addCardToZone("Forest", player, ZoneType.Library);
        addCards("Island", 2, player);
        rule(AlternativeCost.Flashback, "AltCostVariant$ True | VariantDescription$ discard | VariantAppendCost$ Discard<1/Card> | VariantReduceMana$ 1");
        rule(AlternativeCost.Flashback, "AltCostAppend$ PayLife<2>");
        List<SpellAbility> pool = null;
        for (int i = 0; i < 3; i++) {
            pool = ComputerUtilAbility.getOriginalAndAltCostAbilities(card.getAllPossibleAbilities(player, false), player);
            assertEquals(pool.stream().filter(s -> s.isAlternativeCost(AlternativeCost.Flashback)).count(), 2L);
        }
        final SpellAbility selected = pool.stream().filter(AlternativeCostVariantBuilder::isDerivedVariant).findFirst().orElseThrow();
        assertTrue(human ? PlaySpellAbility.playSpellAbility(controller, player, selected)
                : ComputerUtil.handlePlayingSpellAbility(player, selected, null));
        assertEquals(player.getLife(), 18);
        assertEquals(tapped(), 2L);
        assertTrue(game.getCardState(fodder).isInZone(ZoneType.Graveyard));
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Exile));
        assertEquals(player.getCardsIn(ZoneType.Hand).size(), 1);
        assertTrue(controller.menus.isEmpty(), "a selected framework variant must not reopen the alternative menu");
    }

    @DataProvider
    public Object[][] independentChoices() {
        return new Object[][] {{0, 3, 1}, {1, 6, 1}, {2, 4, 3}};
    }

    @Test(dataProvider = "independentChoices")
    public void independentRulesProduceSiblingsAndNeverRecursivelyCombine(final int index, final int mana, final int life) {
        fresh(false);
        final Card card = fixture(ZoneType.Hand);
        final SpellAbility raw = card.getFirstSpellAbility().copy(player);
        raw.setAlternativeCost(AlternativeCost.Evoke);
        raw.setPayCosts(new Cost("4 B PayLife<1>", false));
        raw.putParam("SelfAltCost", "Evoke");
        raw.putParam("SelfAltCostVariant", "True");
        raw.putParam("VariantDescription", "self reduce");
        raw.putParam("VariantReduceMana", "1");
        raw.getOriginalMapParams().putAll(raw.getMapParams());
        rule(AlternativeCost.Evoke, "AltCostVariant$ True | VariantDescription$ raise | VariantRaiseMana$ 2");
        rule(AlternativeCost.Evoke, "AltCostVariant$ True | VariantDescription$ life | VariantAppendCost$ PayLife<2>");
        rule(AlternativeCost.Evoke, "AltCostReduce$ 1");
        List<SpellAbility> pool = ComputerUtilAbility.getOriginalAndAltCostAbilities(List.of(raw), player);
        for (int i = 0; i < 3; i++) {
            pool = ComputerUtilAbility.getOriginalAndAltCostAbilities(pool, player);
            assertEquals(pool.size(), 4);
            assertEquals(pool.stream().filter(AlternativeCostVariantBuilder::isDerivedVariant).count(), 3L);
        }
        addCards("Swamp", mana, player);
        final SpellAbility selected = pool.stream().filter(AlternativeCostVariantBuilder::isDerivedVariant).toList().get(index);
        assertTrue(ComputerUtil.handlePlayingSpellAbility(player, selected, null));
        assertEquals(tapped(), (long) mana);
        assertEquals(player.getLife(), 20 - life);
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Battlefield));
    }

    @DataProvider
    public Object[][] fixedCosts() {
        return new Object[][] {{false, false}, {false, true}, {true, false}, {true, true}};
    }

    @Test(dataProvider = "fixedCosts")
    public void fixedOrFreeEffectDoesNotOfferCompetingNativeAlternatives(final boolean human, final boolean free) {
        fresh(human);
        controller.choice = "base";
        final Card card = addCardToZone("Mulldrifter", player, ZoneType.Exile);
        for (int i = 0; i < 6; i++) {
            addCardToZone("Forest", player, ZoneType.Library);
        }
        rule(AlternativeCost.Evoke, "AltCostVariant$ True | VariantDescription$ forbidden | VariantAppendCost$ PayLife<9>");
        final SpellAbility permission = AbilityFactory.getAbility("DB$ Play | Defined$ Self | Optional$ True | "
                + (free ? "WithoutManaCost$ True" : "PlayCost$ 0"), card);
        permission.setActivatingPlayer(player);
        AbilityUtils.resolve(permission);
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Battlefield));
        assertTrue(controller.menus.isEmpty());
        assertEquals(player.getLife(), 20);
        assertEquals(controller.casts.size(), 1);
        assertNull(controller.casts.get(0).getAlternativeCost());
        assertEquals(player.getCardsIn(ZoneType.Hand).size(), 2);
    }

    @Test(dataProvider = "players")
    public void modalFaceAndMadnessTypeAreEstablishedBeforeVariantSelection(final boolean human) {
        fresh(human);
        controller.choice = "derived";
        controller.face = CardStateName.Backside;
        addCard("Shabriri Chaos Incarnate", player);
        final Card card = fixture(ZoneType.Hand, "K:Madness:1 B", "AlternateMode:Modal", "ALTERNATE",
                "Name:Variant back face", "ManaCost:2 R", "Types:Creature", "PT:4/4", "Oracle:Test back face.");
        fixture(ZoneType.Hand, "SVar:DiscardMe:2");
        game.getAction().checkStaticAbilities();
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        final Card result = game.getCardState(card);
        assertTrue(result.isInZone(ZoneType.Battlefield));
        assertEquals(result.getCurrentStateName(), CardStateName.Backside);
        assertEquals(result.getName(), "Variant back face");
        assertEquals(result.getNetPower(), 4);
        assertEquals(controller.casts.size(), 1);
        assertTrue(controller.casts.get(0).isMadness());
        assertEquals(controller.menus.size(), 1);
        final List<SpellAbility> menu = controller.menus.get(0);
        assertEquals(menu.size(), 4);
        assertEquals(menu.stream().filter(AlternativeCostVariantBuilder::isDerivedVariant).count(), 2L);
        assertTrue(menu.stream().allMatch(s -> s.isMadness() && s.isCastFromPlayEffect()));
        assertEquals(tapped(), 0L);
        assertTrue(player.getCardsIn(ZoneType.Hand).isEmpty());
    }

    @Test(dataProvider = "players")
    public void effectContextFiltersAreVisibleBeforeNativeVariantsAreConstructed(final boolean human) {
        fresh(human);
        final Card card = fixture(ZoneType.Exile, "K:Evoke:2 B");
        rule(AlternativeCost.Evoke, "AltCostVariant$ True | RequiredSpellParam$ ReduceCost | VariantDescription$ contextual | VariantAppendCost$ PayLife<2>");
        addCards("Swamp", 2, player);
        final SpellAbility permission = AbilityFactory.getAbility("DB$ Play | Defined$ Self | Optional$ True | PlayReduceCost$ 1", card);
        permission.setActivatingPlayer(player);
        AbilityUtils.resolve(permission);
        assertEquals(controller.menus.size(), 1);
        assertTrue(controller.menus.get(0).stream().anyMatch(AlternativeCostVariantBuilder::isDerivedVariant));
        assertEquals(player.getLife(), 18);
        assertEquals(tapped(), 2L);
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Graveyard), "the native Evoke context survives variant selection");
    }

    @Test(dataProvider = "players")
    public void replaceCostVariantIsNotDiscardedBecauseTheBaseCannotPayLife(final boolean human) {
        fresh(human);
        final Card card = fixture(ZoneType.Exile, "K:Evoke:2 B PayLife<30>");
        rule(AlternativeCost.Evoke, "AltCostVariant$ True | VariantDescription$ replace | VariantReplaceCost$ 0");
        final SpellAbility permission = AbilityFactory.getAbility("DB$ Play | Defined$ Self | Optional$ True", card);
        permission.setActivatingPlayer(player);
        AbilityUtils.resolve(permission);
        assertEquals(controller.casts.size(), 1, "affordability must be checked after variant construction");
        assertEquals(controller.casts.get(0).getAlternativeCost(), AlternativeCost.Evoke);
        assertEquals(player.getLife(), 20);
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Graveyard));
    }

    @Test(dataProvider = "players")
    public void targetedMadnessVariantRetainsItsTargetAndActuallyDealsDamage(final boolean human) {
        fresh(human);
        controller.choice = human ? "derived" : "auto";
        addCard("Shabriri Chaos Incarnate", player);
        final Card card = addCardToZone("Fiery Temper", player, ZoneType.Hand);
        final Card fodder = fixture(ZoneType.Hand, "SVar:DiscardMe:2");
        game.getAction().checkStaticAbilities();
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertEquals(player.getOpponents().getFirst().getLife(), 17);
        assertTrue(game.getCardState(card).isInZone(ZoneType.Graveyard));
        assertTrue(game.getCardState(fodder).isInZone(ZoneType.Graveyard));
        assertEquals(controller.casts.size(), 1);
        assertTrue(controller.casts.get(0).isMadness());
        assertTrue(controller.casts.get(0).isTargetNumberValid());
        assertEquals(tapped(), 0L);
    }

    @DataProvider
    public Object[][] restrictedPaths() {
        return new Object[][] {{"human"}, {"normal"}, {"stack"}, {"noStack"}};
    }

    @Test(dataProvider = "restrictedPaths")
    public void derivedSpectacleDoesNotBypassItsLifeLostRestriction(final String path) {
        fresh(path.equals("human"));
        final Card card = addCardToZone("Skewer the Critics", player, ZoneType.Hand);
        rule(AlternativeCost.Spectacle, "AltCostVariant$ True | VariantDescription$ restricted | VariantReplaceCost$ 0 PayLife<2>");
        game.getAction().checkStaticAbilities();
        final SpellAbility raw = card.getSpellAbilities().stream()
                .filter(s -> s.isAlternativeCost(AlternativeCost.Spectacle)).findFirst().orElseThrow();
        raw.setActivatingPlayer(player);
        final SpellAbility selected = derived(AlternativeCostVariantBuilder.expandAlternativeCosts(raw, player));
        selected.getTargets().add(player.getOpponents().getFirst());
        assertFalse(selected.canPlay());
        final boolean played = switch (path) {
            case "human" -> PlaySpellAbility.playSpellAbility(controller, player, selected);
            case "normal" -> ComputerUtil.handlePlayingSpellAbility(player, selected, null);
            case "stack" -> ComputerUtil.playStack(selected, player, game);
            default -> ComputerUtil.playNoStack(player, selected, game, false);
        };
        assertFalse(played);
        assertEquals(player.getLife(), 20);
        assertTrue(game.getCardState(card).isInZone(ZoneType.Hand));
        assertTrue(game.getStack().isEmpty());
        assertTrue(GameActionUtil.getAlternativeCosts(card.getFirstSpellAbility(), player, true).isEmpty());
    }

    @Test
    public void ordinaryLandPlayFromAnEffectIsUnaffected() {
        fresh(false);
        controller.choice = "base";
        final Card land = addCardToZone("Mountain", player, ZoneType.Exile);
        final SpellAbility permission = AbilityFactory.getAbility("DB$ Play | Defined$ Self", land);
        permission.setActivatingPlayer(player);
        AbilityUtils.resolve(permission);
        assertTrue(game.getCardState(land).isInZone(ZoneType.Battlefield));
        assertTrue(controller.menus.isEmpty());
    }

    @Test(dataProvider = "players")
    public void effectPreparationPreservesTheExistingCostPartVariantPipeline(final boolean human) {
        fresh(human);
        final Card card = fixture(ZoneType.Exile, "K:Evoke:2 B", "K:Traverse");
        rule(AlternativeCost.Evoke, "AltCostVariant$ True | VariantDescription$ free mana | VariantReplaceMana$ 0");
        fixture(ZoneType.Battlefield, "S:Mode$ ReplaceCostPart | EffectZone$ Battlefield | CostPart$ Traverse"
                + " | AltCost$ Evoke | Cost$ PayLife<2> | CostPartAIPreference$ Alternative");
        final SpellAbility permission = AbilityFactory.getAbility("DB$ Play | Defined$ Self | Optional$ True", card);
        permission.setActivatingPlayer(player);
        AbilityUtils.resolve(permission);
        assertEquals(controller.casts.size(), 1);
        assertEquals(controller.casts.get(0).getAlternativeCost(), AlternativeCost.Evoke);
        assertEquals(player.getLife(), 18);
        assertEquals(tapped(), 0L);
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Graveyard));
    }

    @Test
    public void nativeTemplateWithAnOldActivatorUsesTheCurrentCastingPlayer() {
        fresh(false);
        final Card card = addCardToZone("Mulldrifter", player, ZoneType.Hand);
        for (int i = 0; i < 6; i++) {
            addCardToZone("Forest", player, ZoneType.Library);
        }
        final SpellAbility raw = card.getSpellAbilities().stream()
                .filter(s -> s.isAlternativeCost(AlternativeCost.Evoke)).findFirst().orElseThrow();
        final Player previous = player.getOpponents().getFirst();
        raw.setActivatingPlayer(previous);
        rule(AlternativeCost.Evoke, "AltCostVariant$ True | VariantDescription$ current player | VariantReduceMana$ 1");
        rule(AlternativeCost.Evoke, "AltCostAppend$ PayLife<2>");
        addCards("Island", 2, player);
        final List<SpellAbility> pool = card.getAllPossibleAbilities(player, false).stream()
                .filter(s -> s.isAlternativeCost(AlternativeCost.Evoke)).toList();
        final SpellAbility selected = derived(pool);
        assertSame(raw.getActivatingPlayer(), previous, "the template must not be rebound while constructing choices");
        assertSame(selected.getActivatingPlayer(), player);
        assertTrue(ComputerUtil.handlePlayingSpellAbility(player, selected, null));
        assertEquals(player.getLife(), 18);
        assertEquals(tapped(), 2L);
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Graveyard));
    }

    @Test(dataProvider = "players")
    public void faceDownSpellReceivesTheEffectsFreeCostBeforeCasting(final boolean human) {
        fresh(human);
        controller.choice = "base";
        final Card card = addCardToZone("Shivan Dragon", player, ZoneType.Hand);
        final SpellAbility permission = AbilityFactory.getAbility(
                "DB$ Play | Defined$ Self | WithoutManaCost$ True | CastFaceDown$ True", card);
        permission.setActivatingPlayer(player);
        AbilityUtils.resolve(permission);
        assertEquals(controller.casts.size(), 1);
        assertTrue(controller.casts.get(0).isCastFaceDown());
        assertNull(controller.casts.get(0).getAlternativeCost());
        assertTrue(controller.casts.get(0).getPayCosts().getTotalMana().isZero());
        resolve();
        final Card result = game.getCardState(card);
        assertTrue(result.isInZone(ZoneType.Battlefield));
        assertTrue(result.isFaceDown());
        assertEquals(result.getNetPower(), 2);
        assertEquals(result.getNetToughness(), 2);
        assertEquals(tapped(), 0L);
        assertEquals(player.getLife(), 20);
    }
}
