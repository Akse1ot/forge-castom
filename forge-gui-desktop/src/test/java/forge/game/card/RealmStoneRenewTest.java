package forge.game.card;

import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import forge.ai.AITest;
import forge.ai.AiPlayDecision;
import forge.ai.PlayerControllerAi;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.ApiType;
import forge.game.mana.Mana;
import forge.game.phase.PhaseType;
import forge.game.player.DelayedReveal;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.gamemodes.limited.CardRanker;
import forge.item.PaperCard;
import forge.model.FModel;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static forge.card.MagicColor.BLUE;
import static forge.card.MagicColor.COLORLESS;
import static forge.card.MagicColor.GREEN;
import static org.testng.Assert.*;

public class RealmStoneRenewTest extends AITest {
    private static final String FILTER = "Card.hasAbilityLabelRenew";

    @DataProvider
    public Object[][] counts() {
        return new Object[][] {{0}, {1}, {2}, {3}};
    }

    @Test(dataProvider = "counts")
    public void choosesUpToThreeAtResolution(int count) {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Card stone = addCard("Realm Stone", player);
        List<Card> eligible = new ArrayList<>(List.of(
                addCardToZone("Agent of Kotis", player, ZoneType.Graveyard),
                addCardToZone("Freeze Over", player, ZoneType.Graveyard),
                addCardToZone("Dredge the Realms", player, ZoneType.Graveyard)));
        Card flashback = addCardToZone("Ancient Grudge", player, ZoneType.Graveyard);
        Card escape = addCardToZone("Escape Velocity", player, ZoneType.Graveyard);
        Card unearth = addCardToZone("Yotian Frontliner", player, ZoneType.Graveyard);
        Card mentionsRenew = addCardToZone("Reflective Spirit", player, ZoneType.Graveyard);
        mentionsRenew.addSpellAbility(AbilityFactory.getAbility(
                "AB$ Draw | Cost$ 1 | SpellDescription$ Draw a card, then renew your resolve.", mentionsRenew));
        Card otherGraveyard = addCardToZone("Qarsi Revenant", game.getPlayers().get(0), ZoneType.Graveyard);
        fillLibrary(player, 8);

        SpellAbility ability = activateStone(stone, player);
        assertFalse(ability.usesTargeting());
        assertEquals(player.getCardsIn(ZoneType.Hand).size(), 0);
        assertTrue(player.getCardsIn(ZoneType.Graveyard).containsAll(eligible));
        Card lateArrival = addCardToZone("Root Familiar", player, ZoneType.Graveyard);
        lateArrival.addSpellAbility(AbilityFactory.getAbility(
                "AB$ Draw | Cost$ 1 | SpellDescription$ Draw a card.", lateArrival));
        eligible.add(0, lateArrival);
        player.dangerouslySetController(new PlayerControllerAi(game, player, player.getLobbyPlayer()) {
            @Override
            public boolean isAI() {
                return false;
            }

            @Override
            public List<Card> chooseCardsForZoneChange(ZoneType destination, List<ZoneType> origin,
                    SpellAbility sa, CardCollection fetchList, int min, int max, DelayedReveal reveal,
                    String prompt, Player decider) {
                assertEquals(min, 0);
                assertEquals(max, 3);
                assertEquals(new HashSet<>(fetchList), new HashSet<>(eligible));
                return eligible.subList(0, count);
            }
        });

        game.getStack().resolveStack();
        assertEquals(new HashSet<>(player.getCardsIn(ZoneType.Exile)),
                new HashSet<>(eligible.subList(0, count)));
        assertEquals(player.getCardsIn(ZoneType.Hand).size(), count);
        assertTrue(player.getCardsIn(ZoneType.Graveyard).containsAll(List.of(flashback, escape, unearth, mentionsRenew)));
        assertTrue(otherGraveyard.isInZone(ZoneType.Graveyard));
        assertTrue(Iterables.isEmpty(ability.getHostCard().getRemembered()));
    }

    @Test
    public void aiActivatesAndDrawsOnlyForActualExile() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Card stone = addCard("Realm Stone", player);
        Card normal = addCardToZone("Freeze Over", player, ZoneType.Graveyard);
        Card redirected = addCardToZone("Agent of Kotis", player, ZoneType.Graveyard);
        addCardToZone("Ancient Grudge", player, ZoneType.Graveyard);
        fillLibrary(player, 8);
        Card replacement = Card.fromPaperCard(new PaperCard(CardRules.fromScript(List.of(
                "Name:Redirect exile for this test", "ManaCost:0", "Types:Artifact",
                "R:Event$ Moved | ActiveZones$ Battlefield | Origin$ Graveyard | Destination$ Exile"
                        + " | ValidCard$ Card.namedAgent of Kotis | ReplaceWith$ ReturnToLibrary",
                "SVar:ReturnToLibrary:DB$ ChangeZone | Origin$ Graveyard | Destination$ Library"
                        + " | Defined$ ReplacedCard | LibraryPosition$ -1", "Oracle:")), "TST", CardRarity.Common), player);
        player.getZone(ZoneType.Battlefield).add(replacement);

