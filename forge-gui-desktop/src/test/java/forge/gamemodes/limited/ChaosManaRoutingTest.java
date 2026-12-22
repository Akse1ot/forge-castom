package forge.gamemodes.limited;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import forge.GuiDesktop;
import forge.ai.simulation.GameCopier;
import forge.card.MagicColor;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.gui.GuiBase;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.util.MyRandom;
import org.testng.annotations.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;

import static org.mockito.Mockito.mockConstruction;
import static org.testng.Assert.*;

public class ChaosManaRoutingTest {
    private static final String MASTER = "forge.chaosDraft.manaOptimizer";
    private static final String EXPERIMENT = MASTER + ".experimental";
    private static final String BUILDER = "forge.chaosDraft.deckBuilder";

    @Test
    public void productionPickerRoutesManaModesInAnIsolatedProfile() throws Exception {
        Path directory = Files.createTempDirectory("chaos-mana-routing-");
        Path log = directory.resolve("probe.log");
        try {
            var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "--add-opens=java.base/java.util=ALL-UNNAMED", "-Xmx1g", "-Djava.awt.headless=true",
                    "-Duser.home=" + directory, "-Dforge.chaosDraft.dir=" + directory,
                    "-Dforge.chaosDraft.report=true", "-cp", System.getProperty("java.class.path"),
                    Probe.class.getName(), directory.toString()).redirectErrorStream(true).redirectOutput(log.toFile());
            for (String variable : List.of("APPDATA", "LOCALAPPDATA", "XDG_DATA_HOME", "XDG_CACHE_HOME")) {
                process.environment().put(variable, directory.toString());
            }
            Process child = process.start();
            try {
                assertTrue(child.waitFor(120, TimeUnit.SECONDS), "Routing probe timed out");
                assertEquals(child.exitValue(), 0, Files.readString(log));
            } finally {
                child.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }

    public static final class Probe {
        public static void main(String[] args) {
            try {
                check(Path.of(args[0]));
                System.exit(0);
            } catch (Throwable failure) {
                failure.printStackTrace();
                System.exit(1);
            }
        }

        private static void check(Path settings) throws Exception {
            Files.createFile(settings.resolve("enabled.flag"));
            GuiBase.setUsingAppDirectory(true);
            GuiBase.setInterface(new GuiDesktop());
            FModel.initialize(null, preferences -> {
                preferences.setPref(FPref.LOAD_CARD_SCRIPTS_LAZILY, false);
                preferences.setPref(FPref.UI_LANGUAGE, "en-US");
                preferences.setPref(FPref.DECKGEN_CARDBASED, false);
                return null;
            });
            assertNull(FullChaosDraftPicker.getCardRating(card("Grizzly Bears")));
            var pool = new ArrayList<>(Collections.nCopies(14, card("Grizzly Bears")));
            pool.addAll(Collections.nCopies(12, card("Colossal Dreadmaw")));
            pool.addAll(Collections.nCopies(7, card("Centaur Courser")));
            pool.addAll(Collections.nCopies(5, card("Counterspell")));
            pool.add(card("Simic Guildgate").getFoiled());
            pool.add(card("Yavimaya Coast"));
            pool.add(FModel.getMagicDb().getCommonCards().getCard("Grizzly Bears", "10E").getFoiled());
            var own = new Deck();
            own.getOrCreate(DeckSection.Conspiracy).add(FModel.getMagicDb().getVariantCards().getCard("Backup Plan"));
            var special = printings(own.get(DeckSection.Conspiracy).toFlatList());

            try (var games = mockConstruction(Game.class); var copies = mockConstruction(GameCopier.class)) {
                Deck a = build(settings, LimitedPoolType.Full, pool, own, "false", null, true, "A", "disabled");
                same(a, build(settings, LimitedPoolType.Full, pool, own, "false", "true", true, "A", "disabled"));
                same(a, build(settings, LimitedPoolType.Full, pool, own, "invalid", "true", true, "A", "disabled"));
                Deck b = build(settings, LimitedPoolType.Full, pool, own, "true", null, true, "B", null);
                same(b, build(settings, LimitedPoolType.Full, pool, own, "true", "invalid", true, "B", null));
                same(b, build(settings, LimitedPoolType.Full, pool, own, "true", "false", true, "B", null));
                boolean defaultEnabled = FullChaosDraftPicker.ManaMode.ENABLED_BY_DEFAULT;
                Deck defaultDeck = defaultEnabled ? b : a;
                String defaultMode = defaultEnabled ? "B" : "A";
                String defaultStatus = defaultEnabled ? null : "disabled";
                same(defaultDeck, build(settings, LimitedPoolType.Full, pool, own, null, null,
                        true, defaultMode, defaultStatus));
                same(defaultDeck, build(settings, LimitedPoolType.Full, pool, own, null, "true",
                        true, defaultMode, defaultStatus));
                Deck c = build(settings, LimitedPoolType.Full, pool, own, "true", "true", true, "C", null);
                assertEquals(spells(a), spells(b));
                assertEquals(a.getMain().countAll() - spells(a).size(), b.getMain().countAll() - spells(b).size());
                assertEquals(printings(owned(pool, b)), printings(pool));
                assertEquals(printings(b.get(DeckSection.Conspiracy).toFlatList()), special);
                assertEquals(printings(c.get(DeckSection.Conspiracy).toFlatList()), special);
                same(b, build(settings, LimitedPoolType.Chaos, pool, own, "true", null, true, "B", null));

                Deck nativeDeck = build(settings, LimitedPoolType.Full, pool, own, "false", null, false, "A", "disabled");
                same(nativeDeck, build(settings, LimitedPoolType.Full, pool, own, "true", "true", false, "A", "disabled"));
                assertFalse(nativeDeck.has(DeckSection.Conspiracy));
                System.setProperty("forge.chaosDraft.deckOptimizer", "true");
                try {
                    var optimized = build(settings, LimitedPoolType.Full, pool, own, null, null, true, "B", null);
                    assertEquals(printings(owned(pool, optimized)), printings(pool));
                    assertEquals(printings(optimized.get(DeckSection.Conspiracy).toFlatList()), special);
                    same(nativeDeck, build(settings, LimitedPoolType.Full, pool, own, null, null, false, "A", "disabled"));
                    same(optimized, build(settings, LimitedPoolType.Full, pool, own, null, null, true, "B", null));
                    same(c, build(settings, LimitedPoolType.Full, pool, own, "true", "true", true, "C", null));
                } finally {
                    System.clearProperty("forge.chaosDraft.deckOptimizer");
                }

                var oversized = new ArrayList<>(pool);
                oversized.addAll(Collections.nCopies(257, card("Grizzly Bears")));
                Deck fallback = build(settings, LimitedPoolType.Full, oversized, own, "true", null, true,
                        "B", "unsupported_size");
                same(fallback, build(settings, LimitedPoolType.Full, oversized, own, "false", null, true, "A", "disabled"));

                assertEquals(shadowCount(settings), 0L);
                Files.createFile(settings.resolve("mana-demand-shadow.flag"));
                same(a, build(settings, LimitedPoolType.Full, pool, own, "false", null, true, "A", "disabled"));
                assertEquals(shadowCount(settings), 1L);
                same(b, build(settings, LimitedPoolType.Full, pool, own, "true", null, true, "B", null));
                assertEquals(shadowCount(settings), 2L);
                assertTrue(games.constructed().isEmpty(), "Draft deck building started a game");
                assertTrue(copies.constructed().isEmpty(), "Draft deck building copied a game");
            }
        }

        private static Deck build(Path settings, LimitedPoolType type, List<PaperCard> pool, Deck own,
                                  String master, String experimental, boolean builder, String mode, String status)
                throws Exception {
            property(MASTER, master);
            property(EXPERIMENT, experimental);
            property(BUILDER, Boolean.toString(builder));
            MyRandom.setRandom(new Random(12456L));
            var field = Collections.class.getDeclaredField("r");
            field.setAccessible(true);
            field.set(null, new Random(19872L));
            var draft = new BoosterDraft(type, 8);
            var colors = new DeckColors(2);
            colors.setColorsByList(List.of((byte) (MagicColor.GREEN | MagicColor.BLUE)));
            Deck deck = FullChaosDraftPicker.buildDeck(pool, colors, "M21", 0, draft, own);
            List<JsonObject> events;
            Path reports = settings.resolve("reports");
            try (var paths = Files.list(reports)) {
                var file = paths.filter(path -> path.getFileName().toString().startsWith("draft_")).findFirst().orElseThrow();
                try (var lines = Files.lines(file)) {
                    events = lines.map(line -> JsonParser.parseString(line).getAsJsonObject()).toList();
                }
                Files.delete(file);
            }
            var mana = events.stream().filter(e -> e.get("event").getAsString().equals("mana_optimization")).findFirst().orElseThrow();
            var deckEvent = events.stream().filter(e -> e.get("event").getAsString().equals("deck")).findFirst().orElseThrow();
            assertEquals(deckEvent.get("builder").getAsString(), builder ? "chaos_rated" : "native");
            assertEquals(mana.get("mode").getAsString(), mode);
            assertEquals(mana.get("enabled").getAsBoolean(), !mode.equals("A"));
            assertEquals(mana.get("attempted").getAsBoolean(), !mode.equals("A"));
            boolean construction = builder && mode.equals("B") && Boolean.getBoolean("forge.chaosDraft.deckOptimizer");
            var searches = events.stream().filter(e -> e.get("event").getAsString().equals("deck_optimization")).toList();
            assertEquals(searches.size(), construction ? 1 : 0);
            if (construction) {
                assertEquals(searches.get(0).get("masks").getAsInt(), 32);
                assertFalse(searches.get(0).get("status").getAsString().startsWith("failed"));
            }
            if (status != null) {
                assertEquals(mana.get("status").getAsString(), status);
                assertFalse(mana.get("changed").getAsBoolean());
                assertFalse(mana.get("budgetExhausted").getAsBoolean());
                assertEquals(mana.get("fallback").getAsBoolean(), status.equals("unsupported_size"));
            }
            return deck;
        }

        private static void property(String key, String value) {
            if (value == null) System.clearProperty(key);
            else System.setProperty(key, value);
        }

        private static long shadowCount(Path directory) throws Exception {
            try (var paths = Files.list(directory.resolve("reports"))) {
                return paths.filter(path -> path.getFileName().toString().startsWith("mana-demand-shadow-")).count();
            }
        }

        private static PaperCard card(String name) {
            return FModel.getMagicDb().getCommonCards().getCard(name);
        }

        private static List<String> spells(Deck deck) {
            return printings(deck.getMain().toFlatList().stream().filter(c -> !c.getMainFace().getType().isLand()).toList());
        }

        private static List<PaperCard> owned(List<PaperCard> stock, Deck deck) {
            var result = new ArrayList<>(deck.get(DeckSection.Sideboard).toFlatList());
            result.addAll(deck.getMain().toFlatList());
            return result.stream().filter(c -> !c.getMainFace().getType().isBasicLand() || stock.contains(c)).toList();
        }

        private static Map<DeckSection, List<String>> sections(Deck deck) {
            var result = new EnumMap<DeckSection, List<String>>(DeckSection.class);
            for (var section : deck) result.put(section.getKey(), printings(section.getValue().toFlatList()));
            return result;
        }

        private static List<String> printings(List<PaperCard> cards) {
            return cards.stream().map(ChaosDraftReport::printing).map(Map::toString).sorted().toList();
        }

        private static void same(Deck expected, Deck actual) {
            assertEquals(sections(actual), sections(expected));
        }
    }
}
