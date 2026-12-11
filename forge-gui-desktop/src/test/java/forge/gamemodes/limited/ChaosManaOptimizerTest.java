package forge.gamemodes.limited;

import forge.ai.AITest;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.item.PaperCard;
import forge.model.FModel;
import org.testng.annotations.Test;
import org.testng.annotations.DataProvider;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static forge.gamemodes.limited.ChaosDeckTunerTest.card;
import static org.testng.Assert.*;

public class ChaosManaOptimizerTest extends AITest {
    @Test
    public void structuralStageCanAddOrCutLandAccordingToDemand() throws Exception {
        var directory = Files.createTempDirectory("mana-optimizer-");
        try {
            var ratings = new ChaosRatings(directory);
            for (boolean heavy : new boolean[]{true, false}) {
                var deck = new Deck();
                int lands = heavy ? 15 : 19;
                var spell = card(heavy ? "Colossal Dreadmaw" : "Grizzly Bears");
                deck.getMain().add(card("Forest"), lands);
                deck.getMain().add(spell, 40 - lands);
                if (!heavy) deck.getOrCreate(DeckSection.Sideboard).add(spell, 2);
                var stock = new ArrayList<>(deck.getMain().toFlatList());
                if (!heavy) stock.addAll(deck.get(DeckSection.Sideboard).toFlatList());
                var fixed = new ChaosManaOptimizer(ratings, false).improveSources(deck, stock, null);
                var revised = new ChaosManaOptimizer(ratings, false).improve(deck, stock, null);
                assertEquals(fixed.deck().getMain().toFlatList(), deck.getMain().toFlatList());
                long finalLands = revised.deck().getMain().toFlatList().stream()
                        .filter(c -> c.getMainFace().getType().isLand()).count();
                assertTrue(heavy ? finalLands > lands : finalLands < lands, revised.status());
            }
        } finally {
            Files.delete(directory);
        }
    }

    @Test
    public void fixesDoubleBlueWithoutChangingTheSeedAndWithoutExternalRatings() throws Exception {
        var directory = Files.createTempDirectory("mana-optimizer-");
        try {
            var ratings = new ChaosRatings(directory);
            var deck = new Deck();
            deck.getMain().add(card("Plains"), 16);
            deck.getMain().add(card("Island"), 1);
            deck.getMain().add(card("Counterspell"), 12);
            deck.getMain().add(card("Savannah Lions"), 11);
            var before = deck.getMain().toFlatList();
            var first = new ChaosManaOptimizer(ratings, false).improve(deck, before, card("Plains").getEdition());
            var reported = new ChaosManaOptimizer(ratings, true).improve(deck, before, card("Plains").getEdition());
            var fixed = new ChaosManaOptimizer(ratings, false).improveSources(deck, before, card("Plains").getEdition());
            assertEquals(first.status(), "accepted");
            assertTrue(first.deck().getMain().toFlatList().stream().filter(c -> c.getName().equals("Island")).count() > 1);
            assertEquals(first.deck().getMain().toFlatList(), reported.deck().getMain().toFlatList());
            assertEquals(first.delta(), reported.delta());
            assertEquals(first.nodes(), reported.nodes());
            assertEquals(deck.getMain().toFlatList(), before);
            assertEquals(first.deck().getMain().countAll(), 40);
            assertEquals(fixed.deck().getMain().toFlatList().stream().filter(c -> !c.getMainFace().getType().isLand()).toList(),
                    before.stream().filter(c -> !c.getMainFace().getType().isLand()).toList());
            assertEquals(fixed.deck().getMain().countAll(), 40);
        } finally {
            Files.delete(directory);
        }
    }

