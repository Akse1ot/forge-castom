package forge.game.ability.effects;

import java.util.List;

import forge.ai.AITest;
import forge.card.CardStateName;
import forge.card.CardRules;
import forge.card.CardRarity;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardCopyService;
import forge.game.card.CardFactory;
import forge.game.card.CounterEnumType;
import forge.game.card.CardCollection;
import forge.game.combat.Combat;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.replacement.ReplacementHandler;
import forge.game.staticability.StaticAbility;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.trigger.TriggerHandler;
import forge.game.ability.AbilityKey;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import static org.testng.Assert.*;

public class RemoveRulesTextEffectTest extends AITest {
    private SpellAbility spell(Game game, Player player, String name) {
        Card card = createCard(name, player);
        card.setGameTimestamp(game.getNextTimestamp());
        game.getStackZone().add(card);
        SpellAbility spell = card.getFirstSpellAbility();
        spell.setActivatingPlayer(player);
        card.setCastSA(spell);
        card.setCastFrom(player.getZone(ZoneType.Hand));
        game.getStack().add(spell);
        return game.getStack().peekAbility();
    }

    private SpellAbility wipe(SpellAbility target) {
        Card source = createCard("Island", target.getActivatingPlayer());
        SpellAbility wipe = AbilityFactory.getAbility(
                "SP$ ChangeText | TargetType$ Spell | ValidTgts$ Creature | TgtZone$ Stack"
                + " | RemoveRulesText$ True | Duration$ Permanent | IsCurse$ True"
                + " | SpellDescription$ Target creature spell loses all text.", source);
        wipe.setActivatingPlayer(source.getController());
        wipe.getTargets().add(target);
        return wipe;
    }

    private void resolveWipe(SpellAbility target) {
        AbilityUtils.resolve(wipe(target));
    }

    private Card resolveCreature(Game game, SpellAbility spell) {
        game.getStack().resolveStack();
        return game.getCardState(spell.getHostCard());
    }

    @Test
    public void preservesSpellCharacteristicsAndResolvesAsCreature() {
        Game game = initAndCreateGame();
        SpellAbility target = spell(game, game.getPlayers().get(0), "Serra Angel");
        Card card = target.getHostCard();
        String oracle = card.getCurrentState().getOracleText();
        resolveWipe(target);
        assertSame(game.getStack().peekAbility(), target);
        assertEquals(card.getName(), "Serra Angel");
        assertEquals(card.getManaCost().getCMC(), 5);
        assertTrue(card.getType().hasSubtype("Angel"));
        assertTrue(card.getColor().hasWhite());
        assertEquals(card.getNetPower(), 4);
        assertEquals(card.getNetToughness(), 4);
        assertFalse(card.hasKeyword(Keyword.FLYING));
        assertFalse(card.hasKeyword(Keyword.VIGILANCE));
        assertEquals(card.getCurrentState().getOracleText(), oracle);
        Card permanent = resolveCreature(game, target);
        assertTrue(permanent.isInPlay());
        assertFalse(permanent.hasKeyword(Keyword.FLYING));
        assertFalse(permanent.hasKeyword(Keyword.VIGILANCE));
    }

