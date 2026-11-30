package forge.game;

import forge.ai.AITest;
import forge.ai.PlayerControllerAi;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.card.CardFactory;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerHandler;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.StreamSupport;

import static org.testng.Assert.*;

public class SacrificeTriggerContextTest extends AITest {
    private static final String EFFECT = "SacrificeInAPNAP | Defined$ You | SacValid$ Permanent"
            + " | AnyNumber$ True | AdditionalTriggersForSacrifices$ True";

    @Test
    public void zeroChoiceAndOrdinarySacrificeDoNotReceiveTheBonus() {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Card devil = addCard("Mayhem Devil", player);
        Card bear = addCard("Grizzly Bears", player);
        Card protectedPermanent = addCard("Hithlain Rope", player);
        choose(player, (min, max, legal) -> {
            assertEquals(min, 0);
            assertEquals(max, 2);
            assertTrue(legal.contains(bear));
            assertFalse(legal.contains(protectedPermanent));
            return new CardCollection();
        });

        resolve(game, spell(player, EFFECT));
        assertTrue(game.getStack().isEmpty());
        assertTrue(bear.isInPlay());
        assertTrue(player.getSacrificedThisTurn().isEmpty());

        choose(player, (min, max, legal) -> new CardCollection(bear));
        resolve(game, spell(player, "Sacrifice | Defined$ You | SacValid$ Creature"));
        assertEquals(triggers(game, devil, TriggerType.Sacrificed), 1);
        assertTrue(protectedPermanent.isInPlay());
    }

    @Test
    public void mixedPermanentsGiveAnIndividualBonusAndOneBonusPerGroup() {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Player opponent = game.getPlayers().get(1 - game.getPlayers().indexOf(player));
        Card devil = addCard("Mayhem Devil", player);
        Card opposingDevil = addCard("Mayhem Devil", opponent);
        Card land = addCard("Plains", player);
        Card artifact = addCard("Sol Ring", player);
        Card token = addToken("w_1_1_soldier", player);
        Card protectedPermanent = addCard("Hithlain Rope", player);
        Card observer = observer(player, "Mixed Batch Observer",
                "T:Mode$ SacrificedOnce | ValidCard$ Permanent | ValidPlayer$ You | Execute$ Gain",
                "T:Mode$ ChangesZoneAll | TriggerZones$ Battlefield | Origin$ Battlefield | Destination$ Graveyard | ValidCards$ Permanent | Execute$ Gain",
                "T:Mode$ ChangesZone | Origin$ Battlefield | Destination$ Graveyard | ValidCard$ Land | Execute$ Gain");
        choose(player, (min, max, legal) -> {
            assertEquals(min, 0);
            assertFalse(legal.contains(protectedPermanent) || legal.contains(opposingDevil));
            assertTrue(land.isInPlay() && artifact.isInPlay() && token.isInPlay());
            return new CardCollection(List.of(land, artifact, token));
        });

        resolve(game, spell(player, EFFECT));

        assertFalse(land.isInPlay() || artifact.isInPlay() || token.isInPlay());
        assertTrue(protectedPermanent.isInPlay());
        assertEquals(player.getSacrificedThisTurn().size(), 3);
        assertEquals(triggers(game, devil, TriggerType.Sacrificed), 6);
        assertEquals(triggers(game, opposingDevil, TriggerType.Sacrificed), 3);
        assertEquals(triggers(game, observer, TriggerType.SacrificedOnce), 2);
        assertEquals(triggers(game, observer, TriggerType.ChangesZoneAll), 2);
        assertEquals(triggers(game, observer, TriggerType.ChangesZone), 2);
        assertSame(game.getStack().peekAbility().getActivatingPlayer(), opponent, "APNAP puts the opponent's triggers on top");
    }

    @DataProvider
    public Object[][] deathDoublers() {
        return new Object[][] {
                {List.of(), 2},
                {List.of("Teysa Karlov"), 3},
                {List.of("Drivnod, Carnage Dominus"), 3},
                {List.of("Teysa Karlov", "Drivnod, Carnage Dominus"), 4}
        };
    }

