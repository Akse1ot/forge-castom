package forge.game.card;

import forge.ai.AITest;
import forge.ai.AiBlockController;
import forge.ai.ComputerUtil;
import forge.ai.SpellApiToAi;
import forge.card.MagicColor;
import forge.game.Game;
import forge.game.ability.ApiType;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.mana.Mana;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

public class CnvlMustBlockAllButTest extends AITest {
    private static final String REQUIREMENT = "Mode$ MustBlockAllBut | ValidAttacker$ Creature.YouCtrl | ExceptAmount$ 1";

    private record Fight(Game game, Player attacker, Player defender, Combat combat, Card eye) {
    }

    private Fight fight(boolean requirement) {
        Game game = initAndCreateGame();
        Player attacker = game.getPlayers().get(1);
        Player defender = game.getPlayers().get(0);
        Combat combat = new Combat(attacker);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, attacker);
        game.getPhaseHandler().setCombat(combat);
        Card eye = addCard("Eye of Evolution", attacker);
        assertEquals(eye.getSetCode(), "CNVL");
        if (requirement) {
            eye.addStaticAbility(REQUIREMENT);
        }
        return new Fight(game, attacker, defender, combat, eye);
    }

    private Card attack(Fight fight, String name) {
        Card attacker = addCard(name, fight.attacker());
        fight.combat().addAttacker(attacker, fight.defender());
        return attacker;
    }

    private String validate(Fight fight) {
        return CombatUtil.validateBlocks(fight.combat(), fight.defender());
    }

    @Test
    public void partialRequirementRejectsNoBlocksButAcceptsTheOneAvailableBlock() {
        Fight fight = fight(false);
        Card first = attack(fight, "Grizzly Bears");
        attack(fight, "Grizzly Bears");
        attack(fight, "Grizzly Bears");
        assertNull(validate(fight));
        Card blocker = addCard("Grizzly Bears", fight.defender());
        assertNull(validate(fight), "ordinary combat permits declining the block");
        fight.eye().addStaticAbility(REQUIREMENT);
        assertNotNull(validate(fight));
        assertTrue(fight.combat().getAllBlockers().isEmpty(), "validation must not change the live combat");
        fight.combat().addBlocker(first, blocker);
        assertNull(validate(fight));
    }

    @Test
    public void acceptsNoBlocksWhenNoneArePossible() {
        Fight fight = fight(true);
        attack(fight, "Grizzly Bears");
        attack(fight, "Boggart Brute");
        attack(fight, "Invisible Stalker");
        addCard("Grizzly Bears", fight.defender()).setTapped(true);
        assertNull(validate(fight));
    }

    @Test
    public void movingBothBlockersToMenaceCannotAlsoRetainTheOldBlock() {
        Fight fight = fight(true);
        Card normal = attack(fight, "Grizzly Bears");
        Card menace = attack(fight, "Boggart Brute");
        attack(fight, "Invisible Stalker");
        Card first = addCard("Grizzly Bears", fight.defender());
        Card second = addCard("Grizzly Bears", fight.defender());
        fight.combat().addBlocker(normal, first);
        fight.combat().addBlocker(normal, second);
        assertNull(validate(fight));
        assertEquals(fight.combat().getBlockers(normal).size(), 2);
        assertTrue(fight.combat().getBlockers(menace).isEmpty());
    }

    @Test
    public void swappingFlyingAndGroundAssignmentsIncreasesTheNumberOfBlocks() {
        Fight fight = fight(true);
        Card ground = attack(fight, "Grizzly Bears");
        Card flyer = attack(fight, "Wind Drake");
        attack(fight, "Invisible Stalker");
        Card groundBlocker = addCard("Grizzly Bears", fight.defender());
        Card flyingBlocker = addCard("Wind Drake", fight.defender());
        fight.combat().addBlocker(ground, flyingBlocker);
        assertNotNull(validate(fight));
        assertEquals(fight.combat().getBlockers(ground).getFirst(), flyingBlocker);
        fight.combat().removeBlockAssignment(ground, flyingBlocker);
        fight.combat().addBlocker(ground, groundBlocker);
        fight.combat().addBlocker(flyer, flyingBlocker);
        assertNull(validate(fight));
    }

    @Test
    public void oneCreatureCanBeRequiredToBlockSeveralAttackers() {
        Fight fight = fight(true);
        Card first = attack(fight, "Grizzly Bears");
        Card second = attack(fight, "Grizzly Bears");
        attack(fight, "Invisible Stalker");
        Card guard = addCard("Palace Guard", fight.defender());
        fight.game().getAction().checkStaticAbilities();
        fight.combat().addBlocker(first, guard);
        assertNotNull(validate(fight));
        fight.combat().addBlocker(second, guard);
        assertNull(validate(fight));
    }

    @Test
    public void blockingLimitsAndPaymentsApplyToTheWholeDeclaration() {
        Fight fight = fight(true);
        Card first = attack(fight, "Grizzly Bears");
        attack(fight, "Grizzly Bears");
        attack(fight, "Grizzly Bears");
        Card blocker = addCard("Grizzly Bears", fight.defender());
        addCard("Grizzly Bears", fight.defender());
        fight.eye().addStaticAbility("Mode$ BlockRestrict | MaxBlockers$ 1");
        assertNotNull(validate(fight));
        fight.combat().addBlocker(first, blocker);
        assertNull(validate(fight));

        fight.combat().undoBlockingAssignment(blocker);
        fight.eye().addStaticAbility("Mode$ CantBlockUnless | Cost$ 1");
        assertNotNull(CombatUtil.getBlockCost(fight.game(), blocker, first));
        assertNull(validate(fight), "the defender need not pay to block");
    }

    @Test
    public void lureCanBeWorthMoreThanSplittingTheBlockers() {
        Fight fight = fight(true);
        Card lure = attack(fight, "Taunting Elf");
        Card other = attack(fight, "Grizzly Bears");
        attack(fight, "Grizzly Bears");
        Card first = addCard("Grizzly Bears", fight.defender());
        Card second = addCard("Grizzly Bears", fight.defender());
        fight.combat().addBlocker(lure, first);
        assertTrue(CombatUtil.canBlock(other, second, fight.combat()), "a tied assignment must be selectable");
        fight.combat().addBlocker(other, second);
        // Two assignments to Lure plus one Eye requirement tie one Lure plus two Eye requirements.
        assertNull(validate(fight));
        fight.combat().removeBlockAssignment(other, second);
        assertNotNull(validate(fight));
        fight.combat().addBlocker(lure, second);
        assertNull(validate(fight));
    }

    @DataProvider
    public Object[][] stockBlockPaths() {
        return new Object[][] {{false}, {true}};
    }

    @Test(dataProvider = "stockBlockPaths")
    public void stockAiCompletesTheRequiredBlockEvenOnFallback(boolean fallback) {
        Fight fight = fight(true);
        attack(fight, "Colossal Dreadmaw");
        attack(fight, "Colossal Dreadmaw");
        attack(fight, "Colossal Dreadmaw");
        addCard("Grizzly Bears", fight.defender());
        AiBlockController blocks = new AiBlockController(fight.defender(), false);
        if (fallback) {
            blocks.completeRequiredBlocks(fight.combat());
        } else {
            blocks.assignBlockersForCombat(fight.combat());
        }
        assertEquals(fight.combat().getAllBlockers().size(), 1);
        assertNull(validate(fight));
    }

    @Test
    public void stockAiActivatesTheLandOnlyWhenForcingAProfitableBlock() {
        Fight fight = fight(false);
        attack(fight, "Colossal Dreadmaw");
        SpellAbility ability = fight.eye().getSpellAbilities().stream().filter(sa -> sa.getApi() == ApiType.Effect)
                .findFirst().orElseThrow();
        ability.setActivatingPlayer(fight.attacker());
        for (byte color : new byte[] {MagicColor.COLORLESS, MagicColor.COLORLESS, MagicColor.COLORLESS,
                MagicColor.COLORLESS, MagicColor.GREEN, MagicColor.BLUE}) {
            fight.attacker().getManaPool().addMana(new Mana(color, fight.eye(), null, fight.attacker()));
        }
        assertFalse(SpellApiToAi.Converter.get(ApiType.Effect)
                .canPlayWithSubs(fight.attacker(), ability).willingToPlay());
        attack(fight, "Colossal Dreadmaw");
        addCard("Hill Giant", fight.defender());
        assertTrue(SpellApiToAi.Converter.get(ApiType.Effect)
                .canPlayWithSubs(fight.attacker(), ability).willingToPlay());
        assertTrue(ComputerUtil.handlePlayingSpellAbility(fight.attacker(), ability, null));
        fight.game().getStack().resolveStack();
        assertTrue(fight.eye().isTapped());
        assertEquals(fight.attacker().getManaPool().totalMana(), 0);
        assertNotNull(validate(fight));
        assertFalse(SpellApiToAi.Converter.get(ApiType.Effect)
                .canPlayWithSubs(fight.attacker(), ability).willingToPlay());
    }

    @Test(timeOut = 8000)
    public void largeUnevenBattleUsesAnAugmentingAssignment() {
        Fight fight = fight(true);
        for (int i = 0; i < 32; i++) {
            attack(fight, i % 2 == 0 ? "Grizzly Bears" : "Wind Drake");
        }
        for (int i = 0; i < 20; i++) {
            addCard(i < 6 ? "Wind Drake" : "Grizzly Bears", fight.defender());
        }
        assertNotNull(validate(fight));
        new AiBlockController(fight.defender(), false).completeRequiredBlocks(fight.combat());
        assertEquals(fight.combat().getAllBlockers().size(), 20);
        assertNull(validate(fight));
    }

    @Test(timeOut = 8000)
    public void largeMenaceBattleStopsAtTheNumberOfCompletePairs() {
        Fight fight = fight(true);
        for (int i = 0; i < 18; i++) {
            attack(fight, "Boggart Brute");
        }
        addCards("Grizzly Bears", 12, fight.defender());
        assertNotNull(validate(fight));
        new AiBlockController(fight.defender(), false).completeRequiredBlocks(fight.combat());
        assertEquals(fight.combat().getAllBlockers().size(), 12);
        assertNull(validate(fight));
    }

    @Test(timeOut = 8000)
    public void largeLureBattleAccountsForTheSameBlockersOnlyOnce() {
        Fight fight = fight(true);
        Card lure = attack(fight, "Taunting Elf");
        for (int i = 0; i < 24; i++) {
            attack(fight, "Grizzly Bears");
        }
        for (final Card blocker : addCards("Grizzly Bears", 16, fight.defender())) {
            fight.combat().addBlocker(lure, blocker);
        }
        assertNull(validate(fight));
    }
}
