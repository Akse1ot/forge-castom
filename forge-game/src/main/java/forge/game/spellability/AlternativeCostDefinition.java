package forge.game.spellability;

import java.util.Iterator;

import forge.card.mana.IParserManaCost;
import forge.card.mana.ManaCost;
import forge.card.mana.ManaCostShard;

/** Forms an alternative mana cost before additional costs and payment choices exist. */
public final class AlternativeCostDefinition {
    private AlternativeCostDefinition() {
    }

    public static ManaCost reduceGeneric(final ManaCost source, final int reduction) {
        if (reduction < 0) {
            throw new IllegalArgumentException("An initial cost reduction must be nonnegative: " + reduction);
        }
        if (source.isNoCost() || reduction == 0) {
            return source;
        }
        // Do not expand X or choose how to pay hybrid/Phyrexian symbols here.
        final Iterator<ManaCostShard> shards = source.iterator();
        return new ManaCost(new IParserManaCost() {
            @Override
            public boolean hasNext() {
                return shards.hasNext();
            }

            @Override
            public ManaCostShard next() {
                return shards.next();
            }

            @Override
            public int getTotalGenericCost() {
                return Math.max(0, source.getGenericCost() - reduction);
            }
        });
    }
}
