package forge.gamemodes.limited;

import forge.ai.AITest;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.item.PaperCard;
import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

import static forge.gamemodes.limited.ChaosDeckTunerTest.card;
import static org.testng.Assert.*;

public class ChaosDeckOptimizerTest extends AITest {
    private final ChaosRatings ratings = new ChaosRatings(Path.of("missing-construction-test-ratings"));

    @Test
    public void paymentMasksIncludeColorlessHybridAndAllFiveColors() {
        for (int mask = 0; mask < 32; mask++) {
            var pips = new ArrayList<Integer>();
            for (int bit = 1; bit <= 16; bit <<= 1) if ((mask & bit) != 0) pips.add(bit);
            var cost = new ChaosManaDemand.Cost(0, pips, pips.size(), true, "probe");
            assertTrue(ChaosDeckOptimizer.fits(cost, mask));
            if (mask != 0) assertFalse(ChaosDeckOptimizer.fits(cost, mask & (mask - 1)));
        }
        var hybrid = ChaosManaDemandReader.castingCost(card("Kitchen Finks"));
        assertTrue(ChaosDeckOptimizer.fits(hybrid, 1));
        assertTrue(ChaosDeckOptimizer.fits(hybrid, 16));
        assertFalse(ChaosDeckOptimizer.fits(hybrid, 0));
        assertTrue(ChaosDeckOptimizer.fits(ChaosManaDemandReader.castingCost(card("Warping Wail")), 0));
        var cards = new ArrayList<>(Collections.nCopies(14, card("Forest")));
        var multicolor = card("Fusion Elemental");
        assertEquals(new ChaosManaPlan(cards, new HashMap<>()).castability(multicolor), 0.0);
        cards.addAll(Collections.nCopies(6, card("City of Brass")));
        assertTrue(new ChaosManaPlan(cards, new HashMap<>()).castability(multicolor) > 0);
    }

    private static ChaosDeckSynergy.Support support(String... names) {
        var facts = new ArrayList<ChaosDeckSynergy.Facts>();
        for (var name : names) {
            var c = card(name);
            facts.add(ChaosDeckSynergy.read(c, ChaosCardProfile.read(c)));
        }
        return ChaosDeckSynergy.measure(facts, 40);
    }

    @Test
    public void disposableBodyCanPayOnceAndFeedMultipleObservers() {
        assertEquals(support("Blood Artist", "Carrion Feeder").chains(), 0);
        var chain = support("Blood Artist", "Zulaport Cutthroat", "Carrion Feeder", "Carrion Feeder", "Raise the Alarm");
        assertEquals(chain.chains(), 2);
        assertEquals(chain.consumed(), 2);
        assertEquals(support("Carrion Feeder", "Carrion Feeder", "Doomed Traveler").consumed(), 0);
        assertTrue(support("Young Pyromancer", "Opt").density() > support("Young Pyromancer", "Forest").density());
        assertTrue(support("Young Pyromancer", "Opt", "Opt").density() < 2 * support("Young Pyromancer", "Opt").density());
    }

    @Test
    public void variableSizeUsesActualDrawPopulationAndPreservesStock() {
        for (int size = 40; size <= 42; size++) {
            Deck deck = new Deck();
            deck.getMain().add(card("Forest"), 17);
            deck.getMain().add(card("Grizzly Bears"), size - 17);
            var stock = new ArrayList<>(deck.getMain().toFlatList());
            stock.add(card("Counterspell").getFoiled());
            ChaosDeckTuner.reconcile(deck, stock, size);
            assertEquals(deck.get(DeckSection.Sideboard).countAll(), 1);
            var samples = new ChaosManaOptimizer(ratings, false).constructionScores(deck, ChaosManaDemand.scenarios(24, size, 71));
            assertEquals(samples.length, 24);
            assertTrue(ChaosDeckOptimizer.miss(4, size + 1, 10) > ChaosDeckOptimizer.miss(4, size, 10));
            if (size > 40) assertThrows(IllegalStateException.class, () -> ChaosDeckTuner.reconcile(deck, stock));
        }
    }

    @Test
    public void rebuildsFromOwnPoolAndKeepsControlOnBudgetExit() {
        Deck control = new Deck();
        control.getMain().add(card("Plains"), 17);
        control.getMain().add(card("Grizzly Bears"), 23);
        var stock = new ArrayList<>(Collections.nCopies(25, card("Grizzly Bears")));
        stock.addAll(Collections.nCopies(4, card("Llanowar Elves")));
        stock.addAll(Collections.nCopies(6, card("Colossal Dreadmaw")));
        ChaosDeckTuner.reconcile(control, stock);
        var before = control.getMain().toFlatList();
        var optimizer = new ChaosDeckOptimizer(ratings);
        var result = optimizer.optimize(control, stock, "M21");
        assertEquals(result.masks(), 32);
        assertEquals(result.status(), "accepted");
        assertTrue(result.deck().getMain().toFlatList().stream().anyMatch(c -> c.getName().equals("Forest")));
        assertEquals(control.getMain().toFlatList(), before);
        for (var limit : List.of(new ChaosDeckOptimizer.Options(0, 100, 42, 6, true),
                new ChaosDeckOptimizer.Options(240, 0, 42, 6, true))) {
            var fallback = new ChaosDeckOptimizer(ratings, limit).optimize(control, stock, "M21");
            assertSame(fallback.deck(), control);
            assertTrue(fallback.status().endsWith("_budget"), fallback.status());
        }
        var other = new ArrayList<>(Collections.nCopies(26, card("Counterspell")));
        var opponent = new Deck();
        opponent.getMain().add(card("Island"), 17);
        opponent.getMain().add(card("Counterspell"), 23);
        optimizer.optimize(opponent, other, "M21");
        other.add(card("Black Lotus"));
        new ChaosDeckOptimizer(ratings).optimize(opponent, other, "M21");
        var repeated = optimizer.optimize(control, stock, "M21");
        assertEquals(repeated.deck().getMain().toFlatList(), result.deck().getMain().toFlatList());
        assertEquals(repeated.nodes(), result.nodes());
    }