    @Test
    public void fetchConsumesOnlyARealLibraryTargetAndCannotSupplyManaImmediately() {
        var reader = new ChaosManaDemandReader();
        var paper = card("Evolving Wilds");
        var fetch = ChaosManaSources.read(paper, reader.read(paper));
        assertNotNull(fetch);
        assertNull(reader.read(paper).resource().source());
        var forest = ChaosManaSources.basic(reader.read(card("Forest")).resource());
        for (int target : new int[]{1, 39}) {
            var slots = new ArrayList<>(Collections.nCopies(40, ChaosManaDemand.BLANK));
            slots.set(0, fetch);
            slots.set(target, forest);
            var observed = new ArrayList<Integer>();
            ChaosManaDemand.develop(slots, java.util.stream.IntStream.range(0, 40).toArray(), false,
                    2, 1000, List.of(), List.of(), null, (board, drawn, played, draws, beforeRamp) -> {
                        assertTrue(board.on[target]);
                        observed.add(board.free().size());
                    });
            assertEquals(observed, target == 39 ? List.of(0, 1) : List.of(1, 1));
        }
    }

    @Test
    public void committedSacrificeCannotBeUsedAgain() {
        var reader = new ChaosManaDemandReader();
        var paper = card("Lotus Petal");
        var petal = ChaosManaSources.read(paper, reader.read(paper));
        assertNotNull(petal);
        var board = new ChaosManaDemand.Development(List.of(petal), 1000);
        board.turn = 1;
        board.enter(0);
        var first = ChaosManaDemand.fund(board, ChaosManaDemand.generic(1), List.of());
        assertNotNull(first);
        ChaosManaDemand.commit(board, first);
        board.turn = 2;
        board.tapped[0] = false;
        assertNull(ChaosManaDemand.fund(board, ChaosManaDemand.generic(1), List.of()));
    }

    @Test
    public void searchSpellsUseTheRightZoneAndTreasureRequiresDeployment() {
        var reader = new ChaosManaDemandReader();
        var forest = ChaosManaSources.basic(reader.read(card("Forest")).resource());
        var growth = card("Rampant Growth");
        var handSearch = card("Lay of the Land");
        var treasureSpell = card("Strike It Rich");
        assertEquals(ChaosManaSources.read(growth, reader.read(growth)).search(), ChaosManaDemand.Search.BASIC_TAPPED);
        assertEquals(ChaosManaSources.read(handSearch, reader.read(handSearch)).search(), ChaosManaDemand.Search.BASIC_HAND);
        assertTrue(ChaosManaSources.read(treasureSpell, reader.read(treasureSpell)).singleUse());
        var slots = new ArrayList<>(Collections.nCopies(40, ChaosManaDemand.BLANK));
        slots.set(0, forest);
        slots.set(1, ChaosManaSources.read(handSearch, reader.read(handSearch)));
        slots.set(39, forest);
        var mana = new ArrayList<Integer>();
        ChaosManaDemand.develop(slots, java.util.stream.IntStream.range(0, 40).toArray(), false,
                2, 1000, List.of(), List.of(), null, (board, drawn, played, draws, beforeRamp) -> {
                    if (board.turn == 1) assertFalse(board.on[39]);
                    if (beforeRamp) mana.add(board.free().size());
                });
        assertEquals(mana, List.of(1, 2));
    }

    @Test
    public void budgetAndInsufficientCoverageKeepTheExactDeck() throws Exception {
        var directory = Files.createTempDirectory("mana-optimizer-");
        try {
            var ratings = new ChaosRatings(directory);
            var deck = new Deck();
            deck.getMain().add(card("Forest"), 16);
            deck.getMain().add(card("Grizzly Bears"), 24);
            deck.getOrCreate(DeckSection.Sideboard).add(card("Llanowar Elves"));
            var stock = new ArrayList<>(deck.getMain().toFlatList());
            stock.addAll(deck.get(DeckSection.Sideboard).toFlatList());
            var exhausted = new ChaosManaOptimizer(ratings, false, 1).improve(deck, stock, null);
            assertEquals(exhausted.status(), "budget_exhausted");
            assertSame(exhausted.deck(), deck);
            assertEquals(deck.get(DeckSection.Sideboard).countAll(), 1);
            var unclear = new Deck();
            unclear.getMain().add(card("Snow-Covered Forest"), 16);
            unclear.getMain().add(card("Grizzly Bears"), 24);
            assertEquals(new ChaosManaOptimizer(ratings, false).improve(unclear,
                    unclear.getMain().toFlatList(), null).status(), "insufficient_coverage");
            var shortDeck = new Deck();
            assertSame(new ChaosManaOptimizer(ratings, false).improve(shortDeck, List.of(), null).deck(), shortDeck);
        } finally {
            Files.delete(directory);
        }
    }

