package forge.game.ability.effects;

import forge.ImageKeys;
import forge.StaticData;
import forge.ai.AITest;
import forge.ai.ComputerUtil;
import forge.ai.LobbyPlayerAi;
import forge.ai.PlayerControllerAi;
import forge.ai.simulation.GameSimulator;
import forge.card.CardEdition;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.card.DeckHints;
import forge.card.GamePieceType;
import forge.card.MagicColor;
import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.GameRules;
import forge.game.GameSnapshot;
import forge.game.GameStage;
import forge.game.GameType;
import forge.game.Match;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.card.CounterEnumType;
import forge.game.mana.Mana;
import forge.game.phase.PhaseType;
import forge.game.player.DelayedReveal;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.player.RegisteredPlayer;
import forge.game.replacement.ReplacementHandler;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerHandler;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import forge.item.PaperToken;
import forge.player.LobbyPlayerHuman;
import forge.util.collect.FCollectionView;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.testng.Assert.*;

public class SubjugateEffectTest extends AITest {
    private static final String SCRIPT = "vicious_nightmare";
    private static final String NAME = "Vicious Nightmare";

    @Test
    public void reportsLibraryMovementIndependentlyOfAmount() {
        Game game = initAndCreateGame();
        Card host = addCard("Forest", game.getPlayers().get(0));
        for (int amount : new int[] {0, 3}) {
            SpellAbility sa = subjugate(host, amount);
            assertTrue(sa.getApi().getSpellEffect().movesCardToOrFromLibrary(sa));
        }
    }

    @Test
    public void subjugateInManaChainPreventsManaAbilityClassification() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        Card forest = addCard("Forest", player);
        SpellAbility mana = AbilityFactory.getAbility(
                "AB$ Mana | Cost$ T | Produced$ G | Amount$ 1", forest);
        mana.setActivatingPlayer(player);
        assertTrue(mana.isManaAbility(), "The standalone mana part is a mana ability");

        mana.setSubAbility((AbilitySub) subjugate(forest, 3));

