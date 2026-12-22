# Full Cardpool and Chaos Draft mana optimization

The custom AI deck builder in Full Cardpool and standard Chaos Draft optimizes
mana sources after tuning the deck. Production mode B keeps the land count and
the exact spell printings selected by the tuner. The custom builder requires
`enabled.flag` in the Chaos Draft settings directory, which can be set with
`-Dforge.chaosDraft.dir=<directory>`. The builder is bypassed with
`-Dforge.chaosDraft.deckBuilder=false`. External ratings TSV files are optional.

An [experimental deck search](chaos-draft-construction.md) can run after mode B.
It is off by default. When enabled it can replace spells and change the land count.

| `forge.chaosDraft.manaOptimizer` | `forge.chaosDraft.manaOptimizer.experimental` | Mode |
| --- | --- | --- |
| Unset | Any value | B |
| `false` or invalid | Any value | A, tuned deck before mana optimization |
| `true` | Unset, `false` or invalid | B |
| `true` | `true` | C, experimental changes to land count and spell selection |

Pin both JVM properties when replaying research. Use `false/false` for A,
`true/false` for B and `true/true` for C. Shadow diagnostics use their own
`mana-demand-shadow.flag`. With draft reporting enabled, the
`mana_optimization` event records the mode, whether it ran or changed the deck,
whether it retained a previously validated deck, and budget exhaustion.

The mana model estimates castability under bounded development scenarios.
Conditional fetches, modal double-faced cards, snow mana and complex payment
paths have limited coverage. Limited Goldfish runs fresh games from the desktop
test module for research. Its quick regression runs with Maven and extended
research runs require an explicit launch. Production deck building does not
start games for this optimization.

Run `ChaosManaRoutingTest`, `ChaosManaOptimizerTest`, `ChaosDeckTunerTest`,
`ChaosManaDemandTest` and `LimitedGoldfishTest` before and after integrating
upstream changes. Changes to Limited deck building or mana-source
classification also warrant exact archived deck comparisons and Full Cardpool
and Chaos draft replays, with and without a ratings TSV.

## Known Tax test instability

The test `CnvlMechanicsTest#taxCanChangeTheEnteringPermanentsCounters` has
intermittently missed the expected counter since before this patch. It has
reproduced in isolation in a regular game and warrants a separate investigation.
