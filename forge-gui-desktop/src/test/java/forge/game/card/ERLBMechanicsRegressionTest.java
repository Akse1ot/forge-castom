package forge.game.card;

import forge.StaticData;
import forge.ai.AITest;
import forge.ai.ComputerUtil;
import forge.ai.ComputerUtilMana;
import forge.ai.PlayerControllerAi;
import forge.card.CardStateName;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.List;
import java.util.Set;

import static org.testng.Assert.*;

public class ERLBMechanicsRegressionTest extends AITest {
    private static SpellAbility spiritAsh(Card card, Player player) {
        return card.getAllPossibleAbilities(player, false).stream().filter(SpellAbility::isSpiritAsh)
                .findFirst().orElseThrow();
    }

    private PlayerControllerAi stockAi(Player player) {
        for (Player participant : player.getGame().getPlayers()) {
            fillLibrary(participant, 12);
        }
        return (PlayerControllerAi) player.getController();
    }

    private static SpellAbility choose(PlayerControllerAi controller) {
        List<SpellAbility> choice = controller.chooseSpellAbilityToPlay();
        assertNotNull(choice, "Stock AI passed priority");
        assertFalse(choice.isEmpty(), "Stock AI passed priority");
        return choice.get(0);
    }

    @Test
    public void stockAiChoosesFingercreeperSpiritAshAndCreatesCountersForPaidX() {
        var game = initAndCreateGame();
        var player = game.getPlayers().get(1);
        var ai = stockAi(player);
        Card host = addCardToZone("Fingercreeper", player, ZoneType.Graveyard);
        assertEquals(host.getSetCode(), "ERLB");
        SpellAbility generated = spiritAsh(host, player);
        assertEquals(generated.getParam("WithCountersType"), "P1P1");
        assertEquals(generated.getParam("WithCountersAmount"), "X");
        addCards("Forest", 5, player);

        SpellAbility action = choose(ai);
        assertEquals(action.getHostCard(), host);
        assertTrue(action.isSpiritAsh());
        assertTrue(ai.playChosenSpellAbility(action));
        assertTrue(game.getCardState(host).isInZone(ZoneType.Exile));
        game.getStack().resolveStack();
        Card copy = findCardWithName(game, "Fingercreeper");
        assertNotNull(copy);
        assertTrue(copy.isToken());
        assertTrue(copy.getType().isEnchantment());
        assertTrue(copy.getType().hasSubtype("Spirit"));
        assertEquals(copy.getCounters(CounterEnumType.P1P1), 2);
    }

    @Test
    public void igonRequiresAnOpposingDragonOnlyAsAnActivationRestriction() {
        var game = initAndCreateGame();
        var player = game.getPlayers().get(1);
        var ai = stockAi(player);
        var opponent = player.getOpponents().get(0);
        Card igon = addCardToZone("Igon Drake Warrior", player, ZoneType.Graveyard);
        assertEquals(igon.getSetCode(), "ERLB");
        SpellAbility ability = spiritAsh(igon, player);
        ability.setActivatingPlayer(player);
        assertFalse(ability.canPlay());
        addCard("Shivan Dragon", player);
        assertFalse(ability.canPlay(), "A friendly Dragon is insufficient");
        List<SpellAbility> withoutDragon = ai.chooseSpellAbilityToPlay();
        assertTrue(withoutDragon == null || withoutDragon.isEmpty());

        Card enemy = addCard("Shivan Dragon", opponent);
        assertTrue(ability.canPlay());
        SpellAbility action = choose(ai);
        assertEquals(action.getHostCard(), igon);
        assertTrue(action.isSpiritAsh());
        assertTrue(ai.playChosenSpellAbility(action));
        game.getAction().moveToGraveyard(enemy, null);
        game.getStack().resolveStack();
        assertNotNull(findCardWithName(game, "Igon Drake Warrior"));
    }

    @Test
    public void spiritcallerGrantsAndWithdrawsAshWithoutChangingThePrintedCost() {
        var game = initAndCreateGame();
        var player = game.getPlayers().get(1);
        var bear = addCardToZone("Grizzly Bears", player, ZoneType.Graveyard);
        var snail = addCard("Spiritcaller Snail", player);
        assertEquals(snail.getSetCode(), "ERLB");
        game.getAction().checkStaticAbilities();
        assertEquals(spiritAsh(bear, player).getPayCosts().getTotalMana(), bear.getManaCost());
        game.getAction().moveToGraveyard(snail, null);
        game.getAction().checkStaticAbilities();
        assertTrue(bear.getAllPossibleAbilities(player, false).stream().noneMatch(SpellAbility::isSpiritAsh));
    }