    @Test(dataProvider = "deathDoublers")
    public void ownDeathUsesLkiAndAdditionalTriggersAdd(List<String> doublers, int expectedPerDeath) {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Player opponent = player.getOpponents().get(0);
        Card cutthroat = addCard("Zulaport Cutthroat", opponent);
        cutthroat.setController(player, game.getNextTimestamp());
        game.getAction().controllerChangeZoneCorrection(cutthroat);
        Card bear = addCard("Grizzly Bears", player);
        Card bloodArtist = addCard("Blood Artist", opponent);
        List<Card> selection = new ArrayList<>(List.of(cutthroat, bear));
        for (String name : doublers) {
            selection.add(addCard(name, player));
        }
        observeChoice(player, selection);

        resolve(game, spell(player, EFFECT));

        assertEquals(triggers(game, cutthroat, TriggerType.ChangesZone), expectedPerDeath * selection.size());
        assertEquals(triggers(game, bloodArtist, TriggerType.ChangesZone), selection.size());
        assertTrue(StreamSupport.stream(game.getStack().spliterator(), false)
                .filter(i -> i.getSpellAbility().getHostCard().equals(cutthroat))
                .allMatch(i -> i.getSpellAbility().getActivatingPlayer() == player));
        assertTrue(game.getCardState(cutthroat).isInZone(ZoneType.Graveyard));
    }

    @Test
    public void activationLimitAndTriggerSuppressionStillApply() {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Card hushbringer = addCard("Hushbringer", player);
        Card cutthroat = addCard("Zulaport Cutthroat", player);
        Card bear = addCard("Grizzly Bears", player);
        Card elvishMystic = addCard("Elvish Mystic", player);
        Card land = addCard("Plains", player);
        Card restricted = observer(player, "Limited Observer",
                "T:Mode$ Sacrificed | ValidPlayer$ You | ValidCard$ Card | ActivationLimit$ 1 | Execute$ Gain",
                "T:Mode$ ChangesZoneAll | TriggerZones$ Battlefield | Origin$ Battlefield | Destination$ Graveyard | ValidCards$ Creature | Execute$ Gain");
        Card group = observer(player, "Surviving Group Observer",
                "T:Mode$ ChangesZoneAll | TriggerZones$ Battlefield | Origin$ Battlefield | Destination$ Graveyard | ValidCards$ Permanent | Execute$ Gain");
        observeChoice(player, List.of(bear, elvishMystic, hushbringer, land));

        resolve(game, spell(player, EFFECT));

        assertEquals(triggers(game, cutthroat, TriggerType.ChangesZone), 0);
        assertEquals(triggers(game, restricted, TriggerType.ChangesZoneAll), 0);
        assertEquals(triggers(game, restricted, TriggerType.Sacrificed), 1);
        assertEquals(triggers(game, group, TriggerType.ChangesZoneAll), 2);
        while (!game.getStack().isEmpty()) {
            resolveTop(game);
        }
        Card nextLand = addCard("Plains", player);
        observeChoice(player, List.of(nextLand));
        resolve(game, spell(player, EFFECT));
        assertEquals(triggers(game, restricted, TriggerType.Sacrificed), 0, "The surviving source already triggered this turn");
    }

    @DataProvider
    public Object[][] departureOrders() {
        return new Object[][] {{true}, {false}};
    }

    @Test(dataProvider = "departureOrders")
    public void restInPeaceRedirectsTheWholeBatchInEitherOrder(boolean replacementFirst) {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Card replacement = addCard("Rest in Peace", player);
        Card bear = addCard("Grizzly Bears", player);
        Card devil = addCard("Mayhem Devil", player);
        Card soulherder = addCard("Soulherder", player);
        Card cutthroat = addCard("Zulaport Cutthroat", player);
        Card observer = observer(player, "Exile Observer",
                "T:Mode$ ChangesZone | Origin$ Battlefield | ValidCard$ Permanent | Execute$ Gain",
                "T:Mode$ ChangesZoneAll | TriggerZones$ Battlefield | Origin$ Battlefield | Destination$ Exile | ValidCards$ Permanent | Execute$ Gain");
        observeChoice(player, replacementFirst ? List.of(replacement, bear) : List.of(bear, replacement));

        resolve(game, spell(player, EFFECT));

        assertTrue(game.getCardState(replacement).isInZone(ZoneType.Exile));
        assertTrue(game.getCardState(bear).isInZone(ZoneType.Exile));
        assertEquals(player.getSacrificedThisTurn().size(), 2);
        assertEquals(triggers(game, devil, TriggerType.Sacrificed), 4);
        assertEquals(triggers(game, soulherder, TriggerType.Exiled), 2);
        assertEquals(triggers(game, cutthroat, TriggerType.ChangesZone), 0);
        assertEquals(triggers(game, observer, TriggerType.ChangesZone), 4);
        assertEquals(triggers(game, observer, TriggerType.ChangesZoneAll), 2);
    }