    @Test
    public void rejectsAbilitiesAndNoncreatureSpellsAndIgnoresDepartedTarget() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        SpellAbility target = spell(game, player, "Serra Angel");
        SpellAbility wipe = wipe(target);
        SpellAbility ability = AbilityFactory.getAbility("AB$ Draw | Cost$ 0", target.getHostCard());
        ability.setActivatingPlayer(player);
        assertFalse(wipe.canTargetSpellAbility(ability));
        SpellAbility instant = spell(game, player, "Divination");
        assertFalse(wipe.canTargetSpellAbility(instant));
        SpellAbility counter = AbilityFactory.getAbility("DB$ Counter | TargetType$ Spell | ValidTgts$ Card", wipe.getHostCard());
        counter.setActivatingPlayer(player);
        counter.getTargets().add(target);
        AbilityUtils.resolve(counter);
        AbilityUtils.resolve(wipe);
        assertTrue(game.getCardState(target.getHostCard()).hasKeyword(Keyword.FLYING));
    }

    @Test
    public void retainsGrantedAbilitiesBeforeAndAfterWipeAndRepeatedWipes() {
        Game game = initAndCreateGame();
        SpellAbility target = spell(game, game.getPlayers().get(0), "Serra Angel");
        Card card = target.getHostCard();
        card.addChangedCardKeywords(List.of("Haste"), null, false, game.getNextTimestamp(), null);
        resolveWipe(target);
        assertTrue(card.hasKeyword(Keyword.HASTE));
        card.addChangedCardKeywords(List.of("Trample"), null, false, game.getNextTimestamp(), null);
        resolveWipe(target);
        assertTrue(card.hasKeyword(Keyword.HASTE));
        assertTrue(card.hasKeyword(Keyword.TRAMPLE));
        assertFalse(card.hasKeyword(Keyword.FLYING));
        Card permanent = resolveCreature(game, target);
        assertTrue(permanent.hasKeyword(Keyword.HASTE));
        assertTrue(permanent.hasKeyword(Keyword.TRAMPLE));
    }

    @DataProvider
    public Object[][] entryCreatures() {
        return new Object[][] {{"Elvish Visionary"}, {"Walking Ballista"}, {"Scarwood Treefolk"}, {"Clone"}, {"Voice of All"}};
    }

    @Test(dataProvider = "entryCreatures")
    public void removesOwnEntryTriggersAndReplacements(String name) {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        addCardToZone("Forest", player, ZoneType.Library);
        SpellAbility target = spell(game, player, name);
        target.setXManaCostPaid(3);
        resolveWipe(target);
        assertTrue(target.getHostCard().getTriggers().isEmpty());
        assertTrue(target.getHostCard().getCurrentState().getReplacementEffects(false).isEmpty());
        Card card = resolveCreature(game, target);
        assertEquals(player.getCardsIn(ZoneType.Hand).size(), 0);
        assertEquals(card.getCounters(CounterEnumType.P1P1), 0);
        assertFalse(card.isTapped());
        assertFalse(card.hasChosenColor());
        assertEquals(card.getName(), name);
    }

    @Test
    public void retainsExternalEntryReplacementAndEntryTrigger() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        addCard("Authority of the Consuls", game.getPlayers().get(1));
        game.getTriggerHandler().resetActiveTriggers();
        SpellAbility target = spell(game, player, "Serra Angel");
        resolveWipe(target);
        Card card = resolveCreature(game, target);
        assertTrue(card.isTapped());
        game.getTriggerHandler().runWaitingTriggers();
        game.getStack().addAllTriggeredAbilitiesToStack();
        assertFalse(game.getStack().isEmpty(), "The Authority's external life-gain trigger must remain");
    }

    @DataProvider
    public Object[][] definingCreatures() {
        return new Object[][] {{"Ulamog's Nullifier", Keyword.DEVOID}, {"Changeling Outcast", Keyword.CHANGELING}, {"Tarmogoyf", null}};
    }

    @Test(dataProvider = "definingCreatures")
    public void removesCharacteristicDefiningText(String name, Keyword keyword) {
        Game game = initAndCreateGame();
        SpellAbility target = spell(game, game.getPlayers().get(0), name);
        resolveWipe(target);
        Card card = target.getHostCard();
        if (keyword != null) {
            assertFalse(card.hasKeyword(keyword));
        }
        if (keyword == Keyword.DEVOID) {
            assertFalse(card.getColor().isColorless());
        } else if (keyword == Keyword.CHANGELING) {
            assertFalse(card.getType().hasSubtype("Elf"));
            assertTrue(card.getType().hasSubtype("Shapeshifter"));
        } else {
            assertEquals(card.getNetPower(), 0);
            assertEquals(card.getNetToughness(), 1);
        }
    }

    @Test
    public void preservesTypeLineWordChangesAndLandManaAbilities() {
        Game game = initAndCreateGame();
        SpellAbility target = spell(game, game.getPlayers().get(0), "Serra Angel");
        Card card = target.getHostCard();
        card.addChangedTextTypeWord("Angel", "Elf", game.getNextTimestamp(), 0);
        resolveWipe(target);
        assertTrue(card.getType().hasSubtype("Elf"));
        assertFalse(card.getType().hasSubtype("Angel"));
        card.addType("Land");
        card.addType("Forest");
        game.getAction().checkStaticAbilities();
        Card permanent = resolveCreature(game, target);
        assertFalse(permanent.getManaAbilities().isEmpty());
    }

    @Test
    public void resetsOnZoneChangeButNotPhasingOrTransformation() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        SpellAbility target = spell(game, player, "Delver of Secrets");
        resolveWipe(target);
        Card card = resolveCreature(game, target);
        card.setState(CardStateName.Backside, true);
        assertFalse(card.hasKeyword(Keyword.FLYING));
        card.phase(false);
        assertTrue(card.isPhasedOut());
        card.phase(false);
        assertFalse(card.hasKeyword(Keyword.FLYING));
        card = game.getAction().exile(card, null, null);
        card = game.getAction().moveToPlay(card, null, null);
        assertFalse(card.getTriggers().isEmpty(), "Blink restores Delver's original text");
        card = game.getAction().moveToHand(card, null);
        assertTrue(card.getChangedCardTraitsByText().isEmpty());
        assertFalse(card.getTriggers().isEmpty());
    }

    @Test
    public void lkiAndGameCopiesHaveDifferentSemantics() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        SpellAbility target = spell(game, player, "Serra Angel");
        resolveWipe(target);
        assertFalse(CardCopyService.getLKICopy(target.getHostCard()).hasKeyword(Keyword.FLYING));
        SpellAbility copier = AbilityFactory.getAbility("DB$ CopySpellAbility", createCard("Island", player));
        copier.setActivatingPlayer(player);
        SpellAbility copy = CardFactory.copySpellAbilityAndPossiblyHost(copier, target, player);
        game.getStackZone().add(copy.getHostCard());
        game.getStack().add(copy);
        assertTrue(copy.getHostCard().hasKeyword(Keyword.FLYING));
        resolveWipe(copy);
        assertFalse(copy.getHostCard().hasKeyword(Keyword.FLYING));
        assertTrue(resolveCreature(game, copy).isInPlay());
    }

    @Test
    public void laterCopyEffectDoesNotRestoreErasedText() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        SpellAbility target = spell(game, player, "Serra Angel");
        resolveWipe(target);
        Card card = resolveCreature(game, target);
        Card donor = addCard("Birds of Paradise", player);
        SpellAbility clone = AbilityFactory.getAbility("DB$ Clone | Defined$ Remembered | CloneTarget$ Self", card);
        clone.setActivatingPlayer(player);
        card.addRemembered(donor);
        AbilityUtils.resolve(clone);
        assertEquals(card.getName(), "Birds of Paradise");
        assertFalse(card.hasKeyword(Keyword.FLYING));
        assertTrue(card.getManaAbilities().isEmpty());
    }

    @Test
    public void exchangeOfWordsCanReplaceTheEmptyTextAndRevertIt() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        SpellAbility target = spell(game, player, "Grizzly Bears");
        resolveWipe(target);
        Card blank = resolveCreature(game, target);
        blank.addChangedCardKeywords(List.of("Haste"), null, false, game.getNextTimestamp(), null);
        Card angel = addCard("Serra Angel", player);
        Card exchange = addCard("Exchange of Words", player);
        SpellAbility ability = AbilityFactory.getAbility(exchange.getSVar("DBExchangeText"), exchange);
        ability.setActivatingPlayer(player);
        ability.getTargets().add(blank);
        ability.getTargets().add(angel);
        AbilityUtils.resolve(ability);
        assertTrue(blank.hasKeyword(Keyword.FLYING));
        assertTrue(blank.hasKeyword(Keyword.HASTE));
        assertFalse(angel.hasKeyword(Keyword.FLYING));
        assertFalse(angel.hasKeyword(Keyword.HASTE));
        game.getAction().moveToGraveyard(exchange, null);
        assertFalse(blank.hasKeyword(Keyword.FLYING));
        assertTrue(blank.hasKeyword(Keyword.HASTE));
        assertTrue(angel.hasKeyword(Keyword.FLYING));
    }

    @Test
    public void contradictRealityStillReplacesTheResolvingSpell() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        addCardToZone("Forest", player, ZoneType.Library);
        SpellAbility target = spell(game, player, "Divination");
        Card source = createCard("Contradict Reality", player);
        SpellAbility ability = source.getFirstSpellAbility();
        ability.setActivatingPlayer(player);
        ability.getTargets().add(target);
        AbilityUtils.resolve(ability);
        assertTrue(target.hasResolvingAbilityReplacement());
        game.getStack().resolveStack();
        assertEquals(player.getCardsIn(ZoneType.Hand).size(), 1);
        assertEquals(player.getCardsIn(ZoneType.Library).size(), 0);
    }

    @DataProvider
    public Object[][] paidKeywords() {
        return new Object[][] {{"Dash:1 R", false}, {"Dash:1 R", true}, {"Blitz:1 R", false}, {"Blitz:1 R", true}, {"Warp:1 R", false}, {"Warp:1 R", true}};
    }

    @Test(dataProvider = "paidKeywords")
    public void onlyCreatesDelayedTriggersWhileThePaidKeywordSurvives(String keyword, boolean blank) {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        Card card = createCard("Grizzly Bears", player);
        KeywordInterface instance = card.addIntrinsicKeyword(keyword);
        SpellAbility target = instance.getAbilities().iterator().next();
        target.setActivatingPlayer(player);
        game.getStackZone().add(card);
        card.setCastSA(target);
        card.setCastFrom(player.getZone(ZoneType.Hand));
        game.getStack().add(target);
        if (blank) {
            resolveWipe(target);
        }
        Card permanent = resolveCreature(game, target);
        assertEquals(permanent.hasSVar("EndOfTurnLeavePlay"), !blank);
        game.getPhaseHandler().devModeSet(PhaseType.END_OF_TURN, player);
        game.getTriggerHandler().runTrigger(TriggerType.Phase, AbilityKey.mapFromPlayer(player), false);
        game.getTriggerHandler().runWaitingTriggers();
        game.getStack().addAllTriggeredAbilitiesToStack();
        assertEquals(game.getStack().isEmpty(), blank);
        if (!blank) {
            game.getStack().resolveStack();
            assertFalse(game.getCardState(permanent).isInPlay());
        }
    }

    @Test
    public void evokePaymentSurvivesButItsEntrySacrificeDoesNot() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        Card card = createCard("Mulldrifter", player);
        SpellAbility target = card.getKeywords(Keyword.EVOKE).iterator().next().getAbilities().iterator().next();
        target.setActivatingPlayer(player);
        game.getStackZone().add(card);
        card.setCastSA(target);
        game.getStack().add(target);
        resolveWipe(target);
        assertTrue(target.isEvoke());
        Card permanent = resolveCreature(game, target);
        assertTrue(permanent.isInPlay());
        assertTrue(game.getStack().isEmpty());
    }

    @Test
    public void doesNotEraseAnAlreadyTriggeredCastAbility() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        SpellAbility target = spell(game, player, "Ulamog, the Ceaseless Hunger");
        // A cast trigger that has already triggered is an independent stack object.
        SpellAbility trigger = AbilityFactory.getAbility("DB$ GainLife | Defined$ You | LifeAmount$ 3", target.getHostCard());
        trigger.setActivatingPlayer(player);
        trigger.setTrigger(TriggerHandler.parseTrigger("Mode$ SpellCast | ValidCard$ Card.Self", target.getHostCard(), true));
        game.getStack().add(trigger);
        int life = player.getLife();
        resolveWipe(target);
        assertSame(game.getStack().peekAbility(), trigger);
        game.getStack().resolveStack();
        assertEquals(player.getLife(), life + 3);
        assertTrue(resolveCreature(game, target).isInPlay());
    }

    @DataProvider
    public Object[][] printedCosts() {
        return new Object[][] {{"Zurgo Bellstriker", Keyword.DASH}, {"Jaxis, the Troublemaker", Keyword.BLITZ}, {"Bygone Colossus", Keyword.WARP}};
    }

    @Test(dataProvider = "printedCosts")
    public void mapsThePaidPrintedInstanceAcrossCastingZoneChange(String name, Keyword keyword) {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        Card card = addCardToZone(name, player, ZoneType.Hand);
        SpellAbility cast = card.getKeywords(keyword).iterator().next().getAbilities().iterator().next();
        cast.setActivatingPlayer(player);
        game.getStack().addAndUnfreeze(cast);
        Card permanent = resolveCreature(game, cast);
        assertTrue(permanent.hasSVar("EndOfTurnLeavePlay"));
    }

    @Test
    public void anotherGrantedInstanceCannotStandInForTheErasedPaidInstance() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        Card card = createCard("Grizzly Bears", player);
        KeywordInterface paid = card.addIntrinsicKeyword("Dash:1 R");
        card.addIntrinsicKeyword("Dash:2 R");
        SpellAbility target = paid.getAbilities().iterator().next();
        target.setActivatingPlayer(player);
        game.getStackZone().add(card);
        card.setCastSA(target);
        card.setCastFrom(player.getZone(ZoneType.Hand));
        game.getStack().add(target);
        resolveWipe(target);
        card.addChangedCardKeywords(List.of("Dash:1 R", "Dash:2 R"), null, false, game.getNextTimestamp(), null);
        assertTrue(card.hasKeyword(Keyword.DASH));
        assertFalse(resolveCreature(game, target).hasSVar("EndOfTurnLeavePlay"));
    }

    @Test
    public void aSurvivingGrantedPaidInstanceStillCreatesItsDelayedTrigger() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        Card card = createCard("Grizzly Bears", player);
        card.addChangedCardKeywords(List.of("Dash:1 R"), null, false, game.getNextTimestamp(), null);
        KeywordInterface paid = card.getKeywords(Keyword.DASH).iterator().next();
        SpellAbility target = paid.getAbilities().iterator().next();
        target.setActivatingPlayer(player);
        game.getStackZone().add(card);
        card.setCastSA(target);
        card.setCastFrom(player.getZone(ZoneType.Hand));
        game.getStack().add(target);
        resolveWipe(target);
        assertTrue(resolveCreature(game, target).hasSVar("EndOfTurnLeavePlay"));
    }

    @DataProvider
    public Object[][] blankOrNot() {
        return new Object[][] {{false}, {true}};
    }

    @Test(dataProvider = "blankOrNot")
    public void sneakStillEntersTappedAndAttacking(boolean blank) {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0), defender = game.getPlayers().get(1);
        Card attacker = addCard("Grizzly Bears", player);
        Combat combat = new Combat(player);
        combat.addAttacker(attacker, defender);
        game.getPhaseHandler().setCombat(combat);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_BLOCKERS, player, false);
        Card card = createCard("Foot Ninjas", player);
        SpellAbility target = card.getKeywords(Keyword.SNEAK).iterator().next().getAbilities().iterator().next();
        target.setActivatingPlayer(player);
        target.getPaidHash().put("Returned", true, new CardCollection(attacker));
        game.getAction().moveToHand(attacker, target);
        game.getStackZone().add(card);
        card.setCastSA(target);
        game.getStack().add(target);
        if (blank) {
            resolveWipe(target);
        }
        Card permanent = resolveCreature(game, target);
        assertTrue(permanent.isTapped());
        assertTrue(game.getCombat().isAttacking(permanent));
        assertSame(game.getCombat().getDefenderByAttacker(permanent), defender);
        assertTrue(player.getCardsIn(ZoneType.Hand).contains(attacker));
    }

    @Test
    public void retainsGrantedNonkeywordTraitsInEveryCategory() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        SpellAbility target = spell(game, player, "Serra Angel");
        Card card = target.getHostCard();
        SpellAbility granted = AbilityFactory.getAbility("AB$ Draw | Cost$ 1", card);
        granted.setIntrinsic(false);
        var trigger = TriggerHandler.parseTrigger("Mode$ ChangesZone | Origin$ Any | Destination$ Battlefield | ValidCard$ Card.Self", card, false);
        trigger.setOverridingAbility(AbilityFactory.getAbility("DB$ GainLife | Defined$ You | LifeAmount$ 1", card));
        var replacement = ReplacementHandler.parseReplacement("Event$ Moved | ValidCard$ Card.Self | Destination$ Battlefield | ActiveZones$ Battlefield | ReplacementResult$ Updated", card, false);
        replacement.setOverridingAbility(AbilityFactory.getAbility("DB$ Tap | ETB$ True | Defined$ ReplacedCard", card));
        var statics = StaticAbility.create("Mode$ Continuous | Affected$ Creature.Self | AddPower$ 1 | AddToughness$ 1", card, card.getCurrentState(), false);
        card.addChangedCardTraits(List.of(granted), List.of(trigger), List.of(replacement), List.of(statics), null, game.getNextTimestamp(), 0);
        resolveWipe(target);
        assertTrue(card.getSpellAbilities().contains(granted));
        assertTrue(card.getTriggers().contains(trigger));
        assertTrue(card.getReplacementEffects().contains(replacement));
        assertTrue(card.getStaticAbilities().contains(statics));
        Card permanent = resolveCreature(game, target);
        assertTrue(permanent.isTapped());
        assertEquals(permanent.getNetPower(), 5);
        game.getTriggerHandler().runWaitingTriggers();
        game.getStack().addAllTriggeredAbilitiesToStack();
        assertFalse(game.getStack().isEmpty());
    }

    @Test
    public void zeroToughnessCreatureDiesWithoutItsOwnEntryCounters() {
        Game game = initAndCreateGame();
        SpellAbility target = spell(game, game.getPlayers().get(0), "Walking Ballista");
        target.setXManaCostPaid(4);
        resolveWipe(target);
        Card card = resolveCreature(game, target);
        assertEquals(target.getXManaCostPaid(), Integer.valueOf(4));
        assertEquals(card.getNetToughness(), 0);
        game.getAction().checkStateEffects(true);
        assertTrue(game.getCardState(card).isInZone(ZoneType.Graveyard));
        assertTrue(game.getCardState(card).getChangedCardTraitsByText().isEmpty());
    }

    @Test
    public void newPermanentCopyDoesNotInheritTheTextWipe() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        SpellAbility target = spell(game, player, "Serra Angel");
        resolveWipe(target);
        Card blank = resolveCreature(game, target);
        Card copy = addCard("Grizzly Bears", player);
        copy.addRemembered(blank);
        SpellAbility clone = AbilityFactory.getAbility("DB$ Clone | Defined$ Remembered | CloneTarget$ Self", copy);
        clone.setActivatingPlayer(player);
        AbilityUtils.resolve(clone);
        assertEquals(copy.getName(), "Serra Angel");
        assertTrue(copy.hasKeyword(Keyword.FLYING));
        assertFalse(blank.hasKeyword(Keyword.FLYING));
    }

    @Test(dataProvider = "printedCosts")
    public void copiedPermanentSpellKeepsItsPaidPrintedKeyword(String name, Keyword keyword) {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        Card card = addCardToZone(name, player, ZoneType.Hand);
        SpellAbility cast = card.getKeywords(keyword).iterator().next().getAbilities().iterator().next();
        cast.setActivatingPlayer(player);
        game.getStack().addAndUnfreeze(cast);
        SpellAbility copier = AbilityFactory.getAbility("DB$ CopySpellAbility", createCard("Island", player));
        copier.setActivatingPlayer(player);
        SpellAbility copy = CardFactory.copySpellAbilityAndPossiblyHost(copier, cast, player);
        game.getStackZone().add(copy.getHostCard());
        game.getStack().add(copy);
        assertTrue(resolveCreature(game, copy).hasSVar("EndOfTurnLeavePlay"));
    }

    @Test(dataProvider = "blankOrNot")
    public void copiedSpellTracksWhichIdenticalPrintedInstanceWasPaid(boolean removePaid) {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(0);
        CardRules rules = CardRules.fromScript(List.of("Name:Two dash instances", "ManaCost:1 R", "Types:Creature Human",
                "PT:2/2", "K:Dash:1 R", "K:Dash:1 R"));
        Card card = CardFactory.getCard(new PaperCard(rules, "TST", CardRarity.Common), player, game);
        player.getZone(ZoneType.Hand).add(card);
        List<KeywordInterface> printed = List.copyOf(card.getKeywords(Keyword.DASH));
        assertEquals(printed.size(), 2);
        SpellAbility cast = printed.get(1).getAbilities().iterator().next();
        cast.setActivatingPlayer(player);
        game.getStack().addAndUnfreeze(cast);
        SpellAbility copier = AbilityFactory.getAbility("DB$ CopySpellAbility", createCard("Island", player));
        copier.setActivatingPlayer(player);
        SpellAbility copy = CardFactory.copySpellAbilityAndPossiblyHost(copier, cast, player);
        game.getStackZone().add(copy.getHostCard());
        game.getStack().add(copy);
        List<KeywordInterface> copiedKeywords = List.copyOf(copy.getHostCard().getKeywords(Keyword.DASH));
        copy.getHostCard().addChangedCardKeywordsInternal(List.of(), List.of(copiedKeywords.get(removePaid ? 1 : 0)),
                false, game.getNextTimestamp(), null, true);
        assertEquals(resolveCreature(game, copy).hasSVar("EndOfTurnLeavePlay"), !removePaid);
    }

    @Test
    public void rejectsUnsupportedDurationAndConflictingTextModes() {
        Game game = initAndCreateGame();
        SpellAbility target = spell(game, game.getPlayers().get(0), "Serra Angel");
        SpellAbility wipe = wipe(target);
        wipe.putParam("Duration", "UntilEndOfTurn");
        assertThrows(IllegalArgumentException.class, () -> AbilityUtils.resolve(wipe));
        wipe.putParam("Duration", "Permanent");
        wipe.putParam("ChangeTypeWord", "Angel Elf");
        assertThrows(IllegalArgumentException.class, () -> AbilityUtils.resolve(wipe));
        assertTrue(target.getHostCard().hasKeyword(Keyword.FLYING));
    }
}
