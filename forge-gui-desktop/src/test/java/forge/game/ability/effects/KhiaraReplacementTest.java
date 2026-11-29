package forge.game.ability.effects;

import forge.ai.AITest;
import forge.ai.PlayerControllerAi;
import forge.ai.simulation.GameCopier;
import forge.card.CardRarity;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.replacement.ReplaceShuffleCreatedCards;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementHandler;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerHandler;
import forge.game.zone.ZoneType;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.function.BiPredicate;

import static org.testng.Assert.*;

public class KhiaraReplacementTest extends AITest {
    private static final String KHIARA = "Khiara, the Bewitched";
    private static final String NIGHTMARE = "Vicious Nightmare";
    private static final String EMANATIONS = "Terrible Emanations";

    @DataProvider
    public Object[][] groupSizes() {
        return new Object[][] {{1}, {5}};
    }

    @Test(dataProvider = "groupSizes")
    public void replacesTheWholeGroupInlineAndKeepsSubjugated(int count) {
        Fixture f = fixture(ZoneType.Battlefield);
        assertEquals(f.khiara().getSetCode(), "TWDS");
        assertEquals(f.khiara().getRarity(), CardRarity.MythicRare);
        assertEquals(f.khiara().getNetPower(), 3);
        assertEquals(f.khiara().getNetToughness(), 4);
        assertTrue(f.khiara().getType().isLegendary());
        assertTrue(f.khiara().getType().hasSubtype("Nightmare"));
        assertTrue(f.khiara().hasKeyword(Keyword.DEATHTOUCH));

        final Decisions confirm = new Decisions(f.initiator(), (recipient, amount) -> true);
        final Decisions order = new Decisions(f.recipient(), (recipient, amount) -> false);
        watch(f.host(), "Mode$ Shuffled | ValidPlayer$ Opponent", 1);
        watch(f.host(), "Mode$ DamageDone | ValidTarget$ Opponent", 10);
        watch(f.host(), "Mode$ LifeLost | ValidPlayer$ Opponent", 100);
        addWatcher(f.host(), "Mode$ Subjugated | ValidPlayer$ You | FirstTime$ True", false, 1000);
        prepare(f.game());

        int life = f.initiator().getLife();
        withControllers(f, confirm, order, subjugate(f.host(), count));
        assertEquals(confirm.amounts, List.of(count));
        assertEquals(confirm.recipients, List.of(f.recipient()));
        assertTrue(confirm.questions.get(0).contains(count + " × " + NIGHTMARE));
        assertTrue(confirm.questions.get(0).contains(f.recipient().getName()));
        assertTrue(order.amounts.isEmpty(), "The library owner orders replacements but does not confirm Khiara");
        assertEquals(order.chosenHosts, List.of(f.khiara().getId()));
        assertEquals(f.recipient().getLife(), 20 - count);
        assertEquals(f.initiator().getLife() - life, 100, "One LifeLost, no damage and no shuffle event");
        assertEquals(f.initiator().getNumTokenCreatedThisTurn(), 0);
        assertTrue(f.recipient().getZone(ZoneType.None).isEmpty());
        assertTrue(f.recipient().getCardsIn(ZoneType.Library).isEmpty());

        f.game().getStack().addAllTriggeredAbilitiesToStack();
        SpellAbility triggered = f.game().getStack().peekAbility();
        assertEquals(triggered.getTriggeringObject(AbilityKey.Amount), count);
        assertTrue(((CardCollectionView) triggered.getTriggeringObject(AbilityKey.Cards)).isEmpty());
        assertEquals(triggered.getTriggeringObject(AbilityKey.FirstTime), true);
        f.game().getStack().resolveStack();
        withControllers(f, confirm, order, subjugate(f.host(), 1));
        f.game().getStack().addAllTriggeredAbilitiesToStack();
        assertTrue(f.game().getStack().isEmpty(), "FirstTime is consumed even when the first group was replaced");
        assertEquals(f.initiator().getSubjugatedNumThisTurn(), 2);
    }

