package forge.game.ability.effects;

import forge.StaticData;
import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCopyService;
import forge.game.card.CardZoneTable;
import forge.game.event.GameEventTokenCreated;
import forge.game.player.Player;
import forge.game.player.PlayerCollection;
import forge.game.replacement.ReplaceShuffleCreatedCards;
import forge.game.spellability.SpellAbility;
import forge.game.zone.Zone;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import forge.item.PaperToken;
import forge.token.TokenDb;

import java.util.LinkedHashMap;
import java.util.Map;

public class SubjugateEffect extends SpellAbilityEffect {
    private static final String NIGHTMARE_SCRIPT = "vicious_nightmare";

    @Override
    public boolean movesCardToOrFromLibrary(final SpellAbility sa) {
        return true;
    }

    private static PaperCard getNightmareTemplate(final Card host) {
        final TokenDb tokens = StaticData.instance().getAllTokens();
        final PaperToken template = tokens == null ? null
                : tokens.getToken(NIGHTMARE_SCRIPT, host.getSetCode());
        if (template == null) {
            throw new IllegalStateException("SubjugateEffect didn't find token script: " + NIGHTMARE_SCRIPT);
        }

        // Use a card printing so CardFactory rebuilds it as a CARD on zone changes.
        final String imageKey = template.getImageKey(0);
        return new PaperCard(template.getRules(), template.getEdition(), template.getRarity()) {
            @Override
            public String getImageKey(boolean altState) {
                return imageKey;
            }
        };
    }

    @Override
    protected String getStackDescription(final SpellAbility sa) {
        return "Subjugate " + AbilityUtils.calculateAmount(
                sa.getHostCard(), sa.getParamOrDefault("Amount", "1"), sa) + ".";
    }

    @Override
    public void resolve(final SpellAbility sa) {
        final Card host = sa.getHostCard();
        final Game game = host.getGame();
        final Player initiator = sa.getActivatingPlayer() == null ? host.getController() : sa.getActivatingPlayer();
        final int amount = AbilityUtils.calculateAmount(host, sa.getParamOrDefault("Amount", "1"), sa);
        if (amount <= 0) {
            return;
        }

        final PlayerCollection opponents = initiator.getOpponents();
        final PaperCard printing = getNightmareTemplate(host);
        final Map<Player, Integer> groups = new LinkedHashMap<>();
        // Resolve the group replacements in turn order before introducing any cards into zones.
        final Player activePlayer = game.getPhaseHandler().getPlayerTurn();
        final PlayerCollection players = activePlayer == null ? new PlayerCollection(game.getPlayersInTurnOrder())
                : game.getPlayersInTurnOrder(activePlayer);
        for (Player recipient : players) {
            if (recipient.isInGame() && opponents.contains(recipient)) {
                final Card prototype = Card.fromPaperCard(printing, recipient);
                prototype.setTokenCard(true);
                ReplaceShuffleCreatedCards.replaceAmount(initiator, recipient, prototype, amount, sa)
                        .ifPresent(count -> groups.put(recipient, count));
            }
        }

        final Map<AbilityKey, Object> moveParams = AbilityKey.newMap();
        final CardZoneTable moves = AbilityKey.addCardZoneTableParams(moveParams, sa);
        final CardCollection created = new CardCollection();
        for (Map.Entry<Player, Integer> group : groups.entrySet()) {
            final Player recipient = group.getKey();
            if (!recipient.isInGame()) {
                continue;
            }
            for (int i = 0; i < group.getValue(); i++) {
                final Card card = createNightmare(printing, recipient, sa, moveParams);
                if (card != null) {
                    final Card lki = CardCopyService.getLKICopy(card);
                    moves.addToken(lki, initiator, initiator.getNumTokenCreatedThisTurn() == 0);
                    initiator.addTokensCreatedThisTurn(lki);
                    created.add(card);
                }
            }
        }

        moves.triggerChangesZoneAll(game, sa);
        if (!created.isEmpty()) {
            game.fireEvent(new GameEventTokenCreated());
        }

        // CR 701.24c: a surviving shuffle instruction does not depend on the outcome of Moved.
        for (Player recipient : groups.keySet()) {
            if (recipient.isInGame()) {
                recipient.shuffle(sa);
            }
        }

        initiator.addSubjugatedThisTurn(amount, created, sa);
    }

    private static Card createNightmare(PaperCard printing, Player recipient, SpellAbility cause,
                                        Map<AbilityKey, Object> moveParams) {
        final Game game = recipient.getGame();
        final Card card = Card.fromPaperCard(printing, recipient);
        card.setGameTimestamp(game.getNextTimestamp());
        card.setTokenCard(true);
        card.setTokenSpawningAbility(cause);

        final Zone staging = recipient.getZone(ZoneType.None);
        try {
            game.getAction().moveTo(staging, card, cause);
            final Card moved = game.getAction().moveToLibrary(card, 0, cause, moveParams);
            // On a terminal Moved replacement the return value can still be the original
            // instance. Find the real result by ID only on that path.
            return moved == card ? game.findById(card.getId()) : moved;
        } finally {
            if (staging.contains(card)) {
                staging.remove(card);
                card.setZone(null);
            }
        }
    }
}
