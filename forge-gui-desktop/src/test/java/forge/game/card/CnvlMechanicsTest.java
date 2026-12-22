package forge.game.card;

import forge.ai.AITest;
import forge.ai.ComputerUtil;
import forge.ai.ComputerUtilCost;
import forge.ai.PlayerControllerAi;
import forge.card.MagicColor;
import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.ability.ApiType;
import forge.game.ability.effects.CharmEffect;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.cost.CostAdjustment;
import forge.game.cost.CostSacrifice;
import forge.game.mana.Mana;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.AlternativeCost;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.WrappedAbility;
import forge.game.zone.ZoneType;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.List;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

public class CnvlMechanicsTest extends AITest {
    @Test
    public void immunityChangesWhatStockAiCanPayForAnOpposingTarget() {
        Game game = initAndCreateGame();
        Player owner = game.getPlayers().get(0);
        Player opponent = game.getPlayers().get(1);
        Card predator = addCard("Freshwinged Predator", owner);
        SpellAbility shock = addCardToZone("Shock", opponent, ZoneType.Hand).getFirstSpellAbility();
        shock.setActivatingPlayer(opponent);
        shock.getTargets().add(predator);
        game.getAction().checkStaticAbilities();
        mana(opponent, shock.getHostCard(), MagicColor.RED);
        assertFalse(ComputerUtilCost.canPayCost(shock, opponent, false));
        mana(opponent, shock.getHostCard(), MagicColor.COLORLESS, MagicColor.COLORLESS);
        assertTrue(ComputerUtilCost.canPayCost(shock, opponent, false));

        SpellAbility friendly = addCardToZone("Shock", owner, ZoneType.Hand).getFirstSpellAbility();
        friendly.setActivatingPlayer(owner);
        friendly.getTargets().add(predator);
        mana(owner, friendly.getHostCard(), MagicColor.RED);
        assertTrue(ComputerUtilCost.canPayCost(friendly, owner, false));
    }

