package forge.gamemodes.limited;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import forge.ai.AITest;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.card.ColorSet;
import forge.card.MagicColor;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.gamemodes.limited.ChaosCardProfile.Support;
import forge.gamemodes.limited.ChaosDraftEvaluator.PackEvaluation;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgeConstants;
import forge.model.FModel;
import org.testng.annotations.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.testng.Assert.*;
import static forge.gamemodes.limited.ChaosDeckTunerTest.card;

public class ChaosDraftEvaluatorTest extends AITest {
    @Test
    public void stockDraftStillPassesPacksAndBuildsAnAiDeck() {
        assertDraftCompletes(LimitedPoolType.Block);
    }

    @Test
    public void fullPoolDraftStillPassesPacksAndBuildsAnAiDeck() {
        assertDraftCompletes(LimitedPoolType.Full);
    }

    private void assertDraftCompletes(LimitedPoolType format) {
        var oldLandSet = IBoosterDraft.LAND_SET_CODE[0];
        String oldRankings = IBoosterDraft.CUSTOM_RANKINGS_FILE[0];
        try {
            IBoosterDraft.LAND_SET_CODE[0] = FModel.getMagicDb().getEditions().get("M11");
            IBoosterDraft.CUSTOM_RANKINGS_FILE[0] = null;
            BoosterDraft draft = new BoosterDraft(format, 2);
            List<PaperCard> pack = List.of(card("Llanowar Elves"), card("Grizzly Bears"), card("Giant Spider"));
            for (int round = 0; round < 15; round++) {
                draft.product.add(() -> new ArrayList<>(pack));
            }
            draft.initializeBoosters();
            assertFalse(draft.isCommanderDraft());
            int picks = 0;
            while (draft.hasNextChoice() && picks < 60) {
                var choices = draft.nextChoice().toFlatList();
                assertFalse(choices.isEmpty());
                assertTrue(draft.setChoice(choices.get(0)));
                picks++;
            }
            assertEquals(picks, 45);
            assertFalse(draft.hasNextChoice());
            Deck[] opponents = draft.getComputerDecks();
            assertEquals(opponents.length, 1);
            assertEquals(opponents[0].getMain().countAll(), 40);
            assertTrue(opponents[0].getMain().toFlatList().stream().anyMatch(c -> c.getRules().getType().isLand()));
            assertTrue(opponents[0].getMain().toFlatList().stream().anyMatch(c -> !c.getRules().getType().isLand()));
        } finally {
            IBoosterDraft.LAND_SET_CODE[0] = oldLandSet;
            IBoosterDraft.CUSTOM_RANKINGS_FILE[0] = oldRankings;
        }
    }

    @Test
    public void replaysEightArchivedPacksWithComparableNativeEvidence() throws IOException {
        JsonObject fixtures = unratedFixtures();
        try (RatingFiles files = new RatingFiles()) {
            ChaosRatings ratings = fixtureRatings(files, fixtures);
            assertEquals(fixtures.getAsJsonArray("fixtures").size(), 8);
            for (var item : fixtures.getAsJsonArray("fixtures")) {
                JsonObject fixture = item.getAsJsonObject();
                List<PaperCard> pack = fixtureCards(fixture.getAsJsonArray("ranked"));
                List<PaperCard> pool = fixtureCards(fixture.getAsJsonArray("pool"));
                DeckColors colors = colors(fixture.get("colors").getAsInt());
                var evaluator = new ChaosDraftEvaluator(ratings, pool, colors.getChosenColors(), new Deck(), true);
                var before = evaluator.evaluatePack(pack, 2, true);
                assertTrue(before.get(0).selectable(), "case " + fixture.get("id"));
                assertEquals(before.get(0).strength().base().source(), "forge_rnk");
                assertEquals(before.get(0).strength().base().value(),
                        ChaosCardValuation.calibrate(CardRanker.getRawScore(pack.get(0))), .000001);
                assertTrue(Double.isFinite(before.get(0).score()));
                PaperCard expected = pack.stream().filter(card -> card.getName().equals(
                        fixture.get("expected").getAsString())).findFirst().orElseThrow();
                for (int repeat = 0; repeat < 3; repeat++) {
                    assertSame(choose(pack, pool, colors, ratings), expected, "case " + fixture.get("id"));
                }
                assertEquals(evaluator.evaluatePack(pack, 2, true), before);
                assertEquals(colors.getChosenColors().getColor(), fixture.get("colors").getAsInt());
            }
        }
    }

    @Test
    public void usesTheCurrentPropheticPrismRestrictionWithoutRestoringTheArchive() throws IOException {
        JsonObject fixtures = unratedFixtures();
        try (RatingFiles files = new RatingFiles()) {
            ChaosRatings ratings = fixtureRatings(files, fixtures);
            JsonObject fixture = fixtures.getAsJsonObject("prismCase");
            List<PaperCard> pack = fixtureCards(fixture.getAsJsonArray("ranked"));
            List<PaperCard> pool = fixtureCards(fixture.getAsJsonArray("pool"));
            var colors = colors(fixture.get("colors").getAsInt());
            var candidates = new ChaosDraftEvaluator(ratings, pool, colors.getChosenColors(), new Deck(), true)
                    .evaluatePack(pack, 2, true);
            var prism = candidates.stream().filter(c -> c.card().getName().equals("Prophetic Prism"))
                    .findFirst().orElseThrow();
            assertTrue(prism.selectable());
            assertEquals(prism.score(), 89.81, .000001);
            assertSame(choose(pack, pool, colors, ratings), prism.card());
        }
    }

