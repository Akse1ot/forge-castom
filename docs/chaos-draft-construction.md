# Experimental Full Cardpool and Chaos Draft deck construction

Use `-Dforge.chaosDraft.deckOptimizer=true` to try the search. Removing the
property or setting it to false restores the production pipeline. The custom
builder must be active (`enabled.flag` and no deckBuilder override disabling it).
The search only follows [mana mode B](chaos-draft-mana.md). Mana modes A and C,
the native fallback, picks and human deck construction bypass it.

## What the search sees

Each call receives a single player's completed production deck, the player's
draft stock including special sections, a basic land edition and read-only
ratings. Ratings are optional. The search uses local card profiles, costs,
candidate keys and evaluation state. It has no reference to the draft table.
The existing picker supplies the stock after handling draft-specific effects.

## Selection

* Rank 32 payment masks, including zero. Hybrid symbols can use either color.
  Mandatory colorless mana has a separate bit. Shortlist up to six distinct
  spell lists. The deck's draft colors do not restrict these plans.
* Start with sizes 40 through 42. The center of the five land counts depends
  on mana value and early acceleration. Rebuild sources for each candidate,
  considering fixing, fetches, utility lands and the normal free basics.
* Expand four promising lists with singles, pairs, explicit enabler and payoff
  pairs and alternative source allocations. Compare normalized values and
  functional coverage. Count a disposable creature token once for payment,
  even when several triggers can observe the same death.
* Evaluate up to four leaders and an additional representative per size with
  48 development scenarios each. Compare the winner with the production deck
  on a fresh bank of 160 scenarios. The lower bound of the paired difference
  must be positive. This measures simulation noise in a heuristic score.
  It does not estimate match win probability.

The default caps are 240 proposals, 450,000 development nodes and 8,000 nodes
per scenario. A stock over 256 cards bypasses the search. Exhaustion, errors
and insufficient evidence retain the original deck. Finalists are reconciled
on copies and checked against Limited legality. When draft reporting is active,
`deck_optimization` records the status, counts of masks, candidates, linked
proposals and nodes, and estimated gain. Runtime failures also go to stderr.

## Limits and regression checks

The model uses selected primary-face effects. The mana prefilter recognizes
simple Evoke and Dash paths. X, snow, Phyrexian payments, unusual additional
costs, conditional fixing, MDFCs and complex token or graveyard chains can be
undervalued or missed. The mana simulator uses virtual payments. It cannot
predict every in-game AI choice. The interaction model has conservative
selectors and incomplete coverage. Rare cards and multicolor splashes need
particular scrutiny. In the first independent pilot the search increased
color shortfalls and reduced fourth land availability on average.

Run `ChaosDeckOptimizerTest`, `ChaosManaRoutingTest`, `ChaosManaOptimizerTest`,
`ChaosDeckTunerTest` and `LimitedGoldfishTest` in the desktop suite after
upstream merges. Verify the default path against archived 40-card controls
before comparing an enabled search on new drafts.
