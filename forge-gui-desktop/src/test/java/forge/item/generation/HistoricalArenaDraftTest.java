package forge.item.generation;

import forge.StaticData;
import forge.ai.AITest;
import forge.card.CardEdition;
import forge.card.CardRarity;
import forge.card.CardSplitType;
import forge.item.PaperCard;
import forge.item.SealedTemplate;
import forge.model.CardBlock;
import forge.model.FModel;
import forge.util.MyRandom;
import org.testng.annotations.Test;

import java.util.*;

import static org.testng.Assert.*;

/** Regression test of the 2022 historical draft resource configuration.
 * Does not claim to reproduce undocumented Arena color collation. */
public class HistoricalArenaDraftTest extends AITest {
    private static final int PACKS = 50_000;
    private static final String SNC_BLOCK = "Streets of New Capenna - Planeshifted (2022-10-13)";
    private static final String HBG_BLOCK = "Alchemy Horizons Baldur's Gate - Historical (2022-08-11)";
    private static final Set<String> SNC_REPLACEMENTS = Set.of(
            "Buy Your Silence",
            "Celebrity Fencer",
            "Speakeasy Server",
            "Case the Joint",
            "Psionic Snoop",
            "Public Enemy",
            "Sewer Crocodile",
            "Deal Gone Bad",
            "Demon's Due",
            "Graveyard Shift",
            "Incriminate",
            "Midnight Assassin",
            "Revel Ruiner",
            "Vampire Scrivener",
            "Exhibition Magician",
            "Jackhammer",
            "Pyre-Sledge Arsonist",
            "Ready to Rumble",
            "Riveteers Initiate",
            "Sizzling Soloist",
            "Capenna Express",
            "Glittermonger",
            "High-Rise Sawjack",
            "Most Wanted",
            "Social Climber",
            "Warm Welcome",
            "Cabaretti Charm",
            "Celestial Regulator",
            "Civil Servant",
            "Forge Boss",
            "Glamorous Outlaw",
            "Masked Bandits",
            "Metropolis Angel",
            "Mr. Orfeo, the Boulder",
            "Queza, Augur of Agonies",
            "Rakish Revelers",
            "Security Rhox",
            "Shattered Seraph",
            "Spara's Adjudicators",
            "Stimulus Package",
            "Syndicate Infiltrator",
            "Ominous Parcel",
            "Paragon of Modernity"
    );
    private static final Set<String> HBG_REPLACEMENTS = Set.of(
            "Blessed Hippogriff",
            "Steadfast Unicorn",
            "Dragonborn Looter",
            "Goggles of Night",
            "Kenku Artificer",
            "Lapis Orb of Dragonkind",
            "Pseudodragon Familiar",
            "You Come to a River",
            "Young Blue Dragon",
            "Baleful Beholder",
            "Eyes of the Beholder",
            "Guildsworn Prowler",
            "Manticore",
            "Sigil of Myrkul",
            "Carnelian Orb of Dragonkind",
            "Young Red Dragon",
            "Circle of the Land Druid",
            "Druidic Ritual",
            "Emerald Dragon",
            "Jade Orb of Dragonkind",
            "Split the Spoils",
            "Lantern of Revealing",
            "Navigation Orb",
            "Sepulcher Ghoul",
            "Earthquake Dragon",
            "Minsc & Boo, Timeless Heroes",
            "Baba Lysaga, Night Witch",
            "Monster Manual"
    );
    private static final Map<String, String> HBG_AREX_PRINTINGS = Map.of(
            "A-Baba Lysaga, Night Witch", "4", "A-Monster Manual", "10");
    private record Expected(CardRarity rarity, String edition, String number) {}

    @Test
    public void sncPlaneshifted() {
        runDraft(SNC_BLOCK, "SNC", SNC_REPLACEMENTS, 261, false);
    }

    @Test
    public void hbgHistorical() {
        runDraft(HBG_BLOCK, "HBG", HBG_REPLACEMENTS, 266, true);
    }