    @Test
    public void independentMultiplayerDecisionsAndAnIndependentShuffle() {
        Game game = initAndCreateThreePlayerGame();
        Player initiator = game.getPlayers().get(0);
        Player first = game.getPlayers().get(1);
        Player second = game.getPlayers().get(2);
        Card host = addCard("Forest", initiator);
        addCard(KHIARA, initiator);
        Decisions confirm = new Decisions(initiator, (recipient, amount) -> recipient == first);
        watch(host, "Mode$ Shuffled | ValidPlayer$ Opponent", 1);
        prepare(game);
        int life = initiator.getLife();

        SpellAbility operation = subjugate(host, 3);
        operation.setSubAbility((AbilitySub) AbilityFactory.getAbility("DB$ Shuffle | Defined$ Opponent", host));
        initiator.runWithController(() -> AbilityUtils.resolve(operation), confirm);
        assertEquals(confirm.amounts, List.of(3, 3));
        assertEquals(confirm.recipients.size(), 2);
        assertTrue(confirm.recipients.containsAll(List.of(first, second)));
        assertEquals(first.getLife(), 17);
        assertTrue(first.getCardsIn(ZoneType.Library).isEmpty());
        assertEquals(second.getLife(), 20);
        assertEquals(second.getCardsIn(ZoneType.Library).size(), 3);
        assertEquals(initiator.getLife() - life, 3, "Two independent shuffles plus the declined group's shuffle");
    }

    @DataProvider
    public Object[][] ordering() {
        return new Object[][] {
                {EMANATIONS, true, 10, 0},
                {KHIARA, true, 5, 0},
                {EMANATIONS, false, 10, 10},
                {KHIARA, false, 5, 10}
        };
    }

    @Test(dataProvider = "ordering")
    public void affectedPlayerChoosesTheOrderWithTerribleEmanations(String preferred, boolean accept,
                                                                    int offered, int created) {
        Fixture f = fixture(ZoneType.Battlefield);
        Card emanations = addCard(EMANATIONS, f.initiator());
        Decisions confirm = new Decisions(f.initiator(), (recipient, amount) -> accept);
        Decisions order = new Decisions(f.recipient(), (recipient, amount) -> false, preferred);
        watch(f.host(), "Mode$ Shuffled | ValidPlayer$ Opponent", 1);
        prepare(f.game());
        int life = f.initiator().getLife();

        withControllers(f, confirm, order, subjugate(f.host(), 5));
        assertEquals(confirm.amounts, List.of(offered));
        assertEquals(f.recipient().getLife(), accept ? 20 - offered : 20);
        assertEquals(f.recipient().getCardsIn(ZoneType.Library).size(), created);
        assertEquals(f.initiator().getLife() - life, accept ? 0 : 1);
        if (preferred.equals(KHIARA)) {
            assertEquals(order.chosenHosts, accept ? List.of(f.khiara().getId())
                    : List.of(f.khiara().getId(), emanations.getId()));
        } else {
            assertEquals(order.chosenHosts, List.of(emanations.getId(), f.khiara().getId()));
        }
        assertTrue(confirm.chosenHosts.isEmpty());
    }

    @Test
    public void multipleCopiesEachGetOneOpportunity() {
        Fixture f = fixture(ZoneType.Battlefield);
        addCard("Mirror Box", f.initiator());
        Card anotherKhiara = addCard(KHIARA, f.initiator());
        Card firstEmanations = addCard(EMANATIONS, f.initiator());
        Card secondEmanations = addCard(EMANATIONS, f.initiator());
        Decisions confirm = new Decisions(f.initiator(), (recipient, amount) -> false);
        Decisions order = new Decisions(f.recipient(), (recipient, amount) -> false, EMANATIONS);
        prepare(f.game());
        f.game().getAction().checkStateEffects(false);
        prepare(f.game());

        withControllers(f, confirm, order, subjugate(f.host(), 5));
        assertEquals(confirm.amounts, List.of(20, 20));
        assertEquals(f.recipient().getLife(), 20);
        assertEquals(f.recipient().getCardsIn(ZoneType.Library).size(), 20);
        assertEquals(order.chosenHosts.size(), 4);
        assertTrue(order.chosenHosts.subList(0, 2).containsAll(List.of(firstEmanations.getId(), secondEmanations.getId())));
        assertTrue(order.chosenHosts.subList(2, 4).containsAll(List.of(f.khiara().getId(), anotherKhiara.getId())));
    }