    @Test
    public void preventedMovementDoesNotDetachOrCountAsSacrifice() {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Card target = scripted(player, ZoneType.Battlefield, "Name:Prevented Sacrifice Observer", "ManaCost:1",
                "Types:Creature Bear", "PT:2/2",
                "R:Event$ Moved | Layer$ CantHappen | ActiveZones$ Battlefield | ValidCard$ Card.Self | Origin$ Battlefield | Destination$ Graveyard");
        Card wargear = addCard("Grafted Wargear", player);
        wargear.attachToEntity(target, null, true);
        Card devil = addCard("Mayhem Devil", player);
        Card land = addCard("Plains", player);
        observeChoice(player, List.of(target, land));

        resolve(game, spell(player, EFFECT));

        assertTrue(target.isInPlay());
        assertSame(wargear.getEntityAttachedTo(), target);
        assertEquals(player.getSacrificedThisTurn().size(), 1);
        assertEquals(triggers(game, devil, TriggerType.Sacrificed), 2);
        assertEquals(triggers(game, wargear, TriggerType.Unattached), 0);
    }

    @Test
    public void directUnattachTriggersTwiceButItsLaterSacrificeIsOrdinary() {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Card wargear = addCard("Grafted Wargear", player);
        Card bear = addCard("Grizzly Bears", player);
        wargear.attachToEntity(bear, null, true);
        Card devil = addCard("Mayhem Devil", player);
        observeChoice(player, List.of(wargear));

        resolve(game, spell(player, EFFECT));

        assertEquals(triggers(game, wargear, TriggerType.Unattached), 2);
        assertEquals(triggers(game, devil, TriggerType.Sacrificed), 2);
        while (game.getStack().peekAbility().getTrigger().getMode() != TriggerType.Unattached) {
            resolveTop(game);
        }
        long before = triggers(game, devil, TriggerType.Sacrificed);
        resolveTop(game);
        assertFalse(bear.isInPlay());
        assertEquals(triggers(game, devil, TriggerType.Sacrificed), before + 1);
    }

    @Test
    public void unattachingBothDepartingPermanentsIsOneEvent() {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Card wargear = addCard("Grafted Wargear", player);
        Card bear = addCard("Grizzly Bears", player);
        wargear.attachToEntity(bear, null, true);
        observeChoice(player, List.of(bear, wargear));

        resolve(game, spell(player, EFFECT));

        assertEquals(triggers(game, wargear, TriggerType.Unattached), 2);
    }

    @Test
    public void replacementSideMovementUsingTheSameTableReceivesNoBonus() {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Card bear = addCard("Grizzly Bears", player);
        Card land = addCard("Plains", player);
        scripted(player, ZoneType.Battlefield, "Name:Replacement With Side Movement", "ManaCost:1", "Types:Enchantment",
                "R:Event$ Moved | ActiveZones$ Battlefield | ValidCard$ Creature.YouCtrl | Origin$ Battlefield"
                        + " | Destination$ Graveyard | ReplaceWith$ Redirect",
                "SVar:Redirect:DB$ ChangeZone | Defined$ ReplacedCard | Origin$ Battlefield | Destination$ Exile | SubAbility$ Side",
                "SVar:Side:DB$ ChangeZone | Defined$ Valid Land.YouCtrl | Origin$ Battlefield | Destination$ Exile");
        Card mixedGroup = observer(player, "Mixed Replacement Observer",
                "T:Mode$ ChangesZoneAll | TriggerZones$ Battlefield | Origin$ Battlefield | Destination$ Exile | ValidCards$ Permanent"
                        + " | ValidAmount$ EQ2 | Execute$ Gain");
        Card landObserver = observer(player, "Collateral Land Observer",
                "T:Mode$ ChangesZone | Origin$ Battlefield | Destination$ Exile | ValidCard$ Land | Execute$ Gain",
                "T:Mode$ Exiled | Origin$ Battlefield | ValidCard$ Land | Execute$ Gain",
                "T:Mode$ ChangesZoneAll | TriggerZones$ Battlefield | Origin$ Battlefield | Destination$ Exile | ValidCards$ Land | Execute$ Gain");
        Card devil = addCard("Mayhem Devil", player);
        observeChoice(player, List.of(bear, land));

        resolve(game, spell(player, EFFECT));

        assertTrue(game.getCardState(bear).isInZone(ZoneType.Exile));
        assertTrue(game.getCardState(land).isInZone(ZoneType.Exile));
        assertEquals(player.getSacrificedThisTurn().size(), 1, "The chosen land left before its sacrifice was attempted");
        assertEquals(triggers(game, devil, TriggerType.Sacrificed), 2);
        assertEquals(triggers(game, landObserver, TriggerType.ChangesZone), 1);
        assertEquals(triggers(game, landObserver, TriggerType.Exiled), 1);
        assertEquals(triggers(game, landObserver, TriggerType.ChangesZoneAll), 1);
        assertEquals(triggers(game, mixedGroup, TriggerType.ChangesZoneAll), 2);
    }