        assertFalse(mana.isManaAbility(), "The whole chain moves cards into a library");
        assertFalse(forest.getManaAbilities().isEmpty());
        assertTrue(forest.getManaAbilities().get(0).isManaAbility(),
                "Forest's ordinary printed mana ability is unchanged");
    }

    // A minimal in-memory fixture keeps the regression independent of user folders.
    // An installed custom token is used unchanged when present.
    private void ensureNightmareTemplate() {
        if (!StaticData.instance().getAllTokens().containsRule(SCRIPT)) {
            CardRules rules = new CardRules.Reader().readCard(List.of(
                    "Name:" + NAME, "ManaCost:no cost", "Types:Instant", "K:Cycling:2",
                    "T:Mode$ Cycled | ValidCard$ Card.Self | Execute$ TrigDraw",
                    "SVar:TrigDraw:DB$ Draw | Defined$ Opponent | NumCards$ 1"), SCRIPT);
            StaticData.instance().getAllTokens().getRules().put(SCRIPT, rules);
        }
        assertNull(StaticData.instance().getCommonCards().getUniqueByName(NAME),
                "The regression must not have a CommonCards fallback");
        assertNotNull(StaticData.instance().getAllTokens().getToken(SCRIPT));
    }

    @DataProvider
    public Object[][] controllers() {
        return new Object[][] {{false}, {true}};
    }

    @Test(dataProvider = "controllers")
    public void createsPersistentCardsForEachOpponentAndShufflesOnce(boolean human) {
        Game game = threePlayers(human);
        ensureNightmareTemplate();
        Player caster = game.getPlayers().get(0);
        assertEquals(caster.getController().isAI(), !human);
        Card host = addCard("Forest", caster);
        watch(host, "Mode$ Shuffled | ValidPlayer$ Opponent", 1);
        watch(host, "Mode$ Subjugated | ValidPlayer$ You", 10);
        prepare(game);
        int life = caster.getLife();
        SpellAbility sa = subjugate(host, 3);

        AbilityUtils.resolve(sa);

        assertTrue(caster.getCardsIn(ZoneType.Library).isEmpty());
        for (Player opponent : caster.getOpponents()) {
            assertEquals(opponent.getCardsIn(ZoneType.Library).size(), 3);
            for (Card card : opponent.getCardsIn(ZoneType.Library)) {
                assertNightmare(card, opponent, ZoneType.Library);
            }
        }
        assertEquals(caster.getLife(), life + 12, "Two shuffles and one Subjugated event");
        assertEquals(caster.getNumTokenCreatedThisTurn(), 6);
        assertEquals(caster.getSubjugatedNumThisTurn(), 1);
        assertTrue(StaticData.instance().getAllTokens().getToken(SCRIPT).isToken());
    }

    @Test
    public void generatedCardSurvivesZoneChangesAndCanBeDrawn() {
        Game game = initAndCreateGame();
        ensureNightmareTemplate();
        Player caster = game.getPlayers().get(0);
        Player recipient = game.getPlayers().get(1);
        SpellAbility sa = subjugate(addCard("Forest", caster), 1);
        prepare(game);
        AbilityUtils.resolve(sa);
        Card card = recipient.getCardsIn(ZoneType.Library).get(0);
        int id = card.getId();
        String imageKey = card.getView().getCurrentState().getTrackableImageKey();
        assertEquals(imageKey.split("\\|", 2)[0], ImageKeys.getTokenKey(SCRIPT));

        for (ZoneType zone : List.of(ZoneType.Hand, ZoneType.Graveyard, ZoneType.Exile, ZoneType.Library)) {
            card = game.getAction().moveTo(zone, card, sa, AbilityKey.newMap());
            game.getAction().checkStateEffects(false);
            assertNightmare(card, recipient, zone);
            assertEquals(card.getView().getCurrentState().getTrackableImageKey(), imageKey);
            assertEquals(card.getId(), id);
            assertSame(game.findById(id), card);
        }
        Card drawn = recipient.drawCard().get(0);
        assertNightmare(drawn, recipient, ZoneType.Hand);
        assertEquals(drawn.getView().getCurrentState().getTrackableImageKey(), imageKey);
        assertEquals(drawn.getId(), id);
    }

    @Test
    public void cyclingPaysItsCostAndBothPlayersDraw() {
        Game game = initAndCreateGame();
        ensureNightmareTemplate();
        Player caster = game.getPlayers().get(0);
        Player recipient = game.getPlayers().get(1);
        Card host = addCard("Forest", caster);
        SpellAbility sa = subjugate(host, 1);
        prepare(game);
        AbilityUtils.resolve(sa);
        Card card = recipient.drawCard().get(0);
        for (int i = 0; i < 5; i++) {
            addCardToZone("Forest", caster, ZoneType.Library);
            addCardToZone("Forest", recipient, ZoneType.Library);
        }
        SpellAbility cycling = card.getSpellAbilities().stream()
                .filter(SpellAbility::isCycling).findFirst().orElseThrow();
        cycling.setActivatingPlayer(recipient);
        recipient.getManaPool().addMana(new Mana(MagicColor.BLUE, host, null, recipient),
                new Mana(MagicColor.BLUE, host, null, recipient));
        int casterHand = caster.getCardsIn(ZoneType.Hand).size();
        int recipientHand = recipient.getCardsIn(ZoneType.Hand).size();
        prepare(game);

        assertTrue(ComputerUtil.handlePlayingSpellAbility(recipient, cycling, null));
        GameSimulator.resolveStack(game, caster);

        assertEquals(recipient.getManaPool().totalMana(), 0);
        assertEquals(cycling.getTotalManaSpent(), 2);
        assertNightmare(game.findById(card.getId()), recipient, ZoneType.Graveyard);
        assertEquals(recipient.getCardsIn(ZoneType.Hand).size(), recipientHand,
                "Cycling discards one card and draws one card");
        assertEquals(caster.getCardsIn(ZoneType.Hand).size(), casterHand + 1,
                "The printed Cycled trigger makes the opponent draw");
    }

    @Test
    public void ordinaryCardsAndTokensKeepTheirCreationPaths() {
        Game game = initAndCreateGame();
        ensureNightmareTemplate();
        Player caster = game.getPlayers().get(0);
        Card forest = addCard("Forest", caster);
        AbilityUtils.resolve(subjugate(forest, 1));
        Card ordinary = createCard("Runeclaw Bear", caster);
        assertEquals(ordinary.getGamePieceType(), GamePieceType.CARD);
        assertFalse(ordinary.isTokenCard());
        assertFalse(ordinary.getPaperCard().isToken());

        SpellAbility tokens = AbilityFactory.getAbility(
                "DB$ Token | TokenScript$ w_1_1_warrior | TokenAmount$ 2", forest);
        tokens.setActivatingPlayer(caster);
        AbilityUtils.resolve(tokens);
        assertEquals(caster.getCreaturesInPlay().size(), 2);
        for (Card token : caster.getCreaturesInPlay()) {
            assertTrue(token.isRealToken());
            assertTrue(token.getPaperCard().isToken());
        }

        replacement(forest, "Event$ ShuffleCreatedCards | ActiveZones$ Battlefield | Skip$ True", null);
        SpellAbility conjure = AbilityFactory.getAbility(
                "DB$ MakeCard | Conjure$ True | Name$ Forest | Zone$ Library", forest);
        conjure.setActivatingPlayer(caster);
        prepare(game);
        AbilityUtils.resolve(conjure);
        Card conjured = caster.getCardsIn(ZoneType.Library).get(0);
        assertEquals(conjured.getName(), "Forest");
        assertEquals(conjured.getGamePieceType(), GamePieceType.CARD);
        assertFalse(conjured.isTokenCard());
        assertEquals(caster.getNumTokenCreatedThisTurn(), 3);
    }

    @Test
    public void resolvesAsASpellInAiSimulation() {
        Game original = initAndCreateGame();
        ensureNightmareTemplate();
        Player caster = original.getPlayers().get(1);
        CardRules rules = new CardRules.Reader().readCard(List.of(
                "Name:Subjugate Regression Spell", "ManaCost:0", "Types:Sorcery",
                "A:SP$ Subjugate | Amount$ 2 | SpellDescription$ Subjugate 2."));
        Card source = Card.fromPaperCard(new PaperCard(rules, CardEdition.UNKNOWN_CODE, CardRarity.Special), caster);
        caster.getZone(ZoneType.Hand).add(source);
        SpellAbility spell = source.getSpellAbilities().get(0);
        spell.setActivatingPlayer(caster);
        GameSimulator simulation = new GameSimulator(original, caster);

        assertTrue(simulation.applySpellAbility(spell));

        Player simCaster = simulation.getSimulatedAiPlayer();
        Player recipient = simCaster.getOpponents().get(0);
        assertEquals(recipient.getCardsIn(ZoneType.Library).size(), 2);
        for (Card card : recipient.getCardsIn(ZoneType.Library)) {
            assertNightmare(card, recipient, ZoneType.Library);
        }
        assertTrue(original.getPlayers().get(0).getCardsIn(ZoneType.Library).isEmpty());
        assertTrue(source.isInZone(ZoneType.Hand));
    }

    @Test
    public void loadsTwdsPrintingAndCopiesAnExistingNightmareIntoSimulation() {
        Game game = initAndCreateGame();
        Player caster = game.getPlayers().get(0);
        Player recipient = game.getPlayers().get(1);
        Card host = twds("Invade the Mind", caster, ZoneType.Hand);
        PaperToken token = StaticData.instance().getAllTokens().getToken(SCRIPT, "TWDS");
        assertNotNull(token);
        assertEquals(token.getEdition(), "TWDS");
        assertTrue(token.getRules().getPath().replace('\\', '/').endsWith("/TWDS/vicious_nightmare.txt"));

        SpellAbility cause = subjugate(host, 1);
        AbilityUtils.resolve(cause);
        Card card = recipient.getCardsIn(ZoneType.Library).get(0);
        game.getAction().checkStateEffects(false);
        assertNightmare(card, recipient, ZoneType.Library);
        assertSame(card.getController(), recipient);
        assertEquals(card.getSetCode(), "TWDS");
        assertTrue(card.isValid("Card.token", caster, host, cause));
        assertFalse(card.isValid("Card.!token", caster, host, cause));

        Game copied = new GameSimulator(game, caster).getSimulatedGameState();
        Card copiedCard = copied.findById(card.getId());
        Player copiedCaster = copied.getPlayer(caster.getId());
        Card copiedHost = copied.findById(host.getId());
        assertNightmare(copiedCard, copied.getPlayer(recipient.getId()), ZoneType.Library);
        assertTrue(copiedCard.isValid("Card.token", copiedCaster, copiedHost, null));
        assertFalse(copiedCard.isValid("Card.!token", copiedCaster, copiedHost, null));
        assertNull(copiedCard.getTokenSpawningAbility(), "Snapshots must not retain the original game's ability");
        Game snapshot = new GameSnapshot(game).makeCopy();
        assertNightmare(snapshot.findById(card.getId()), snapshot.getPlayer(recipient.getId()), ZoneType.Library);

        Card drawn = recipient.drawCard().get(0);
        SpellAbility spell = drawn.getSpellAbilities().stream().filter(SpellAbility::isSpell).findFirst().orElseThrow();
        spell.setActivatingPlayer(recipient);
        assertTrue(spell.getPayCosts().getCostMana().getMana().isNoCost());
        assertFalse(spell.canPlay());
        assertSame(drawn.getTokenSpawningAbility(), cause);
    }

    @DataProvider
    public Object[][] libraryMoveReplacements() {
        return new Object[][] {{false}, {true}};
    }

    @Test(dataProvider = "libraryMoveReplacements")
    public void countsOnlyActualMovesAndStillShufflesAfterMovedReplacement(boolean redirect) {
        Game game = initAndCreateGame();
        Player caster = game.getPlayers().get(0);
        Player recipient = game.getPlayers().get(1);
        Card host = addCard("Forest", caster);
        String event = "Event$ Moved | ActiveZones$ Battlefield | Origin$ None | Destination$ Library"
                + " | ValidCard$ Card.namedVicious_Nightmare";
        replacement(host, redirect ? event : event + " | Prevent$ True",
                redirect ? "DB$ ChangeZone | Hidden$ True | Origin$ All | Destination$ Exile | Defined$ ReplacedCard" : null);
        watch(host, "Mode$ Shuffled | ValidPlayer$ Opponent", 1);
        watch(host, "Mode$ TokenCreated | ValidPlayer$ You", 10);
        watch(host, "Mode$ Subjugated | ValidPlayer$ You | FirstTime$ True", 100);
        Card old = addCardToZone("Island", recipient, ZoneType.Library);
        prepare(game);

        int life = caster.getLife();
        AbilityUtils.resolve(subjugate(host, 2));
        assertEquals(recipient.getZone(ZoneType.None).size(), 0);
        assertEquals(recipient.getCardsIn(ZoneType.Library).size(), 1);
        assertSame(recipient.getCardsIn(ZoneType.Library).get(0), old);
        assertEquals(recipient.getCardsIn(ZoneType.Exile).size(), redirect ? 2 : 0);
        for (Card card : recipient.getCardsIn(ZoneType.Exile)) {
            assertNightmare(card, recipient, ZoneType.Exile);
        }
        assertEquals(caster.getNumTokenCreatedThisTurn(), redirect ? 2 : 0);
        assertEquals(caster.getLife() - life, redirect ? 121 : 101);
    }

    @Test
    public void replacesOnlyTheMatchingLibraryAndKeepsSubjugatedWithPrintedAmount() {
        Game game = threePlayers(false);
        Player caster = game.getPlayers().get(0);
        Player protectedPlayer = game.getPlayers().get(1);
        Player other = game.getPlayers().get(2);
        Card host = addCard("Forest", caster);
        Card shield = addCard("Forest", protectedPlayer);
        replacement(shield, "Event$ ShuffleCreatedCards | ActiveZones$ Battlefield | ValidPlayer$ You"
                + " | ValidInitiator$ Opponent | ValidCard$ Card.namedVicious_Nightmare | Skip$ True", null);
        watch(host, "Mode$ Shuffled | ValidPlayer$ Opponent", 1);
        Trigger trigger = TriggerHandler.parseTrigger(
                "Mode$ Subjugated | ValidPlayer$ You | FirstTime$ True | TriggerZones$ Battlefield", host, true);
        trigger.setOverridingAbility(AbilityFactory.getAbility("DB$ GainLife | Defined$ You | LifeAmount$ 1", host));
        host.addTrigger(trigger);
        prepare(game);

        int life = caster.getLife();
        AbilityUtils.resolve(subjugate(host, 0));
        assertEquals(caster.getSubjugatedNumThisTurn(), 0);
        AbilityUtils.resolve(subjugate(host, 2));
        assertEquals(protectedPlayer.getCardsIn(ZoneType.Library).size(), 0);
        assertEquals(other.getCardsIn(ZoneType.Library).size(), 2);
        assertEquals(caster.getLife() - life, 1);
        game.getStack().addAllTriggeredAbilitiesToStack();
        SpellAbility first = game.getStack().peekAbility();
        assertEquals(first.getTriggeringObject(AbilityKey.Amount), 2);
        assertEquals(((CardCollectionView) first.getTriggeringObject(AbilityKey.Cards)).size(), 2);
        game.getStack().resolveStack();

        replacement(addCard("Forest", other), "Event$ ShuffleCreatedCards | ActiveZones$ Battlefield"
                + " | ValidPlayer$ You | ValidInitiator$ Opponent | Skip$ True", null);
        prepare(game);
        AbilityUtils.resolve(subjugate(host, 3));
        assertEquals(caster.getSubjugatedNumThisTurn(), 2);
        assertEquals(caster.getNumTokenCreatedThisTurn(), 2);
        assertEquals(caster.getLife() - life, 2);
        game.getStack().addAllTriggeredAbilitiesToStack();
        assertTrue(game.getStack().isEmpty());
    }

    @Test
    public void anUpdatedZeroStillShufflesAndASeparateShuffleSurvivesFullReplacement() {
        Game game = initAndCreateGame();
        Player caster = game.getPlayers().get(0);
        Player recipient = game.getPlayers().get(1);
        Card host = addCard("Forest", caster);
        String event = "Event$ ShuffleCreatedCards | ActiveZones$ Battlefield | ValidInitiator$ You";
        replacement(host, event, "DB$ ReplaceEffect | VarName$ Amount | VarValue$ 0");
        watch(host, "Mode$ Shuffled | ValidPlayer$ Opponent", 1);
        prepare(game);
        int life = caster.getLife();

        AbilityUtils.resolve(subjugate(host, 2));
        assertEquals(caster.getLife() - life, 1);
        assertEquals(recipient.getCardsIn(ZoneType.Library).size(), 0);
        assertEquals(caster.getNumTokenCreatedThisTurn(), 0);

        Card shield = addCard("Forest", caster);
        replacement(shield, event + " | Layer$ CantHappen | Prevent$ True", null);
        SpellAbility separateShuffle = subjugate(host, 2);
        separateShuffle.setSubAbility((AbilitySub) AbilityFactory.getAbility("DB$ Shuffle | Defined$ Opponent", host));
        prepare(game);
        AbilityUtils.resolve(separateShuffle);
        assertEquals(caster.getLife() - life, 2);
        assertEquals(caster.getSubjugatedNumThisTurn(), 2);
    }

    @Test
    public void terribleEmanationsDoublesEachGroupAndBattlefieldReplacementsStaySeparate() {
        Game game = threePlayers(false);
        Player caster = game.getPlayers().get(0);
        Player recipient = game.getPlayers().get(1);
        Player other = game.getPlayers().get(2);
        Card host = addCard("Forest", caster);
        twds("Terrible Emanations", caster, ZoneType.Battlefield);
        for (String card : List.of("Doubling Season", "Parallel Lives", "Anointed Procession",
                "Chatterfang, Squirrel General", "Divine Visitation", "Xorn")) {
            addCard(card, recipient);
        }
        Card cutpurse = addCard("Crafty Cutpurse", caster);
        SpellAbility cutpurseEffect = cutpurse.getTriggers().get(0).ensureAbility();
        cutpurseEffect.setActivatingPlayer(caster);
        AbilityUtils.resolve(cutpurseEffect);
        prepare(game);

        AbilityUtils.resolve(subjugate(host, 2));
        for (Player opponent : List.of(recipient, other)) {
            assertEquals(opponent.getCardsIn(ZoneType.Library).size(), 4);
            for (Card card : opponent.getCardsIn(ZoneType.Library)) {
                assertNightmare(card, opponent, ZoneType.Library);
            }
        }
        assertTrue(caster.getCardsIn(ZoneType.Library).isEmpty());

        SpellAbility tokens = AbilityFactory.getAbility(
                "DB$ Token | TokenScript$ w_1_1_warrior | TokenAmount$ 1", host);
        tokens.setActivatingPlayer(other);
        AbilityUtils.resolve(tokens);
        assertTrue(caster.getCreaturesInPlay().stream().anyMatch(card -> card.isRealToken() && card.getType().hasSubtype("Warrior")));
        assertEquals(other.getNumTokenCreatedThisTurn(), 1);

        addCardToZone("Island", caster, ZoneType.Library);
        caster.drawCard();
        GameSimulator.resolveStack(game, other);
        assertEquals(recipient.getCardsIn(ZoneType.Library).size(), 6);
        assertEquals(other.getCardsIn(ZoneType.Library).size(), 6);
    }

    @Test
    public void cycledTriggerDrawsForBothOpponentsBeforeCyclingResolvesWithDiscardReplacement() {
        Game game = threePlayers(false);
        Player caster = game.getPlayers().get(0);
        Player recipient = game.getPlayers().get(1);
        Player other = game.getPlayers().get(2);
        Card host = addCard("Forest", caster);
        addCard("Rest in Peace", caster);
        AbilityUtils.resolve(subjugate(host, 1));
        Card nightmare = recipient.drawCard().get(0);
        for (Player player : game.getPlayers()) {
            addCardToZone("Forest", player, ZoneType.Library);
            addCardToZone("Forest", player, ZoneType.Library);
        }
        SpellAbility cycling = nightmare.getSpellAbilities().stream()
                .filter(SpellAbility::isCycling).findFirst().orElseThrow();
        cycling.setActivatingPlayer(recipient);
        recipient.getManaPool().addMana(new Mana(MagicColor.BLUE, host, null, recipient),
                new Mana(MagicColor.BLUE, host, null, recipient));
        prepare(game);
        assertTrue(ComputerUtil.handlePlayingSpellAbility(recipient, cycling, null));
        assertNightmare(game.findById(nightmare.getId()), recipient, ZoneType.Exile);

        game.getStack().addAllTriggeredAbilitiesToStack();
        assertFalse(game.getStack().peekAbility().isCycling());
        game.getStack().resolveStack();
        assertEquals(caster.getCardsIn(ZoneType.Hand).size(), 1);
        assertEquals(other.getCardsIn(ZoneType.Hand).size(), 1);
        assertTrue(recipient.getCardsIn(ZoneType.Hand).isEmpty());
        assertTrue(game.getStack().peekAbility().isCycling());
        game.getStack().resolveStack();
        assertEquals(recipient.getCardsIn(ZoneType.Hand).size(), 1);
    }

    @Test
    public void twilightGripCanCastThePrintedNightmareForFree() {
        Game game = initAndCreateGame();
        Player caster = game.getPlayers().get(0);
        Player recipient = game.getPlayers().get(1);
        Card grip = twds("Twilight Grip", caster, ZoneType.Hand);
        SpellAbility spell = grip.getSpellAbilities().stream().filter(SpellAbility::isSpell).findFirst().orElseThrow();
        spell.setActivatingPlayer(caster);
        PlayerControllerAi choosesNightmare = new PlayerControllerAi(game, caster, caster.getLobbyPlayer()) {
            @Override
            public <T extends GameEntity> T chooseSingleEntityForEffect(FCollectionView<T> options,
                    DelayedReveal reveal, SpellAbility ability, String title,
                    boolean optional, Player related, Map<String, Object> params) {
                return options.get(0);
            }

            @Override
            public boolean confirmAction(SpellAbility ability, PlayerActionConfirmMode mode, String message,
                                         List<String> options, Card shown, Map<String, Object> params) {
                return true;
            }

            @Override
            public boolean playSaFromPlayEffect(SpellAbility ability) {
                assertTrue(ability.isCastFromPlayEffect());
                assertTrue(ability.getPayCosts().getTotalMana().isZero());
                return ComputerUtil.playStack(ability, caster, game);
            }
        };
        caster.runWithController(() -> AbilityUtils.resolve(spell), choosesNightmare);
        SpellAbility freeSpell = game.getStack().peekAbility();
        assertEquals(freeSpell.getHostCard().getName(), NAME);
        assertSame(freeSpell.getActivatingPlayer(), caster);
        assertSame(freeSpell.getHostCard().getOwner(), recipient);
        assertSame(freeSpell.getHostCard().getController(), caster);
        game.getStack().resolveStack();
        assertEquals(recipient.getCardsIn(ZoneType.Graveyard).size(), 1);
    }

    @Test
    public void eternalAnguishReadsDiscardHistoryAfterFurtherMovesAndInSimulation() {
        Game game = initAndCreateGame();
        Player caster = game.getPlayers().get(0);
        Player recipient = game.getPlayers().get(1);
        Card anguish = twds("Eternal Anguish", caster, ZoneType.Battlefield);
        addCardToZone("Forest", caster, ZoneType.Library);
        SpellAbility subjugate = subjugate(anguish, 1);
        AbilityUtils.resolve(subjugate);
        Card card = recipient.drawCard().get(0);
        Card discarded = recipient.discard(card, subjugate, true, AbilityKey.newMap());
        game.getAction().exile(discarded, subjugate, AbilityKey.newMap());
        assertEquals(AbilityUtils.calculateAmount(anguish, "X", anguish.getTriggers().get(0)), 1);

        GameSnapshot snapshot = new GameSnapshot(game);
        for (Game copy : List.of(new GameSimulator(game, caster).getSimulatedGameState(), snapshot.makeCopy())) {
            Card anguishCopy = copy.findById(anguish.getId());
            assertEquals(AbilityUtils.calculateAmount(anguishCopy, "X", anguishCopy.getTriggers().get(0)), 1);
            Card historical = copy.getPlayer(recipient.getId()).getDiscardedThisTurn().get(0);
            assertSame(historical.getGame(), copy);
            assertSame(historical.getOwner(), copy.getPlayer(recipient.getId()));
        }

        game.getPhaseHandler().devModeSet(PhaseType.END_OF_TURN, recipient);
        prepare(game);
        game.getTriggerHandler().runTrigger(TriggerType.Phase, AbilityKey.mapFromPlayer(recipient), false);
        GameSimulator.resolveStack(game, recipient);
        assertEquals(caster.getCardsIn(ZoneType.Hand).size(), 1);
        assertEquals(recipient.getCardsIn(ZoneType.Library).size(), 4);
        recipient.resetDiscardedThisTurn();
        snapshot.restoreGameState(game);
        assertEquals(recipient.getDiscardedThisTurn().size(), 1);
        assertEquals(recipient.getCardsIn(ZoneType.Exile).size(), 1);
    }

    @DataProvider
    public Object[][] discardPayoffs() {
        return new Object[][] {
                {"Destiny Eater"}, {"Flaying Nightmare"}, {"Light Swallower"}, {"Prophet of Bad Dreams"}
        };
    }

    @Test(dataProvider = "discardPayoffs")
    public void twdsDiscardPayoffsUseTheEventPlayer(String name) {
        Game game = threePlayers(false);
        Player caster = game.getPlayers().get(0);
        Player owner = game.getPlayers().get(1);
        Player discarder = game.getPlayers().get(2);
        Card payoff = twds(name, caster, ZoneType.Battlefield);
        Card ownerCreature = addCard("Runeclaw Bear", owner);
        List<Card> victims = addCards("Runeclaw Bear", 2, discarder);
        SpellAbility cause = subjugate(payoff, 1);
        prepare(game);
        AbilityUtils.resolve(cause);
        Card nightmare = owner.drawCard().get(0);

        // Use different owner and discarder identities to distinguish the two script definitions.
        discarder.discard(nightmare, cause, true, AbilityKey.newMap());
        game.getStack().addAllTriggeredAbilitiesToStack();
        SpellAbility triggered = game.getStack().peekAbility();
        assertSame(triggered.getTriggeringObject(AbilityKey.Player), discarder);
        assertSame(((Card) triggered.getTriggeringObject(AbilityKey.Card)).getOwner(), owner);
        int life = discarder.getLife();
        int ownerLife = owner.getLife();
        GameSimulator.resolveStack(game, discarder);

        assertEquals(owner.getLife(), ownerLife);
        assertTrue(ownerCreature.isInZone(ZoneType.Battlefield));
        assertFalse(ownerCreature.isTapped());
        switch (name) {
            case "Destiny Eater" -> {
                assertEquals(victims.stream().filter(Card::isTapped).count(), 1L);
                assertEquals(victims.stream().mapToInt(card -> card.getCounters(CounterEnumType.STUN)).sum(), 1);
            }
            case "Flaying Nightmare" -> assertEquals(discarder.getLife(), life - 5);
            case "Light Swallower" -> assertTrue(discarder.getCreaturesInPlay().isEmpty());
            case "Prophet of Bad Dreams" -> assertEquals(discarder.getCreaturesInPlay().size(), 1);
            default -> fail("Unexpected test card " + name);
        }
    }

    @Test
    public void adversaryIncludesTokenCardsInGraveyardAndKeepsBothDeckHints() {
        Game game = initAndCreateGame();
        Player opponent = game.getPlayers().get(0);
        Player owner = game.getPlayers().get(1);
        Card adversary = twds("Adversary of Life", owner, ZoneType.Battlefield);
        Card crawling = twds("Crawling Nightmare", owner, ZoneType.Hand);
        DeckHints has = adversary.getRules().getAiHints().getDeckHas();
        assertTrue(has.contains(DeckHints.Type.ABILITY, "Graveyard"));
        assertTrue(has.contains(DeckHints.Type.ABILITY, "Subjugate"));
        DeckHints hints = crawling.getRules().getAiHints().getDeckHints();
        assertTrue(hints.contains(DeckHints.Type.TYPE, "Instant"));
        assertTrue(hints.contains(DeckHints.Type.TYPE, "Sorcery"));
        assertTrue(hints.contains(DeckHints.Type.ABILITY, "Subjugate"));

        SpellAbility cause = subjugate(addCard("Forest", opponent), 1);
        AbilityUtils.resolve(cause);
        Card nightmare = owner.drawCard().get(0);
        prepare(game);
        owner.discard(nightmare, cause, true, AbilityKey.newMap());
        GameSimulator.resolveStack(game, opponent);
        assertEquals(opponent.getCardsIn(ZoneType.Library).size(), 1);
    }

    private Card twds(String name, Player owner, ZoneType zone) {
        Card card = addCardToZone(name, owner, zone);
        assertEquals(card.getSetCode(), "TWDS", name);
        return card;
    }

    private void replacement(Card host, String params, String ability) {
        var effect = ReplacementHandler.parseReplacement(params, host, true);
        if (ability != null) {
            effect.setOverridingAbility(AbilityFactory.getAbility(ability, host));
        }
        host.addReplacementEffect(effect);
    }

    private Game threePlayers(boolean human) {
        List<RegisteredPlayer> players = new ArrayList<>();
        players.add(new RegisteredPlayer(new Deck()).setPlayer(human
                ? new LobbyPlayerHuman("human") : new LobbyPlayerAi("caster", null)));
        players.add(new RegisteredPlayer(new Deck()).setPlayer(new LobbyPlayerAi("opponent1", null)));
        players.add(new RegisteredPlayer(new Deck()).setPlayer(new LobbyPlayerAi("opponent2", null)));
        GameRules rules = new GameRules(GameType.Constructed);
        Game game = new Game(players, rules, new Match(rules, players, "Subjugate test"));
        game.setAge(GameStage.Play);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, game.getPlayers().get(0));
        game.getPhaseHandler().onStackResolved();
        return game;
    }

    private SpellAbility subjugate(Card host, int amount) {
        SpellAbility sa = AbilityFactory.getAbility("DB$ Subjugate | Amount$ " + amount, host);
        sa.setActivatingPlayer(host.getController());
        return sa;
    }

    private void assertNightmare(Card card, Player owner, ZoneType zone) {
        assertNotNull(card);
        assertEquals(card.getName(), NAME);
        assertSame(card.getOwner(), owner);
        assertTrue(card.isInZone(zone));
        assertEquals(card.getGamePieceType(), GamePieceType.CARD);
        assertFalse(card.isRealToken());
        assertTrue(card.isTokenCard());
        assertFalse(card.getPaperCard().isToken());
        assertTrue(card.getSpellAbilities().stream().anyMatch(SpellAbility::isCycling));
    }

    private void watch(Card host, String params, int life) {
        Trigger trigger = TriggerHandler.parseTrigger(params
                + " | TriggerZones$ Battlefield | Static$ True", host, true);
        trigger.setOverridingAbility(AbilityFactory.getAbility(
                "DB$ GainLife | Defined$ You | LifeAmount$ " + life, host));
        host.addTrigger(trigger);
    }

    private void prepare(Game game) {
        game.getAction().checkStaticAbilities();
        game.copyLastState();
        game.getTriggerHandler().resetActiveTriggers();
    }
}