    @Test
    public void arexPrintingsKeepTheirRebalancedRulesAndDraftSheets() {
        var db = StaticData.instance();
        var cards = db.getCommonCards();
        var entries = db.getEditions().get("AREX").getCards();
        assertEquals(entries.size(), 14);
        Set<PaperCard> fullPool = new HashSet<>();
        for (var slot : SealedTemplate.genericDraftBooster.getSlots()) {
            fullPool.addAll(BoosterGenerator.makeSheet(slot.getLeft(), cards.getAllCards()).toFlatList());
        }
        for (var entry : entries) {
            assertTrue(entry.name().startsWith("A-"), entry.name());
            PaperCard printing = cards.getCard(entry.name(), "AREX", entry.collectorNumber());
            PaperCard original = cards.getCard(entry.name().substring(2));
            assertNotNull(printing, entry.name());
            assertNotNull(original, entry.name());
            assertEquals(printing.getName(), entry.name());
            assertEquals(printing.getEdition(), "AREX", entry.name());
            assertEquals(printing.getCollectorNumber(), entry.collectorNumber(), entry.name());
            assertEquals(printing.getRarity(), entry.rarity(), entry.name());
            assertNotSame(printing.getRules(), original.getRules(), entry.name());
            assertTrue(fullPool.contains(printing), entry.name() + " must be available in Full Cardpool Draft");
        }

        var historicalRares = BoosterGenerator.tryGetStaticSheet("HBG Historical RareMythic").toFlatList();
        assertEquals(historicalRares.size(), 125);
        for (var entry : HBG_AREX_PRINTINGS.entrySet()) {
            PaperCard printing = cards.getCard(entry.getKey(), "AREX", entry.getValue());
            assertNotNull(printing, entry.getKey());
            assertEquals(printing.getRarity(), CardRarity.Rare, entry.getKey());
            assertEquals(Collections.frequency(historicalRares, printing), 2, entry.getKey());
        }
        var baba = cards.getCard("A-Baba Lysaga, Night Witch", "AREX", "4").getRules();
        assertEquals(baba.getManaCost().getCMC(), 4);
        assertEquals(baba.getMainPart().getPower(), "4");
        assertEquals(baba.getMainPart().getToughness(), "4");
        var manual = cards.getCard("A-Monster Manual", "AREX", "10").getRules();
        assertEquals(manual.getSplitType(), CardSplitType.Adventure);
        assertEquals(manual.getOtherPart().getName(), "A-Zoological Study");
        assertEquals(manual.getOtherPart().getManaCost().getCMC(), 3);
    }

    private static Map<String, Expected> expectedPool(String code, Set<String> replacements, int size) {
        CardEdition edition = StaticData.instance().getEditions().get(code);
        assertNotNull(edition, code);
        Map<String, CardEdition.EditionEntry> rebalanced = new HashMap<>();
        for (var entry : edition.getRebalancedCards()) rebalanced.put(entry.name(), entry);
        Map<String, Expected> expected = new HashMap<>();
        Set<String> foundReplacements = new HashSet<>();
        for (var entry : edition.getCards()) {
            if (entry.rarity() == CardRarity.BasicLand) continue;
            String name = entry.name();
            String printedCode = code;
            String number = entry.collectorNumber();
            if (replacements.contains(name)) {
                foundReplacements.add(name);
                name = "A-" + name;
                if (code.equals("HBG") && HBG_AREX_PRINTINGS.containsKey(name)) {
                    printedCode = "AREX";
                    number = HBG_AREX_PRINTINGS.get(name);
                } else {
                    var alternate = rebalanced.get(name);
                    assertNotNull(alternate, name);
                    assertEquals(alternate.rarity(), entry.rarity(), name);
                    number = alternate.collectorNumber();
                }
            }
            assertNull(expected.put(name, new Expected(entry.rarity(), printedCode, number)), name);
        }
        assertEquals(foundReplacements, replacements, "Replacement originals in edition");
        assertEquals(expected.size(), size, "Historical pool size");
        return expected;
    }