    @Test
    public void returningTheSameCardThroughTheReplacementDoesNotRepeatTheBonus() {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Card bear = addCard("Grizzly Bears", player);
        scripted(player, ZoneType.Battlefield, "Name:Replacement With Return", "ManaCost:1", "Types:Enchantment",
                "R:Event$ Moved | ActiveZones$ Battlefield | ValidCard$ Creature.YouCtrl | Origin$ Battlefield"
                        + " | Destination$ Graveyard | ReplaceWith$ Redirect",
                "SVar:Redirect:DB$ ChangeZone | Defined$ ReplacedCard | Origin$ Battlefield | Destination$ Exile"
                        + " | RememberChanged$ True | SubAbility$ Return",
                "SVar:Return:DB$ ChangeZone | Defined$ Remembered | Origin$ Exile | Destination$ Battlefield");
        Card leaves = observer(player, "Departure Observer",
                "T:Mode$ ChangesZone | Origin$ Battlefield | Destination$ Exile | ValidCard$ Creature | Execute$ Gain");
        Card enters = observer(player, "Return Observer",
                "T:Mode$ ChangesZone | Origin$ Exile | Destination$ Battlefield | Execute$ Gain");
        observeChoice(player, List.of(bear));

        resolve(game, spell(player, EFFECT));

        Card returned = game.getCardState(bear);
        assertTrue(returned.isInPlay());
        assertFalse(returned.equalsWithGameTimestamp(bear));
        assertEquals(player.getSacrificedThisTurn().size(), 1);
        assertEquals(triggers(game, leaves, TriggerType.ChangesZone), 2);
        assertEquals(triggers(game, enters, TriggerType.ChangesZone), 1);
    }

    @Test
    public void aSeparateSacrificeInsideAReplacementHasNoBonusEvenForTheSameCard() {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Card bear = addCard("Grizzly Bears", player);
        Card devil = addCard("Mayhem Devil", player);
        scripted(player, ZoneType.Battlefield, "Name:Replacement With Separate Sacrifice", "ManaCost:1", "Types:Enchantment",
                "R:Event$ Moved | ActiveZones$ Battlefield | ValidCard$ Bear.YouCtrl | Origin$ Battlefield"
                        + " | Destination$ Graveyard | ReplaceWith$ Sac",
                "SVar:Sac:DB$ Sacrifice | Defined$ You | SacValid$ Creature.Bear");
        observeChoice(player, List.of(bear));

        resolve(game, spell(player, EFFECT));

        assertTrue(game.getCardState(bear).isInZone(ZoneType.Graveyard));
        assertEquals(player.getSacrificedThisTurn().size(), 1);
        assertEquals(triggers(game, devil, TriggerType.Sacrificed), 1);
    }

    @Test
    public void aBattlefieldSourceOfAFromAnywhereTriggerMustSurviveTheBatch() {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Card bear = addCard("Grizzly Bears", player);
        String trigger = "T:Mode$ ChangesZoneAll | TriggerZones$ Battlefield | Origin$ Any | Destination$ Graveyard"
                + " | ValidCards$ Creature | Execute$ Gain";
        Card surviving = observer(player, "Surviving Graveyard Observer", trigger);
        Card departing = observer(player, "Departing Graveyard Observer", trigger);
        observeChoice(player, List.of(bear, departing));

        resolve(game, spell(player, EFFECT));

        assertEquals(triggers(game, surviving, TriggerType.ChangesZoneAll), 2);
        assertEquals(triggers(game, departing, TriggerType.ChangesZoneAll), 0);
    }