    @Test
    public void normalTunerStillRejectsLossOfTotalCastability() {
        var baseline = new ChaosDeckTuner.Metrics(10, 23, 0, 7, 12, 4, 17, List.of(17, 0, 0, 0, 0), 0);
        var extraLand = new ChaosDeckTuner.Metrics(10, 22, 0, 7, 12, 4, 18, List.of(18, 0, 0, 0, 0), 0);
        assertEquals(ChaosDeckTuner.protect(extraLand, baseline, baseline), "castability");
        assertNull(ChaosDeckTuner.protect(extraLand, baseline, baseline, false));
    }

    @DataProvider
    public Object[][] draftCurves() {
        return new Object[][]{
                {"early aggro", "Mountain", "Goblin Piker", "Shock", "Raging Goblin", "Smoldering Crater"},
                {"late threats", "Forest", "Woolly Loxodon", "Colossal Dreadmaw", "Llanowar Elves", "Tranquil Thicket"},
                {"established mana", "Forest", "Grizzly Bears", "Centaur Courser", "Runeclaw Bear", "Forest"},
                {"late ramp", "Island", "Divination", "Aether Adept", "Dreamstone Hedron", "Remote Isle"},
                {"colorless", "Wastes", "Warping Wail", "Spatial Contortion", "Mind Stone", "Unknown Shores"},
                {"utility land", "Mountain", "Goblin Piker", "Shock", "Raging Goblin", "Rogue's Passage"},
                {"fetch without target", "Wastes", "Warping Wail", "Spatial Contortion", "Mind Stone", "Flooded Strand"},
                {"commander-only mana", "Forest", "Grizzly Bears", "Centaur Courser", "Arcane Signet", "Forest"},
                {"multiple taplands", "Tranquil Thicket", "Grizzly Bears", "Centaur Courser", "Llanowar Elves", "Forest"},
        };
    }

    @Test(dataProvider = "draftCurves")
    public void preservesStockAndReturnsAnImprovementOrTheIntactDeck(String scenario, String basic, String spell,
                                                                      String other, String incoming, String land)
            throws Exception {
        var directory = Files.createTempDirectory("mana-optimizer-");
        try {
            var ratings = new ChaosRatings(directory);
            var deck = new Deck();
            deck.getMain().add(card(basic), 17);
            deck.getMain().add(card(spell), 13);
            deck.getMain().add(card(other), 10);
            PaperCard conspiracy = FModel.getMagicDb().getVariantCards().getCard("Backup Plan");
            assertNotNull(conspiracy);
            deck.getOrCreate(DeckSection.Conspiracy).add(conspiracy);
            deck.getOrCreate(DeckSection.Sideboard).add(List.of(card(incoming), card(land)));
            var before = deck.getMain().toFlatList();
            var board = deck.get(DeckSection.Sideboard).toFlatList();
            var stock = new ArrayList<>(before);
            stock.addAll(board);
            stock.add(conspiracy);
            var result = new ChaosManaOptimizer(ratings, false).improve(deck, stock, null);
            assertFalse(result.status().startsWith("failed"), scenario + ": " + result.status());
            assertEquals(deck.getMain().toFlatList(), before, scenario);
            assertEquals(deck.get(DeckSection.Sideboard).toFlatList(), board, scenario);
            assertEquals(result.deck().getMain().countAll(), 40, scenario);
            assertEquals(result.deck().get(DeckSection.Conspiracy).toFlatList(), List.of(conspiracy));
            var finalDeck = result.deck().getMain().toFlatList();
            assertTrue(finalDeck.stream().allMatch(c -> ChaosAiEvidence.deckAllowed(c, finalDeck)), scenario);
            if (result.deck() != deck) {
                assertEquals(result.status(), "accepted", scenario);
                assertTrue(result.delta().low() > 0, scenario);
            }
            if (scenario.equals("fetch without target") || scenario.equals("commander-only mana")) {
                assertFalse(finalDeck.contains(card(scenario.equals("fetch without target") ? land : incoming)), scenario);
            }
        } finally {
            Files.delete(directory);
        }
    }