    private static void runDraft(String blockName, String code, Set<String> replacements, int poolSize, boolean hbg) {
        Map<String, Expected> expected = expectedPool(code, replacements, poolSize);
        CardBlock block = FModel.getBlocks().get(blockName);
        assertNotNull(block, blockName);
        assertEquals(block.getCntBoostersDraft(), 3);
        assertEquals(block.getLandSet().getCode(), code);
        assertTrue(block.getSets().isEmpty(), "Historical block should use only its special booster");
        List<String> metas = new ArrayList<>();
        for (String key : block.getMetaSetNames()) {
            if (block.getMetaSet(key).isDraftable()) metas.add(key);
        }
        assertEquals(metas.size(), 1, "Expected one draftable metaset");
        IUnOpenedProduct product = block.getBooster(metas.get(0));
        assertNotNull(product);

        Map<String, Integer> hits = new TreeMap<>();
        int[] variants = new int[3];
        int mythics = 0;
        int allFiveCommonColors = 0;
        Random previous = MyRandom.getRandom();
        MyRandom.setRandom(new Random(hbg ? 20220811L : 20221013L));
        try {
            for (int i = 0; i < PACKS; i++) {
                List<PaperCard> pack = product.get();
                assertEquals(pack.size(), 14, code + " pack " + i);
                Set<String> unique = new HashSet<>();
                int commons = 0, uncommons = 0, rareMythic = 0, specU = 0, specRM = 0, mask = 0;
                for (PaperCard card : pack) {
                    assertNotNull(card);
                    String name = card.getName();
                    Expected e = expected.get(name);
                    assertNotNull(e, "Unexpected card: " + name);
                    assertTrue(unique.add(name), "Duplicate: " + name);
                    assertFalse(card.getRules().isUnsupported(), name);
                    assertFalse(card.getRules().getType().isBasicLand(), name);
                    assertFalse(card.isFoil(), name);
                    assertEquals(card.getEdition(), e.edition(), name);
                    assertEquals(card.getCollectorNumber(), e.number(), name);
                    assertEquals(card.getRarity(), e.rarity(), name);
                    boolean specialize = card.getRules().getSplitType() == CardSplitType.Specialize;
                    switch (e.rarity()) {
                        case Common -> {
                            commons++;
                            assertFalse(specialize, name);
                            mask |= card.getRules().getColor().getColor();
                        }
                        case Uncommon -> { uncommons++; if (specialize) specU++; }
                        case Rare, MythicRare -> {
                            rareMythic++;
                            if (specialize) specRM++;
                            if (e.rarity() == CardRarity.MythicRare) mythics++;
                        }
                        default -> fail("Unexpected historical rarity: " + name);
                    }
                    hits.merge(name, 1, Integer::sum);
                }
                assertEquals(commons, 10);
                assertEquals(uncommons, 3);
                assertEquals(rareMythic, 1);
                assertTrue(specU + specRM <= (hbg ? 1 : 0), "Specialize count");
                variants[specU == 1 ? 1 : specRM == 1 ? 2 : 0]++;
                if ((mask & 31) == 31) allFiveCommonColors++;
            }
        } finally {
            MyRandom.setRandom(previous);
        }
        Set<String> missing = new TreeSet<>(expected.keySet());
        missing.removeAll(hits.keySet());
        assertTrue(missing.isEmpty(), "Missing historical cards: " + missing);
        if (hbg) {
            // Candidate probabilities from the three resource-defined pack variants.
            assertEquals(variants[0] / (double) PACKS, 0.48, 0.015);
            assertEquals(variants[1] / (double) PACKS, 0.40, 0.015);
            assertEquals(variants[2] / (double) PACKS, 0.12, 0.015);
            for (String name : HBG_AREX_PRINTINGS.keySet()) {
                // 54 ordinary rares at weight 2, 17 mythics at weight 1.
                double probability = 0.88 * 2 / 125;
                double expectedHits = PACKS * probability;
                double tolerance = 6 * Math.sqrt(PACKS * probability * (1 - probability));
                assertEquals(hits.get(name).doubleValue(), expectedHits, tolerance, name);
                System.out.printf(Locale.ROOT, "%s hits: %d%n", name, hits.get(name));
            }
        }
        double mythicRate = hbg ? 0.88 * 17 / 125 + 0.12 * 3 / 15 : 20.0 / 140;
        assertEquals(mythics / (double) PACKS, mythicRate, 0.015);
        System.out.printf(Locale.ROOT,
                "%s: packs=%d, distinct=%d, normal=%d, specializeU=%d, specializeRM=%d, mythics=%d, allFiveCommonColors=%d%n",
                code, PACKS, hits.size(), variants[0], variants[1], variants[2], mythics, allFiveCommonColors);
    }
}
