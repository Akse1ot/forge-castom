package forge.card;

import forge.StaticData;
import forge.ai.AITest;
import forge.game.card.Card;
import forge.game.card.CardFactory;
import forge.game.player.Player;
import forge.item.PaperCard;
import forge.item.PaperToken;
import forge.model.FModel;
import forge.util.ImageUtil;
import org.testng.annotations.Test;

import java.util.Collections;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.testng.Assert.*;

/** Guards custom scripts and digital printings against resource-loader changes from upstream. */
public class CustomResourceLoadingTest extends AITest {
    private static boolean custom(CardRules rules) {
        String path = rules.getPath();
        return rules.isCustom() || path != null && path.replace('\\', '/').toLowerCase(Locale.ROOT).contains("custom");
    }

    private static void assertAsciiApostrophes(CardRules rules) {
        final String nonAsciiApostrophes = "\u2018\u2019\u201B\u02BC\uFF07\uA78C\u02B9\u2032\u00B4`";
        for (var face : rules.getAllFaces()) {
            assertTrue(face.getName().chars().noneMatch(c -> nonAsciiApostrophes.indexOf(c) >= 0),
                    "Custom face names must use ASCII apostrophes: " + face.getName());
        }
    }

    @Test
    public void loadedCustomCardsAndTokensStillBuildTheirGameObjects() {
        Player player = initAndCreateGame().getPlayers().get(1);
        Set<CardRules> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        int cards = 0;
        for (PaperCard printed : StaticData.instance().getCommonCards().getAllCards()) {
            if (custom(printed.getRules()) && seen.add(printed.getRules())) {
                assertAsciiApostrophes(printed.getRules());
                Card card = CardFactory.getCard(printed, player, player.getGame());
                assertEquals(card.getName(), printed.getName());
                assertSame(card.getOwner(), player);
                cards++;
            }
        }
        int tokens = 0;
        // Token printings are loaded on demand; getAllTokens() only lists cached printings.
        for (var entry : StaticData.instance().getAllTokens().getRules().entrySet()) {
            if (custom(entry.getValue()) && seen.add(entry.getValue())) {
                assertAsciiApostrophes(entry.getValue());
                PaperToken printed = StaticData.instance().getAllTokens().getToken(entry.getKey());
                assertNotNull(printed, entry.getKey());
                Card card = CardFactory.getCard(printed, player, player.getGame());
                assertEquals(card.getName(), printed.getName());
                assertSame(card.getOwner(), player);
                tokens++;
            }
        }
        assertTrue(cards > 0, "custom cards must actually be loaded");
        assertTrue(tokens > 0, "custom tokens must actually be loaded");
        System.out.printf("CUSTOM RESOURCE OBJECTS cards=%d tokens=%d%n", cards, tokens);
    }

    @Test
    public void aenyrExactPrintingsKeepTheirTypesCreditsAndImageKeys() {
        var db = StaticData.instance();
        var edition = db.getEditions().get("AENR");
        assertEquals(edition.getType(), CardEdition.Type.CUSTOM_SET);
        assertEquals(edition.getCards().size(), 254);
        Map<CardRarity, Integer> rarities = new EnumMap<>(CardRarity.class);
        Player player = initAndCreateGame().getPlayers().get(1);
        for (var entry : edition.getCards()) {
            PaperCard card = db.getCommonCards().getCard(entry.name(), "AENR", entry.collectorNumber());
            assertNotNull(card, entry.name());
            assertEquals(card.getEdition(), "AENR", entry.name());
            assertEquals(card.getCollectorNumber(), entry.collectorNumber(), entry.name());
            assertEquals(card.getRarity(), entry.rarity(), entry.name());
            assertFalse(card.getArtist().isBlank(), entry.name());
            assertEquals(card.getArtist(), entry.artistName(), entry.name());
            assertEquals(ImageUtil.getPaperCardFromImageKey(card.getImageKey(false)), card, entry.name());
            assertEquals(CardFactory.getCard(card, player, player.getGame()).getName(), entry.name());
            assertFalse(FModel.getFormats().getVintage().getFilterPrinted().test(card), entry.name());
            rarities.merge(card.getRarity(), 1, Integer::sum);
        }
        assertEquals(rarities, Map.of(CardRarity.Common, 101, CardRarity.Uncommon, 80,
                CardRarity.Rare, 53, CardRarity.MythicRare, 15, CardRarity.BasicLand, 5));

        assertEquals(edition.getTokens().size(), 5);
        for (var entry : edition.getTokens().values()) {
            PaperToken token = db.getAllTokens().getToken(entry.name(), "AENR");
            assertNotNull(token, entry.name());
            assertEquals(token.getImageKey(0), "t:" + entry.name() + "|AENR|" + entry.collectorNumber() + "|1");
            assertEquals(token.getArtist(), "Unknown", entry.name());
            assertEquals(CardFactory.getCard(token, player, player.getGame()).getName(), token.getName());
        }
        assertEquals(db.getOtherImageKey("emblem_Roselyn_Valvidia", "AENR"), "t:emblem_Roselyn_Valvidia|AENR|6");
        PaperCard trumpeter = db.getCommonCards().getCard("Thundersong Trumpeter I", "AENR");
        assertTrue(trumpeter.getRules().getType().hasSubtype("Bard"));
        assertFalse(db.getCommonCards().getCard("Thundersong Trumpeter").getRules().getType().hasSubtype("Bard"));
        for (String legacyName : Set.of("Refute AENR", "Blood Pact AENR", "Danse Macabre AENR")) {
            assertNull(db.getCommonCards().getCard(legacyName));
        }
    }