    @Test
    public void stockAiPaysTheSacrificeAndManaToReanimate() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Card hulk = addCardToZone("Voracious Hulk", player, ZoneType.Graveyard);
        SpellAbility action = hulk.getSpellAbilities().stream()
                .filter(sa -> sa.getAlternativeCost() == AlternativeCost.Reanimate).findFirst().orElseThrow();
        action.setActivatingPlayer(player);
        mana(player, hulk, MagicColor.COLORLESS, MagicColor.COLORLESS, MagicColor.COLORLESS, MagicColor.GREEN);
        assertFalse(ComputerUtilCost.canPayCost(action, player, false));
        Card fodder = addCard("Grizzly Bears", player);
        assertTrue(ComputerUtil.handlePlayingSpellAbility(player, action, null));
        assertTrue(game.getCardState(fodder).isInZone(ZoneType.Graveyard));
        drain(game);
        assertTrue(game.getCardState(hulk).isInZone(ZoneType.Battlefield));
    }

    @DataProvider
    public Object[][] librarySizes() {
        return new Object[][] {{12, 11, 19}, {1, 1, 20}};
    }

    @Test(dataProvider = "librarySizes")
    public void stockAiDerangesOnlyWhenItCanAffordToMill(int librarySize, int remaining, int life) {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        Card dread = addCard("Faceless Dread", player);
        fillLibrary(player, librarySize);
        Combat combat = new Combat(player);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, player);
        game.getPhaseHandler().setCombat(combat);
        combat.addAttacker(dread, opponent);
        game.getTriggerHandler().resetActiveTriggers();
        CombatUtil.checkDeclaredAttacker(game, dread, combat, true);
        drain(game);
        assertEquals(player.getCardsIn(ZoneType.Library).size(), remaining);
        assertEquals(opponent.getLife(), life);
    }

    @Test
    public void stockAiCanExileAGraveyardLandForTerritorial() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Card forest = addCardToZone("Forest", player, ZoneType.Graveyard);
        Card elder = addCardToZone("Swamp Elder", player, ZoneType.Hand);
        SpellAbility spell = elder.getFirstSpellAbility();
        spell.setActivatingPlayer(player);
        mana(player, elder, MagicColor.GREEN);
        assertTrue(ComputerUtil.handlePlayingSpellAbility(player, spell, null));
        drain(game);
        Card permanent = game.getCardState(elder);
        game.getAction().checkStaticAbilities();
        assertTrue(game.getCardState(forest).isInZone(ZoneType.Exile), "the AI must choose the land in the graveyard");
        assertFalse(permanent.hasKeyword("Defender"), "the exiled land must belong to this battlefield object");
    }

    @Test
    public void aetherBombSacrificesAsACostOnlyForTheDrawMode() {
        Game game = initAndCreateGame();
        Player caster = game.getPlayers().get(1);
        caster.dangerouslySetController(new PlayerControllerAi(game, caster, caster.getLobbyPlayer()) {
            @Override
            public List<AbilitySub> chooseModeForAbility(SpellAbility spell, List<AbilitySub> possible, int min,
                                                        int num, boolean allowRepeat) {
                assertEquals(min, 1);
                assertEquals(num, 1);
                return new ArrayList<>(List.of(possible.stream().filter(mode -> mode.getApi() == ApiType.Draw)
                        .findFirst().orElseThrow()));
            }
        });
        Card bomb = addCardToZone("Aether Bomb", caster, ZoneType.Hand);
        SpellAbility spell = bomb.getFirstSpellAbility();
        spell.setActivatingPlayer(caster);
        assertEquals(spell.getAdditionalAbilityList("Choices").size(), 3);
        var modes = CharmEffect.makePossibleOptions(spell);
        var mill = modes.stream().filter(mode -> mode.getApi() == ApiType.Mill).findFirst().orElseThrow();
        CharmEffect.chainAbilities(spell, new ArrayList<>(List.of(mill)));
        assertNull(CostAdjustment.adjust(spell.getPayCosts(), spell, false).getCostPartByType(CostSacrifice.class));
        spell.setSubAbility(null);
        var draw = modes.stream().filter(mode -> mode.getApi() == ApiType.Draw).findFirst().orElseThrow();
        CharmEffect.chainAbilities(spell, new ArrayList<>(List.of(draw)));
        assertNotNull(CostAdjustment.adjust(spell.getPayCosts(), spell, false).getCostPartByType(CostSacrifice.class));
        mana(caster, bomb, MagicColor.BLUE, MagicColor.BLUE, MagicColor.BLUE);
        assertFalse(ComputerUtilCost.canPayCost(spell, caster, false));
        Card permanent = addCard("Grizzly Bears", caster);
        fillLibrary(caster, 3);
        assertTrue(ComputerUtil.handlePlayingSpellAbility(caster, spell, null));
        assertTrue(game.getCardState(permanent).isInZone(ZoneType.Graveyard), "payment happens before resolution");
        assertEquals(caster.getCardsIn(ZoneType.Library).size(), 3);
        drain(game);
        assertEquals(caster.getCardsIn(ZoneType.Library).size(), 1);
    }

    @Test
    public void taxCanChangeTheEnteringPermanentsCounters() {
        checkTaxEntry(true);
    }

    @Test
    public void decliningTaxKeepsLifeAndAddsNoCounter() {
        checkTaxEntry(false);
    }

    private void checkTaxEntry(boolean payTax) {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        List<WrappedAbility> choices = new ArrayList<>();
        player.dangerouslySetController(new PlayerControllerAi(game, player, player.getLobbyPlayer()) {
            @Override
            public boolean confirmTrigger(WrappedAbility ability) {
                if (ApiType.Tax.equals(ability.getApi())) {
                    choices.add(ability);
                    return payTax;
                }
                return super.confirmTrigger(ability);
            }
        });
        Card knight = addCardToZone("Knight of Diamonds", player, ZoneType.Hand);
        SpellAbility spell = knight.getFirstSpellAbility();
        spell.setActivatingPlayer(player);
        mana(player, knight, MagicColor.WHITE);
        game.getTriggerHandler().resetActiveTriggers();
        assertTrue(ComputerUtil.handlePlayingSpellAbility(player, spell, null));
        drain(game);
        Card permanent = game.getCardState(knight);
        assertTrue(permanent.isInZone(ZoneType.Battlefield));
        assertEquals(choices.size(), 1);
        assertEquals(permanent.getCounters(CounterEnumType.P1P1), payTax ? 1 : 0);
        assertEquals(player.getLife(), payTax ? 17 : 20);
    }

    @Test
    public void hallowedPunisherRecognizesAnotherSacrificedCreature() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        player.dangerouslySetController(new PlayerControllerAi(game, player, player.getLobbyPlayer()) {
            @Override
            public boolean confirmTrigger(WrappedAbility ability) {
                if (ApiType.Draw.equals(ability.getApi())) {
                    return true;
                }
                return super.confirmTrigger(ability);
            }
        });
        addCard("Hallowed Punisher", player);
        Card feeder = addCard("Carrion Feeder", player);
        Card offering = addCard("Grizzly Bears", player);
        addCardToZone("Forest", player, ZoneType.Hand);
        fillLibrary(player, 4);
        game.copyLastState();
        game.getTriggerHandler().resetActiveTriggers();
        SpellAbility ability = feeder.getSpellAbilities().stream().filter(sa -> sa.getApi() == ApiType.PutCounter)
                .findFirst().orElseThrow();
        ability.setActivatingPlayer(player);
        var table = new CardZoneTable(game.getLastStateBattlefield(), game.getLastStateGraveyard());
        assertEquals(game.getAction().sacrificeBatch(List.of(offering), ability, table).size(), 1);
        table.triggerChangesZoneAll(game, ability);
        assertEquals(countCardsWithName(game, "Hallowed Punisher"), 1);
        drain(game);
        assertEquals(player.getCardsIn(ZoneType.Library).size(), 3);
        assertEquals(player.getCardsIn(ZoneType.Hand).size(), 1);
    }

    @Test
    public void vigilantBreederReplenishesOnItsOwnEntryOnly() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Card breeder = addCardToZone("Vigilant Breeder", player, ZoneType.Hand);
        game.getTriggerHandler().resetActiveTriggers();
        game.getAction().moveToPlay(breeder, null, AbilityKey.newMap());
        drain(game);
        assertEquals(countCardsWithName(game, "Food Canovol Token"), 1);
        Card other = addCardToZone("Grizzly Bears", player, ZoneType.Hand);
        game.getTriggerHandler().resetActiveTriggers();
        game.getAction().moveToPlay(other, null, AbilityKey.newMap());
        drain(game);
        assertEquals(countCardsWithName(game, "Food Canovol Token"), 1);
    }

    @Test
    public void mageIsRegisteredAsACreatureSubtype() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Card neophyte = addCard("Nightmare Neophyte", player);
        assertEquals(neophyte.getSetCode(), "CNVL");
        assertTrue(neophyte.getType().getCreatureTypes().contains("Mage"));
        assertTrue(neophyte.isValid(new String[] {"Creature.Mage"}, player, neophyte, null));
    }

    private void mana(Player player, Card source, byte... colors) {
        for (byte color : colors) {
            player.getManaPool().addMana(new Mana(color, source, null, player));
        }
    }

    private void drain(Game game) {
        for (int i = 0; i < 20; i++) {
            game.getTriggerHandler().runWaitingTriggers();
            game.getStack().addAllTriggeredAbilitiesToStack();
            if (game.getStack().isEmpty()) {
                return;
            }
            game.getStack().resolveStack();
        }
        throw new AssertionError("Stack did not clear");
    }
}
