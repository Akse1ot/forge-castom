# AENR audit closure

The Aenyr audit and the re-ranking of its 249 nonbasic cards were approved on 2026-12-04. Findings AENR-01 through AENR-19 are closed. The audit found no remaining confirmed regression caused by its changes.

## Local commits

| Commit | Scope |
| --- | --- |
| `c2c00963e4e` | Resonance and Chromatic Brush casting |
| `f3c55f26215` | Seven card-script fixes |
| `4288fe16679` | Maskborn Muse and `FirstTimePerOwner` |
| `2dcbb60a76a` | Reflected mana based on a reveal cost |
| `64c28efa9b8` | Edition rankings in Custom Expansion and Chaos Draft |
| `a1ebe5af46b` | Printing metadata, scripts, names, and resource tests |
| `543d151e180` | Re-ranked all 249 nonbasic cards |

## Mechanics registry summary

| Registry | Contract and permanent coverage |
| --- | --- |
| M001, Resonance | Donor definitions travel with the ability graph. Each donor has its own temporary remembered objects and delayed effects capture what they need. The receiving spell remains the host. See `ResonanceCastLifecycleTest` and `CausalityAiIntegrationTest` for transfer, rollback, and Splice. |
| M002, next-spell colors | Resolved color choices accumulate and apply before target validation. The AI checks whether it can cast a suitable spell without using Chromatic Brush for mana. See `ChromaticBrushTest`. |
| M009, first zone-change batch | `FirstTimePerOwner$ True` on `ChangesZone` uses existing turn history and gives one trigger per qualifying owner in that owner's first batch, including when that batch has several cards. See `MaskbornMuseTest` and `FirstTimeHistoryTest`. |
| M178, reflected mana | For `ManaReflected` with `Valid$ Defined.Revealed` and one supported reveal cost, the AI forecasts mana from legal cards and reveals a card compatible with its planned payment. See `ReflectedManaBehaviorTest`. |
| M154, Limited | Custom Expansion uses the printing's edition rankings. New non-cube drafts clear an earlier cube override. Cube rankings and fallback remain in Custom and Import. See `DraftRankingModeTest`. Global ranking state and possible inheritance by Sealed are tracked separately. |

The full Java 17 reactor recorded 5,044 passes, two failures, and 12 skips. The failures were the Rogue card image lookup after a test database change and the HBG historical draft expectation for the AREX printing of A-Monster Manual. Both were traced to pre-audit code or resources. All AENR regressions passed. The separate packaging run succeeded. A control Custom Expansion Draft and a Sealed run produced legal 40-card AI decks. Forge resolved all 260 image keys.

The full report, before-and-after rankings, and diagnostic evidence are kept in the local audit archive under `AENR`. The canonical mechanics registry remains in `forge-audit/CUSTOM_MECHANICS_INVENTORY.md`.