    @Test
    public void keepsNativeOnTiesAndUsesAnExactRatedPrintingWithoutNativeEvidence() throws IOException {
        try (RatingFiles files = new RatingFiles()) {
            PaperCard orb = FModel.getMagicDb().getCommonCards().getCard("Sunlight Orb", "CNVL");
            PaperCard winds = FModel.getMagicDb().getCommonCards().getCard("Shredding Winds", "THS");
            double rawScore = CardRanker.getRawScore(orb);
            assertTrue(rawScore >= 0);
            double nativeScore = ChaosCardValuation.calibrate(rawScore);
            // The first native slot has a 0.5 larger booster preference than the second.
            Files.writeString(files.directory.resolve("ratings.tsv"),
                    "Shredding Winds\t" + (nativeScore + 0.5) + "\nGrizzly Bears\t65\n");
            var ratings = files.load();
            var tie = new ChaosDraftEvaluator(ratings, List.of(), ColorSet.fromMask(MagicColor.WHITE | MagicColor.GREEN),
                    new Deck(), true).evaluatePack(List.of(orb, winds), 2, true);
            assertTrue(tie.get(0).selectable());
            assertEquals(nativeScore + tie.get(0).nativeBonus(), tie.get(1).score());
            assertSame(choose(List.of(orb, winds), List.of(), colors(MagicColor.WHITE | MagicColor.GREEN), ratings), orb);

            PaperCard unknown = custom("Name:Unrated Priority Probe", "ManaCost:G", "Types:Instant",
                    "A:SP$ Pump | ValidTgts$ Creature | NumAtt$ 2 | NumDef$ 2");
            PaperCard bears = FModel.getMagicDb().getCommonCards().getCard("Grizzly Bears", "M10");
            PaperCard otherPrinting = FModel.getMagicDb().getCommonCards().getCard("Grizzly Bears", "10E");
            assertNotSame(bears, otherPrinting);
            assertTrue(CardRanker.getRawScore(unknown) < 0);
            for (int repeat = 0; repeat < 3; repeat++) {
                assertSame(choose(List.of(unknown, bears, otherPrinting), List.of(), colors(MagicColor.GREEN), ratings), bears);
            }
        }
    }

    @Test
    public void preservesFallbackWithNoRatedCandidateAndKeepsCustomStandaloneSelectable() throws IOException {
        try (RatingFiles files = new RatingFiles()) {
            PaperCard first = custom("Name:First Unknown Trick", "ManaCost:G", "Types:Instant",
                    "A:SP$ Pump | ValidTgts$ Creature | NumAtt$ 1 | NumDef$ 1");
            PaperCard second = custom("Name:Second Unknown Trick", "ManaCost:G", "Types:Instant",
                    "A:SP$ Pump | ValidTgts$ Creature | NumAtt$ 2 | NumDef$ 2");
            var ratings = files.load();
            assertSame(choose(List.of(first, second), List.of(), colors(MagicColor.GREEN), ratings), first);
            assertSame(choose(List.of(first), List.of(), colors(MagicColor.GREEN), ratings), first);
            assertNull(choose(List.of(), List.of(), colors(MagicColor.GREEN), ratings));
            PaperCard offColor = custom("Name:Unknown White Trick", "ManaCost:W", "Types:Instant",
                    "A:SP$ Pump | ValidTgts$ Creature | NumAtt$ 2 | NumDef$ 2");
            PaperCard forest = FModel.getMagicDb().getCommonCards().getCard("Forest", "M10");
            var pool = Collections.nCopies(12, forest);
            assertSame(choose(List.of(offColor, forest), pool, colors(MagicColor.BLUE | MagicColor.GREEN), ratings), offColor);

            Files.writeString(files.directory.resolve("ratings.tsv"), "Weldfast Wingsmith\t1.69\n");
            ratings = files.load();
            PaperCard harbinger = FModel.getMagicDb().getCommonCards().getCard("Abyssal Harbinger", "IAMR");
            PaperCard wingsmith = FModel.getMagicDb().getCommonCards().getCard("Weldfast Wingsmith", "KLD");
            var strength = new ChaosDraftEvaluator(ratings, List.of(), ColorSet.C, new Deck(), true).strength(harbinger);
            assertNull(strength.external());
            assertEquals(strength.standalone(), 30.0);
            assertSame(choose(List.of(harbinger, wingsmith), List.of(), colors(MagicColor.BLUE | MagicColor.BLACK), ratings), harbinger);
        }
    }

    @Test
    public void doesNotLetUnratedPriorityBypassCandidateExclusions() throws IOException {
        try (RatingFiles files = new RatingFiles()) {
            PaperCard bears = FModel.getMagicDb().getCommonCards().getCard("Grizzly Bears", "M10");
            PaperCard offColor = custom("Name:Excluded White Trick", "ManaCost:W", "Types:Instant",
                    "A:SP$ Pump | ValidTgts$ Creature | NumAtt$ 2 | NumDef$ 2");
            PaperCard blocked = custom("Name:Excluded Ai Trick", "ManaCost:G", "Types:Instant",
                    "A:SP$ Pump | ValidTgts$ Creature | NumAtt$ 2 | NumDef$ 2", "AI:RemoveDeck:All");
            PaperCard unsupported = new PaperCard(CardRules.getUnsupportedCardNamed("Unsupported Priority Probe"), "M10", CardRarity.Common);
            PaperCard forest = FModel.getMagicDb().getCommonCards().getCard("Forest", "M10");
            var excludedCandidates = new ChaosDraftEvaluator(files.load(), Collections.nCopies(12, bears),
                    ColorSet.fromMask(MagicColor.BLUE | MagicColor.GREEN), new Deck(), true)
                    .evaluatePack(List.of(offColor, blocked, unsupported, forest, bears), 2, true);
            assertEquals(excludedCandidates.get(0).exclusion(), "color_cap");
            assertEquals(excludedCandidates.get(1).exclusion(), "native_ai_deck_restriction");
            assertTrue(excludedCandidates.stream().noneMatch(candidate -> candidate.card() == unsupported));
            assertEquals(excludedCandidates.get(2).exclusion(), "free_basic_land");
            for (PaperCard excluded : List.of(offColor, blocked, unsupported, forest)) {
                assertSame(choose(List.of(excluded, bears), Collections.nCopies(12, bears),
                        colors(MagicColor.BLUE | MagicColor.GREEN), files.load()), bears);
            }
        }
    }

