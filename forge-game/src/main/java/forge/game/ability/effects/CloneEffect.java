package forge.game.ability.effects;

import forge.game.player.PlayerController;
import java.util.Collections;
import com.google.common.collect.Lists;
import forge.GameCommand;
import forge.StaticData;
import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.*;
import forge.game.event.GameEventCardStatsChanged;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.IterableUtil;
import forge.util.Localizer;
import forge.util.collect.FCollection;

import java.util.ArrayList;
import java.util.Arrays;
import forge.util.Lang;

import java.util.List;

public class CloneEffect extends SpellAbilityEffect {

    @Override
    protected String getStackDescription(SpellAbility sa) {
        final StringBuilder sb = new StringBuilder();
        final Card host = sa.getHostCard();
        Card tgtCard = host;

        Card cardToCopy = host;
        if (sa.hasParam("Defined")) {
            List<Card> cloneSources = AbilityUtils.getDefinedCards(host, sa.getParam("Defined"), sa);
            if (!cloneSources.isEmpty()) {
                cardToCopy = cloneSources.get(0);
            }
        } else if (sa.usesTargeting()) {
            cardToCopy = sa.getTargetCard();
        }

        List<Card> cloneTargets = AbilityUtils.getDefinedCards(host, sa.getParam("CloneTarget"), sa);
        if (!cloneTargets.isEmpty()) {
            tgtCard = cloneTargets.get(0);
        }

        sb.append(tgtCard);
        if (cardToCopy == null) {
            // chosen on resolution ("a creature you control", ...)
            final String[] valid = sa.usesTargeting() ? sa.getTargetRestrictions().getValidTgts() : null;
            final String choice = sa.hasParam("ChoiceTitle") ? sa.getParam("ChoiceTitle").toLowerCase().replaceFirst("^choose ", "")
                    : valid != null && valid.length > 0 ? Lang.getInstance().describeValidList(String.join(",", valid))
                    : sa.hasParam("Choices") ? Lang.getInstance().describeValidList(sa.getParam("Choices")) : "permanent";
            sb.append(" becomes a copy of ").append(Lang.startsWithVowel(choice) ? "an " : "a ").append(choice).append(".");
        } else {
            sb.append(" becomes a copy of ").append(cardToCopy).append(".");
        }

        return sb.toString();
    }

