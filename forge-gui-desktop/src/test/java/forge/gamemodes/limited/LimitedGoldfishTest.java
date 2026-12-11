package forge.gamemodes.limited;

import forge.ai.AITest;
import forge.deck.Deck;
import org.testng.annotations.Test;

import static forge.gamemodes.limited.ChaosDeckTunerTest.card;
import static org.testng.Assert.assertEquals;

public class LimitedGoldfishTest extends AITest {
    @Test
    public void replaysFreshDraftGamesAndStopsAtTheRequestedTurn() throws Exception {
        var subject = new Deck();
        subject.getMain().add(card("Forest"), 17);
        subject.getMain().add(card("Grizzly Bears"), 23);
        var opponent = new Deck();
        opponent.getMain().add(card("Plains"), 40);
        var scenario = new LimitedGoldfishRunner.Scenario(72350110, false, false, 2, 10000, "Default");
        var first = LimitedGoldfishRunner.play(subject, opponent, scenario, () -> 0);
        assertEquals(first, LimitedGoldfishRunner.play(subject, opponent, scenario, () -> 0));
        assertEquals(first.stop(), "horizon");
        assertEquals(first.first(), "opponent");
        assertEquals(first.mulligans(), 0);
        assertEquals(first.opening().size(), 7);
        assertEquals(first.turns().size(), 2);
        assertEquals(subject.getMain().countAll(), 40);
    }
}
