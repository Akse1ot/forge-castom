package forge.gamemodes.limited;

import forge.game.ability.AbilityFactory;
import forge.game.ability.ApiType;
import forge.item.PaperCard;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** Evidence from the primary face only. Consumable bodies and observable events have different accounting. */
final class ChaosDeckSynergy {
    enum Event { CAST, DRAW, DISCARD, GAIN, LOSS, PAY, COUNTER, LAND, SACRIFICE, DEATH }

    record Facts(PaperCard card, ChaosCardProfile profile, Set<Event> provides, Set<Event> watches,
                 boolean outlet, boolean repeatable, int fodder, int turn) {}

    record Support(double density, int consumed, int chains) {}

    static Facts read(PaperCard card, ChaosCardProfile profile) {
        var face = card.getMainFace();
        var offers = EnumSet.noneOf(Event.class);
        var wants = EnumSet.noneOf(Event.class);
        if (face.getType().isInstant() || face.getType().isSorcery()) offers.add(Event.CAST);
        if (face.getType().isLand()) offers.add(Event.LAND);
        if (profile.supplies(ApiType.Draw)) offers.add(Event.DRAW);
        if (profile.supplies(ApiType.GainLife)) offers.add(Event.GAIN);
        if (profile.supplies(ApiType.LoseLife)) offers.add(Event.LOSS);
        if (profile.supplies(ApiType.Discard)) offers.add(Event.DISCARD);
        if (profile.supplies(ApiType.PutCounter)) offers.add(Event.COUNTER);
        boolean outlet = false;
        boolean repeatable = false;
        for (String line : face.getAbilities()) {
            var params = AbilityFactory.getMapParams(line);
            String cost = params.getOrDefault("Cost", "");
            if (cost.contains("PayLife<")) {
                offers.add(Event.PAY);
                offers.add(Event.LOSS);
            }
            if (cost.contains("Discard<")) offers.add(Event.DISCARD);
            if (cost.contains("Sac<1/Creature>") || cost.contains("Sac<1/Creature.Other>")) {
                outlet = true;
                repeatable |= params.containsKey("AB") && cost.startsWith("Sac<") && !params.containsKey("ActivationLimit");
            }
        }
        for (String line : face.getTriggers()) {
            var p = AbilityFactory.getMapParams(line);
            if (!"Battlefield".equals(p.getOrDefault("TriggerZones", "Battlefield"))
                    || p.containsKey("CheckSVar") || p.containsKey("IsPresent")) continue;
            String valid = p.getOrDefault("ValidCard", "");
            boolean self = "You".equals(p.get("ValidPlayer"));
            switch (p.getOrDefault("Mode", "")) {
                case "SpellCast" -> {
                    if ("You".equals(p.get("ValidActivatingPlayer")) && valid.equals("Instant,Sorcery")) wants.add(Event.CAST);
                }
                case "ChangesZone" -> {
                    if ("Battlefield".equals(p.get("Destination")) && valid.equals("Land.YouCtrl")) wants.add(Event.LAND);
                    if ("Graveyard".equals(p.get("Destination")) && "Battlefield".equals(p.get("Origin"))
                            && Set.of("Creature", "Creature.YouCtrl", "Creature.Other", "Card.Self,Creature.Other",
                            "Card.Self,Creature.Other+YouCtrl").contains(valid)) wants.add(Event.DEATH);
                }
                case "Sacrificed", "SacrificedOnce" -> {
                    if (self && Set.of("", "Creature", "Permanent").contains(valid)) wants.add(Event.SACRIFICE);
                }
                case "LifeGained" -> { if (self) wants.add(Event.GAIN); }
                case "LifeLost" -> { if (self) wants.add(Event.LOSS); }
                case "PayLife" -> { if (self) wants.add(Event.PAY); }
                case "Drawn" -> { if (self && !p.containsKey("Number")) wants.add(Event.DRAW); }
                case "Discarded", "DiscardedAll" -> { if (self && valid.isEmpty()) wants.add(Event.DISCARD); }
                case "CounterAdded" -> {
                    if ("Permanent.YouCtrl".equals(valid) && !p.containsKey("CounterType")) wants.add(Event.COUNTER);
                }
            }
        }
        return new Facts(card, profile, offers, wants, outlet, repeatable, profile.disposableBodies(), face.getManaCost().getCMC());
    }

    static Support measure(List<Facts> cards, int size) {
        int supply = 0;
        var outlets = new ArrayList<Facts>();
        for (var card : cards) {
            supply += card.fodder();
            if (card.outlet()) outlets.add(card);
        }
        // Only disposable tokens are credited. Each one can pay exactly one sacrifice cost.
        int capacity = outlets.stream().mapToInt(c -> c.repeatable() ? 2 : 1).sum();
        int consumed = Math.min(capacity, supply);
        double density = 0;
        int chains = 0;
        double draw = Math.min(1, 12.0 / size);
        for (int i = 0; i < cards.size(); i++) {
            var payoff = cards.get(i);
            double count = 0;
            if (payoff.watches().isEmpty() && payoff.profile().constructionRequirements().isEmpty()) continue;
            for (int j = 0; j < cards.size(); j++) {
                if (j == i) continue;
                var provider = cards.get(j);
                boolean linked = !java.util.Collections.disjoint(provider.provides(), payoff.watches());
                for (var requirement : payoff.profile().constructionRequirements()) {
                    if (!requirement.isRecognized() || requirement.needsSticker()
                            || requirement.kind() != ChaosRequirement.Kind.PERMANENT) continue;
                    if ("Battlefield".equals(requirement.zone())) {
                        linked |= provider.card().getMainFace().getType().isPermanent()
                                && requirement.matches(provider.card().getMainFace().getType(), false)
                                || provider.profile().constructionTokens().stream().anyMatch(t -> requirement.matches(t, true));
                    } else if ("Graveyard".equals(requirement.zone()) && provider.provides().contains(Event.DISCARD)) {
                        linked |= cards.stream().anyMatch(target -> target != provider && target != payoff
                                && requirement.matches(target.card().getMainFace().getType(), false));
                    }
                }
                if (linked) count += Math.min(1, 6.0 / Math.max(1, provider.turn() + payoff.turn()));
            }
            if (consumed > 0 && (payoff.watches().contains(Event.DEATH) || payoff.watches().contains(Event.SACRIFICE))) {
                chains++;
                count += draw * consumed;
            }
            density += draw * (1 - Math.pow(1 - draw, count));
        }
        return new Support(density + consumed * draw * draw, consumed, chains);
    }
}