    @Test
    public void preservesDisabledAndOtherLimitedEntryPoints() throws IOException {
        try (RatingFiles files = new RatingFiles()) {
            PaperCard unknown = custom("Name:Disabled Unrated Probe", "ManaCost:G", "Types:Instant",
                    "A:SP$ Pump | ValidTgts$ Creature | NumAtt$ 2 | NumDef$ 2");
            PaperCard bears = FModel.getMagicDb().getCommonCards().getCard("Grizzly Bears", "M10");
            var pack = List.of(unknown, bears);
            var colors = colors(MagicColor.GREEN);
            assertSame(FullChaosDraftPicker.choose(pack, List.of(), colors, 1,
                    new BoosterDraft(LimitedPoolType.Full), new Deck(), files.load(), false), unknown);
            for (LimitedPoolType type : List.of(LimitedPoolType.Block, LimitedPoolType.FantasyBlock, LimitedPoolType.Custom)) {
                assertSame(FullChaosDraftPicker.choose(pack, List.of(), colors, 1,
                        new BoosterDraft(type), new Deck(), files.load(), true), unknown);
            }
            var sealed = new SealedDeckBuilder(new ArrayList<>(Collections.nCopies(23, bears))).buildDeck("M10");
            assertEquals(sealed.getMain().countAll(), 40);
            assertNull(forge.game.GameType.Sealed.getDeckFormat().getDeckConformanceProblem(sealed));
        }
    }

    private static PaperCard choose(List<PaperCard> pack, List<PaperCard> pool, DeckColors colors, ChaosRatings ratings) {
        return FullChaosDraftPicker.choose(pack, pool, colors, 1, new BoosterDraft(LimitedPoolType.Full), new Deck(), ratings, true);
    }

    private static DeckColors colors(int mask) {
        DeckColors colors = new DeckColors();
        colors.setColorsByList(List.of((byte) mask));
        return colors;
    }

