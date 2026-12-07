package forge.game.card;

import forge.ai.AITest;
import forge.ai.ComputerUtil;
import forge.card.MagicColor;
import forge.game.Game;
import forge.game.ability.ApiType;
import forge.game.keyword.Keyword;
import forge.game.mana.Mana;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertTrue;

public class CnvlRigTest extends AITest {
    @Test
    public void pyroclasticPlatingProtectsItselfAsACreatureAndItsBearerAsEquipment() {
        Game game = initAndCreateGame();
        Player player = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        Card plating = addCard("Pyroclastic Plating", player);
        Card bearer = addCard("Grizzly Bears", player);
        Card opposingCreature = addCard("Grizzly Bears", opponent);
        Card wings = addCard("Pyroclastic Wings", player);

        game.getAction().checkStaticAbilities();
        game.copyLastState();
        game.getTriggerHandler().resetActiveTriggers();

        assertEquals(plating.getSetCode(), "CNVL");
        assertEquals(plating.getManaCost().getCMC(), 6);
        assertEquals(plating.getNetPower(), 3);
        assertEquals(plating.getNetToughness(), 3);
        assertTrue(plating.hasKeyword(Keyword.FLYING));
        assertTrue(plating.hasKeyword(Keyword.INDESTRUCTIBLE));
        assertTrue(plating.hasKeyword(Keyword.HEXPROOF));
        assertEquals(wings.getSetCode(), "CNVL");
        assertEquals(wings.getManaCost().getCMC(), 1);
        assertEquals(wings.getNetPower(), 1);
        assertFalse(wings.hasKeyword(Keyword.HEXPROOF));

        SpellAbility rig = plating.getSpellAbilities().stream()
                .filter(ability -> ability.getApi() == ApiType.Attach)
                .findFirst().orElseThrow();
        rig.setActivatingPlayer(player);
        assertTrue(rig.canTarget(bearer));
        assertFalse(rig.canTarget(plating));
        assertFalse(rig.canTarget(opposingCreature));
        rig.getTargets().add(bearer);
        for (byte color : new byte[] {MagicColor.COLORLESS, MagicColor.COLORLESS, MagicColor.WHITE, MagicColor.BLUE}) {
            player.getManaPool().addMana(new Mana(color, plating, null, player));
        }

        assertTrue(rig.canPlay());
        assertTrue(ComputerUtil.handlePlayingSpellAbility(player, rig, null));
        assertEquals(player.getManaPool().totalMana(), 0);
        game.getStack().resolveStack();
        game.getAction().checkStaticAbilities();

        assertTrue(plating.getType().isEquipment());
        assertFalse(plating.isCreature());
        assertFalse(plating.hasKeyword(Keyword.INDESTRUCTIBLE));
        assertFalse(plating.hasKeyword(Keyword.HEXPROOF));
        assertSame(plating.getEntityAttachedTo(), bearer);
        assertEquals(bearer.getNetPower(), 5);
        assertEquals(bearer.getNetToughness(), 5);
        assertTrue(bearer.hasKeyword(Keyword.FLYING));
        assertTrue(bearer.hasKeyword(Keyword.INDESTRUCTIBLE));
        assertTrue(bearer.hasKeyword(Keyword.HEXPROOF));

        game.getUpkeep().executeUntil(player);
        game.getAction().checkStateEffects(true);
        assertTrue(plating.isCreature());
        assertFalse(plating.getType().isEquipment());
        assertTrue(plating.hasKeyword(Keyword.FLYING));
        assertTrue(plating.hasKeyword(Keyword.INDESTRUCTIBLE));
        assertTrue(plating.hasKeyword(Keyword.HEXPROOF));
        assertFalse(plating.isAttachedToEntity(bearer));
        assertEquals(bearer.getNetPower(), 2);
        assertFalse(bearer.hasKeyword(Keyword.HEXPROOF));
    }
}