    @Test
    public void zeroOtherInitiatorsAndOtherLibraryOperationsDoNotOfferTheEffect() {
        Fixture f = fixture(ZoneType.Battlefield);
        Card otherHost = addCard("Forest", f.recipient());
        Decisions confirm = new Decisions(f.initiator(), (recipient, amount) -> true);
        prepare(f.game());
        f.initiator().runWithController(() -> {
            AbilityUtils.resolve(subjugate(f.host(), 0));
            assertEquals(f.initiator().getSubjugatedNumThisTurn(), 0);
            AbilityUtils.resolve(subjugate(otherHost, 2));
            Card existing = f.initiator().drawCard().get(0);
            assertEquals(existing.getName(), NIGHTMARE);
            SpellAbility cause = ability(f.host(), "DB$ Shuffle | Defined$ Opponent");
            assertEquals(ReplaceShuffleCreatedCards.replaceAmount(f.initiator(), f.initiator(), existing, 2, cause),
                    OptionalInt.of(2));

            Card nonToken = f.initiator().getCardsIn(ZoneType.Library).get(0);
            nonToken.setTokenCard(false);
            assertEquals(ReplaceShuffleCreatedCards.replaceAmount(f.initiator(), f.recipient(), nonToken, 2, cause),
                    OptionalInt.of(2));
            f.game().getAction().moveToLibrary(existing, cause);
            AbilityUtils.resolve(cause);
            AbilityUtils.resolve(ability(f.host(), "DB$ Token | TokenScript$ w_1_1_warrior"));
            AbilityUtils.resolve(ability(f.host(), "DB$ MakeCard | Name$ Island | Conjure$ True | Zone$ Library | Defined$ Opponent"));
        }, confirm);
        assertTrue(confirm.amounts.isEmpty());
        assertEquals(f.recipient().getLife(), 20);
        assertEquals(f.initiator().getCardsIn(ZoneType.Library).size(), 2);
        assertEquals(f.initiator().getCreaturesInPlay().size(), 2);
        assertEquals(f.recipient().getCardsIn(ZoneType.Library).size(), 1);
    }

    @Test
    public void aKhiaraInExileIsInactive() {
        Fixture f = fixture(ZoneType.Exile);
        Decisions confirm = new Decisions(f.initiator(), (recipient, amount) -> true);
        prepare(f.game());
        f.initiator().runWithController(() -> AbilityUtils.resolve(subjugate(f.host(), 2)), confirm);
        assertTrue(confirm.amounts.isEmpty());
        assertEquals(f.recipient().getCardsIn(ZoneType.Library).size(), 2);
    }

    @Test
    public void asksTheNewControllerEvenAfterTheSameEffectHasResolved() {
        Fixture f = fixture(ZoneType.Battlefield);
        Card newSource = addCard("Island", f.recipient());
        Decisions original = new Decisions(f.initiator(), (recipient, amount) -> true);
        Decisions current = new Decisions(f.recipient(), (recipient, amount) -> true);
        prepare(f.game());
        withControllers(f, original, current, subjugate(f.host(), 1));
        assertEquals(original.amounts, List.of(1));
        f.khiara().setController(f.recipient(), f.game().getNextTimestamp());
        prepare(f.game());
        withControllers(f, original, current, subjugate(newSource, 3));
        assertEquals(original.amounts, List.of(1));
        assertEquals(current.amounts, List.of(3));
        assertEquals(current.recipients, List.of(f.initiator()));
        assertEquals(f.initiator().getLife(), 17);
        assertEquals(f.recipient().getLife(), 19);
    }

    @Test
    public void aPlayerMayReplaceTheGroupEvenIfLifeLossIsPrevented() {
        Fixture f = fixture(ZoneType.Battlefield);
        final int life = f.recipient().getLife();
        preventLifeLoss(f);
        Decisions confirm = new Decisions(f.initiator(), (recipient, amount) -> true);
        prepare(f.game());
        f.initiator().runWithController(() -> AbilityUtils.resolve(subjugate(f.host(), 5)), confirm);
        assertEquals(confirm.amounts, List.of(5));
        assertEquals(f.recipient().getLife(), life);
        assertTrue(f.recipient().getCardsIn(ZoneType.Library).isEmpty());
    }