    private static JsonObject unratedFixtures() throws IOException {
        try (var stream = ChaosDraftEvaluatorTest.class.getResourceAsStream("unrated-picks.json")) {
            if (stream == null) {
                throw new IOException("Missing unrated-picks.json");
            }
            return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private static ChaosRatings fixtureRatings(RatingFiles files, JsonObject fixtures) throws IOException {
        StringBuilder table = new StringBuilder();
        fixtures.getAsJsonObject("ratings").entrySet().forEach(entry ->
                table.append(entry.getKey()).append('\t').append(entry.getValue().getAsDouble()).append('\n'));
        Files.writeString(files.directory.resolve("ratings.tsv"), table);
        return files.load();
    }

    private static List<PaperCard> fixtureCards(JsonArray rows) {
        List<PaperCard> cards = new ArrayList<>();
        for (var row : rows) {
            var fields = row.getAsJsonArray();
            PaperCard card = FModel.getMagicDb().getCommonCards().getCard(fields.get(0).getAsString(),
                    fields.get(1).getAsString(), fields.get(2).getAsString());
            assertNotNull(card, row.toString());
            assertEquals(card.getName(), fields.get(0).getAsString());
            assertEquals(card.getEdition(), fields.get(1).getAsString());
            assertEquals(card.getCollectorNumber(), fields.get(2).getAsString());
            cards.add(card);
        }
        return cards;
    }

    @Test
    public void evaluatesOpeningAndVisitingSeparately() throws IOException {
        try (RatingFiles files = new RatingFiles()) {
            PaperCard cutter = script("l/line_cutter.txt", "UNF");
            PaperCard coming = script("c/coming_attraction.txt", "UNF");
            PaperCard balloon = script("b/balloon_stand.txt", "UNF");
            Deck deck = new Deck();
            deck.getOrCreate(DeckSection.Sideboard).add(balloon, 3);
            var empty = evaluator(files, deck, List.of(coming));
            assertEquals(empty.strength(cutter).support(), Support.UNAVAILABLE);
            assertEquals(empty.strength(cutter).value(), 38.0);
            assertEquals(empty.strength(coming).value(), 48.0);

            deck.getOrCreate(DeckSection.Attractions).add(balloon, 2);
            assertEquals(evaluator(files, deck, List.of(coming)).strength(cutter).support(), Support.UNAVAILABLE);
            deck.getOrCreate(DeckSection.Attractions).add(balloon);
            var noOpener = evaluator(files, deck, List.of());
            assertEquals(noOpener.strength(cutter).support(), Support.UNAVAILABLE);
            assertEquals(noOpener.strength(coming).support(), Support.AVAILABLE);
            var supported = evaluator(files, deck, List.of(coming));
            assertEquals(supported.strength(cutter).support(), Support.AVAILABLE);
            assertEquals(supported.strength(cutter).value(), 70.71);
        }
    }

    @Test
    public void checksContraptionsAndSelfFundedStickers() throws IOException {
        try (RatingFiles files = new RatingFiles()) {
            PaperCard rigger = script("w/wrench_rigger.txt", "UST");
            PaperCard work = script("w/work_a_double.txt", "UST");
            PaperCard stiltstrider = script("s/stiltstrider.txt", "UNF");
            Deck deck = new Deck();
            var empty = evaluator(files, deck, List.of());
            assertEquals(empty.strength(rigger).support(), Support.UNAVAILABLE);
            assertEquals(empty.strength(work).value(), 0.0);
            assertEquals(empty.strength(stiltstrider).support(), Support.UNAVAILABLE);
            assertTrue(empty.strength(stiltstrider).value() > 0);
            deck.getOrCreate(DeckSection.Contraptions).add(script("w/widget_contraption.txt", "UST"));
            deck.getOrCreate(DeckSection.Stickers).add(script("e/eldrazi_guacamole_tightrope.txt", "UNF"));
            var supported = evaluator(files, deck, List.of());
            assertEquals(supported.strength(rigger).support(), Support.AVAILABLE);
            assertEquals(supported.strength(work).value(), 66.0);
            assertEquals(supported.strength(stiltstrider).support(), Support.AVAILABLE);
            assertTrue(supported.strength(stiltstrider).value() > empty.strength(stiltstrider).value());
        }
    }

    @Test
    public void followsActualProvidersForStaticAbilitiesAndReplacementEffects() throws IOException {
        try (RatingFiles files = new RatingFiles()) {
            PaperCard winner = script("b/big_winner.txt", "UNF");
            PaperCard boss = script("s/steamflogger_boss.txt", "FUT");
            PaperCard stiltstrider = script("s/stiltstrider.txt", "UNF");
            PaperCard rigger = script("w/wrench_rigger.txt", "UST");
            Deck deck = new Deck();
            var empty = evaluator(files, deck, List.of());
            assertEquals(empty.strength(winner).support(), Support.UNAVAILABLE);
            assertEquals(empty.strength(boss).support(), Support.UNAVAILABLE);
            deck.getOrCreate(DeckSection.Stickers).add(script("e/eldrazi_guacamole_tightrope.txt", "UNF"));
            deck.getOrCreate(DeckSection.Contraptions).add(script("w/widget_contraption.txt", "UST"), 2);
            assertEquals(evaluator(files, deck, List.of()).strength(winner).support(), Support.UNAVAILABLE);
            assertTrue(evaluator(files, deck, List.of(rigger)).strength(boss).availableContribution() > 5);
            var supported = evaluator(files, deck, List.of(stiltstrider, rigger));
            assertEquals(supported.strength(winner).support(), Support.AVAILABLE);
            assertEquals(supported.strength(boss).support(), Support.AVAILABLE);
            assertTrue(supported.strength(winner).value() > empty.strength(winner).value());
            assertTrue(supported.strength(boss).value() > empty.strength(boss).value());
        }
    }

    @Test
    public void recognizesGenericArtifactPayoffsAndPotentialTokenSupply() throws IOException {
        try (RatingFiles files = new RatingFiles()) {
            PaperCard artifact = script("m/mox_sapphire.txt", "LEA");
            PaperCard treasure = script("s/strike_it_rich.txt", "MH2");
            for (String path : List.of("f/foundry_screecher.txt", "a/aeronaut_tinkerer.txt")) {
                PaperCard payoff = script(path, "KLD");
                var empty = evaluator(files, new Deck(), List.of()).strength(payoff);
                var supported = evaluator(files, new Deck(), List.of(artifact)).strength(payoff);
                assertEquals(empty.support(), Support.UNAVAILABLE);
                assertEquals(supported.support(), Support.AVAILABLE);
                assertTrue(supported.value() > empty.value());
                assertEquals(evaluator(files, new Deck(), List.of(treasure)).strength(payoff).support(),
                        Support.POTENTIAL);
            }
            PaperCard disentomb = script("d/disentomb.txt", "M10");
            assertEquals(evaluator(files, new Deck(), List.of(treasure)).strength(disentomb).support(),
                    Support.UNAVAILABLE);
            assertEquals(evaluator(files, new Deck(), List.of(script("g/grizzly_bears.txt", "M10")))
                    .strength(disentomb).support(), Support.POTENTIAL);
        }
    }

    @Test
    public void separatesAiVetoFromMechanicalAvailabilityAndDiceUtility() throws IOException {
        try (RatingFiles files = new RatingFiles()) {
            PaperCard worst = script("w/worst_fears.txt", "JOU");
            PaperCard coming = script("c/coming_attraction.txt", "UNF");
            PaperCard cutter = script("l/line_cutter.txt", "UNF");
            PaperCard dice = script("s/steel_squirrel.txt", "UST");
            Deck deck = new Deck();
            var human = evaluator(files, deck, List.of());
            var ai = new ChaosDraftEvaluator(files.load(), List.of(), ColorSet.fromMask(0), deck, true);
            assertEquals(human.strength(worst).value(), 85.0);
            assertEquals(ai.strength(worst).value(), 0.0);
            assertTrue(ai.strength(worst).aiEvidence().contains("CannotPlayAi:ControlPlayer"));
            assertEquals(human.strength(coming).value(), 48.0);
            assertEquals(ai.strength(coming).value(), 0.0);
            assertTrue(ai.strength(coming).aiEvidence().contains("chkDrawback"));
            var dieSupport = evaluator(files, deck, List.of(dice)).strength(cutter);
            assertEquals(dieSupport.support(), Support.UNAVAILABLE);
            assertTrue(dieSupport.value() > human.strength(cutter).value());
        }
    }

    @Test
    public void estimatesRealRulesWithoutGuessingUnknownEffectsOrReusingNames() throws IOException {
        try (RatingFiles files = new RatingFiles()) {
            Files.writeString(files.directory.resolve("custom_ratings.tsv"), "Grizzly Bears\tM10\t87\n");
            PaperCard official = script("g/grizzly_bears.txt", "M10");
            PaperCard collision = custom("Name:Grizzly Bears", "ManaCost:1 G", "Types:Creature Bear", "PT:4/3",
                    "A:AB$ UnrecognizedForgeEffect", "SVar:Unused:DB$ OpenAttraction", "Oracle:Open an Attraction.");
            PaperCard noEstimate = custom("Name:Unrated Puzzle", "ManaCost:1 G", "Types:Sorcery",
                    "A:SP$ UnrecognizedForgeEffect", "Oracle:Unrecognized effect.");
            var evaluator = evaluator(files, new Deck(), List.of());
            assertEquals(evaluator.strength(official).value(), 87.0);
            assertNull(evaluator.strength(collision).external());
            assertEquals(evaluator.strength(collision).base().confidence(), ChaosCardValuation.Confidence.APPROXIMATE);
            assertEquals(evaluator.strength(collision).support(), Support.UNKNOWN);
            assertTrue(evaluator.strength(collision).value() > 0);
            assertNull(evaluator.strength(noEstimate).value());
            assertEquals(evaluator.strength(noEstimate).support(), Support.UNKNOWN);

            PaperCard unreachable = custom("Name:Unreachable", "ManaCost:1 G", "Types:Creature Bear", "PT:2/2",
                    "SVar:Unused:DB$ OpenAttraction", "Oracle:Open an Attraction.");
            assertEquals(evaluator.strength(unreachable).support(), Support.INDEPENDENT);
            PaperCard draw = custom("Name:New Research", "ManaCost:2 U", "Types:Sorcery",
                    "A:SP$ Draw | NumCards$ 2", "Oracle:Draw two cards.");
            assertEquals(evaluator.strength(draw).support(), Support.INDEPENDENT);
            assertTrue(evaluator.strength(draw).value() > 0);
        }
    }

    @Test
    public void appliesLegacyManualRatingsToAnIdentifiedCustomScript() throws IOException {
        try (RatingFiles files = new RatingFiles()) {
            PaperCard card = FModel.getMagicDb().getCommonCards().getAllCards().stream()
                    .filter(print -> print.getName().startsWith("Aspects of the Crucible Horn")
                            && "ERLB".equals(print.getEdition()))
                    .findFirst().orElseThrow();
            assertTrue(ChaosRatings.isCustom(card));
            Files.writeString(files.directory.resolve("custom_ratings.tsv"),
                    card.getName() + "\t68\tmanual\n" + card.getName() + "\tERLB\t73\n");
            assertEquals(files.load().lookup(card).value(), 73.0);
        }
    }

    @Test
    public void preservesOrdinaryRatingsAndNativeColorsWhenInactive() throws IOException {
        try (RatingFiles files = new RatingFiles()) {
            PaperCard bears = script("g/grizzly_bears.txt", "M10");
            var evaluator = evaluator(files, new Deck(), List.of());
            assertEquals(evaluator.evaluatePack(List.of(bears), 2, true).get(0).score(), 65.0);
            assertEquals(evaluator.preview(List.of(bears)).get(bears).text(), "65.0");
            assertEquals(evaluator.preview(List.of(bears, bears)).get(bears).text(), "65.0");
            assertTrue(evaluator.preview(List.of(bears, bears)).get(bears).recommended());
            BoosterDraft full = new BoosterDraft(LimitedPoolType.Full, 1);
            BoosterDraft block = new BoosterDraft(LimitedPoolType.Block, 1);
            assertTrue(FullChaosDraftPicker.usesValuation(true, full));
            assertFalse(FullChaosDraftPicker.usesValuation(false, full));
            assertFalse(FullChaosDraftPicker.usesValuation(true, block));
            assertSame(FullChaosDraftPicker.choose(List.of(bears, PaperCard.FAKE_CARD), List.of(),
                    new DeckColors(), 1, block), bears);

            PaperCard land = script("t/temple_garden.txt", "GRN");
            for (boolean enabled : List.of(false, true)) {
                DeckColors inactive = new DeckColors();
                FullChaosDraftPicker.updateColors(inactive, land, FullChaosDraftPicker.usesValuation(enabled, block));
                DeckColors nativeColors = new DeckColors();
                nativeColors.getChosenColors();
                nativeColors.addColorsOf(land);
                assertFalse(nativeColors.getChosenColors().isColorless());
                assertEquals(inactive.getChosenColors(), nativeColors.getChosenColors());
            }
        }
    }

    @Test
    public void comparesAllSourcesWithoutAnExternalFileAndKeepsNativeOptOut() throws IOException {
        try (RatingFiles files = new RatingFiles()) {
            PaperCard strong = custom("Name:Strong Unknown Body", "ManaCost:2 G", "Types:Creature Bear",
                    "PT:4/4", "K:Trample");
            PaperCard weak = custom("Name:Weak Unknown Body", "ManaCost:2 G", "Types:Creature Bear",
                    "PT:1/1", "K:Defender");
            PaperCard unknown = custom("Name:Unclassified Effect", "ManaCost:2 G", "Types:Sorcery",
                    "A:SP$ DigUntil | DigNum$ X", "SVar:X:Count$Valid Creature.YouCtrl");
            PaperCard nativeOfficial = script("m/murder.txt", "M13");
            PaperCard nativeCustom = FModel.getMagicDb().getCommonCards().getCard("Sunlight Orb", "CNVL");
            PaperCard unrankedCustom = FModel.getMagicDb().getCommonCards().getCard("Fantasy Dragon", "TWDS");
            Files.delete(files.directory.resolve("ratings.tsv"));
            var ratings = files.load();
            var nonlandPack = List.of(weak, strong, unknown, nativeOfficial, nativeCustom, unrankedCustom);
            var draft = new BoosterDraft(LimitedPoolType.Chaos, 2);
            var colors = colors(MagicColor.GREEN);
            var picker = new ChaosDraftEvaluator(ratings, List.of(), colors.getChosenColors(), new Deck(), true);
            var builder = new ChaosDraftEvaluator(ratings, nonlandPack, colors.getChosenColors(), new Deck(), true, true);
            var tuner = new ChaosDraftEvaluator(ratings, nonlandPack, colors.getChosenColors(), new Deck(), true, true,
                    new ChaosManaPlan(nonlandPack, new java.util.IdentityHashMap<>()), new java.util.IdentityHashMap<>());
            for (PaperCard card : nonlandPack) {
                assertEquals(builder.strength(card).base(), picker.strength(card).base(), card.getName());
                assertEquals(tuner.strength(card).base(), picker.strength(card).base(), card.getName());
            }
            assertEquals(picker.strength(nativeOfficial).base().source(), "forge_rnk");
            assertEquals(picker.strength(nativeCustom).base().source(), "forge_rnk");
            assertNull(picker.strength(nativeCustom).external());
            assertTrue(ChaosRatings.isCustom(unrankedCustom));
            assertNull(DraftRankCache.getRanking(unrankedCustom.getName(), unrankedCustom.getEdition()));
            assertEquals(picker.strength(unrankedCustom).base().confidence(), ChaosCardValuation.Confidence.APPROXIMATE);
            assertEquals(picker.strength(strong).base().confidence(), ChaosCardValuation.Confidence.APPROXIMATE);
            assertTrue(picker.strength(strong).base().value() > picker.strength(weak).base().value());
            assertEquals(picker.strength(unknown).base(), ChaosCardValuation.UNKNOWN);
            assertNull(picker.strength(unknown).value());
            var pack = List.of(weak, strong);
            assertSame(FullChaosDraftPicker.choose(pack, List.of(), colors, 1, draft, null, ratings, true), strong);
            assertSame(FullChaosDraftPicker.choose(pack, List.of(), colors, 1, draft, null, ratings, false), weak);
            assertSame(FullChaosDraftPicker.choose(List.of(weak, nativeOfficial), List.of(),
                    colors(MagicColor.BLACK), 1, draft, null, ratings, true), nativeOfficial);
            var visible = FullChaosDraftPicker.evaluateVisiblePack(draft, pack, new Deck(), ratings, true);
            assertTrue(visible.get(strong).recommended());
            assertTrue(visible.get(strong).value() > visible.get(weak).value());

            var normal = picker.strength(nativeOfficial).base();
            String saved = IBoosterDraft.CUSTOM_RANKINGS_FILE[0];
            try {
                IBoosterDraft.CUSTOM_RANKINGS_FILE[0] = "not-a-chaos-ranking.rnk";
                var separate = new ChaosDraftEvaluator(ratings, List.of(), ColorSet.C, new Deck(), true);
                assertEquals(separate.strength(nativeOfficial).base(), normal);
                var cube = new BoosterDraft(LimitedPoolType.Custom, 2);
                assertSame(FullChaosDraftPicker.choose(pack, List.of(), colors, 1, cube, null, ratings, true), weak);
                assertSame(FullChaosDraftPicker.evaluateVisiblePack(cube, pack, new Deck(), ratings, true), PackEvaluation.empty());
            } finally {
                IBoosterDraft.CUSTOM_RANKINGS_FILE[0] = saved;
            }
        }
    }

    @Test
    public void verifiesScriptCostsAndConditionsWhenMechanicalRatingsAreNeeded() throws IOException {
        try (RatingFiles files = new RatingFiles()) {
            PaperCard abrade = FModel.getMagicDb().getCommonCards().getCard("Abrade", "HOU");
            PaperCard fetch = FModel.getMagicDb().getCommonCards().getCard("Fabled Passage", "ELD");
            PaperCard kicker = FModel.getMagicDb().getCommonCards().getCard("Burst Lightning", "ZEN");
            PaperCard costly = custom("Name:Costly Draw Probe", "ManaCost:1 U", "Types:Sorcery",
                    "A:SP$ Draw | NumCards$ 2 | Cost$ Sac<1/Creature>");
            PaperCard clean = custom("Name:Clean Draw Probe", "ManaCost:1 U", "Types:Sorcery", "A:SP$ Draw | NumCards$ 2");
            PaperCard explicitMana = custom("Name:Explicit Mana Draw Probe", "ManaCost:1 U", "Types:Sorcery",
                    "A:SP$ Draw | NumCards$ 2 | Cost$ 1 U");
            PaperCard limited = custom("Name:Restricted Repeat Draw Probe", "ManaCost:U", "Types:Artifact",
                    "A:AB$ Draw | Cost$ T | NumCards$ 1 | Activation$ Threshold | GameActivationLimit$ 1");
            var context = new ChaosCardProfile.Context(List.of(), List.of(), new Deck(), false, true);
            for (PaperCard card : List.of(abrade, fetch, kicker)) {
                var masked = ChaosCardProfile.read(card).strength(null, null, context);
                assertEquals(masked.base().confidence(), ChaosCardValuation.Confidence.APPROXIMATE, card.getName());
                assertTrue(masked.value() >= 45, card.getName());
            }
            var evaluator = evaluator(files, new Deck(), List.of());
            assertTrue(evaluator.strength(costly).base().value() < evaluator.strength(clean).base().value());
            assertEquals(evaluator.strength(explicitMana).base().value(), evaluator.strength(clean).base().value());
            assertEquals(evaluator.strength(limited).base().confidence(), ChaosCardValuation.Confidence.INSUFFICIENT);
        }
    }

    @Test
    public void distinguishesVanillaBodiesIncompleteScriptsAndRecognizedGrowth() throws IOException {
        PaperCard hydra = FModel.getMagicDb().getCommonCards().getCard("Mossborn Hydra", "FDN");
        PaperCard vanilla = custom("Name:Vanilla Growth Control", "ManaCost:2 G", "Types:Creature Bear", "PT:3/3");
        PaperCard uncertain = custom("Name:Uncertain Growth Control", "ManaCost:2 G", "Types:Creature Bear", "PT:3/3",
                "A:AB$ DigUntil | Cost$ T | DigNum$ X", "SVar:X:Count$Valid Creature.YouCtrl");
        var empty = new ChaosCardProfile.Context(List.of(), List.of(), new Deck(), false, true);
        var known = ChaosCardProfile.read(hydra).strength(null, null, empty);
        var plain = ChaosCardProfile.read(vanilla).strength(null, null, empty);
        var open = ChaosCardProfile.read(uncertain).strength(null, null, empty);
        assertEquals(plain.base().coverage(), ChaosCardValuation.Coverage.NONE);
        assertEquals(open.base().coverage(), ChaosCardValuation.Coverage.UNRECOGNIZED);
        assertEquals(known.base().coverage(), ChaosCardValuation.Coverage.COMPLETE);
        assertTrue(known.value() > plain.value());
        assertEquals(open.base().value(), plain.base().value());
        assertTrue(open.value() < plain.value());
        try (RatingFiles files = new RatingFiles()) {
            assertSame(choose(List.of(uncertain, vanilla), List.of(), colors(MagicColor.GREEN), files.load()), vanilla);
        }
    }

    @Test
    public void limitsThematicRankPremiumWhileKeepingIndependentPower() {
        PaperCard theme = FModel.getMagicDb().getCommonCards().getAllCards("Arbitrary Punishment").stream()
                .filter(paper -> DraftRankCache.getRanking(paper.getName(), paper.getEdition()) != null)
                .findFirst().orElseThrow();
        PaperCard enabler = custom("Name:Theme Enabler", "ManaCost:B", "Types:Creature Bear", "PT:1/1",
                "A:AB$ Draw | Cost$ Discard<1/Card> | NumCards$ 1");
        PaperCard hintOnly = custom("Name:Theme Hint Control", "ManaCost:B", "Types:Creature Bear", "PT:1/1",
                "DeckHas:Ability$Token");
        PaperCard body = custom("Name:Independent Theme Body", "ManaCost:1 B", "Types:Creature Bear", "PT:5/5",
                "T:Mode$ Discarded | ValidPlayer$ You | Execute$ Drain",
                "SVar:Drain:DB$ LoseLife | LifeAmount$ 1 | Defined$ Opponent", "DeckHints:Ability$Discard");
        var profile = ChaosCardProfile.read(theme);
        var empty = new ChaosCardProfile.Context(List.of(), List.of(), new Deck(), false, true);
        var completed = new ChaosCardProfile.Context(List.of(), List.of(), new Deck(), true, true);
        var supported = new ChaosCardProfile.Context(List.of(ChaosCardProfile.read(enabler)), List.of(enabler), new Deck(), true, true);
        var hinted = new ChaosCardProfile.Context(List.of(ChaosCardProfile.read(hintOnly)), List.of(hintOnly), new Deck(), true, true);
        var early = profile.strength(null, empty);
        var late = profile.strength(null, completed);
        assertEquals(early.base().source(), "forge_rnk");
        assertEquals(early.base(), late.base());
        assertTrue(late.value() < early.value());
        assertTrue(early.value() < profile.strength(null, supported).value());
        assertEquals(profile.strength(null, hinted).value(), late.value());
        assertTrue(late.dependencyReason().contains("thematic_support_unobserved"));
        var high = new ChaosCardValuation.Base(62, "forge_rnk", ChaosCardValuation.Confidence.RATED);
        assertEquals(ChaosCardProfile.read(body).strength(high, null, completed).value(), high.value());
    }

    @Test
    public void valuesReanimationTargetsAndCountsLinkedDrawOnlyOnce() {
        PaperCard zombify = FModel.getMagicDb().getCommonCards().getCard("Zombify");
        PaperCard small = custom("Name:Small Reanimation Target", "ManaCost:B", "Types:Creature Bear", "PT:1/1");
        PaperCard big = custom("Name:Large Reanimation Target", "ManaCost:5 B", "Types:Creature Bear", "PT:5/5");
        PaperCard draw = custom("Name:Draw Control", "ManaCost:2 U", "Types:Sorcery", "A:SP$ Draw | NumCards$ 2");
        PaperCard modal = custom("Name:Equivalent Modal Draw", "ManaCost:2 U", "Types:Sorcery",
                "A:SP$ Charm | Choices$ DBDraw,DBScry",
                "SVar:DBDraw:DB$ Draw | NumCards$ 2", "SVar:DBScry:DB$ Scry | ScryNum$ 2");
        var empty = new ChaosCardProfile.Context(List.of(), List.of(), new Deck(), false, true);
        var smallPool = new ChaosCardProfile.Context(List.of(ChaosCardProfile.read(small)), List.of(small), null, false, true);
        var bigPool = new ChaosCardProfile.Context(List.of(ChaosCardProfile.read(big)), List.of(big), null, false, true);
        var reanimate = ChaosCardProfile.read(zombify);
        var independent = reanimate.strength(null, null, empty);
        var smallTarget = reanimate.strength(null, null, smallPool);
        var bigTarget = reanimate.strength(null, null, bigPool);
        assertEquals(independent.base(), bigTarget.base());
        assertTrue(independent.value() < smallTarget.value());
        assertTrue(smallTarget.value() < bigTarget.value());
        assertEquals(ChaosCardProfile.read(modal).strength(null, null, empty).base().value(),
                ChaosCardProfile.read(draw).strength(null, null, empty).base().value());
    }

    @Test
    public void respectsTheIndependentDeckBuilderSwitch() {
        String key = "forge.chaosDraft.deckBuilder";
        String previous = System.getProperty(key);
        try {
            System.setProperty(key, "false");
            assertFalse(FullChaosDraftPicker.useDeckBuilder(true));
            System.setProperty(key, "true");
            assertTrue(FullChaosDraftPicker.useDeckBuilder(true));
            assertFalse(FullChaosDraftPicker.useDeckBuilder(false));
        } finally {
            if (previous == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, previous);
            }
        }
    }

    @Test
    public void keepsRandomConditionalWithoutConfusingItWithAiAbilitySupport() throws IOException {
        PaperCard card = custom("Name:Test Random Draw", "ManaCost:2 U", "Types:Sorcery",
                "A:SP$ Draw | NumCards$ 2", "AI:RemoveDeck:Random", "DeckNeeds:Type$Creature",
                "Oracle:Draw two cards.");
        assertFalse(ChaosAiEvidence.deckAllowed(card, List.of()));
        assertTrue(ChaosAiEvidence.deckAllowed(card, List.of(script("g/grizzly_bears.txt", "M10"))));
        try (RatingFiles files = new RatingFiles()) {
            var human = evaluator(files, new Deck(), List.of());
            assertTrue(human.strength(card).value() > 0);
            assertEquals(human.strength(card).aiSupport(), ChaosAiEvidence.Status.UNKNOWN);
        }
    }

    @Test
    public void retriesWithOriginalPoolAndColorsAndLetsErrorsEscape() throws IOException {
        PaperCard bears = script("g/grizzly_bears.txt", "M10");
        List<PaperCard> pool = new ArrayList<>(Collections.nCopies(22, bears));
        DeckColors colors = new DeckColors();
        colors.setColorsByList(List.of(MagicColor.GREEN));
        Deck nativeDeck = new BoosterDeckBuilder(new ArrayList<>(pool), colors).buildDeck("M10");
        var result = FullChaosDraftPicker.buildWithFallback(pool, colors, "M10", (cards, attemptColors) -> {
            cards.clear();
            attemptColors.setColorsByList(List.of(MagicColor.RED));
            throw new IllegalStateException("deliberate failure");
        });
        assertFalse(result.chaosBuilder());
        assertEquals(result.deck().getMain().countAll(), 40);
        assertEquals(result.deck().getMain().toFlatList(), nativeDeck.getMain().toFlatList());
        assertEquals(pool.size(), 22);
        assertEquals(colors.getChosenColors(), ColorSet.fromMask(MagicColor.GREEN));
        expectThrows(OutOfMemoryError.class, () -> FullChaosDraftPicker.buildWithFallback(pool, colors, "M10",
                (cards, attemptColors) -> { throw new OutOfMemoryError("test sentinel"); }));
    }

    @Test
    public void archdemonPreventsEvenReadingHiddenCandidates() throws IOException {
        try (RatingFiles files = new RatingFiles()) {
            BoosterDraft draft = new BoosterDraft(LimitedPoolType.Full, 1);
            LimitedPlayer human = draft.getHumanPlayer();
            PaperCard archdemon = script("a/archdemon_of_paliano.txt", "CN2");
            human.receiveOpenedPack(new DraftPack(new ArrayList<>(List.of(archdemon)), 0));
            human.draftCard(archdemon);
            assertTrue(human.hasArchdemonCurse());
            List<PaperCard> unreadable = new AbstractList<>() {
                @Override public PaperCard get(int index) { throw new AssertionError("read hidden card"); }
                @Override public int size() { throw new AssertionError("read hidden pack"); }
            };
            assertSame(FullChaosDraftPicker.evaluateVisiblePack(draft, unreadable, human.getDeck(), files.load(), true),
                    PackEvaluation.empty());
        }
    }

    public static PackEvaluation preview(List<PaperCard> pack) throws IOException {
        try (RatingFiles files = new RatingFiles()) {
            return evaluator(files, new Deck(), List.of()).preview(pack);
        }
    }

    private static ChaosDraftEvaluator evaluator(RatingFiles files, Deck deck, List<PaperCard> picked) {
        return new ChaosDraftEvaluator(files.load(), picked, ColorSet.fromMask(0), deck, false);
    }

    public static PaperCard script(String relativePath, String edition) throws IOException {
        CardRules rules = new CardRules.Reader().readCard(Files.readAllLines(
                Path.of(ForgeConstants.CARD_DATA_DIR, relativePath)));
        return new PaperCard(rules, edition, CardRarity.Common);
    }

    private static PaperCard custom(String... lines) {
        CardRules rules = CardRules.fromScript(List.of(lines));
        rules.setCustom();
        return new PaperCard(rules, "M10", CardRarity.Common);
    }

    private static final class RatingFiles implements AutoCloseable {
        private final Path directory = Files.createTempDirectory("forge-chaos-ratings-test");

        RatingFiles() throws IOException {
            Files.writeString(directory.resolve("ratings.tsv"), "Line Cutter\t70.71\nComing Attraction\t80\n"
                    + "Wrench Rigger\t65\nWork a Double\t66\nStiltstrider\t67\nGrizzly Bears\t65\n"
                    + "Big Winner\t62\nSteamflogger Boss\t70\nWorst Fears\t85\n"
                    + "Serra Angel\t80\nSoulcipher Board\t74\n");
        }

        ChaosRatings load() {
            return new ChaosRatings(directory);
        }

        @Override
        public void close() throws IOException {
            Files.deleteIfExists(directory.resolve("custom_ratings.tsv"));
            Files.deleteIfExists(directory.resolve("ratings.tsv"));
            Files.delete(directory);
        }
    }
}
