package forge.ai;

import com.google.common.collect.Lists;
import forge.ai.simulation.GameSimulator;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.card.GamePieceType;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardFactory;
import forge.game.card.CounterEnumType;
import forge.game.cost.Cost;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseType;
import forge.game.player.PlaySpellAbility;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.AlternativeCost;
import forge.game.spellability.ResonanceHelper;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.testng.Assert.*;

public class ResonanceCastLifecycleTest extends AITest {
    @DataProvider
    public Object[][] aenyrDonors() {
        return new Object[][] {
                {"Evanescing Chord"}, {"Inspiring March"}, {"Prismatic Harmony"}, {"Diminuendo"},
                {"Ethereal Chord"}, {"Serenade of the Mists"}, {"Sonata of Somnolence"}, {"Symphonic Harmony"},
                {"Chant of the Damned"}, {"Hymn of the Lost"}, {"Nightmarish Chord"},
                {"Deafening Ballad"}, {"Fiery Bolero"}, {"Passionate Anthem"}, {"Sparkling Chord"},
                {"Aria of the Spider"}, {"Awakening Melody"}, {"Flourishing Chord"}
        };
    }

    @Test(dataProvider = "aenyrDonors")
    public void preservesAenyrDonorGraph(String name) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card donor = pending(ai, name);
        SpellAbility original = AbilityUtils.getBasicSpellsFromPlayEffect(donor, ai).get(0);
        SpellAbility recipient = spell(ai, "Nourish");
        try (ResonanceHelper.CastAttempt ignored = ResonanceHelper.prepareCast(game, ai, recipient)) {
            assertGraph(original, recipient.getSubAbility(), recipient.getHostCard());
            assertSame(ai.getPendingResonance().get(0), donor);
        }
        assertNull(recipient.getSubAbility());
    }

    private static void assertGraph(SpellAbility original, SpellAbility transferred, Card host) {
        if (original == null) {
            assertNull(transferred);
            return;
        }
        assertNotNull(transferred, original.toString());
        assertSame(transferred.getHostCard(), host);
        assertSame(transferred.getCardState().getCard(), host);
        assertEquals(transferred.getApi(), original.getApi());
        assertEquals(transferred.getMapParams(), original.getMapParams());
        original.getSVars().keySet().forEach(name ->
                assertEquals(transferred.getSVar(name), original.getSVar(name), name));
        assertEquals(transferred.getAdditionalAbilities().keySet(), original.getAdditionalAbilities().keySet());
        original.getAdditionalAbilities().forEach((key, child) ->
                assertGraph(child, transferred.getAdditionalAbility(key), host));
        assertEquals(transferred.getAdditionalAbilityLists().keySet(), original.getAdditionalAbilityLists().keySet());
        original.getAdditionalAbilityLists().forEach((key, children) -> {
            var actual = transferred.getAdditionalAbilityLists().get(key);
            assertEquals(actual.size(), children.size());
            for (int i = 0; i < children.size(); i++) {
                assertGraph(children.get(i), actual.get(i), host);
            }
        });
        assertGraph(original.getSubAbility(), transferred.getSubAbility(), host);
    }

    @DataProvider
    public Object[][] nestedAenyrDonors() {
        return new Object[][] {
                {"Evanescing Chord", ApiType.ChangeZone, true, false},
                {"Prismatic Harmony", ApiType.Pump, true, false},
                {"Sonata of Somnolence", ApiType.Tap, false, false},
                {"Passionate Anthem", ApiType.Untap, false, true},
                {"Awakening Melody", ApiType.Untap, true, true}
        };
    }

    @Test(dataProvider = "nestedAenyrDonors")
    public void resolvesAenyrNestedEffects(String donorName, ApiType rootApi, boolean own, boolean startsTapped) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Player controller = own ? ai : game.getPlayers().get(0);
        Card target = addCard("Awakening Melody".equals(donorName) ? "Mountain" : "Runeclaw Bear", controller);
        target.setTapped(startsTapped);
        addCards("Forest", 2, ai);
        Card donor = pending(ai, donorName);
        SpellAbility recipient = spell(ai, "Nourish");
        var choices = new PlayerControllerAi(game, ai, ai.getLobbyPlayer()) {
            @Override
            public boolean chooseTargetsFor(SpellAbility ability) {
                assertEquals(ability.getApi(), rootApi);
                assertTrue(ability.canTarget(target));
                ability.getTargets().add(target);
                return true;
            }

            @Override
            public String chooseProtectionType(SpellAbility ability, List<String> options) {
                return options.stream().filter("black"::equalsIgnoreCase).findFirst().orElseThrow();
            }
        };
        ai.runWithController(() -> {
            assertTrue(cast(ai, recipient, false));
            assertTrue(game.getCardState(donor).isInZone(ZoneType.Graveyard));
            resolvePending(game);
            Card result = game.getCardState(target);
            switch (donorName) {
                case "Evanescing Chord" -> {
                    assertTrue(result.isInZone(ZoneType.Exile));
                    long exiledTimestamp = result.getGameTimestamp();
                    beginEndStep(game, ai);
                    Card returned = game.getCardState(target);
                    assertTrue(returned.isInZone(ZoneType.Battlefield));
                    assertSame(returned.getController(), ai);
                    assertNotEquals(returned.getGameTimestamp(), exiledTimestamp);
                }
                case "Prismatic Harmony" -> {
                    assertEquals(result.getNetPower(), 3);
                    assertEquals(result.getNetToughness(), 3);
                    assertTrue(result.hasKeyword("Protection from black"));
                }
                case "Sonata of Somnolence" -> {
                    assertTrue(result.isTapped());
                    assertTrue(result.hasKeyword("This card doesn't untap during your next untap step."));
                }
                case "Passionate Anthem" -> {
                    assertFalse(result.isTapped());
                    assertSame(result.getController(), ai);
                    assertTrue(result.hasKeyword(Keyword.HASTE));
                }
                case "Awakening Melody" -> {
                    assertFalse(result.isTapped());
                    assertTrue(result.isLand());
                    assertTrue(result.isCreature());
                    assertEquals(result.getCounters(CounterEnumType.P1P1), 5);
                    assertTrue(result.hasKeyword(Keyword.HASTE));
                }
                default -> fail("Missing resolution assertion for " + donorName);
            }
        }, choices);
    }

    @Test(dataProvider = "castPaths")
    public void delayedContributionsRememberTheirOwnTargets(boolean oneIsTheRecipient) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card bear = addCard("Runeclaw Bear", ai);
        Card elf = addCard("Llanowar Elves", ai);
        pending(ai, "Evanescing Chord");
        SpellAbility recipient;
        var targets = new ArrayDeque<Card>();
        if (oneIsTheRecipient) {
            addCard("Plains", ai);
            recipient = spell(ai, "Evanescing Chord");
            recipient.getTargets().add(bear);
        } else {
            addCards("Forest", 2, ai);
            recipient = spell(ai, "Nourish");
            pending(ai, "Evanescing Chord");
            targets.add(bear);
        }
        targets.add(elf);
        var choices = new PlayerControllerAi(game, ai, ai.getLobbyPlayer()) {
            @Override
            public boolean chooseTargetsFor(SpellAbility ability) {
                ability.getTargets().add(targets.removeFirst());
                return true;
            }
        };
        ai.runWithController(() -> assertTrue(cast(ai, recipient, false)), choices);
        resolvePending(game);
        assertTrue(game.getCardState(bear).isInZone(ZoneType.Exile));
        assertTrue(game.getCardState(elf).isInZone(ZoneType.Exile));
        beginEndStep(game, ai);
        assertTrue(game.getCardState(bear).isInZone(ZoneType.Battlefield));
        assertTrue(game.getCardState(elf).isInZone(ZoneType.Battlefield));
    }

    @Test
    public void delayedBranchUsesDonorSVarAndRecipientAsHost() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card bear = addCard("Runeclaw Bear", ai);
        Card donor = fromScript(ai, ZoneType.Exile, "Name:Resonance donor with branch", "ManaCost:U", "Types:Instant",
                "A:SP$ Branch | BranchConditionSVar$ Amount | TrueSubAbility$ DBChoice | FalseSubAbility$ DBGrowth",
                "SVar:Amount:Count$Valid Creature.YouCtrl",
                "SVar:DBChoice:DB$ GenericChoice | Defined$ You | Choices$ DBDelay | AtRandom$ True",
                "SVar:DBDelay:DB$ DelayedTrigger | Mode$ Phase | Phase$ End of Turn | Execute$ DBGrowth",
                "SVar:DBGrowth:DB$ GainLife | Defined$ You | LifeAmount$ Amount", "Oracle: ");
        ai.addPendingResonance(donor);
        addCard("Forest", ai);
        SpellAbility recipient = fromScript(ai, ZoneType.Hand, "Name:Resonance recipient with branch", "ManaCost:G",
                "Types:Instant", "A:SP$ GainLife | Defined$ You | LifeAmount$ 6", "SVar:Amount:0",
                "SVar:DBGrowth:DB$ GainLife | Defined$ You | LifeAmount$ 21", "Oracle: ").getFirstSpellAbility();
        recipient.setActivatingPlayer(ai);
        assertTrue(cast(ai, recipient, false));
        SpellAbility onStack = game.getStack().peekAbility();
        SpellAbility branch = onStack.getSubAbility();
        assertEquals(branch.getSVar("Amount"), "Count$Valid Creature.YouCtrl");
        var choices = branch.getAdditionalAbility("TrueSubAbility").getAdditionalAbilityList("Choices");
        assertEquals(choices.size(), 1);
        assertSame(choices.get(0).getAdditionalAbility("Execute").getHostCard(), onStack.getHostCard());
        resolvePending(game);
        assertEquals(ai.getLife(), 26, "The selected branch must wait for the end step");
        addCard("Runeclaw Bear", ai);
        assertTrue(bear.isInZone(ZoneType.Battlefield));
        beginEndStep(game, ai);
        assertEquals(ai.getLife(), 28, "The delayed effect must evaluate the donor's definition at resolution");
    }

    @Test
    public void voiceReturnsAndDiscountsTheDonorBeforeResonanceTriggersVirtuoso() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card chord = addCardToZone("Ethereal Chord", ai, ZoneType.Graveyard);
        Card ordinary = addCardToZone("Nourish", ai, ZoneType.Graveyard);
        addCards("Island", 3, ai);
        addCard("Lifesong Flutist", ai);
        fillLibrary(ai, 8);
        assertTrue(cast(ai, spell(ai, "Voice of Lost Songs"), false));
        resolvePending(game);
        Card returned = game.getCardState(chord);
        assertTrue(returned.isInZone(ZoneType.Hand));
        assertTrue(game.getCardState(ordinary).isInZone(ZoneType.Graveyard));
        assertEquals(ai.getLife(), 22, "Voice itself is a multicolored spell");
        addCards("Island", 2, ai);
        SpellAbility alternate = returned.getSpellAbilities().stream()
                .filter(sa -> sa.getAlternativeCost() == AlternativeCost.Resonance).findFirst().orElseThrow().copy(ai);
        assertTrue(cast(ai, alternate, false));
        assertEquals(alternate.getTotalManaSpent(), 2);
        resolvePending(game);
        assertEquals(ai.getPendingResonance().size(), 1);
        assertEquals(ai.getLife(), 22, "The blue donor has not triggered Virtuoso");
        addCards("Forest", 2, ai);
        assertTrue(cast(ai, spell(ai, "Nourish"), false));
        resolvePending(game);
        assertEquals(ai.getLife(), 30, "Nourish gains six life and its added blue triggers Virtuoso");
        assertTrue(ai.getPendingResonance().isEmpty());
    }

    private static Card fromScript(Player owner, ZoneType zone, String... script) {
        PaperCard paper = new PaperCard(CardRules.fromScript(List.of(script)), "AENR", CardRarity.Common);
        Card card = CardFactory.getCard(paper, owner, owner.getGame());
        card.setGameTimestamp(owner.getGame().getNextTimestamp());
        owner.getZone(zone).add(card);
        return card;
    }

    private static void beginEndStep(Game game, Player player) {
        game.getPhaseHandler().devModeSet(PhaseType.END_OF_TURN, player);
        game.getTriggerHandler().runTrigger(TriggerType.Phase, AbilityKey.mapFromPlayer(player), false);
        resolvePending(game);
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

    @DataProvider
    public Object[][] castPaths() {
        return new Object[][] {{false}, {true}};
    }

    @Test(dataProvider = "castPaths")
    public void addedDamagePreservesTheMainTargetAndX(boolean playStack) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        Card pending = pending(ai, "Fiery Bolero");
        addCard("Mountain", ai);
        SpellAbility spell = spell(ai, "Lightning Bolt");
        spell.getTargets().add(opponent);
        spell.setXManaCostPaid(4);

        assertTrue(cast(ai, spell, playStack));
        SpellAbility played = game.getStack().peekAbility();
        assertSame(played.getTargets().getFirstTargetedPlayer(), opponent);
        assertEquals(played.getXManaCostPaid(), Integer.valueOf(4));
        assertNotNull(played.getSubAbility());
        assertSame(played.getSubAbility().getTargets().getFirstTargetedPlayer(), opponent);
        assertTrue(ai.getPendingResonance().isEmpty());
        assertTrue(game.getCardState(pending).isInZone(ZoneType.Graveyard));
        game.getStack().resolveStack();
        assertEquals(opponent.getLife(), 14);
    }

    @Test(dataProvider = "castPaths")
    public void invalidMainTargetsDoNotSpendPendingOrManaAndCanBeRetried(boolean playStack) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        Card pending = pending(ai, "Fiery Bolero");
        Card mountain = addCard("Mountain", ai);
        SpellAbility spell = spell(ai, "Lightning Bolt");

        assertFalse(cast(ai, spell, playStack));
        assertTrue(game.getStack().isEmpty());
        assertFalse(mountain.isTapped());
        assertEquals(ai.getPendingResonance().size(), 1);
        assertTrue(pending.isInZone(ZoneType.Exile));
        assertNull(spell.getSubAbility());
        assertTrue(spell.getHostCard().isInZone(ZoneType.Hand));

        spell.getTargets().add(opponent);
        assertTrue(cast(ai, spell, playStack));
        assertNull(game.getStack().peekAbility().getSubAbility().getSubAbility(), "Retry must merge once");
        game.getStack().resolveStack();
        assertEquals(opponent.getLife(), 14);
        assertTrue(ai.getPendingResonance().isEmpty());
    }

    @Test(dataProvider = "castPaths")
    public void failedPaymentAndReusedAbilityDoNotDuplicateEffects(boolean playStack) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        fillLibrary(ai, 8);
        Card pending = pending(ai, "Ethereal Chord");
        SpellAbility spell = spell(ai, "Nourish");
        Card firstForest = addCard("Forest", ai);
        assertFalse(cast(ai, spell, playStack));
        assertNull(spell.getSubAbility());
        assertEquals(ai.getPendingResonance().size(), 1);
        assertTrue(pending.isInZone(ZoneType.Exile));
        assertTrue(spell.getHostCard().isInZone(ZoneType.Hand));
        assertFalse(firstForest.isTapped(), "Partial mana payment must be refunded");

        addCard("Forest", ai);
        assertTrue(cast(ai, spell, playStack));
        game.getStack().resolveStack();
        assertEquals(ai.getLife(), 26);
        assertEquals(ai.getCardsIn(ZoneType.Library).size(), 7);
        assertTrue(ai.getPendingResonance().isEmpty());

        // Reuse the same SA, rather than a freshly generated ability, for another real cast.
        Card returned = game.getAction().moveToHand(game.getCardState(spell.getHostCard()), null);
        spell.setHostCard(returned);
        addCards("Forest", 2, ai);
        assertTrue(cast(ai, spell, playStack));
        assertNull(game.getStack().peekAbility().getSubAbility());
        game.getStack().resolveStack();
        assertEquals(ai.getLife(), 32);
        assertEquals(ai.getCardsIn(ZoneType.Library).size(), 7, "Committed effects must not replay");
    }

    @Test(dataProvider = "castPaths")
    public void unusableOptionalTargetsDoNotPreventTheMainSpell(boolean playStack) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card pending = pending(ai, "Nightmarish Chord");
        addCards("Forest", 2, ai);
        SpellAbility spell = spell(ai, "Nourish");

        assertTrue(cast(ai, spell, playStack));
        assertNull(game.getStack().peekAbility().getSubAbility());
        assertTrue(ai.getPendingResonance().isEmpty());
        game.getStack().resolveStack();
        assertEquals(ai.getLife(), 26);
        assertTrue(game.getCardState(pending).isInZone(ZoneType.Graveyard));
    }

    @Test(dataProvider = "castPaths")
    public void multiplePendingSourcesCanBeAcceptedOrDeclinedIndependently(boolean playStack) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        fillLibrary(ai, 8);
        Card draw = pending(ai, "Ethereal Chord");
        Card damage = pending(ai, "Fiery Bolero");
        addCards("Forest", 2, ai);
        SpellAbility spell = spell(ai, "Nourish");
        PlayerControllerAi controller = new PlayerControllerAi(game, ai, ai.getLobbyPlayer()) {
            @Override
            public boolean confirmAction(SpellAbility sa, PlayerActionConfirmMode mode, String message,
                    List<String> options, Card cardToShow, Map<String, Object> params) {
                return cardToShow != damage;
            }
        };

        ai.runWithController(() -> {
            assertTrue(cast(ai, spell, playStack));
            SpellAbility played = game.getStack().peekAbility();
            assertNotNull(played.getSubAbility());
            assertNull(played.getSubAbility().getSubAbility());
            assertTrue(played.getHostCard().getColor().hasBlue());
            assertFalse(played.getHostCard().getColor().hasRed());
            assertTrue(ai.getPendingResonance().isEmpty());
            game.getStack().resolveStack();
        }, controller);
        assertEquals(ai.getCardsIn(ZoneType.Library).size(), 7);
        assertEquals(ai.getLife(), 26);
        assertEquals(game.getPlayers().get(0).getLife(), 20);
        assertTrue(game.getCardState(draw).isInZone(ZoneType.Graveyard));
        assertTrue(game.getCardState(damage).isInZone(ZoneType.Graveyard));
    }

    @Test(dataProvider = "castPaths")
    public void monteCarloChoosesAddedTargetsOnlyInTheCopiedGame(boolean snapshot) {
        Game game = initAndCreateGame();
        game.EXPERIMENTAL_RESTORE_SNAPSHOT = snapshot;
        Player ai = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        Card pending = pending(ai, "Fiery Bolero");
        Card mountain = addCard("Mountain", ai);
        SpellAbility spell = spell(ai, "Lightning Bolt");
        spell.getTargets().add(opponent);
        GameSimulator simulator = new GameSimulator(game, ai);
        Game simulation = simulator.getSimulatedGameState();
        Player copiedAi = simulator.getSimulatedAiPlayer();
        Player copiedOpponent = copiedAi.getOpponents().get(0);
        Card copiedPending = copiedAi.getPendingResonance().get(0);

        assertTrue(simulator.applySpellAbility(spell, false));
        SpellAbility played = simulation.getStack().peekAbility();
        assertSame(played.getTargets().getFirstTargetedPlayer(), copiedOpponent);
        assertSame(played.getSubAbility().getTargets().getFirstTargetedPlayer(), copiedOpponent);
        GameSimulator.resolveStack(simulation, copiedOpponent);
        assertEquals(copiedOpponent.getLife(), 14);
        assertTrue(copiedAi.getPendingResonance().isEmpty());
        assertTrue(simulation.getCardState(copiedPending).isInZone(ZoneType.Graveyard));
        assertEquals(opponent.getLife(), 20);
        assertFalse(mountain.isTapped());
        assertSame(ai.getPendingResonance().get(0), pending);
        assertTrue(pending.isInZone(ZoneType.Exile));
        assertTrue(spell.getHostCard().isInZone(ZoneType.Hand));
        assertNull(spell.getSubAbility());
        assertSame(spell.getTargets().getFirstTargetedPlayer(), opponent);
    }

    @Test
    public void humanCastPathStillMergesAndRollsBackOnlyItsOwnEffects() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        fillLibrary(ai, 8);
        Card pending = pending(ai, "Ethereal Chord");
        SpellAbility spell = spell(ai, "Nourish");
        AbilitySub original = (AbilitySub) AbilityFactory.getAbility(
                "DB$ GainLife | Defined$ You | LifeAmount$ 1", spell.getHostCard());
        spell.appendSubAbility(original);
        spell.setActivatingPlayer(ai);

        assertFalse(new PlaySpellAbility(ai.getController(), spell).playAbility(true, false, false));
        assertSame(spell.getSubAbility(), original);
        assertNull(original.getSubAbility());
        assertEquals(ai.getPendingResonance().size(), 1);
        assertTrue(pending.isInZone(ZoneType.Exile));
        addCards("Forest", 2, ai);
        assertTrue(new PlaySpellAbility(ai.getController(), spell).playAbility(true, false, false));
        game.getStack().resolveStack();
        assertEquals(ai.getLife(), 27);
        assertEquals(ai.getCardsIn(ZoneType.Library).size(), 7);
        assertTrue(ai.getPendingResonance().isEmpty());
    }

    @Test
    public void aNonSpellAbilityDoesNotConsumePending() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card pending = pending(ai, "Ethereal Chord");
        Card source = addCard("Forest", ai);
        SpellAbility ability = AbilityFactory.getAbility("AB$ GainLife | Cost$ 0 | Defined$ You | LifeAmount$ 1", source);
        assertTrue(cast(ai, ability, false));
        game.getStack().resolveStack();
        assertEquals(ai.getLife(), 21);
        assertSame(ai.getPendingResonance().get(0), pending);
        assertTrue(pending.isInZone(ZoneType.Exile));
    }

    @Test(dataProvider = "castPaths")
    public void spliceAndResonanceBothResolve(boolean humanPath) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        fillLibrary(ai, 8);
        pending(ai, "Ethereal Chord");
        addCard("Island", ai);
        addCards("Mountain", 2, ai);
        SpellAbility spell = spell(ai, "Reach Through Mists");
        // The test selects this cast for its spliced effect, independently of draw timing heuristics.
        spell.putParam("AILogic", "PlayForSub");
        spell.getOriginalMapParams().put("AILogic", "PlayForSub");
        Card ray = addCardToZone("Glacial Ray", ai, ZoneType.Hand);
        ai.runWithController(() -> {
            if (humanPath) {
                assertTrue(new PlaySpellAbility(ai.getController(), spell).playAbility(true, false, false));
            } else {
                SpellAbility preview = spell.copy();
                AbilityUtils.addSpliceEffect(preview, ray);
                assertEquals(((PlayerControllerAi) ai.getController()).getAi().canPlaySa(preview),
                        AiPlayDecision.WillPlay, "The selected Splice fixture must pass the existing AI recheck");
                assertTrue(cast(ai, spell, false));
            }
            game.getStack().resolveStack();
        }, spliceController(ai, ray));
        assertEquals(ai.getCardsIn(ZoneType.Library).size(), 6);
        assertEquals(game.getPlayers().get(0).getLife(), 18, "Splice damage must still resolve");
        assertTrue(ray.isInZone(ZoneType.Hand));
        assertTrue(ai.getPendingResonance().isEmpty());
    }

    @DataProvider
    public Object[][] goryoSplicePaths() {
        return new Object[][] {{true, false}, {true, true}, {false, false}, {false, true}};
    }

    @Test(dataProvider = "goryoSplicePaths")
    public void goryosVengeanceSpliceOnlyAnimatesItsOwnReturnedCreature(boolean humanPath, boolean transferChord) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card bear = addCard("Runeclaw Bear", ai);
        Card dragon = addCardToZone("Kokusho, the Evening Star", ai, ZoneType.Graveyard);
        fillLibrary(ai, 3);
        addCard("Island", ai);
        addCard("Swamp", ai);
        addCards("Forest", 2, ai);
        Card splice = addCardToZone("Goryo's Vengeance", ai, ZoneType.Hand);
        SpellAbility arcane = spell(ai, "Reach Through Mists");
        arcane.putParam("AILogic", "PlayForSub");
        arcane.getOriginalMapParams().put("AILogic", "PlayForSub");
        if (transferChord) {
            pending(ai, "Evanescing Chord");
        }
        var choices = new PlayerControllerAi(game, ai, ai.getLobbyPlayer()) {
            @Override
            public List<Card> chooseCardsForSplice(SpellAbility spell, List<Card> cards) {
                assertTrue(cards.contains(splice));
                return List.of(splice);
            }

            @Override
            public boolean chooseTargetsFor(SpellAbility part) {
                Card target = "Graveyard".equals(part.getParam("Origin")) ? dragon : bear;
                assertTrue(part.canTarget(target));
                part.getTargets().add(target);
                return true;
            }
        };
        game.copyLastState();
        ai.runWithController(() -> {
            if (humanPath) {
                assertTrue(new PlaySpellAbility(ai.getController(), arcane).playAbility(true, false, false));
            } else {
                assertTrue(cast(ai, arcane, false));
            }
            game.getStack().resolveStack();
        }, choices);
        assertTrue(game.getCardState(dragon).isInZone(ZoneType.Battlefield));
        assertTrue(game.getCardState(dragon).hasKeyword(Keyword.HASTE));
        assertEquals(game.getCardState(bear).getZone().getZoneType(),
                transferChord ? ZoneType.Exile : ZoneType.Battlefield);
        assertFalse(game.getCardState(bear).hasKeyword(Keyword.HASTE));
        beginEndStep(game, ai);
        assertTrue(game.getCardState(dragon).isInZone(ZoneType.Exile));
        assertTrue(game.getCardState(bear).isInZone(ZoneType.Battlefield));
    }

    @Test(dataProvider = "castPaths")
    public void nestedNativeEffectRetainsItsMemoryChangesWhenTheDonorExits(boolean earlyExit) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card bear = addCard("Runeclaw Bear", ai);
        addCards("Forest", 2, ai);
        Card donor = fromScript(ai, ZoneType.Exile, "Name:Resonance memory probe", "ManaCost:U", "Types:Instant",
                "A:SP$ GenericChoice | Defined$ You | ValidTgts$ Creature.YouCtrl | RememberTargets$ True | Choices$ DBLife",
                "SVar:DBLife:DB$ GainLife | Defined$ You | LifeAmount$ 1", "Oracle: ");
        ai.addPendingResonance(donor);
        SpellAbility recipient = fromScript(ai, ZoneType.Hand, "Name:Memory receiver", "ManaCost:G G",
                "Types:Instant", "A:SP$ GainLife | Defined$ You | LifeAmount$ 6",
                "SVar:DBNative:DB$ GainLife | Defined$ You | LifeAmount$ 0", "Oracle: ").getFirstSpellAbility().copy(ai);
        var choices = new PlayerControllerAi(game, ai, ai.getLobbyPlayer()) {
            @Override
            public boolean chooseTargetsFor(SpellAbility part) {
                part.getTargets().add(bear);
                return true;
            }

            @Override
            public List<SpellAbility> chooseSpellAbilitiesForEffect(List<SpellAbility> spells, SpellAbility part,
                    String title, int num, Map<String, Object> params) {
                Card host = part.getHostCard();
                if (part.hasParam("RememberTargets")) {
                    assertEquals(Lists.newArrayList(host.getRemembered()), List.of(bear));
                    var nested = AbilityFactory.getAbility(
                            "DB$ GenericChoice | Defined$ You | Choices$ DBNative", host);
                    nested.setActivatingPlayer(ai);
                    AbilityUtils.resolve(nested);
                    assertEquals(host.getFirstRemembered(), bear);
                } else {
                    assertEquals(host.getFirstRemembered(), "receiver");
                    host.addRemembered("native addition");
                    if (earlyExit) {
                        throw new IllegalStateException("exit from nested resolution");
                    }
                }
                return spells;
            }
        };
        ai.runWithController(() -> {
            assertTrue(cast(ai, recipient, false));
            Card host = game.getStack().peekAbility().getHostCard();
            host.addRemembered("receiver");
            if (earlyExit) {
                var failure = expectThrows(IllegalStateException.class, () -> resolvePending(game));
                assertEquals(failure.getMessage(), "exit from nested resolution");
            } else {
                resolvePending(game);
            }
            assertEquals(Lists.newArrayList(host.getRemembered()), List.of("receiver", "native addition"));
        }, choices);
        assertEquals(ai.getLife(), earlyExit ? 26 : 27);
    }

    @Test
    public void humanSpliceCopyDoesNotLeaveAnUncommittedMergeOnRetry() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        fillLibrary(ai, 8);
        Card pending = pending(ai, "Ethereal Chord");
        SpellAbility spell = spell(ai, "Reach Through Mists");
        Card ray = addCardToZone("Glacial Ray", ai, ZoneType.Hand);
        ai.runWithController(() -> {
            assertFalse(new PlaySpellAbility(ai.getController(), spell).playAbility(true, false, false));
            assertNull(spell.getSubAbility(), "The pre-Splice original must also be rolled back");
            assertTrue(pending.isInZone(ZoneType.Exile));
            assertEquals(ai.getPendingResonance().size(), 1);
            addCard("Island", ai);
            addCards("Mountain", 2, ai);
            assertTrue(new PlaySpellAbility(ai.getController(), spell).playAbility(true, false, false));
            game.getStack().resolveStack();
        }, spliceController(ai, ray));
        assertEquals(ai.getCardsIn(ZoneType.Library).size(), 6);
        assertEquals(game.getPlayers().get(0).getLife(), 18);
        assertTrue(ai.getPendingResonance().isEmpty());
    }

    @Test
    public void chosenModalEffectAndItsOriginalSubAbilitySurvive() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        fillLibrary(ai, 8);
        pending(ai, "Fiery Bolero");
        addCard("Plains", ai);
        addCard("Swamp", ai);
        addCard("Forest", ai);
        SpellAbility spell = spell(ai, "Abzan Charm");
        AbilitySub chosen = spell.getAdditionalAbilityList("Choices").stream()
                .filter(mode -> "Draw".equals(mode.getApi().toString())).findFirst().orElseThrow();
        spell.setChosenList(new ArrayList<>(List.of(chosen)));
        assertTrue(cast(ai, spell, false));
        assertEquals(game.getStack().peekAbility().getChosenList(), List.of(chosen));
        game.getStack().resolveStack();
        assertEquals(ai.getCardsIn(ZoneType.Library).size(), 6);
        assertEquals(ai.getLife(), 18, "The chosen draw mode's life loss must remain");
        assertEquals(game.getPlayers().get(0).getLife(), 17);
    }

    @Test
    public void actualXCostAndDamageAreNotRechosenForTheAddedEffect() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        pending(ai, "Fiery Bolero");
        addCards("Mountain", 4, ai);
        SpellAbility spell = spell(ai, "Fireball");
        spell.getTargets().add(opponent);
        spell.setXManaCostPaid(2);
        assertTrue(cast(ai, spell, false));
        assertEquals(game.getStack().peekAbility().getXManaCostPaid(), Integer.valueOf(2));
        // Fireball's existing surcharge also sees the target added by Resonance.
        assertEquals(game.getStack().peekAbility().getTotalManaSpent(), 4);
        game.getStack().resolveStack();
        assertEquals(opponent.getLife(), 15);
    }

    @Test
    public void additionalLifeCostIsStillPaid() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        fillLibrary(ai, 8);
        pending(ai, "Ethereal Chord");
        addCard("Forest", ai);
        SpellAbility spell = spell(ai, "Nourish");
        spell.setPayCosts(new Cost("G PayLife<2>", false));
        assertTrue(cast(ai, spell, false));
        assertEquals(ai.getLife(), 18);
        game.getStack().resolveStack();
        assertEquals(ai.getLife(), 24);
        assertEquals(ai.getCardsIn(ZoneType.Library).size(), 7);
    }

    @Test
    public void copiedSpellDoesNotConsumeNewPendingSources() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        Card pending = pending(ai, "Ethereal Chord");
        SpellAbility copy = spell(ai, "Lightning Bolt");
        copy.getHostCard().setGamePieceType(GamePieceType.COPIED_SPELL);
        copy.setCopied(true);
        copy.setPayCosts(Cost.Zero);
        copy.getTargets().add(opponent);
        assertTrue(cast(ai, copy, false));
        assertNull(game.getStack().peekAbility().getSubAbility());
        game.getStack().resolveStack();
        assertEquals(opponent.getLife(), 17);
        assertSame(ai.getPendingResonance().get(0), pending);
        assertTrue(pending.isInZone(ZoneType.Exile));
    }

    @Test(dataProvider = "castPaths")
    public void aNestedCastMergesOnceWithoutUnfreezingItsCaller(boolean playStack) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        pending(ai, "Fiery Bolero");
        Card source = addCard("Mountain", ai);
        SpellAbility outer = AbilityFactory.getAbility(
                "AB$ GainLife | Cost$ 0 | Defined$ You | LifeAmount$ 1", source);
        SpellAbility spell = spell(ai, "Lightning Bolt");
        spell.getTargets().add(opponent);
        game.getStack().freezeStack(outer);
        assertTrue(cast(ai, spell, playStack));
        assertTrue(game.getStack().isFrozen());
        assertSame(game.getStack().peekAbility(), spell);
        assertTrue(ai.getPendingResonance().isEmpty());
        game.getStack().unfreezeStack();
        assertEquals(game.getStack().size(), 1);
        game.getStack().resolveStack();
        assertEquals(opponent.getLife(), 14);
    }

    @Test(dataProvider = "castPaths")
    public void rejectedNestedCastDoesNotClearItsCallersFrozenStack(boolean playStack) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card pending = pending(ai, "Fiery Bolero");
        Card source = addCard("Mountain", ai);
        SpellAbility outer = AbilityFactory.getAbility(
                "AB$ GainLife | Cost$ 0 | Defined$ You | LifeAmount$ 1", source);
        game.getStack().freezeStack(outer);
        SpellAbility spell = spell(ai, "Lightning Bolt");
        assertFalse(cast(ai, spell, playStack));
        assertTrue(game.getStack().isFrozen());
        assertTrue(game.getStack().isEmpty());
        assertEquals(ai.getPendingResonance().size(), 1);
        assertTrue(pending.isInZone(ZoneType.Exile));
        assertNull(spell.getSubAbility());
        game.getStack().unfreezeStack();
    }

    private PlayerControllerAi spliceController(Player ai, Card ray) {
        return new PlayerControllerAi(ai.getGame(), ai, ai.getLobbyPlayer()) {
            @Override
            public List<Card> chooseCardsForSplice(SpellAbility sa, List<Card> cards) {
                return List.of(ray);
            }
        };
    }

    private Card pending(Player player, String name) {
        Card card = addCardToZone(name, player, ZoneType.Exile);
        player.addPendingResonance(card);
        return card;
    }

    private SpellAbility spell(Player player, String name) {
        SpellAbility spell = addCardToZone(name, player, ZoneType.Hand).getFirstSpellAbility();
        spell.setActivatingPlayer(player);
        return spell;
    }

    private boolean cast(Player ai, SpellAbility spell, boolean playStack) {
        Game game = ai.getGame();
        game.copyLastState();
        game.getAction().checkStateEffects(true);
        return playStack ? ComputerUtil.playStack(spell, ai, game)
                : ComputerUtil.handlePlayingSpellAbility(ai, spell, null);
    }
}