    @Override
    public void resolve(SpellAbility sa) {
        final String duration = sa.getParam("Duration");
        if (!checkValidDuration(duration, sa)) {
            return;
        }

        final Card host = sa.getHostCard();
        final Player activator = sa.getActivatingPlayer();
        List<Card> cloneTargets = new ArrayList<>();
        final Game game = activator.getGame();
        final boolean attachmentBound = "UntilAttachmentEnds".equals(duration);
        final Card attachmentHost = attachmentBound ? game.getCardState(host, null) : null;
        final long attachmentId;
        if (attachmentBound) {
            if (attachmentHost == null || !attachmentHost.equalsWithGameTimestamp(host)
                    || !attachmentHost.isInPlay() || !attachmentHost.isAttachedToEntity()) {
                return;
            }
            attachmentId = attachmentHost.getAttachmentId();
            if (attachmentId == 0 || (sa.hasParam("AttachmentFromTrigger")
                    && !Long.valueOf(attachmentId).equals(sa.getRootAbility().getTriggeringObject(AbilityKey.AttachmentId)))) {
                return;
            }
        } else {
            attachmentId = 0;
        }

        final List<String> pumpKeywords = Lists.newArrayList();

        if (sa.hasParam("PumpKeywords")) {
            pumpKeywords.addAll(Arrays.asList(sa.getParam("PumpKeywords").split(" & ")));
        }

        // find cloning source i.e. thing to be copied
        Card cardToCopy = null;

        if (sa.hasParam("Choices")) {
            // ChoiceZone may be a single zone or a comma-separated list.
            final String czRaw = sa.hasParam("ChoiceZone") ? sa.getParam("ChoiceZone") : ZoneType.Battlefield.name();
            CardCollection choices = new CardCollection();

            for (String part : czRaw.split(",")) {
                final String zoneName = part.trim();
                if (zoneName.isEmpty()) {
                    continue;
                }

                final ZoneType zone = ZoneType.smartValueOf(zoneName);
                CardCollection zoneChoices = new CardCollection(game.getCardsIn(zone));

                // choices need to be filtered by LastState Battlefield or Graveyard
                // if a Clone enters the field as other cards it could clone,
                // the clone should not be able to clone them
                // but do that only for Replacement Effects
                CardCollectionView lastState = null;
                if (sa.isReplacementAbility()) {
                    if (zone.equals(ZoneType.Battlefield)) {
                        lastState = sa.getLastStateBattlefield();
                    } else if (zone.equals(ZoneType.Graveyard)) {
                        lastState = sa.getLastStateGraveyard();
                    }
                }

                if (lastState == null) {
                    zoneChoices = CardLists.getValidCards(zoneChoices, sa.getParam("Choices"), activator, host, sa);
                } else {
                    // CR 614.12a what it can copy is decided by how they looked before the event
                    zoneChoices.retainAll(CardLists.getValidCards(lastState, sa.getParam("Choices"), activator, host, sa));
                }
                choices.addAll(zoneChoices);
            }
            boolean choiceOpt = sa.hasParam("ChoiceOptional");

            String title = sa.hasParam("ChoiceTitle") ? sa.getParam("ChoiceTitle") :
                    Localizer.getInstance().getMessage("lblChooseaCard") + " ";
            cardToCopy = activator.getController().chooseSingleEntityForEffect(choices, sa, title, choiceOpt, null);
        } else if (sa.hasParam("Defined")) {
            List<Card> cloneSources = AbilityUtils.getDefinedCards(attachmentBound ? attachmentHost : host,
                    sa.getParam("Defined"), sa);
            if (!cloneSources.isEmpty()) {
                cardToCopy = cloneSources.get(0);
            }
        } else if (sa.usesTargeting()) {
            cardToCopy = sa.getTargetCard();
        } else if (sa.hasParam("CopyFromChosenName")) {
            String name = host.getNamedCard();
            cardToCopy = Card.fromPaperCard(StaticData.instance().getCommonCards().getUniqueByName(name), activator);
        }
        if (cardToCopy == null) {
            return;
        }

        final Card durationDefined = "UntilDefinedLeavesZone".equals(sa.getParam("Duration"))
                ? getDurationDefinedCard(sa)
                : null;

        final boolean optional = sa.hasParam("Optional");
        if (optional && !host.getController().getController().confirmAction(sa, null, Localizer.getInstance().getMessage("lblDoYouWantCopy", cardToCopy.getTranslatedName()), cardToCopy, PlayerController.affectedCardsParams(Collections.singletonList(cardToCopy)))) {
            return;
        }

        // find target of cloning i.e. card becoming a clone
        if (sa.hasParam("CloneTarget")) {
            cloneTargets = AbilityUtils.getDefinedCards(host, sa.getParam("CloneTarget"), sa);
            if (cloneTargets.isEmpty()) {
                return;
            }
        } else if (sa.hasParam("Choices") && sa.usesTargeting()) {
            cloneTargets.add(sa.getTargetCard());
        } else {
            cloneTargets.add(host);
        }

        if (cloneTargets.contains(cardToCopy) && sa.hasParam("ExcludeChosen")) {
            cloneTargets.remove(cardToCopy);
        }

        final long ts = game.getNextTimestamp();

        for (Card target : cloneTargets) {
            final Card tgtCard = attachmentBound ? game.getCardState(target, null) : target;
            if (attachmentBound && (tgtCard == null || !tgtCard.equalsWithGameTimestamp(target) || !tgtCard.isInPlay())) {
                continue;
            }
            if (sa.hasParam("CloneZone") &&
                    !tgtCard.isInZone(ZoneType.smartValueOf(sa.getParam("CloneZone")))) {
                continue;
            }

            if (tgtCard.isPhasedOut()) {
                continue;
            }

            game.getTriggerHandler().clearActiveTriggers(tgtCard, null);

            tgtCard.addCloneState(CardFactory.getCloneStates(cardToCopy, tgtCard, sa), ts);
            tgtCard.updateRooms();

            // set ETB tapped of clone
            if (sa.hasParam("IntoPlayTapped")) {
                tgtCard.setTapped(true);
            }

            if (!pumpKeywords.isEmpty()) {
                tgtCard.addChangedCardKeywords(pumpKeywords, Lists.newArrayList(), false, ts, null);
                TokenEffectBase.addPumpUntil(sa, tgtCard, ts);
            }

            tgtCard.updateStateForView();

            // when clone is itself, cleanup from old abilities
            if (host.equals(tgtCard) && !sa.hasParam("ImprintRememberedNoCleanup")) {
                tgtCard.clearImprintedCards();
                tgtCard.clearRemembered();
            }

            if (sa.hasParam("Duration")) {
                final Card cloneCard = tgtCard;
                // if clone is temporary, target needs old values back after (keep Death-Mask Duplicant working)
                final Iterable<Card> clonedImprinted = new CardCollection(tgtCard.getImprintedCards());
                final Iterable<Object> clonedRemembered = new FCollection<>(tgtCard.getRemembered());
                final GameCommand restoreMemory = () -> {
                    // remove values gained while being cloned
                    cloneCard.clearImprintedCards();
                    cloneCard.clearRemembered();
                    // restore original Remembered and Imprinted, ignore cards from players who lost
                    cloneCard.addImprintedCards(IterableUtil.filter(clonedImprinted, CardPredicates.ownerLives()));
                    cloneCard.addRemembered(IterableUtil.filter(clonedRemembered, Player.class));
                    cloneCard.addRemembered(IterableUtil.filter(IterableUtil.filter(clonedRemembered, Card.class), CardPredicates.ownerLives()));
                };

                final GameCommand unclone = new GameCommand() {
                    private static final long serialVersionUID = -78375985476256279L;

                    @Override
                    public void run() {
                        if (attachmentBound) {
                            if (game.getCardState(cloneCard, null) != cloneCard || !cloneCard.removeAttachmentCloneState(ts)) {
                                return;
                            }
                        } else {
                            if (!cloneCard.removeCloneState(ts)) {
                                return;
                            }
                            restoreMemory.run();
                        }
                        cloneCard.updateStateForView();
                        game.fireEvent(new GameEventCardStatsChanged(cloneCard));
                    }
                };

                if (attachmentBound) {
                    cloneCard.addAttachmentCloneMemory(ts, restoreMemory);
                    attachmentHost.addAttachmentEndCommand(attachmentId, unclone);
                } else if ("UntilDefinedLeavesZone".equals(duration)) {
                    addUntilDefinedLeavesZoneCommand(unclone, durationDefined);
                } else {
                    addUntilCommand(sa, unclone);
                }
            }

            // now we can also cleanup in case target was another card
            tgtCard.clearRemembered();
            tgtCard.clearImprintedCards();

            if (sa.hasParam("RememberCloneOrigin")) {
                tgtCard.addRemembered(cardToCopy);
            }
            // spire
            tgtCard.setMarkedColors(cardToCopy.getMarkedColors());

            game.fireEvent(new GameEventCardStatsChanged(tgtCard));
        }
    }
}