    @Test
    public void directEventsAndOrdinaryWaitingEventsShareTheQueue() {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Card devil = addCard("Mayhem Devil", player);
        Card first = addCard("Grizzly Bears", player);
        Card second = addCard("Elvish Mystic", player);
        List<Card> selections = new ArrayList<>(List.of(first, second));
        choose(player, (min, max, legal) -> new CardCollection(selections.remove(0)));
        Card spell = scripted(player, ZoneType.Hand, "Name:Two Sacrifice Instructions", "Types:Instant", "ManaCost:0",
                "A:SP$ Sacrifice | Defined$ You | SacValid$ Creature | SubAbility$ Batch",
                "SVar:Batch:DB$ " + EFFECT);
        SpellAbility ability = spell.getFirstSpellAbility();
        ability.setActivatingPlayer(player);

        resolve(game, ability);

        assertEquals(triggers(game, devil, TriggerType.Sacrificed), 3);
    }

    @Test
    public void delayedAndServiceTriggersDoNotGetTheExtraOccurrence() {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Card bear = addCard("Grizzly Bears", player);
        Card service = observer(player, "Service Observer",
                "T:Mode$ Sacrificed | ValidPlayer$ You | Static$ True | Execute$ Gain");
        Card delayedSource = observer(player, "Delayed Observer");
        Trigger delayed = TriggerHandler.parseTrigger("Mode$ Sacrificed | ValidPlayer$ You | Execute$ Gain", delayedSource, true);
        SpellAbility spawning = spell(player, EFFECT);
        delayed.setSpawningAbility(spawning);
        game.getTriggerHandler().registerDelayedTrigger(delayed);
        observeChoice(player, List.of(bear));

        resolve(game, spawning);

        assertEquals(triggers(game, service, TriggerType.Sacrificed), 0);
        assertEquals(player.getLife(), 21);
        assertEquals(triggers(game, delayedSource, TriggerType.Sacrificed), 1);
    }

    @Test
    public void panharmoniconStillDoublesOrdinaryEntersTriggers() {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        addCard("Panharmonicon", player);
        Card warden = addCard("Soul Warden", player);
        Card bear = addCardToZone("Grizzly Bears", player, ZoneType.Hand);
        prepare(game);

        game.getAction().moveToPlay(bear, null, null);
        game.getStack().unfreezeStack();
        game.getStack().addAllTriggeredAbilitiesToStack();

        assertEquals(triggers(game, warden, TriggerType.ChangesZone), 2);
    }

    @Test
    public void separateAndCopiedResolutionsHaveTheirOwnEvents() {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Card devil = addCard("Mayhem Devil", player);
        Card first = addCard("Grizzly Bears", player);
        Card second = addCard("Elvish Mystic", player);
        Card third = addCard("Plains", player);
        SpellAbility original = spell(player, EFFECT);
        SpellAbility copy = CardFactory.copySpellAbilityAndPossiblyHost(original, original, player);
        SpellAbility other = spell(player, EFFECT);
        List<Card> choices = new ArrayList<>(List.of(first, second, third));
        choose(player, (min, max, legal) -> new CardCollection(choices.remove(0)));
        prepare(game);
        game.getStack().add(other);
        game.getStack().add(original);
        game.getStack().add(copy);

        for (Card selected : List.of(first, second, third)) {
            resolveTop(game);
            assertFalse(selected.isInPlay());
            assertEquals(triggers(game, devil, TriggerType.Sacrificed), 2);
            resolveTop(game);
            resolveTop(game);
        }
        assertTrue(game.getStack().isEmpty());
    }

    @Test
    public void losingHumilityAndLaterStateBasedMovesDoNotCreateExtraTriggers() {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Card humility = addCard("Humility", player);
        Card devil = addCard("Mayhem Devil", player);
        observeChoice(player, List.of(humility));
        resolve(game, spell(player, EFFECT));
        assertEquals(triggers(game, devil, TriggerType.Sacrificed), 0);

        Card bear = addCard("Grizzly Bears", player);
        Card aura = addCard("Rancor", player);
        aura.attachToEntity(bear, null, true);
        Card observer = observer(player, "Aura Observer",
                "T:Mode$ ChangesZone | Origin$ Battlefield | Destination$ Graveyard | ValidCard$ Enchantment | Execute$ Gain");
        observeChoice(player, List.of(bear));
        resolve(game, spell(player, EFFECT));
        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();

        assertTrue(game.getCardState(aura).isInZone(ZoneType.Graveyard));
        assertEquals(triggers(game, observer, TriggerType.ChangesZone), 1);
    }

