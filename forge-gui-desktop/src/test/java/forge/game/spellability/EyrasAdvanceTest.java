package forge.game.spellability;

import java.util.ArrayList;
import java.util.List;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.PlayerControllerAi;
import forge.ai.MadnessAi;
import forge.ai.simulation.GameCopier;
import forge.ai.simulation.GameSimulator;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.card.CardStateName;
import forge.card.mana.ManaCost;
import forge.game.Game;
import forge.game.GameSnapshot;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordWithCostInterface;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlaySpellAbility;
import forge.game.replacement.ReplacementEffect;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import forge.util.ITriggerEvent;

import static org.testng.Assert.*;

/** Exercises the real hand grant, discard replacement, trigger, casting menu and payment. */
public class EyrasAdvanceTest extends AITest {
    private Game game;
    private Player player;
    private Controller controller;
    private int serial;

    private final class Controller extends PlayerControllerAi {
        private final boolean human;
        private String replacement;
        private boolean derived;
        private boolean decline;
        private CardStateName face;
        private boolean kicker;
        private Integer announcedX;
        private int replacementMenus;
        private int replacementIndex;
        private final List<SpellAbility> casts = new ArrayList<>();
        private final List<List<SpellAbility>> menus = new ArrayList<>();

        private Controller(final boolean human) {
            super(EyrasAdvanceTest.this.game, EyrasAdvanceTest.this.player,
                    EyrasAdvanceTest.this.player.getLobbyPlayer());
            this.human = human;
        }

        @Override
        public ReplacementEffect chooseSingleReplacementEffect(final List<ReplacementEffect> options) {
            if (options.size() > 1) {
                replacementMenus++;
            }
            if ("library".equals(replacement)) {
                return options.stream().filter(r -> "test library".equals(r.getParam("Description")))
                        .findFirst().orElseThrow();
            }
            if (replacement != null) {
                return options.stream().filter(r -> r.getKeyword() != null
                        && r.getKeyword().getOriginal().equals(replacement)).skip(replacementIndex).findFirst().orElseThrow();
            }
            return super.chooseSingleReplacementEffect(options);
        }

        @Override
        public SpellAbility getAbilityToPlay(final Card host, final List<SpellAbility> options, final ITriggerEvent event) {
            menus.add(new ArrayList<>(options));
            if (decline) {
                return null;
            }
            return options.stream().filter(s -> AlternativeCostVariantBuilder.isDerivedVariant(s) == derived)
                    .filter(s -> face == null || s.getCardStateName() == face)
                    .findFirst().orElse(null);
        }

        @Override
        public boolean playSaFromPlayEffect(final SpellAbility sa) {
            final boolean result = human ? PlaySpellAbility.playSpellAbility(this, player, sa)
                    : super.playSaFromPlayEffect(sa);
            if (result) {
                casts.add(sa);
            }
            return result;
        }

        @Override
        public List<OptionalCostValue> chooseOptionalCosts(final SpellAbility spell, final List<OptionalCostValue> costs) {
            return kicker ? costs : List.of();
        }

        @Override
        public Integer announceRequirements(final SpellAbility spell, final int min, final int max, final String name) {
            return announcedX != null && "X".equals(name) ? announcedX : super.announceRequirements(spell, min, max, name);
        }
    }