    @Test
    public void losesTheAccelerationWhenTheDorkIsRemoved() {
        var reader = new ChaosManaDemandReader();
        var forest = reader.read(card("Forest")).resource();
        var elf = reader.read(card("Llanowar Elves")).resource();
        var slots = new ArrayList<>(List.of(forest, elf, forest));
        slots.addAll(Collections.nCopies(37, ChaosManaDemand.BLANK));
        var order = java.util.stream.IntStream.range(0, 40).toArray();
        for (boolean remove : new boolean[]{false, true}) {
            boolean[] paid = {false};
            ChaosManaDemand.develop(slots, order, false, 2, 1000, List.of(), List.of(), null,
                    (board, lands, played, draws, beforeRamp) -> {
                        if (remove && board.turn == 1 && board.on[1]) board.on[1] = false;
                        if (board.turn == 2) {
                            paid[0] |= ChaosManaDemand.canFund(board, ChaosManaDemand.generic(3), List.of(),
                                    board.free(), board.activated());
                        }
                    });
            assertEquals(paid[0], !remove);
        }
    }

    @Test
    public void landDropsAndJointRequirementsMatchExactDrawProbabilitiesOnPlayAndDraw() {
        var reader = new ChaosManaDemandReader();
        List<ChaosManaDemand.Card> slots = new ArrayList<>();
        for (PaperCard land : List.of(card("Forest"), card("Island"))) {
            slots.addAll(Collections.nCopies(land.getName().equals("Forest") ? 10 : 7, reader.read(land).resource()));
        }
        slots.addAll(Collections.nCopies(23, ChaosManaDemand.BLANK));
        var generic = new ChaosManaDemand.Probe(ChaosManaDemand.generic(3), 3, 1);
        var green = new ChaosManaDemand.Probe(new ChaosManaDemand.Cost(0, List.of(16), 1, true, "G"), 3, 1);
        var joint = new ChaosManaDemand.Probe(new ChaosManaDemand.Cost(1, List.of(16, 16), 3, true, "1GG"), 3, 1);
        var probes = List.of(generic, green, joint);
        var orders = ChaosManaDemand.scenarios(4096, 40, 817263L);
        for (boolean onDraw : new boolean[]{false, true}) {
            int[] successes = new int[probes.size()];
            for (int[] order : orders) {
                ChaosManaDemand.develop(slots, order, onDraw, 3, 1000, probes, List.of(), null,
                        (board, lands, played, draws, beforeRamp) -> {
                            if (board.turn != 3) return;
                            for (int i = 0; i < probes.size(); i++) {
                                if (ChaosManaDemand.canFund(board, probes.get(i).cost(), probes,
                                        board.free(), board.activated())) successes[i]++;
                            }
                        });
            }
            int draws = onDraw ? 10 : 9;
            double allLands = 0, anyGreen = 0, doubleGreen = 0;
            for (int forests = 0; forests <= 10; forests++) {
                for (int islands = 0; islands <= 7; islands++) {
                    double p = ways(10, forests) * ways(7, islands) * ways(23, draws - forests - islands) / ways(40, draws);
                    if (forests + islands >= 3) allLands += p;
                    if (forests >= 1) anyGreen += p;
                    if (forests >= 2 && forests + islands >= 3) doubleGreen += p;
                }
            }
            // A colored land drawn on turn 3 can occupy the third land drop.
            assertEquals(successes[0] / (double) orders.length, allLands, .035);
            assertEquals(successes[1] / (double) orders.length, anyGreen, .035);
            assertEquals(successes[2] / (double) orders.length, doubleGreen, .035);
        }
    }

    private static double ways(int n, int k) {
        if (k < 0 || k > n) return 0;
        double result = 1;
        for (int i = 0; i < k; i++) result *= (n - i) / (i + 1.0);
        return result;
    }
}