    @Test
    public void ashOfWarAndBothModifiedWaysExpressionsFollowTheEquippedCreature() {
        var game = initAndCreateGame();
        var player = game.getPlayers().get(1);
        var first = addCard("Grizzly Bears", player);
        var second = addCard("Runeclaw Bear", player);
        var standard = addCard("Commanders Standard", player);
        var resolve = addCard("Royal Knights Resolve", player);
        assertEquals(standard.getSetCode(), "ERLB");
        assertEquals(resolve.getSetCode(), "ERLB");
        var create = AbilityFactory.getAbility(standard, "TrigToken");
        create.setActivatingPlayer(player);
        assertEquals(AbilityUtils.calculateAmount(standard, "X", create), 0);
        standard.attachToEntity(first, null);
        resolve.attachToEntity(standard, null);
        game.getAction().checkStaticAbilities();
        assertEquals(first.getModificationTypes(), Set.of(ModificationType.EQUIPMENT, ModificationType.AURA));
        assertEquals(first.getNetPower(), 5);
        assertEquals(first.getNetToughness(), 5);
        assertEquals(AbilityUtils.calculateAmount(standard, "X", create), 4);
        standard.attachToEntity(second, null);
        game.getAction().checkStaticAbilities();
        assertEquals(first.getNetPower(), 2);
        assertEquals(second.getNetPower(), 5);
        addCard("Holy Strength", player.getOpponents().get(0)).attachToEntity(first, null);
        assertFalse(first.isModified());
    }

    @Test
    public void commandersStandardCreatesTwiceTheModificationCountAndExilesTheTokensAtCombatEnd() {
        var game = initAndCreateGame();
        var player = game.getPlayers().get(1);
        var bearer = addCard("Grizzly Bears", player);
        var standard = addCard("Commanders Standard", player);
        var aura = addCard("Lions Claw", player);
        standard.attachToEntity(bearer, null);
        aura.attachToEntity(standard, null);
        game.getAction().checkStaticAbilities();
        game.copyLastState();
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_BEGIN, player);
        game.getTriggerHandler().resetActiveTriggers();
        game.getTriggerHandler().runTrigger(TriggerType.Phase, AbilityKey.mapFromPlayer(player), false);
        game.getTriggerHandler().runWaitingTriggers();
        game.getStack().addAllTriggeredAbilitiesToStack();
        assertFalse(game.getStack().isEmpty());
        game.getStack().resolveStack();
        var tokens = player.getCardsIn(ZoneType.Battlefield).stream().filter(Card::isToken).toList();
        assertEquals(tokens.size(), 4);
        assertTrue(tokens.stream().allMatch(card -> card.hasKeyword(Keyword.HASTE) && card.getType().isEnchantment()));