    @Test
    public void linkedSwapIsProposedEvenOutsideTheOriginalColors() {
        Deck deck = new Deck();
        deck.getMain().add(card("Forest"), 17);
        deck.getMain().add(card("Grizzly Bears"), 23);
        var stock = new ArrayList<>(Collections.nCopies(25, card("Grizzly Bears")));
        stock.add(card("Carrion Feeder"));
        stock.add(card("Raise the Alarm"));
        ChaosDeckTuner.reconcile(deck, stock);
        var result = new ChaosDeckOptimizer(ratings).optimize(deck, stock, "M21");
        assertTrue(result.linkedProposals() > 0);
        var disabled = new ChaosDeckOptimizer.Options(240, 450000, 42, 0, true);
        assertEquals(new ChaosDeckOptimizer(ratings, disabled).optimize(deck, stock, "M21").linkedProposals(), 0);
        var limited = new ChaosDeckOptimizer.Options(240, 1, 42, 6, true);
        var exhausted = new ChaosDeckOptimizer(ratings, limited).optimize(deck, stock, "M21");
        assertEquals(exhausted.nodes(), 1);
        assertSame(exhausted.deck(), deck);
        assertEquals(exhausted.status(), "node_budget");
    }

    @Test
    public void unratedCustomCardCanBeProfiledWithoutAssumingUnknownAbilities() {
        var rules = CardRules.fromScript(List.of("Name:Construction Research Fixture", "ManaCost:1 G",
                "Types:Creature Bear", "PT:2/2", "Oracle:"));
        rules.setCustom();
        var fixture = new PaperCard(rules, "M10", CardRarity.Common);
        var optimizer = new ChaosDeckOptimizer(ratings);
        assertEquals(optimizer.shape(List.of(fixture)).early(), 1);
        assertEquals(optimizer.shape(List.of(card("Colossal Dreadmaw"))).finishers(), 1);
        assertTrue(ChaosDeckSynergy.read(fixture, ChaosCardProfile.read(fixture)).watches().isEmpty());
    }

    @Test
    public void extraEarlyPlaysCanJustifyDilutionAtSeventeenLands() {
        // Adding live early draws helps development, while diluting an existing four-of and the lands.
        for (int size : List.of(41, 42)) {
            double early = ChaosDeckOptimizer.miss(size - 36, size, 9);
            assertTrue(early < ChaosDeckOptimizer.miss(4, 40, 9));
            assertTrue(ChaosDeckOptimizer.miss(4, size, 9) > ChaosDeckOptimizer.miss(4, 40, 9));
            assertTrue(ChaosDeckOptimizer.miss(17, size, 9) > ChaosDeckOptimizer.miss(17, 40, 9));
            assertTrue(ChaosDeckOptimizer.miss(17, size, 9) < ChaosDeckOptimizer.miss(16, 40, 9));
        }
    }

    @Test
    public void searchCanKeepAnExtraThreatOrTwoWithoutForcingLargerDecks() throws IOException {
        var directory = Files.createTempDirectory("chaos-size-");
        var file = directory.resolve("ratings.tsv");
        try {
            Files.writeString(file, "Llanowar Tribe\t63.23\nDuskdale Wurm\t35.39\nColossal Dreadmaw\t49.82\n"
                    + "Grizzly Bears\t18.47\nRumbling Baloth\t48.17\n");
            var fixed = new ChaosRatings(directory);
            checkSize(fixed, 16, "Llanowar Tribe", 8, "Duskdale Wurm", 41, 17);
            checkSize(fixed, 3, "Colossal Dreadmaw", 22, "Grizzly Bears", 42, 17);
            checkSize(fixed, 22, "Rumbling Baloth", 3, "Grizzly Bears", 40, 17);
        } finally {
            Files.deleteIfExists(file);
            Files.delete(directory);
        }
    }

    private void checkSize(ChaosRatings fixed, int copies, String first, int others, String second, int size, int lands) {
        var stock = new ArrayList<>(Collections.nCopies(copies, card(first)));
        stock.addAll(Collections.nCopies(others, card(second)));
        var control = new Deck();
        control.getMain().add(card("Plains"), 17);
        control.getMain().add(stock.subList(0, 23));
        ChaosDeckTuner.reconcile(control, stock);
        var result = new ChaosDeckOptimizer(fixed).optimize(control, stock, "M21");
        assertEquals(result.status(), "accepted", first);
        assertEquals(result.deck().getMain().countAll(), size, first);
        assertEquals(result.deck().getMain().countByName("Forest"), lands, first);
        assertEquals(control.getMain().countByName("Plains"), 17);
    }
}
