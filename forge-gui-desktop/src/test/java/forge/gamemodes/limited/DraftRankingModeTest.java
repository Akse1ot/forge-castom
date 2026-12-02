package forge.gamemodes.limited;

import forge.GuiDesktop;
import forge.ai.AITest;
import forge.card.CardEdition;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.gui.GuiBase;
import forge.item.PaperCard;
import forge.model.CardBlock;
import forge.model.FModel;
import forge.util.FSerializableFunction;
import org.testng.annotations.Test;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.testng.Assert.*;

public class DraftRankingModeTest extends AITest {
    @Test
    public void customExpansionUsesTheSameExactEditionScoresAsTheFullCardpool() {
        withDraftChoices(() -> {
            start(LimitedPoolType.Full);
            Map<PaperCard, Double> aenyr = editionScores("AENR");
            Map<PaperCard, Double> canovol = editionScores("CNVL");
            assertTrue(aenyr.size() > 200);
            assertTrue(aenyr.values().stream().anyMatch(score -> score > 0));
            assertTrue(canovol.size() > 200);
            assertTrue(canovol.values().stream().anyMatch(score -> score > 0));

            var aenyrDraft = start(LimitedPoolType.CustomExpansion);
            assertTrue(aenyrDraft.product.get(0).get().stream().allMatch(card -> "AENR".equals(card.getEdition())));
            assertEquals(editionScores("AENR"), aenyr);
            selectEdition = "CNVL";
            var canovolDraft = start(LimitedPoolType.CustomExpansion);
            assertTrue(canovolDraft.product.get(0).get().stream().anyMatch(card -> "CNVL".equals(card.getEdition())));
            assertEquals(editionScores("CNVL"), canovol);
            assertEquals(editionScores("AENR"), aenyr);
            assertNull(IBoosterDraft.CUSTOM_RANKINGS_FILE[0]);
        });
    }

    @Test
    public void rankedCubeKeepsItsOwnRatingsAndFallbackWhenModesAreSwitched() {
        withDraftChoices(() -> {
            PaperCard rankedCubeCard = printing("Sol Ring", "CMM");
            PaperCard fallback = printing("Makindi Patrol", "BFZ");
            PaperCard aenyr = printing("Aerial Grace", "AENR");
            start(LimitedPoolType.Full);
            double nativeFallback = CardRanker.getRawScore(fallback);
            double nativeAenyr = CardRanker.getRawScore(aenyr);
            assertTrue(nativeFallback > 0);
            assertTrue(nativeAenyr > 0);

            for (LimitedPoolType next : List.of(LimitedPoolType.Chaos, LimitedPoolType.CustomExpansion,
                    LimitedPoolType.Block, LimitedPoolType.Full)) {
                start(LimitedPoolType.Custom);
                String cube = IBoosterDraft.CUSTOM_RANKINGS_FILE[0];
                assertEquals(cube, "rankings_cubecobra.txt");
                Double explicitRank = DraftRankCache.getCustomRanking(cube, rankedCubeCard.getName());
                assertNotNull(explicitRank);
                assertEquals(CardRanker.getRawScore(rankedCubeCard), 100.0 - 50.0 * explicitRank, 1e-8);
                assertNull(DraftRankCache.getCustomRanking(cube, fallback.getName()));
                assertEquals(CardRanker.getRawScore(fallback), nativeFallback / 2.0, 1e-8);
                assertEquals(CardRanker.getRawScore(aenyr), nativeAenyr / 2.0, 1e-8);

                start(next);
                assertNull(IBoosterDraft.CUSTOM_RANKINGS_FILE[0], next.name());
                assertEquals(CardRanker.getRawScore(fallback), nativeFallback);
                assertEquals(CardRanker.getRawScore(aenyr), nativeAenyr);
            }
        });
    }

    @Test
    public void unrankedPrintingsKeepTheirExistingScoreInExpansionAndCube() {
        withDraftChoices(() -> {
            CardRules rules = CardRules.fromScript(List.of("Name:Unranked Draft Fixture", "ManaCost:1 G",
                    "Types:Creature Bear", "PT:2/2", "Oracle:"));
            PaperCard missingCard = new PaperCard(rules, "AENR", CardRarity.Common);
            PaperCard missingEdition = new PaperCard(printing("Makindi Patrol", "BFZ").getRules(), "ZNTZ",
                    CardRarity.Common);
            assertNull(DraftRankCache.getRanking(missingCard.getName(), missingCard.getEdition()));
            assertNull(DraftRankCache.getRanking(missingEdition.getName(), missingEdition.getEdition()));
            for (LimitedPoolType type : List.of(LimitedPoolType.Full, LimitedPoolType.Custom,
                    LimitedPoolType.CustomExpansion)) {
                start(type);
                assertEquals(CardRanker.getRawScore(missingCard), -100.0, type.name());
                assertEquals(CardRanker.getRawScore(missingEdition), -100.0, type.name());
            }
        });
    }

    private String selectEdition;

    private static PaperCard printing(String name, String edition) {
        PaperCard card = FModel.getMagicDb().getCommonCards().getCard(name, edition);
        assertNotNull(card, name + " [" + edition + "]");
        assertEquals(card.getEdition(), edition);
        return card;
    }

    private static Map<PaperCard, Double> editionScores(String edition) {
        return FModel.getMagicDb().getCommonCards().getAllCards().stream()
                .filter(card -> edition.equals(card.getEdition()))
                .collect(Collectors.toMap(card -> card, CardRanker::getRawScore, (first, duplicate) -> first));
    }

    private static BoosterDraft start(LimitedPoolType format) {
        BoosterDraft draft = BoosterDraft.createDraftForNetwork(format);
        assertNotNull(draft, format.name());
        assertFalse(draft.product.isEmpty(), format.name());
        return draft;
    }

    private void withDraftChoices(Runnable test) {
        var oldGui = GuiBase.getInterface();
        var oldLandSet = IBoosterDraft.LAND_SET_CODE[0];
        String oldRankings = IBoosterDraft.CUSTOM_RANKINGS_FILE[0];
        selectEdition = "AENR";
        GuiBase.setInterface(new GuiDesktop() {
            @Override
            public <T> List<T> getChoices(String message, int min, int max, Collection<T> choices,
                    Collection<T> selected, FSerializableFunction<T, String> display) {
                return choices.stream().filter(value -> value instanceof CardEdition edition
                        && edition.getCode().equals(selectEdition)
                        || value instanceof CustomLimited cube && cube.getName().equals("Regular Cube")
                        || value instanceof ThemedChaosDraft theme && theme.getTag().equals("DEFAULT")
                        || value instanceof CardBlock block && block.getSets().size() == 1
                                && block.getSets().get(0).getCode().equals("M11"))
                        .findFirst().map(List::of)
                        .orElseThrow(() -> new AssertionError("Unexpected draft choice: " + message));
            }
        });
        try {
            test.run();
        } finally {
            GuiBase.setInterface(oldGui);
            IBoosterDraft.LAND_SET_CODE[0] = oldLandSet;
            IBoosterDraft.CUSTOM_RANKINGS_FILE[0] = oldRankings;
        }
    }
}