    @Test
    public void usesLifeReductionAndSelectsLethalInTheCopiedGame() {
        Fixture f = fixture(ZoneType.Battlefield);
        f.recipient().setLife(9, null);
        addCard("Bloodletter of Aclazotz", f.initiator());
        // Without lethal, this payoff makes shuffling preferable at the chosen library size.
        addCard("Flaying Nightmare", f.initiator());
        addLibraryCards(f.recipient(), 12);
        prepare(f.game());
        Game copy = new GameCopier(f.game()).makeCopy();
        Player simulatedOpponent = copy.getPlayer(f.recipient().getId());
        assertEquals(simulatedOpponent.getLife(), 9);
        AbilityUtils.resolve(subjugate(copy.findById(f.host().getId()), 5));
        assertEquals(simulatedOpponent.getLife(), -1, "The AI sees lethal only after doubling the loss");
        assertEquals(simulatedOpponent.getCardsIn(ZoneType.Library).size(), 12);
        assertEquals(f.recipient().getLife(), 9);
        assertEquals(f.initiator().getSubjugatedNumThisTurn(), 0);
    }

    @Test
    public void aiDeclinesWhenLifeCannotBeLostOrTheOpponentCannotLoseTheGame() {
        Fixture prevented = fixture(ZoneType.Battlefield);
        addLibraryCards(prevented.recipient(), 12);
        preventLifeLoss(prevented);
        prepare(prevented.game());
        AbilityUtils.resolve(subjugate(prevented.host(), 5));
        assertEquals(prevented.recipient().getLife(), 20);
        assertEquals(prevented.recipient().getCardsIn(ZoneType.Library).size(), 17);

        Fixture protectedPlayer = fixture(ZoneType.Battlefield);
        protectedPlayer.recipient().setLife(2, null);
        addCard("Platinum Angel", protectedPlayer.recipient());
        addLibraryCards(protectedPlayer.recipient(), 12);
        prepare(protectedPlayer.game());
        AbilityUtils.resolve(subjugate(protectedPlayer.host(), 5));
        assertEquals(protectedPlayer.recipient().getLife(), 2);
        assertEquals(protectedPlayer.recipient().getCardsIn(ZoneType.Library).size(), 17);
    }

    @Test
    public void aiDoesNotRefillAnEmptyLibraryEvenIfLifeLossIsProhibited() {
        Fixture f = fixture(ZoneType.Battlefield);
        preventLifeLoss(f);
        prepare(f.game());
        AbilityUtils.resolve(subjugate(f.host(), 3));
        assertEquals(f.recipient().getLife(), 20);
        assertTrue(f.recipient().getCardsIn(ZoneType.Library).isEmpty());
    }

    @Test
    public void aiFavorsAnActiveDiscardPayoffAndAccountsForReducedLifeLoss() {
        Fixture payoff = fixture(ZoneType.Battlefield);
        addCard("Flaying Nightmare", payoff.initiator());
        addLibraryCards(payoff.recipient(), 40);
        prepare(payoff.game());
        AbilityUtils.resolve(subjugate(payoff.host(), 1));
        assertEquals(payoff.recipient().getLife(), 20);
        assertEquals(payoff.recipient().getCardsIn(ZoneType.Library).size(), 41);

        Fixture reduced = fixture(ZoneType.Battlefield);
        addLibraryCards(reduced.recipient(), 12);
        reduced.recipient().setLife(4, null);
        reduced.host().setSVar("ReduceLoss", "DB$ ReplaceEffect | VarName$ Amount | VarValue$ 1");
        reduced.host().addReplacementEffect(ReplacementHandler.parseReplacement(
                "Event$ LifeReduced | ActiveZones$ Battlefield | ValidPlayer$ Opponent | ReplaceWith$ ReduceLoss",
                reduced.host(), true));
        prepare(reduced.game());
        AbilityUtils.resolve(subjugate(reduced.host(), 5));
        assertEquals(reduced.recipient().getLife(), 4);
        assertEquals(reduced.recipient().getCardsIn(ZoneType.Library).size(), 17);
    }