        game.copyLastState();
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_END, player);
        game.getTriggerHandler().resetActiveTriggers();
        game.getTriggerHandler().runTrigger(TriggerType.Phase, AbilityKey.mapFromPlayer(player), false);
        game.getTriggerHandler().runWaitingTriggers();
        game.getStack().addAllTriggeredAbilitiesToStack();
        assertFalse(game.getStack().isEmpty());
        game.getStack().resolveStack();
        for (Card token : tokens) {
            assertFalse(game.getCardState(token).isInPlay());
        }
    }

    @Test
    public void stockAiChoosesAnAshOfWarSpellAndTargetsItsOwnCreature() {
        var game = initAndCreateGame();
        var player = game.getPlayers().get(1);
        var ai = stockAi(player);
        Card bearer = addCard("Serra Angel", player);
        addCard("Shivan Dragon", player.getOpponents().get(0));
        Card aura = addCardToZone("Royal Knights Resolve", player, ZoneType.Hand);
        assertEquals(aura.getSetCode(), "ERLB");
        addCards("Plains", 3, player);
        addCards("Forest", 3, player);
        addCards("Island", 3, player);
        SpellAbility action = choose(ai);
        assertEquals(action.getHostCard(), aura);
        assertEquals(action.getTargetCard(), bearer);
        assertTrue(ai.playChosenSpellAbility(action));
        game.getStack().resolveStack();
        assertTrue(game.getCardState(aura).isAttachedToEntity(bearer));
        assertTrue(bearer.isModified());
    }

    @Test
    public void stockAiUsesARuneToGiveBanishedKnightOlegTwoModificationTypes() {
        var game = initAndCreateGame();
        var player = game.getPlayers().get(1);
        var ai = stockAi(player);
        Card knight = addCard("Banished Knight Oleg", player);
        assertEquals(knight.getSetCode(), "ERLB");
        addCard("Bonesplitter", player).attachToEntity(knight, null);
        Card rune = addToken("c_a_Rune_sac", player);
        game.getAction().checkStaticAbilities();
        assertFalse(knight.hasKeyword(Keyword.DOUBLE_STRIKE));

        SpellAbility action = choose(ai);
        assertEquals(action.getHostCard(), rune);
        assertEquals(action.getTargetCard(), knight);
        assertTrue(ai.playChosenSpellAbility(action));
        game.getStack().resolveStack();
        assertEquals(knight.getModificationTypes(), Set.of(ModificationType.EQUIPMENT, ModificationType.COUNTER));
        assertTrue(knight.hasKeyword(Keyword.DOUBLE_STRIKE));
    }

    @Test
    public void stockAiSelectsCausalityFromBothModalFacesAndPaysForMatchingMaterials() {
        var game = initAndCreateGame();
        var player = game.getPlayers().get(1);
        var opponent = player.getOpponents().get(0);
        var ai = stockAi(player);
        var host = addCardToZone("Law of Regression", player, ZoneType.Hand);
        assertEquals(host.getSetCode(), "ERLB");
        for (int i = 0; i < 5; i++) {
            addCardToZone("Sol Ring", player, ZoneType.Graveyard);
        }
        Card enemy = addCard("Akroma's Memorial", opponent);
        addCard("Plains", player);

        SpellAbility action = choose(ai);
        assertEquals(action.getHostCard(), host);
        assertEquals(action.getCardState().getStateName(), CardStateName.Backside);
        assertTrue(ai.playChosenSpellAbility(action));
        assertEquals(countCardsWithName(game, "Sol Ring", ZoneType.Exile), 4);
        game.getStack().resolveStack();
        assertTrue(game.getCardState(enemy).isInZone(ZoneType.Exile));
    }

    @Test
    public void bernahlTargetsTwoFriendlyObjectsAndCanMoveAshOfWarOntoEquipment() {
        var game = initAndCreateGame();
        var player = game.getPlayers().get(1);
        var rival = player.getOpponents().get(0);
        Card walker = addCard("Knight Bernahl", player);
        Card original = addCard("Grizzly Bears", player);
        Card recipient = addCard("Runeclaw Bear", player);
        Card equipment = addCard("Bonesplitter", player);
        Card aura = addCard("Lions Claw", player);
        Card foreignAura = addCard("Holy Strength", rival);
        Card foreignCreature = addCard("Runeclaw Bear", rival);
        equipment.attachToEntity(recipient, null);
        aura.attachToEntity(original, null);
        foreignAura.attachToEntity(foreignCreature, null);
        game.getAction().checkStaticAbilities();
        assertEquals(walker.getSetCode(), "ERLB");
        SpellAbility action = bernahlAuraAbility(walker, player);
        assertTrue(action.canTarget(aura));
        assertFalse(action.canTarget(equipment));
        assertFalse(action.canTarget(foreignAura));
        assertTrue(action.getSubAbility().canTarget(equipment));
        assertFalse(action.getSubAbility().canTarget(foreignCreature));
        action.getTargets().add(aura);
        action.getSubAbility().getTargets().add(equipment);
        assertTrue(ComputerUtil.handlePlayingSpellAbility(player, action, null));
        game.getStack().resolveStack();
        assertTrue(aura.isAttachedToEntity(equipment));
        assertTrue(recipient.hasKeyword(Keyword.TRAMPLE));
        assertFalse(original.hasKeyword(Keyword.TRAMPLE));
    }

    @Test
    public void bernahlCannotAttachAnOrdinaryCreatureAuraToEquipment() {
        var game = initAndCreateGame();
        var player = game.getPlayers().get(1);
        var walker = addCard("Knight Bernahl", player);
        var creature = addCard("Grizzly Bears", player);
        var aura = addCard("Holy Strength", player);
        var equipment = addCard("Bonesplitter", player);
        aura.attachToEntity(creature, null);
        SpellAbility action = bernahlAuraAbility(walker, player);
        assertTrue(action.getSubAbility().canTarget(equipment),
                "The ability targets a permanent regardless of the Aura's enchant restriction");
        action.getTargets().add(aura);
        action.getSubAbility().getTargets().add(equipment);
        assertTrue(ComputerUtil.handlePlayingSpellAbility(player, action, null));
        game.getStack().resolveStack();
        assertTrue(aura.isAttachedToEntity(creature));
        assertFalse(aura.isAttachedToEntity(equipment));
    }

    private static SpellAbility bernahlAuraAbility(Card walker, Player player) {
        assertEquals(walker.getSetCode(), "ERLB");
        SpellAbility action = walker.getSpellAbilities().stream()
                .filter(sa -> "AttachAura".equals(sa.getParam("SubAbility"))).findFirst().orElseThrow();
        action.setActivatingPlayer(player);
        action.getSubAbility().setActivatingPlayer(player);
        return action;
    }

    @Test
    public void hornsentNeedsTwoGreenSourcesEvenWhenThreeManaIsAvailable() {
        var player = initAndCreateGame().getPlayers().get(1);
        var hornsent = addCardToZone("Hornsent", player, ZoneType.Hand);
        assertEquals(hornsent.getSetCode(), "ERLB");
        var action = hornsent.getFirstSpellAbility();
        action.setActivatingPlayer(player);
        addCard("Forest", player);
        addCards("Plains", 2, player);
        assertFalse(ComputerUtilMana.canPayManaCost(action, player, 0, false));
        addCard("Forest", player);
        assertTrue(ComputerUtilMana.canPayManaCost(action, player, 0, false));
    }

    @Test
    public void valiantGargoyleTriggersArtifactDeathAbilities() {
        var game = initAndCreateGame();
        var player = game.getPlayers().get(1);
        var gargoyle = addCard("Valiant Gargoyle", player);
        var elemer = addCard("Elemer of the Briar", player);
        assertEquals(gargoyle.getSetCode(), "ERLB");
        fillLibrary(player, 3);
        game.copyLastState();
        game.getTriggerHandler().resetActiveTriggers();
        game.getAction().moveToGraveyard(gargoyle, null);
        game.getTriggerHandler().runWaitingTriggers();
        game.getStack().addAllTriggeredAbilitiesToStack();
        assertFalse(game.getStack().isEmpty());
        assertEquals(game.getStack().peekAbility().getHostCard(), elemer);
        game.getStack().resolveStack();
        assertEquals(player.getCardsIn(ZoneType.Exile).size(), 1);
    }

    @Test
    public void registeredTypesMatchPrintedRulesAndGameSelectorCategories() {
        var db = StaticData.instance().getCommonCards();
        var game = initAndCreateGame();
        var player = game.getPlayers().get(1);
        Card leda = addCard("Needle Knight Leda", player);
        assertTrue(leda.getType().isLegendary());
        Card duplicate = addCard("Needle Knight Leda", player);
        assertEquals(duplicate.getSetCode(), "ERLB");
        game.getAction().checkStateEffects(true);
        assertEquals(countCardsWithName(game, "Needle Knight Leda"), 1);
        var gargoyle = db.getCard("Valiant Gargoyle", "ERLB").getRules().getType();
        assertTrue(gargoyle.isArtifact());
        assertTrue(gargoyle.isCreature());
        assertEquals(gargoyle.getCreatureTypes(), Set.of("Gargoyle"));
        var dame = db.getCard("Chanting Winged Dame", "ERLB").getRules().getType();
        assertEquals(dame.getCreatureTypes(), Set.of("Bat", "Bard"));
        var leonine = db.getCard("Leonine Misbegotten", "ERLB").getRules().getType();
        assertEquals(leonine.getCreatureTypes(), Set.of("Misbegotten", "Warrior"));
        var godrick = db.getCard("Godrick the Grafted", "ERLB").getRules().getOtherPart().getType();
        assertTrue(godrick.isLegendary());
        assertEquals(godrick.getCreatureTypes(), Set.of("Demigod"));
        var ranni = db.getCard("Lunar Princess Ranni", "ERLB").getRules().getType();
        assertEquals(ranni.getPlaneswalkerTypes(), Set.of("Ranni"));
    }

    @Test
    public void serroshAndRoderikaSpiritAreEnchantmentCreaturesAndLoboStaysLegendary() {
        var tokenDb = StaticData.instance().getAllTokens();
        for (String token : List.of("serrosh", "u_1_1_enchantment_spirit")) {
            var type = tokenDb.getToken(token, "ERLB").getRules().getType();
            assertTrue(type.isEnchantment(), token);
            assertTrue(type.isCreature(), token);
            assertTrue(type.hasSubtype("Spirit"), token);
        }
        assertTrue(tokenDb.getToken("lobo", "ERLB").getRules().getType().isLegendary());
    }

    @Test
    public void serroshAndRoderikasSpiritActuallyTriggerHornsent() {
        var game = initAndCreateGame();
        var player = game.getPlayers().get(1);
        addCard("Hornsent", player);
        var godfrey = game.getAction().moveToPlay(
                addCardToZone("Godfrey, First Elden Lord", player, ZoneType.Hand),
                player, null, AbilityKey.newMap());
        var roderika = game.getAction().moveToPlay(
                addCardToZone("Roderika the Spirit Tuner", player, ZoneType.Hand),
                player, null, AbilityKey.newMap());
        game.getAction().checkStaticAbilities();
        game.copyLastState();
        game.getTriggerHandler().resetActiveTriggers();
        for (var walker : List.of(godfrey, roderika)) {
            var action = walker.getSpellAbilities().stream()
                    .filter(sa -> Set.of("serrosh", "u_1_1_enchantment_spirit").contains(
                            sa.getParamOrDefault("TokenScript", "")))
                    .findFirst().orElseThrow();
            action.setActivatingPlayer(player);
            assertTrue(ComputerUtil.handlePlayingSpellAbility(player, action, null));
            game.getStack().resolveStack();
            game.getTriggerHandler().runWaitingTriggers();
            game.getStack().addAllTriggeredAbilitiesToStack();
            assertFalse(game.getStack().isEmpty());
            game.getStack().resolveStack();
        }
        assertEquals(player.getCardsIn(ZoneType.Battlefield).stream()
                .filter(card -> card.isToken() && card.getType().hasSubtype("Rune")).count(), 2L);
    }

    @DataProvider
    public Object[][] ranniDestructionCases() {
        return new Object[][] {
                {"Isamaru, Hound of Konda", false, ZoneType.Graveyard, 1},
                {"Avacyn, Angel of Hope", false, ZoneType.Battlefield, 1},
                {"Grizzly Bears", false, ZoneType.Graveyard, 0},
                {"Isamaru, Hound of Konda", true, ZoneType.Battlefield, 0}
        };
    }

    @Test(dataProvider = "ranniDestructionCases")
    public void ranniDrawsForALegalLegendaryTargetEvenIfItSurvives(
            String targetName, boolean gainShroud, ZoneType expectedZone, int expectedDraws) {
        var game = initAndCreateGame();
        var player = game.getPlayers().get(1);
        fillLibrary(player, 3);
        var walker = game.getAction().moveToPlay(
                addCardToZone("Lunar Princess Ranni", player, ZoneType.Hand),
                player, null, AbilityKey.newMap());
        assertEquals(walker.getSetCode(), "ERLB");
        Card target = addCard(targetName, player);
        game.getAction().checkStaticAbilities();
        var action = walker.getSpellAbilities().stream()
                .filter(sa -> sa.getApi() == ApiType.Destroy).findFirst().orElseThrow();
        action.setActivatingPlayer(player);
        assertTrue(action.canTarget(target));
        action.getTargets().add(target);
        assertTrue(ComputerUtil.handlePlayingSpellAbility(player, action, null));
        assertEquals(walker.getCounters(CounterEnumType.LOYALTY), 1);
        if (gainShroud) {
            target.addIntrinsicKeyword("Shroud");
            game.getAction().checkStaticAbilities();
            assertFalse(game.getStack().peekAbility().canTarget(target, true));
        }

        game.getStack().resolveStack();
        assertTrue(game.getCardState(target).isInZone(expectedZone), targetName);
        assertEquals(player.getCardsIn(ZoneType.Hand).size(), expectedDraws, targetName);
    }
}
