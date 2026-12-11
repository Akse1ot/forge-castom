package forge.gamemodes.limited;

import forge.game.ability.AbilityFactory;
import forge.item.PaperCard;

import java.util.List;
import java.util.Set;

/** Source paths with a state change beyond tapping for mana. Shadow keeps its original reader. */
final class ChaosManaSources {
    private static final Set<String> FETCH = Set.of("AB", "SP", "Cost", "Origin", "Destination", "Tapped",
            "ChangeType", "ChangeTypeDesc", "ChangeNum", "SpellDescription", "StackDescription", "Description");
    private static final Set<String> ONE_SHOT = Set.of("AB", "Cost", "Produced", "Amount", "SpellDescription", "Description");
    private static final Set<String> TREASURE = Set.of("SP", "TokenScript", "TokenAmount", "TokenOwner",
            "SpellDescription", "StackDescription", "Description");

    private ChaosManaSources() {}

    static ChaosManaDemand.Card read(PaperCard card, ChaosManaDemandReader.Profile profile) {
        var face = card.getMainFace();
        var abilities = face.getAbilities().iterator();
        if (!abilities.hasNext() || card.hasBackFace() || face.getType().isSnow()
                || face.getTriggers().iterator().hasNext() || face.getReplacements().iterator().hasNext()
                || face.getStaticAbilities().iterator().hasNext()) return null;
        var params = AbilityFactory.getMapParams(abilities.next());
        if (abilities.hasNext()) return null;
        var cost = profile.castingCost();
        boolean land = face.getType().isLand();
        boolean spell = (face.getType().isSorcery() || face.getType().isInstant()) && cost.known() && !params.containsKey("Cost");
        boolean sacrifice = "T Sac<1/CARDNAME>".equals(params.get("Cost"));
        boolean unmodified = !face.getKeywords().iterator().hasNext();
        if (unmodified && (land && sacrifice && "ChangeZone".equals(params.get("AB"))
                || spell && "ChangeZone".equals(params.get("SP")))
                && "Library".equals(params.get("Origin")) && "Land.Basic".equals(params.get("ChangeType"))
                && "1".equals(params.getOrDefault("ChangeNum", "1")) && FETCH.containsAll(params.keySet())) {
            var search = "Battlefield".equals(params.get("Destination")) && "True".equals(params.get("Tapped"))
                    ? ChaosManaDemand.Search.BASIC_TAPPED : spell && "Hand".equals(params.get("Destination"))
                    ? ChaosManaDemand.Search.BASIC_HAND : ChaosManaDemand.Search.NONE;
            if (search != ChaosManaDemand.Search.NONE) {
                return new ChaosManaDemand.Card("search:" + cost + "/" + search, cost, land, false, false,
                        null, false, false, search);
            }
        }
        if (spell && "Token".equals(params.get("SP")) && "c_a_treasure_sac".equals(params.get("TokenScript"))
                && "1".equals(params.getOrDefault("TokenAmount", "1"))
                && "You".equals(params.getOrDefault("TokenOwner", "You")) && TREASURE.containsAll(params.keySet())) {
            for (String keyword : face.getKeywords()) if (!keyword.startsWith("Flashback:")) return null;
            return disposable(cost, 31);
        }
        if (unmodified && sacrifice && face.getType().isArtifact() && !face.getType().isCreature()
                && cost.known() && "Mana".equals(params.get("AB"))
                && ONE_SHOT.containsAll(params.keySet()) && "1".equals(params.getOrDefault("Amount", "1"))) {
            String produced = params.getOrDefault("Produced", "");
            int color = produced.length() == 1 ? "WUBRGC".indexOf(produced) : -1;
            int mask = "Any".equals(produced) ? 31 : color < 0 ? 0 : 1 << color;
            if (mask != 0) {
                return disposable(cost, mask);
            }
        }
        return null;
    }

    private static ChaosManaDemand.Card disposable(ChaosManaDemand.Cost cost, int mask) {
        return new ChaosManaDemand.Card("single-use:" + cost + "/" + mask, cost, false, false, false,
                new ChaosManaDemand.Source(0, List.of(mask)), true, false, ChaosManaDemand.Search.NONE);
    }

    static ChaosManaDemand.Card basic(ChaosManaDemand.Card resource) {
        return new ChaosManaDemand.Card(resource.id() + "/basic", resource.cost(), resource.land(), resource.creature(),
                resource.tapped(), resource.source(), false, true, ChaosManaDemand.Search.NONE);
    }
}