    private void fresh(final boolean human) {
        game = initAndCreateGame();
        player = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, player);
        controller = new Controller(human);
        player.dangerouslySetController(controller);
        controller.getAi().setUseSimulation(null);
    }

    private Card fixture(final ZoneType zone, final String... extra) {
        final List<String> script = new ArrayList<>(List.of("Name:Eyra fixture " + ++serial,
                "ManaCost:4 B", "Types:Creature", "PT:2/2", "Oracle:Test fixture."));
        script.addAll(List.of(extra));
        final Card card = Card.fromPaperCard(new PaperCard(CardRules.fromScript(script), "TEST", CardRarity.Common), player);
        card.setGameTimestamp(game.getNextTimestamp());
        player.getZone(zone).add(card);
        return card;
    }

    private Card grant() {
        final Card eyra = game.getAction().moveToStack(addCardToZone("Eyra's Advance", player, ZoneType.Hand), null);
        assertEquals(eyra.getName(), "Eyra's Advance");
        final SpellAbility sa = eyra.getFirstSpellAbility();
        sa.setActivatingPlayer(player);
        AbilityUtils.resolve(sa);
        game.getAction().moveToGraveyard(eyra, sa);
        game.getAction().checkStaticAbilities();
        return eyra;
    }

    private void resolve() {
        game.getStack().addAllTriggeredAbilitiesToStack();
        GameSimulator.resolveStack(game, player.getOpponents().getFirst());
    }

    private long tapped() {
        return player.getLandsInPlay().stream().filter(Card::isTapped).count();
    }

    @DataProvider
    public Object[][] definitions() {
        return new Object[][] {{"4 B R", 2, "2 B R"}, {"1 U", 2, "U"}, {"0", 2, "0"},
                {"X R", 2, "X R"}, {"X X 3 G", 2, "X X 1 G"}, {"3 C S W/U B/P 2/R", 2, "1 C S W/U B/P 2/R"},
                {"2/R 2/R", 2, "2/R 2/R"}, {"4 B", 0, "4 B"}, {"4 B", 10, "B"}};
    }

    @Test(dataProvider = "definitions")
    public void initialReductionPreservesSymbols(final String original, final int reduction, final String expected) {
        final ManaCost source = new ManaCost(original);
        assertEquals(AlternativeCostDefinition.reduceGeneric(source, reduction), new ManaCost(expected));
        assertEquals(source, new ManaCost(original));
    }

    @Test
    public void missingManaCostIsNotZero() {
        assertTrue(AlternativeCostDefinition.reduceGeneric(ManaCost.NO_COST, 2).isNoCost());
        assertFalse(AlternativeCostDefinition.reduceGeneric(ManaCost.ZERO, 2).isNoCost());
        assertThrows(IllegalArgumentException.class, () -> AlternativeCostDefinition.reduceGeneric(ManaCost.ONE, -1));
    }

    @DataProvider
    public Object[][] grants() {
        return new Object[][] {{false, 3, false}, {true, 3, false}, {false, 2, false},
                {true, 2, false}, {true, 3, true}, {false, 3, true}};
    }

    @Test(dataProvider = "grants")
    public void handGrantActuallyCastsAndPays(final boolean human, final int mana, final boolean decline) {
        fresh(human);
        final Card card = fixture(ZoneType.Hand);
        addCards("Swamp", mana, player);
        grant();
        final KeywordWithCostInterface madness = (KeywordWithCostInterface) card.getKeywords(Keyword.MADNESS).iterator().next();
        assertEquals(madness.getCost().getTotalMana(), new ManaCost("2 B"));
        assertTrue(madness.getTitle().contains("2"));
        controller.decline = decline;
        player.discard(card, null, true, AbilityKey.newMap());
        assertTrue(game.getCardState(card).isInZone(ZoneType.Exile));
        resolve();
        final boolean cast = mana == 3 && !decline;
        assertTrue(game.getCardState(card).isInZone(cast ? ZoneType.Battlefield : ZoneType.Graveyard));
        assertEquals(tapped(), cast ? 3L : 0L);
        assertEquals(controller.casts.size(), cast ? 1 : 0);
    }

    @Test
    public void handMembershipAndIncarnationAreFixedAtResolution() {
        fresh(false);
        final Card original = fixture(ZoneType.Hand);
        final Card other = fixture(ZoneType.Library);
        grant();
        assertTrue(original.hasKeyword(Keyword.MADNESS));
        final Card drawn = game.getAction().moveToHand(other, null);
        game.getAction().checkStaticAbilities();
        assertFalse(drawn.hasKeyword(Keyword.MADNESS));
        final Card exiled = game.getAction().exile(original, null, null);
        final Card returned = game.getAction().moveToHand(exiled, null);
        game.getAction().checkStaticAbilities();
        assertFalse(returned.hasKeyword(Keyword.MADNESS));
        player.discard(returned, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(returned).isInZone(ZoneType.Graveyard));
        assertTrue(controller.casts.isEmpty());
    }

    @DataProvider
    public Object[][] instances() {
        return new Object[][] {{"Madness:1 B", 2, 0}, {"Madness:ManaCost:2", 3, 0},
                {"Madness:ManaCost:2", 3, 1}};
    }

    @Test(dataProvider = "instances")
    public void selectedInstanceAloneTriggers(final String selected, final int mana, final int index) {
        fresh(true);
        final Card card = fixture(ZoneType.Hand, "K:Madness:1 B");
        addCards("Swamp", 5, player);
        grant();
        grant();
        assertEquals(card.getKeywords(Keyword.MADNESS).size(), 3);
        controller.replacement = selected;
        controller.replacementIndex = index;
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Battlefield));
        assertEquals(controller.casts.size(), 1);
        assertEquals(tapped(), (long) mana);
    }

    @DataProvider
    public Object[][] shabriri() {
        return new Object[][] {{true, true}, {false, true}, {true, false}, {false, false}};
    }

    @Test(dataProvider = "shabriri")
    public void shabririVariantPaysAdditionalDiscardAfterInitialDefinition(final boolean human, final boolean enough) {
        fresh(human);
        addCard("Shabriri Chaos Incarnate", player);
        addCards("Swamp", 1, player);
        final Card card = fixture(ZoneType.Hand, "ManaCost:4 B R");
        final Card fodder = enough ? fixture(ZoneType.Hand, "SVar:DiscardMe:2") : null;
        grant();
        controller.derived = true;
        // The additional discard is a later card, so it cannot create an incidental second Madness cast.
        if (fodder != null) {
            final Card moved = game.getAction().exile(fodder, null, null);
            game.getAction().moveToHand(moved, null);
        }
        game.getAction().checkStaticAbilities();
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(card).isInZone(enough ? ZoneType.Battlefield : ZoneType.Graveyard));
        assertEquals(controller.casts.size(), enough ? 1 : 0);
        assertEquals(tapped(), enough ? 1L : 0L);
        if (enough) {
            assertTrue(game.getCardState(fodder).isInZone(ZoneType.Graveyard));
            assertTrue(controller.casts.get(0).isMadness());
            assertEquals(controller.casts.get(0).getPayCosts().getTotalMana(), new ManaCost("2 B R"));
        }
    }

    @DataProvider
    public Object[][] operations() {
        final List<Object[]> rows = new ArrayList<>();
        for (boolean human : List.of(false, true)) {
            for (boolean self : List.of(false, true)) {
                for (String variant : List.of("ReplaceCost", "ReplaceMana", "AppendCost", "ReduceMana", "RaiseMana")) {
                    for (String post : List.of("Replace", "ReplaceMana", "Append", "Reduce", "Raise", "Set")) {
                        rows.add(new Object[] {human, self, variant, post});
                    }
                }
            }
        }
        return rows.toArray(Object[][]::new);
    }

    @Test(dataProvider = "operations")
    public void dynamicDefinitionPrecedesVariantsAndPostsInActualPayment(final boolean human, final boolean self,
                                                                         final String variant, final String post) {
        fresh(human);
        final String variantValue = switch (variant) {
            case "ReplaceCost" -> "2 B PayLife<2>";
            case "ReplaceMana" -> "1 B";
            case "AppendCost" -> "1 PayLife<2> Discard<1/Card>";
            default -> "1";
        };
        final String postValue = switch (post) {
            case "Replace" -> "2 B PayLife<3>";
            case "ReplaceMana", "Set" -> "1 B";
            case "Append" -> "1 PayLife<2>";
            default -> "1";
        };
        final Card card = self ? fixture(ZoneType.Hand,
                "A:SP$ PermanentCreature | Cost$ 4 B | SelfAltCost$ Madness | SelfAltCostVariant$ True"
                        + " | VariantDescription$ self test | Variant" + variant + "$ " + variantValue
                        + " | SelfAltCost" + post + "$ " + postValue) : fixture(ZoneType.Hand);
        grant();
        final Card fodder = fixture(ZoneType.Hand, "SVar:DiscardMe:2");
        if (!self) {
            fixture(ZoneType.Battlefield, "S:Mode$ Continuous | EffectZone$ Battlefield | AltCost$ Madness"
                + " | ValidPlayer$ You | AltCostVariant$ True | VariantDescription$ test variant | Variant"
                + variant + "$ " + variantValue);
            fixture(ZoneType.Battlefield, "S:Mode$ Continuous | EffectZone$ Battlefield | AltCost$ Madness"
                + " | ValidPlayer$ You | AltCost" + post + "$ " + postValue);
        }
        addCards("Swamp", 8, player);
        controller.derived = true;
        game.getAction().checkStaticAbilities();
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        final int generic = variant.equals("ReplaceMana") ? 1 : variant.equals("AppendCost") ? 3 : 2;
        final int postGeneric = post.equals("Replace") ? 2 : post.equals("ReplaceMana") || post.equals("Set")
                ? 1 : post.equals("Append") ? generic + 1 : generic;
        final int variantDelta = variant.equals("ReduceMana") ? -1 : variant.equals("RaiseMana") ? 1 : 0;
        final int postDelta = post.equals("Reduce") ? -1 : post.equals("Raise") ? 1 : 0;
        final int initialLife = variant.equals("ReplaceCost") || variant.equals("AppendCost") ? 2 : 0;
        final int life = post.equals("Replace") ? 3 : post.equals("Append") ? initialLife + 2 : initialLife;
        assertTrue(game.getCardState(card).isInZone(ZoneType.Battlefield));
        assertEquals(tapped(), (long) Math.max(1, postGeneric + 1 + variantDelta + postDelta));
        assertEquals(player.getLife(), 20 - life);
        assertEquals(game.getCardState(fodder).isInZone(ZoneType.Graveyard),
                variant.equals("AppendCost") && !post.equals("Replace"));
        assertEquals(controller.casts.size(), 1);
    }

    @DataProvider
    public Object[][] expiry() {
        return new Object[][] {{false}, {true}};
    }

    @Test(dataProvider = "expiry")
    public void expiryDoesNotEraseAnAlreadyArisenMadnessTrigger(final boolean held) {
        fresh(true);
        final Card card = fixture(ZoneType.Hand);
        final Card unused = fixture(ZoneType.Hand);
        addCards("Swamp", 3, player);
        grant();
        game.getPhaseHandler().devModeSet(PhaseType.CLEANUP, player);
        if (held) {
            game.getStack().freezeStack(null);
        }
        player.discard(card, null, true, AbilityKey.newMap());
        game.getEndOfTurn().executeUntil();
        game.getAction().checkStaticAbilities();
        assertFalse(unused.hasKeyword(Keyword.MADNESS));
        if (held) {
            game.getStack().unfreezeStack();
            game.getTriggerHandler().runWaitingTriggers();
        }
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Battlefield));
        assertEquals(controller.casts.size(), 1);
        assertEquals(tapped(), 3L);
        player.discard(unused, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(unused).isInZone(ZoneType.Graveyard));
        assertEquals(controller.casts.size(), 1);
    }

    @DataProvider
    public Object[][] discards() {
        return new Object[][] {{false}, {true}};
    }

    @Test(dataProvider = "discards")
    public void discardedThroughEffectOrCostUsesTheNativeTriggerQueue(final boolean cost) {
        fresh(true);
        final Card card = fixture(ZoneType.Hand, "ManaCost:B");
        addCards("Swamp", 1, player);
        grant();
        final Card outlet = fixture(ZoneType.Battlefield, "A:AB$ GainLife | Cost$ Discard<1/Card>"
                + " | LifeAmount$ 1 | SpellDescription$ Test discard cost.");
        if (cost) {
            final SpellAbility ability = outlet.getSpellAbilities().stream().filter(SpellAbility::isActivatedAbility)
                    .findFirst().orElseThrow();
            ability.setActivatingPlayer(player);
            assertTrue(PlaySpellAbility.playSpellAbility(controller, player, ability));
        } else {
            final SpellAbility ability = AbilityFactory.getAbility("DB$ Discard | Defined$ You | Mode$ TgtChoose | NumCards$ 1", outlet);
            ability.setActivatingPlayer(player);
            AbilityUtils.resolve(ability);
        }
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Battlefield));
        assertEquals(tapped(), 1L);
        assertEquals(player.getLife(), cost ? 21 : 20);
    }

    @DataProvider
    public Object[][] nativeCards() {
        return new Object[][] {{"Kitchen Imp", "Swamp", 1, ZoneType.Battlefield},
                {"Shadowgrange Archfiend", "Swamp", 3, ZoneType.Battlefield},
                {"Fiery Temper", "Mountain", 1, ZoneType.Graveyard},
                {"Terminal Agony", "Swamp", 0, ZoneType.Graveyard}};
    }

    @Test(dataProvider = "nativeCards")
    public void nativeMadnessStillResolvesOrDeclines(final String name, final String land, final int mana,
                                                    final ZoneType destination) {
        fresh(false);
        final Card card = addCardToZone(name, player, ZoneType.Hand);
        addCards(land, mana, player);
        game.getAction().checkStaticAbilities();
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(card).isInZone(destination));
        assertEquals(tapped(), (long) mana);
        if (name.equals("Shadowgrange Archfiend")) {
            assertEquals(player.getLife(), 12);
        } else if (name.equals("Fiery Temper")) {
            assertEquals(player.getOpponents().getFirst().getLife(), 17);
        }
    }

    @DataProvider
    public Object[][] competingCosts() {
        return new Object[][] {{"U"}, {"B PayLife<25>"}, {"4 B"}};
    }

    @Test(dataProvider = "competingCosts")
    public void aiChoosesAnAffordableInstanceRatherThanTheFirst(final String printed) {
        fresh(false);
        final Card card = fixture(ZoneType.Hand, "ManaCost:3 B", "K:Madness:" + printed);
        addCards("Swamp", 2, player);
        grant();
        for (int i = 0; i < 4; i++) {
            final SpellAbility preview = MadnessAi.bestPlayable(player, card, null);
            assertNotNull(preview);
            assertEquals(preview.getPayCosts().getTotalMana(), new ManaCost("1 B"));
            assertEquals(tapped(), 0L);
            assertEquals(player.getLife(), 20);
            assertTrue(card.isInZone(ZoneType.Hand));
        }
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Battlefield));
        assertEquals(tapped(), 2L);
        assertEquals(player.getLife(), 20);
        assertEquals(controller.casts.size(), 1);
    }

    @Test
    public void additionalKickerDoesNotConsumeUnusedInitialReduction() {
        fresh(true);
        final Card card = fixture(ZoneType.Hand, "ManaCost:B", "K:Kicker:2");
        addCards("Swamp", 3, player);
        grant();
        controller.kicker = true;
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Battlefield), "zone=" + game.getCardState(card).getZone()
                + "; casts=" + controller.casts + "; menus=" + controller.menus + "; tapped=" + tapped());
        assertEquals(tapped(), 3L);
        assertTrue(game.getCardState(card).getCastSA().isKicked());
        assertEquals(game.getCardState(card).getCastSA().getPayCosts().getTotalMana(), new ManaCost("2 B"));
    }

    @Test
    public void zeroAndMissingCostsAreDifferentInTheActualDiscardChain() {
        fresh(true);
        final Card free = fixture(ZoneType.Hand, "ManaCost:0");
        final Card missing = addCardToZone("Ancestral Vision", player, ZoneType.Hand);
        grant();
        player.discard(free, null, true, AbilityKey.newMap());
        resolve();
        player.discard(missing, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(free).isInZone(ZoneType.Battlefield));
        assertTrue(game.getCardState(missing).isInZone(ZoneType.Graveyard));
        assertEquals(controller.casts.size(), 1);
        assertEquals(player.getCardsIn(ZoneType.Hand).size(), 0);
        assertEquals(tapped(), 0L);
    }

    @Test
    public void simultaneousDiscardCreatesOneCastPerAffectedCard() {
        fresh(true);
        final Card first = fixture(ZoneType.Hand, "ManaCost:B");
        final Card second = fixture(ZoneType.Hand, "ManaCost:B");
        addCards("Swamp", 2, player);
        grant();
        final SpellAbility discard = AbilityFactory.getAbility("DB$ Discard | Defined$ You | Mode$ Hand", first);
        discard.setActivatingPlayer(player);
        AbilityUtils.resolve(discard);
        resolve();
        assertTrue(game.getCardState(first).isInZone(ZoneType.Battlefield));
        assertTrue(game.getCardState(second).isInZone(ZoneType.Battlefield));
        assertEquals(controller.casts.size(), 2);
        assertEquals(tapped(), 2L);
    }

    @DataProvider
    public Object[][] faces() {
        return new Object[][] {{"Modal", CardStateName.Original, "Swamp", 3, ZoneType.Battlefield},
                {"Modal", CardStateName.Backside, "Mountain", 1, ZoneType.Battlefield},
                {"Adventure", CardStateName.Original, "Swamp", 3, ZoneType.Battlefield},
                {"Adventure", CardStateName.Secondary, "Mountain", 1, ZoneType.Exile},
                {"Split", CardStateName.LeftSplit, "Swamp", 3, ZoneType.Graveyard},
                {"Split", CardStateName.RightSplit, "Mountain", 1, ZoneType.Graveyard}};
    }

    @Test(dataProvider = "faces")
    public void initialCostUsesTheChosenSpellFace(final String mode, final CardStateName face,
                                                 final String land, final int mana, final ZoneType result) {
        fresh(true);
        final boolean split = mode.equals("Split");
        final Card card = fixture(ZoneType.Hand, "Types:" + (split ? "Instant" : "Creature"),
                split ? "A:SP$ GainLife | LifeAmount$ 2 | SpellDescription$ Gain 2 life." : "PT:2/2",
                "AlternateMode:" + mode, "ALTERNATE", "Name:Eyra alternate fixture " + ++serial,
                "ManaCost:1 R", "Types:" + (mode.equals("Modal") ? "Creature"
                        : mode.equals("Adventure") ? "Instant Adventure" : "Instant"),
                mode.equals("Modal") ? "PT:4/4"
                        : "A:SP$ GainLife | LifeAmount$ 3 | SpellDescription$ Gain 3 life.", "Oracle:Test alternate face.");
        addCards(land, mana, player);
        grant();
        controller.face = face;
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertEquals(controller.casts.size(), 1);
        assertEquals(controller.casts.get(0).getCardStateName(), face);
        assertEquals(controller.casts.get(0).getPayCosts().getTotalMana(),
                new ManaCost(face == CardStateName.Original || face == CardStateName.LeftSplit ? "2 B" : "R"));
        assertTrue(game.getCardState(card).isInZone(result));
        assertEquals(tapped(), (long) mana);
        if (split || mode.equals("Adventure") && face == CardStateName.Secondary) {
            assertEquals(player.getLife(), face == CardStateName.LeftSplit ? 22 : 23);
        }
    }

    @Test(dataProvider = "expiry")
    public void copiedGrantWorksOnlyOnTheCopiedHandAndExpiresIndependently(final boolean snapshot) {
        fresh(false);
        final Card card = fixture(ZoneType.Hand, "ManaCost:B");
        addCards("Swamp", 1, player);
        grant();
        final Game original = game;
        final Player originalPlayer = player;
        final Game copied = snapshot ? new GameSnapshot(game).makeCopy(null, false)
                : new GameCopier(game).withStack(false).makeCopy();
        game = copied;
        player = copied.getPlayer(originalPlayer.getId());
        controller = new Controller(true);
        player.dangerouslySetController(controller);
        controller.getAi().setUseSimulation(null);
        copied.getTriggerHandler().resetActiveTriggers();
        copied.getAction().checkStaticAbilities();
        final Card mapped = copied.findById(card.getId());
        assertTrue(mapped.hasKeyword(Keyword.MADNESS));
        player.discard(mapped, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(copied.getCardState(mapped).isInZone(ZoneType.Battlefield));
        assertEquals(tapped(), 1L);
        assertTrue(card.isInZone(ZoneType.Hand));
        assertTrue(originalPlayer.getLandsInPlay().stream().noneMatch(Card::isTapped));
        copied.getEndOfTurn().executeUntil();
        assertTrue(copied.getCardsIn(ZoneType.Command).isEmpty());
        assertFalse(original.getCardsIn(ZoneType.Command).isEmpty());
    }

    @Test
    public void actualEyraSpellPaysBlackRedAndThenGrantsMadness() {
        fresh(true);
        final Card card = fixture(ZoneType.Hand, "ManaCost:B");
        final Card eyra = addCardToZone("Eyra's Advance", player, ZoneType.Hand);
        addCards("Swamp", 2, player);
        addCards("Mountain", 1, player);
        final SpellAbility spell = eyra.getFirstSpellAbility();
        spell.setActivatingPlayer(player);
        assertTrue(PlaySpellAbility.playSpellAbility(controller, player, spell));
        assertEquals(tapped(), 2L);
        resolve();
        assertTrue(game.getCardState(eyra).isInZone(ZoneType.Graveyard));
        assertTrue(card.hasKeyword(Keyword.MADNESS));
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Battlefield));
        assertEquals(tapped(), 3L);
    }

    @Test
    public void gorgerGrantAndPrintedMadnessRemainIndependent() {
        fresh(true);
        addCard("Falkenrath Gorger", player);
        final Card card = fixture(ZoneType.Hand, "Types:Creature Vampire", "ManaCost:2 B", "K:Madness:B");
        addCards("Swamp", 3, player);
        game.getAction().checkStaticAbilities();
        controller.replacement = "Madness:ManaCost";
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Battlefield));
        assertEquals(tapped(), 3L);
        assertEquals(controller.casts.size(), 1);
    }

    @Test
    public void aiGrantHeuristicRequiresAnImmediatelyUsableOutlet() {
        fresh(false);
        final Card card = fixture(ZoneType.Hand, "ManaCost:3 B");
        final Card eyra = addCardToZone("Eyra's Advance", player, ZoneType.Hand);
        addCards("Swamp", 3, player);
        addCards("Mountain", 1, player);
        final SpellAbility spell = eyra.getFirstSpellAbility();
        spell.setActivatingPlayer(player);
        assertFalse(MadnessAi.shouldGrant(player, spell));
        addCard("Noose Constrictor", player);
        assertTrue(MadnessAi.shouldGrant(player, spell));
        assertFalse(card.hasKeyword(Keyword.MADNESS), "preview must not install the hypothetical keyword");
        assertEquals(tapped(), 0L);
        assertEquals(player.getCardsIn(ZoneType.Hand).size(), 2);
    }

    @DataProvider
    public Object[][] symbolicPayments() {
        return new Object[][] {{"C", "Wastes", 1, 0}, {"S", "Snow-Covered Swamp", 1, 0},
                {"B/R", "Swamp", 1, 0}, {"2/R", "Swamp", 2, 0}, {"B/P", "Swamp", 0, 2}};
    }

    @Test(dataProvider = "symbolicPayments")
    public void initialReductionDoesNotConsumeOtherSymbolsAtPayment(final String cost, final String land,
                                                                    final int mana, final int life) {
        fresh(true);
        final Card card = fixture(ZoneType.Hand, "ManaCost:" + cost);
        addCards(land, mana, player);
        grant();
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Battlefield));
        assertEquals(tapped(), (long) mana);
        assertEquals(player.getLife(), 20 - life);
    }

    @Test
    public void chosenXIsPaidAfterTheInitialReductionHasBeenClamped() {
        fresh(true);
        final Card card = fixture(ZoneType.Hand, "ManaCost:X B", "SVar:X:Count$xPaid");
        addCards("Swamp", 3, player);
        grant();
        controller.announcedX = 2;
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Battlefield));
        assertEquals(tapped(), 3L);
        assertEquals(controller.casts.get(0).getPayCosts().getTotalMana(), new ManaCost("X B"));
        assertEquals(controller.casts.get(0).getXManaCostPaid(), Integer.valueOf(2));
    }

    @DataProvider
    public Object[][] paymentModifiers() {
        return new Object[][] {{"Sphere of Resistance", "B", 2}, {"Jet Medallion", "4 B", 2},
                {"Trinisphere", "B", 3}};
    }

    @Test(dataProvider = "paymentModifiers")
    public void nativePaymentModifiersApplyAfterTheDefinition(final String modifier, final String printed, final int paid) {
        fresh(true);
        addCard(modifier, player);
        final Card card = fixture(ZoneType.Hand, "ManaCost:" + printed);
        addCards("Swamp", paid, player);
        grant();
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Battlefield));
        assertEquals(tapped(), (long) paid);
    }

    @Test
    public void nativeAvacynJudgmentPaysXAndDealsThatDamage() {
        fresh(true);
        final Card card = addCardToZone("Avacyn's Judgment", player, ZoneType.Hand);
        addCards("Mountain", 3, player);
        controller.announcedX = 2;
        game.getAction().checkStaticAbilities();
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Graveyard));
        assertEquals(controller.casts.size(), 1);
        assertEquals(tapped(), 3L);
        assertEquals(player.getOpponents().getFirst().getLife(), 18);
    }

    @Test
    public void noLegalTargetDeclinesWithoutSpendingResources() {
        fresh(false);
        final Card card = addCardToZone("Terminal Agony", player, ZoneType.Hand);
        addCards("Swamp", 3, player);
        addCards("Mountain", 1, player);
        grant();
        controller.replacement = "Madness:ManaCost:2";
        assertNull(MadnessAi.bestPlayable(player, card, null));
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Graveyard));
        assertEquals(tapped(), 0L);
        assertTrue(controller.casts.isEmpty());
    }

    @Test
    public void anotherChosenDiscardReplacementDoesNotCreateAMadnessTrigger() {
        fresh(true);
        final Card card = fixture(ZoneType.Hand, "ManaCost:B",
                "R:Event$ Moved | ActiveZones$ Hand | ValidCard$ Card.Self | Discard$ True"
                        + " | ReplaceWith$ ToLibrary | Description$ test library",
                "SVar:ToLibrary:DB$ ChangeZone | Defined$ ReplacedCard | Origin$ All | Destination$ Library");
        addCards("Swamp", 1, player);
        grant();
        controller.replacement = "library";
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(card).isInZone(ZoneType.Library));
        assertEquals(controller.replacementMenus, 1);
        assertTrue(controller.casts.isEmpty());
        assertEquals(tapped(), 0L);
    }

    @Test(dataProvider = "expiry")
    public void nativeMandatoryNonmanaCostSurvivesTheDynamicDefinition(final boolean enough) {
        fresh(true);
        final Card card = fixture(ZoneType.Hand, "A:SP$ PermanentCreature | Cost$ 4 B PayLife<3>");
        addCards("Swamp", 3, player);
        player.setLife(enough ? 20 : 2, null);
        grant();
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(card).isInZone(enough ? ZoneType.Battlefield : ZoneType.Graveyard));
        assertEquals(player.getLife(), enough ? 17 : 2);
        assertEquals(tapped(), enough ? 3L : 0L);
        assertEquals(controller.casts.size(), enough ? 1 : 0);
    }

    @Test(dataProvider = "expiry")
    public void aiPreviewUsesTheSameCastingTaxPolicyAsActualPlay(final boolean enough) {
        fresh(false);
        addCard("Nether Void", player);
        final Card card = fixture(ZoneType.Hand, "PT:6/6");
        addCards("Swamp", enough ? 6 : 3, player);
        grant();
        assertEquals(MadnessAi.bestPlayable(player, card, null) != null, enough);
        assertEquals(tapped(), 0L);
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(card).isInZone(enough ? ZoneType.Battlefield : ZoneType.Graveyard));
        assertEquals(tapped(), enough ? 6L : 0L);
    }

    @Test(dataProvider = "expiry")
    public void nativeTerminalAgonyPaysBothColorsAndDestroysItsTarget(final boolean human) {
        fresh(human);
        final Card victim = addCard("Serra Angel", player.getOpponents().getFirst());
        final Card card = addCardToZone("Terminal Agony", player, ZoneType.Hand);
        addCards("Swamp", 1, player);
        addCards("Mountain", 1, player);
        game.getAction().checkStaticAbilities();
        player.discard(card, null, true, AbilityKey.newMap());
        resolve();
        assertTrue(game.getCardState(victim).isInZone(ZoneType.Graveyard));
        assertTrue(game.getCardState(card).isInZone(ZoneType.Graveyard));
        assertEquals(tapped(), 2L);
        assertEquals(controller.casts.size(), 1);
    }
}
