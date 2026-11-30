package forge.game.cost;

import forge.game.ability.IHasForgeParams;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.CostPaymentStack;

/** Payment options for generic mana contributed by X in the selected base cost. */
public final class XPayment implements IHasForgeParams {
    public static final String[] OPTIONAL_PARAMS = {"XPayment"};

    private XPayment() {
    }

    public static int lifePerUnit(final SpellAbility ability) {
        final String definition = ability.getParam("XPayment");
        if (definition == null || ability.isCopied()) {
            return 0;
        }
        if (definition.startsWith("Life:")) {
            final int life = Integer.parseInt(definition.substring("Life:".length()));
            if (life > 0) {
                return life;
            }
        }
        throw new IllegalArgumentException("Invalid XPayment: " + definition);
    }

    public static void prepare(final ManaCostBeingPaid mana, final CostPartMana part,
                               final SpellAbility ability, final int x, final boolean effect) {
        if (!effect && part != null && x > 0 && part.getBaseXSymbols() > 0) {
            final int life = lifePerUnit(ability);
            if (life > 0) {
                mana.enableXLifePayment(Math.multiplyExact(x, part.getBaseXSymbols()), life);
            }
        }
    }

    public static int maxLifeUnits(final ManaCostBeingPaid mana, final Player player,
                                   final SpellAbility ability, final int otherLife) {
        final int perUnit = mana.getLifePerX();
        if (perUnit == 0 || mana.getReplaceableX() == 0) {
            return 0;
        }
        final int life = unreservedLife(player) - otherLife;
        if (life < perUnit || !player.canPayLife(perUnit + otherLife, false, ability)) {
            return 0;
        }
        return Math.min(mana.getReplaceableX(), life / perUnit);
    }

    public static boolean fitsPendingLife(final Player player, final int life) {
        return life <= unreservedLife(player);
    }

    public static int unreservedLife(final Player player) {
        int life = player.getLife();
        CostPayment previous = null;
        for (final CostPaymentStack.Entry entry : player.getGame().costPaymentStack) {
            if (entry.payment() != previous) {
                life -= entry.payment().getPendingXLife(player);
                previous = entry.payment();
            }
        }
        return life;
    }

    public static CostPayment activePayment(final Player player, final SpellAbility ability, final CostPartMana part) {
        final CostPaymentStack.Entry entry = player.getGame().costPaymentStack.peek();
        return entry != null && entry.cost() == part && entry.payment().getAbility() == ability ? entry.payment() : null;
    }

    public static int minimumLife(final Cost cost, final SpellAbility ability) {
        return cost == null ? 0 : cost.getCostParts().stream().mapToInt(part -> minimumLife(part, ability)).sum();
    }

    static int minimumLife(final CostPart part, final SpellAbility ability) {
        if (part instanceof CostPayLife life) {
            return Math.max(0, life.getAbilityAmount(ability));
        }
        if (part instanceof CostOr or) {
            final Cost left = or.getLeftCost();
            final Cost right = or.getRightCost();
            final Player payer = ability.getActivatingPlayer();
            if (payer != null) {
                if (!left.canPay(ability, payer, false)) {
                    return minimumLife(right, ability);
                }
                if (!right.canPay(ability, payer, false)) {
                    return minimumLife(left, ability);
                }
            }
            return Math.min(minimumLife(left, ability), minimumLife(right, ability));
        }
        return 0;
    }

    static int decidedLife(final CostPart part, final PaymentDecision decision, final SpellAbility ability) {
        if (decision == null) {
            return minimumLife(part, ability);
        }
        if (part instanceof CostPayLife) {
            return Math.max(0, decision.c);
        }
        if (part instanceof CostOr or && decision.nested != null) {
            final Cost branch = "Left".equals(decision.type) ? or.getLeftCost() : or.getRightCost();
            if (branch.getCostParts().size() != decision.nested.size()) {
                return minimumLife(part, ability);
            }
            int life = 0;
            for (int i = 0; i < branch.getCostParts().size(); i++) {
                life += decidedLife(branch.getCostParts().get(i), decision.nested.get(i), ability);
            }
            return life;
        }
        return 0;
    }
}