    @Test
    public void aenyrRestoresAuthorTypesCostsAndKeywords() {
        var db = StaticData.instance().getCommonCards();
        for (var entry : Map.of("Kirsus Mongrel", "Demon Dog", "Hellish Idealon", "Elemental Dog",
                "Austere Familiar", "Dog", "Skylyre Archangel", "Angel Bard",
                "Intrepid Poet", "Human Bard Soldier", "Secluded Lumidar", "Beast",
                "Ghastly Mural", "Spirit Wall").entrySet()) {
            var type = db.getCard(entry.getKey(), "AENR").getRules().getType();
            assertEquals(Set.copyOf(type.getSubtypes()), Set.of(entry.getValue().split(" ")), entry.getKey());
        }
        assertTrue(db.getCard("Ashanid the Dreamweaver", "AENR").getRules().getType().isLegendary());
        assertTrue(db.getCard("Mount Chromaziel", "AENR").getRules().getType().isLegendary());

        var graceborn = db.getCard("Graceborn Muse", "AENR").getRules();
        assertEquals(graceborn.getManaCost().getCMC(), 5);
        assertEquals(graceborn.getColorIdentity().getColor(), (byte) (MagicColor.WHITE | MagicColor.BLUE));
        var reconceptualize = db.getCard("Reconceptualize", "AENR").getRules();
        assertEquals(reconceptualize.getManaCost().getCMC(), 7);
        assertEquals(reconceptualize.getColorIdentity().getColor(), (byte) (MagicColor.GREEN | MagicColor.BLUE));

        var brumewing = db.getCard("Brumewing", "AENR").getRules();
        assertTrue(brumewing.hasKeyword("Flying"));
        assertTrue(brumewing.getOracleText().startsWith("Flying"));
        var aristocrat = db.getCard("Delsanian Aristocrat", "AENR").getRules();
        assertTrue(aristocrat.hasKeyword("Lifelink"));
        assertTrue(aristocrat.getOracleText().startsWith("Lifelink"));
        assertFalse(db.getCard("Resentful Giant", "AENR").getRules().hasKeyword("Deathtouch"));
        assertFalse(db.getCard("Torrent of Emotions", "AENR").getRules().hasKeyword("Jump-start"));
    }

    @Test
    public void rebalancedEditionsStillExposeTheirDigitalPrintings() {
        int printings = 0;
        for (CardEdition edition : StaticData.instance().getEditions()) {
            for (CardEdition.EditionEntry entry : edition.getRebalancedCards()) {
                PaperCard card = StaticData.instance().getCommonCards().getCard(entry.name(), edition.getCode());
                assertNotNull(card, edition.getCode() + ": " + entry.name());
                assertEquals(card.getName(), entry.name());
                assertEquals(card.getEdition(), edition.getCode());
                assertTrue(StaticData.instance().isRebalanced(entry.name()), entry.name());
                printings++;
            }
        }
        assertTrue(printings > 0, "rebalanced sections must not silently disappear");
        System.out.printf("REBALANCED PRINTINGS %d%n", printings);
    }
}