    @Test
    public void graveyardSourcesAreUnchangedAndAnEmptyBoardCanSacrifice() {
        Game game = initAndCreateGame();
        Player player = game.getPhaseHandler().getPlayerTurn();
        Card bear = addCard("Grizzly Bears", player);
        Card graveyard = scripted(player, ZoneType.Graveyard, "Name:Graveyard Observer", "ManaCost:1", "Types:Artifact",
                "T:Mode$ Sacrificed | TriggerZones$ Graveyard | ValidPlayer$ You | Execute$ Gain",
                "SVar:Gain:DB$ GainLife | Defined$ You | LifeAmount$ 1");
        observeChoice(player, List.of(bear));
        resolve(game, spell(player, EFFECT));
        assertEquals(triggers(game, graveyard, TriggerType.Sacrificed), 1);
        resolveTop(game);

        Card land = addCard("Plains", player);
        observeChoice(player, List.of(land));
        resolve(game, spell(player, EFFECT));
        assertEquals(triggers(game, graveyard, TriggerType.Sacrificed), 1);
        assertFalse(land.isInPlay());
    }

    private static Card observer(Player player, String name, String... scripts) {
        List<String> lines = new ArrayList<>(List.of("Name:" + name, "ManaCost:1", "Types:Artifact",
                "SVar:Gain:DB$ GainLife | Defined$ You | LifeAmount$ 1"));
        lines.addAll(Arrays.asList(scripts));
        return scripted(player, ZoneType.Battlefield, lines.toArray(String[]::new));
    }

    private static Card scripted(Player player, ZoneType zone, String... lines) {
        Card card = Card.fromPaperCard(new PaperCard(CardRules.fromScript(List.of(lines)), "TEST", CardRarity.Common), player);
        card.setGameTimestamp(player.getGame().getNextTimestamp());
        player.getZone(zone).add(card);
        return card;
    }

    private static SpellAbility spell(Player player, String effect) {
        Card spell = scripted(player, ZoneType.Hand, "Name:Sacrifice Batch Test Spell", "ManaCost:0", "Types:Instant",
                "A:SP$ " + effect + " | SpellDescription$ Sacrifice permanents.");
        SpellAbility ability = spell.getFirstSpellAbility();
        ability.setActivatingPlayer(player);
        return ability;
    }

    private static void observeChoice(Player player, List<Card> cards) {
        choose(player, (min, max, legal) -> {
            assertTrue(legal.containsAll(cards));
            return new CardCollection(cards);
        });
    }

    private static void choose(Player player, SacrificeChoice chooser) {
        player.dangerouslySetController(new PlayerControllerAi(player.getGame(), player, player.getLobbyPlayer()) {
            @Override
            public CardCollectionView choosePermanentsToSacrifice(SpellAbility sa, int min, int max,
                                                                 CardCollectionView legal, String message) {
                return chooser.choose(min, max, legal);
            }

            @Override
            public CardCollectionView orderMoveToZoneList(CardCollectionView cards, ZoneType destination, SpellAbility sa) {
                return cards;
            }
        });
    }

    private interface SacrificeChoice {
        CardCollectionView choose(int min, int max, CardCollectionView legal);
    }

    private static long triggers(Game game, Card card, TriggerType mode) {
        return StreamSupport.stream(game.getStack().spliterator(), false).map(i -> i.getSpellAbility())
                .filter(sa -> sa.isTrigger() && sa.getHostCard().equals(card) && sa.getTrigger().getMode() == mode).count();
    }

    private static void prepare(Game game) {
        game.getAction().checkStaticAbilities();
        game.copyLastState();
        game.getTriggerHandler().resetActiveTriggers();
    }

    private static void resolve(Game game, SpellAbility ability) {
        prepare(game);
        game.getStack().add(ability);
        resolveTop(game);
    }

    private static void resolveTop(Game game) {
        game.getStack().resolveStack();
        game.getStack().unfreezeStack();
        game.getStack().addAllTriggeredAbilitiesToStack();
    }
}