        SpellAbility ability = ability(stone, ApiType.ChangeZone, player);
        PlayerControllerAi ai = (PlayerControllerAi) player.getController();
        player.getManaPool().addMana(new Mana(GREEN, stone, null, player));
        player.getManaPool().addMana(new Mana(BLUE, stone, null, player));
        assertEquals(ai.getAi().canPlaySa(ability), AiPlayDecision.WillPlay);
        assertTrue(ai.playWithRollback(ability, null));
        assertTrue(player.getCardsIn(ZoneType.Graveyard).contains(stone));
        assertTrue(player.getCardsIn(ZoneType.Graveyard).containsAll(List.of(normal, redirected)));
        game.getStack().resolveStack();

        assertEquals(new HashSet<>(player.getCardsIn(ZoneType.Exile)), Set.of(normal));
        assertTrue(player.getCardsIn(ZoneType.Library).contains(redirected));
        assertEquals(player.getCardsIn(ZoneType.Hand).size(), 1);
    }

    @Test
    public void dredgeRenewExilesItsOwnCardAndCopiesTheTarget() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Card target = addCard("Runeclaw Bear", player);
        Card source = addCardToZone("Dredge the Realms", player, ZoneType.Graveyard);
        Card sameName = addCardToZone("Dredge the Realms", player, ZoneType.Graveyard);
        SpellAbility renew = ability(source, ApiType.CopyPermanent, player);
        renew.getTargets().add(target);
        assertTrue(source.isValid(FILTER, player, target, renew));
        assertTrue(renew.getDescription().startsWith("Renew — "));
        assertEquals(renew.getDescription().split("Renew", -1).length, 2);
        for (byte color : new byte[] {GREEN, BLUE, COLORLESS, COLORLESS, COLORLESS}) {
            player.getManaPool().addMana(new Mana(color, target, null, player));
        }
        game.getPhaseHandler().devModeSet(PhaseType.UPKEEP, player);
        assertFalse(renew.canPlay());
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, player);
        assertTrue(renew.canPlay());
        assertTrue(((PlayerControllerAi) player.getController()).playWithRollback(renew, sa -> {
            sa.resetTargets();
            sa.getTargets().add(target);
        }));
        assertTrue(player.getCardsIn(ZoneType.Exile).contains(source));
        assertTrue(player.getCardsIn(ZoneType.Graveyard).contains(sameName));
        game.getStack().resolveStack();
        assertTrue(player.getCardsIn(ZoneType.Battlefield).anyMatch(c ->
                c.isToken() && c.getName().equals(target.getName()) && c.getNetPower() == 2 && c.getNetToughness() == 2));
    }

    @Test
    public void entersAndMillsFourAndCanTapForColorless() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        fillLibrary(player, 8);
        Card stone = game.getAction().moveToPlay(addCardToZone("Realm Stone", player, ZoneType.Hand), player, null, null);
        game.getTriggerHandler().runWaitingTriggers();
        game.getStack().addAllTriggeredAbilitiesToStack();
        game.getStack().resolveStack();
        assertEquals(player.getCardsIn(ZoneType.Graveyard).size(), 4);

        SpellAbility mana = ability(stone, ApiType.Mana, player);
        assertTrue(mana.isManaAbility());
        assertTrue(((PlayerControllerAi) player.getController()).playWithRollback(mana, null));
        assertEquals(player.getManaPool().totalMana(), 1);
        assertTrue(player.getManaPool().iterator().next().isColorless());
        assertTrue(stone.isTapped());
    }

    @Test
    public void limitedHintsMatchOfficialAndCustomRenewCards() {
        PaperCard stone = FModel.getMagicDb().getCommonCards().getCard("Realm Stone", "TWDS");
        assertNotNull(stone);
        PaperCard official = FModel.getMagicDb().getCommonCards().getCard("Champion of Dusan");
        PaperCard custom = FModel.getMagicDb().getCommonCards().getCard("Dredge the Realms", "TWDS");
        PaperCard mentionsRenew = FModel.getMagicDb().getCommonCards().getCard("Reflective Spirit", "TWDS");
        PaperCard flashback = FModel.getMagicDb().getCommonCards().getCard("Ancient Grudge");
        var hints = stone.getRules().getAiHints().getDeckHints();
        assertEquals(new HashSet<>(Lists.newArrayList(
                hints.filter(List.of(official, custom, mentionsRenew, flashback)))), Set.of(official, custom));
        for (PaperCard card : List.of(official, custom, mentionsRenew, flashback)) {
            double base = CardRanker.getScores(List.of(card)).get(0).getLeft();
            double withStone = CardRanker.getScores(List.of(card, stone)).get(0).getLeft();
            if (card == official || card == custom) {
                assertTrue(withStone > base, card.getName());
            } else {
                assertEquals(withStone, base, card.getName());
            }
        }
    }

    private SpellAbility activateStone(Card stone, Player player) {
        SpellAbility ability = ability(stone, ApiType.ChangeZone, player);
        player.getManaPool().addMana(new Mana(GREEN, stone, null, player));
        player.getManaPool().addMana(new Mana(BLUE, stone, null, player));
        assertTrue(((PlayerControllerAi) player.getController()).playWithRollback(ability, null));
        assertTrue(player.getCardsIn(ZoneType.Graveyard).contains(stone));
        assertTrue(stone.isTapped());
        assertFalse(player.getGame().getStack().isEmpty());
        return ability;
    }

    private SpellAbility ability(Card card, ApiType api, Player activator) {
        SpellAbility ability = card.getSpellAbilities().stream()
                .filter(sa -> sa.isActivatedAbility() && sa.getApi() == api).findFirst().orElseThrow();
        ability.setActivatingPlayer(activator);
        return ability;
    }
}