    private record Fixture(Game game, Player initiator, Player recipient, Card host, Card khiara) {
    }

    private Fixture fixture(ZoneType khiaraZone) {
        Game game = initAndCreateGame();
        Player initiator = game.getPlayers().get(0);
        Player recipient = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, initiator);
        return new Fixture(game, initiator, recipient, addCard("Forest", initiator),
                addCardToZone(KHIARA, initiator, khiaraZone));
    }

    private void addLibraryCards(Player player, int amount) {
        for (int i = 0; i < amount; ++i) {
            addCardToZone("Forest", player, ZoneType.Library);
        }
    }

    private static void withControllers(Fixture f, Decisions initiator, Decisions recipient, SpellAbility sa) {
        f.initiator().runWithController(() -> f.recipient().runWithController(() -> AbilityUtils.resolve(sa),
                recipient), initiator);
    }

    private void preventLifeLoss(Fixture f) {
        Card protector = addCard("Forest", f.recipient());
        protector.addStaticAbility(new StaticAbility(
                "Mode$ CantLoseLife | ValidPlayer$ You | ActiveZones$ Battlefield", protector, protector.getCurrentState()));
    }

    private static SpellAbility subjugate(Card host, int count) {
        return ability(host, "DB$ Subjugate | Amount$ " + count);
    }

    private static SpellAbility ability(Card host, String script) {
        SpellAbility sa = AbilityFactory.getAbility(script, host);
        sa.setActivatingPlayer(host.getController());
        return sa;
    }

    private static void watch(Card host, String condition, int amount) {
        addWatcher(host, condition, true, amount);
    }

    private static void addWatcher(Card host, String condition, boolean immediate, int amount) {
        Trigger trigger = TriggerHandler.parseTrigger(condition + " | TriggerZones$ Battlefield"
                + (immediate ? " | Static$ True" : ""), host, true);
        trigger.setOverridingAbility(AbilityFactory.getAbility(
                "DB$ GainLife | Defined$ You | LifeAmount$ " + amount, host));
        host.addTrigger(trigger);
    }

    private static void prepare(Game game) {
        game.getAction().checkStaticAbilities();
        game.copyLastState();
        game.getTriggerHandler().resetActiveTriggers();
    }

    private static final class Decisions extends PlayerControllerAi {
        private final List<Integer> amounts = new ArrayList<>();
        private final List<Player> recipients = new ArrayList<>();
        private final List<String> questions = new ArrayList<>();
        private final List<Integer> chosenHosts = new ArrayList<>();
        private final BiPredicate<Player, Integer> accepts;
        private final String preferred;

        private Decisions(Player player, BiPredicate<Player, Integer> accepts) {
            this(player, accepts, KHIARA);
        }

        private Decisions(Player player, BiPredicate<Player, Integer> accepts, String preferred) {
            super(player.getGame(), player, player.getLobbyPlayer());
            this.accepts = accepts;
            this.preferred = preferred;
        }

        @Override
        public ReplacementEffect chooseSingleReplacementEffect(List<ReplacementEffect> options) {
            ReplacementEffect chosen = options.stream()
                    .filter(re -> re.getHostCard().getName().equals(preferred))
                    .findFirst().orElse(options.get(0));
            if (chosen.getMode() == ReplacementType.ShuffleCreatedCards) {
                chosenHosts.add(chosen.getHostCard().getId());
            }
            return chosen;
        }

        @Override
        public boolean confirmReplacementEffect(ReplacementEffect replacement, SpellAbility effect, GameEntity affected,
                                                String question) {
            assertEquals(replacement.getMode(), ReplacementType.ShuffleCreatedCards);
            assertEquals(effect.getApi(), ApiType.LoseLife);
            assertFalse(effect.usesTargeting());
            Player recipient = (Player) affected;
            int count = (int) effect.getReplacingObject(AbilityKey.Amount);
            assertSame(effect.getReplacingObject(AbilityKey.Player), recipient);
            recipients.add(recipient);
            amounts.add(count);
            questions.add(question);
            return accepts.test(recipient, count);
        }
    }
}
