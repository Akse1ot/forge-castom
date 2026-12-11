package forge.gamemodes.limited;

import com.google.common.eventbus.Subscribe;
import forge.ai.LobbyPlayerAi;
import forge.ai.PlayerControllerAi;
import forge.ai.simulation.SimAudit;
import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameEndReason;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.Match;
import forge.game.card.Card;
import forge.game.event.GameEventCardChangeZone;
import forge.game.event.GameEventLandPlayed;
import forge.game.event.GameEventManaPool;
import forge.game.event.GameEventMulligan;
import forge.game.event.GameEventSpellAbilityCast;
import forge.game.event.GameEventTurnBegan;
import forge.game.event.GameEventTurnEnded;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.game.zone.ZoneType;
import forge.util.MyRandom;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.IntSupplier;

/** Research-only runner. Every trial owns a fresh match and a single-use RNG thread. */
final class LimitedGoldfishRunner {
    record Scenario(long seed, boolean onPlay, boolean mulligans, int turns, int timeoutMillis, String profile) {
        Scenario {
            if (turns < 1 || turns > 20 || timeoutMillis < 1) throw new IllegalArgumentException("Invalid limits");
        }
    }

    record Turn(int number, int landDrops, int lands, int hand, List<String> spells, List<String> draw,
                int manaAddedEvents, int manaRemovedEvents) {}
    record Result(String stop, String first, int mulligans, List<String> opening, int openingLands,
                  List<Turn> turns, int copyAttempts) {}

    private LimitedGoldfishRunner() {}

    static Result play(Deck observed, Deck opponent, Scenario scenario, IntSupplier copierAttempts)
            throws InterruptedException {
        var task = new FutureTask<>(() -> run(observed, opponent, scenario, copierAttempts));
        Thread worker = new Thread(task, "limited-goldfish");
        worker.setDaemon(true);
        worker.start();
        try {
            return task.get(scenario.timeoutMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException expired) {
            task.cancel(true);
            return new Result("timeout", null, 0, List.of(), 0, List.of(), copierAttempts.getAsInt());
        } catch (ExecutionException failed) {
            throw new IllegalStateException("Limited game failed", failed.getCause());
        } finally {
            if (!task.isDone()) task.cancel(true);
            worker.join(2000);
            if (worker.isAlive()) throw new IllegalStateException("Limited game did not stop; terminate research JVM");
        }
    }

    private static Result run(Deck observed, Deck opponent, Scenario scenario, IntSupplier copierAttempts) {
        if (SimAudit.ENABLED) throw new IllegalStateException("SimAudit must be disabled");
        int initialCopies = copierAttempts.getAsInt();
        MyRandom.setRandom(new Random(scenario.seed()));
        var match = new Match(new GameRules(GameType.Draft),
                List.of(register("subject", observed, scenario), register("opponent", opponent, scenario)), "Limited");
        Game game = match.createGame();
        game.setNoGUIUser();
        game.AI_FLAT_MONTE_CARLO = false;
        game.AI_FLAT_MONTE_CARLO_MAX = false;
        game.AI_FLAT_MONTE_CARLO_LITE = false;
        for (Player p : game.getPlayers()) {
            var ai = ((PlayerControllerAi) p.getController()).getAi();
            ai.setUseSimulation(null);
            ai.setFlatMonteCarloOverride(false);
        }
        var recorder = new Recorder(game, game.getPlayers().get(0), scenario.turns());
        game.subscribeToEvents(recorder);
        match.startGame(game);
        int copies = copierAttempts.getAsInt() - initialCopies;
        if (copies != 0) throw new IllegalStateException("GameCopier invoked: " + copies);
        return new Result(recorder.cutoff ? "horizon" : "game_over", recorder.first, recorder.mulligans,
                recorder.opening, recorder.openingLands, List.copyOf(recorder.turns), copies);
    }

    private static RegisteredPlayer register(String name, Deck deck, Scenario scenario) {
        var lobby = new LobbyPlayerAi(name, null) {
            @Override
            public Player createIngamePlayer(Game game, int id) {
                var player = new Player(getName(), game, id);
                player.setFirstController(new PlayerControllerAi(game, player, this) {
                    @Override
                    public Player chooseStartingPlayer(boolean firstGame) {
                        return game.getPlayers().get(scenario.onPlay() ? 0 : 1);
                    }

                    @Override
                    public boolean mulliganKeepHand(Player first, int cardsToReturn) {
                        return !scenario.mulligans() || super.mulliganKeepHand(first, cardsToReturn);
                    }
                });
                return player;
            }
        };
        lobby.setAiProfile(scenario.profile());
        var registration = new RegisteredPlayer(deck);
        registration.setPlayer(lobby);
        if (name.equals("opponent") && deck.getMain().toFlatList().stream()
                .allMatch(card -> card.getMainFace().getType().isLand())) {
            registration.setStartingLife(100);
        }
        return registration;
    }

    public static final class Recorder {
        private final Game game;
        private final Player subject;
        private final int horizon;
        private final List<Turn> turns = new ArrayList<>();
        private final List<String> spells = new ArrayList<>();
        private final List<String> draws = new ArrayList<>();
        private List<String> opening = List.of();
        private String first;
        private int openingLands, mulligans, ownTurn, drops, added, removed;
        private boolean own, cutoff;

        Recorder(Game game, Player subject, int horizon) {
            this.game = game;
            this.subject = subject;
            this.horizon = horizon;
        }

        @Subscribe public void mulligan(GameEventMulligan event) {
            if (event.player().getName().equals(subject.getName())) mulligans++;
        }

        @Subscribe public void begin(GameEventTurnBegan event) {
            own = event.turnOwner().getName().equals(subject.getName());
            if (first == null) {
                first = event.turnOwner().getName();
                var hand = subject.getCardsIn(ZoneType.Hand);
                opening = hand.stream().map(Card::getName).sorted().toList();
                openingLands = (int) hand.stream().filter(Card::isLand).count();
            }
            if (!own) return;
            if (++ownTurn > horizon || Thread.currentThread().isInterrupted()) {
                cutoff = true;
                game.setGameOver(GameEndReason.Draw);
            }
            drops = added = removed = 0;
            spells.clear();
            draws.clear();
        }

        @Subscribe public void end(GameEventTurnEnded event) {
            if (own && !cutoff) turns.add(new Turn(ownTurn, drops, subject.getLandsInPlay().size(),
                    subject.getCardsIn(ZoneType.Hand).size(), List.copyOf(spells), List.copyOf(draws), added, removed));
        }

        @Subscribe public void land(GameEventLandPlayed event) {
            if (own && event.player().getName().equals(subject.getName())) drops++;
        }

        @Subscribe public void spell(GameEventSpellAbilityCast event) {
            if (own && event.sa().isSpell() && event.si().getActivatingPlayer().getName().equals(subject.getName())) {
                spells.add(event.sa().getHostCard().getCurrentState().getName());
            }
        }

        @Subscribe public void changeZone(GameEventCardChangeZone event) {
            if (own && event.from() != null && event.to() != null
                    && event.from().zoneType() == ZoneType.Library && event.to().zoneType() == ZoneType.Hand
                    && event.card().getOwner().getName().equals(subject.getName())) {
                draws.add(event.card().getCurrentState().getName());
            }
        }

        @Subscribe public void mana(GameEventManaPool event) {
            if (!own || !event.player().getName().equals(subject.getName())) return;
            switch (event.mode()) {
                case Added -> added++;
                case Removed -> removed++;
                default -> { }
            }
        }
    }
}
