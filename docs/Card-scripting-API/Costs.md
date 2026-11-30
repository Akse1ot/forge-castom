Cost is a class to streamline costs throughout all cards. It requires that each part is separated by a space. They can generally be found on every ability, although certain keyworded abilities do use costs too.

The base syntax for more complex parts looks like this:  
`{Part}[<{Integer}[/{Type}[/{TypeDescription}]]>]`

Type is often a `Valid` property or `CARDNAME / NICKNAME` for costs that do something to themselves (e.g. Sacrifice Self).

The last parameter in the cost is to allow for complex type definitions to have a better readable text.  
For the more common cost variants the Forge engine should then be able to provide a reasonable ingame display of the printed cost text.  
If that's still not good enough just hardcode the whole cost text with `CostDesc$ {String}`.
Add `PrecostDesc$ {String}` if the card has additional flavor text that should be included.

If a cost contains an X that's free to announce the script needs this definition:  
`SVar:X:Count$xPaid`

This can be refined further with
- `XMin/XMax$ {Count}` - for the few cards with rules text limiting X
- `AIXMax$ {Count}` - useful for abilities where higher X doesn't result in a greater effect. Can reference X for a relative value, e.g. on *Green Sun's Zenith* AI will not default to spending all available mana:  
`Count$ValidLibrary Creature.YouOwn+Green+cmcLEX$GreatestCardManaCost`

The more interesting cost parts are detailed below.

# Discard
`Discard<Num/Type/Description>`

- The first is how many cards are being discarded
- The second is what card types can be discarded
  - "Hand" for the whole hand
  - "Random" for chosen randomly

Examples:
- `Discard<0/Hand>` (The number is ignored here)
- `Discard<1/Creature.Black/black Creature>`

# Draw

# Exile
`Exile<Num/Type/Description>`

There are also a few sister abilities that all fit under the Exile umbrella:
- Exile (for cards on the Battlefield)
- ExileFromGraveyard
- ExileFromHand
- ExileFromTop

Examples:
- `Exile<1/CARDNAME>`
- `ExileFromGrave<1/Treefolk>`
- `ExileFromTop<10/Card>`

# FlipCoin
Only used by *Karplusan Minotaur*.

# Mana

## Paying life for X

`XPayment$ Life:3` lets the caster pay 3 life for each surviving generic mana unit contributed by
X in the chosen mana cost or alternative cost. The amount after `Life:` is a positive integer.
Use `SVar:X:Count$xPaid` when the player announces X. Changing how the cost is paid leaves
that value and the printed mana cost intact.

Apply increases, reductions and effects such as Trinisphere before making the payment.
Generic reductions consume ordinary generic mana before consuming units of X.
Fixed mana, additional costs and increases do not acquire the option from `XPayment`.
Two base X symbols at X = 2 give four potential units before reductions.
Convoke, Delve, Improvise and other payment methods consume the same outstanding cost.
An alternative cost without X and a cast without paying the mana cost give X = 0
when the spell does not define its own X.

The human interface asks how many units to replace and shows the remaining mana.
AI mana payment uses mana where available and can use life for the eligible remainder.
An AI handler choosing X can use `ComputerUtilMana.estimateXPaymentLife` to compare
affordability and life expenditure. `TormentAi` uses it for Sweet Surrender.

## Initial dynamic alternative costs

`Madness:ManaCost:2` grants Madness whose initial cost is the mana cost of the spell being cast,
reduced by two generic mana. `Madness:ManaCost` and fixed costs such as `Madness:1 B` retain their
existing meaning. The third field is a nonnegative integer.

The shared `AlternativeCostDefinition.reduceGeneric` operation forms this definition before
`AlternativeCostVariantBuilder` constructs variants and `AlternativeCostCastProcessor` applies post
rules. Optional and mandatory additional costs and normal payment adjustments then use the existing
casting pipeline. `AltCostReduce`, `SelfAltCostReduce`, `VariantReduceMana` and `PlayReduceCost`
continue to adjust the eventual payment; their meaning has not changed.

Examples for an initial reduction of 2:

| Mana cost | Initial alternative cost |
| --- | --- |
| `4 B R` | `2 B R` |
| `B` | `B` (kicker `2` still requires two additional mana) |
| `X B` | `X B` (the chosen X is paid later) |
| `2/R` | `2/R` (the hybrid payment choice is made later) |
| `3 C S W/U B/P` | `1 C S W/U B/P` |
| `0` | `0` |
| `no cost` | `no cost` (unpayable) |

For split, Adventure and modal double-faced cards, casting uses the selected spell face's mana cost.
The printed mana cost, mana value and color identity are not changed.

For a temporary hand grant, remember the cards at resolution and restrict the static to
`Affected$ Card.IsRememberedIncarnation | AffectedZone$ Hand`. The selected Madness replacement
carries its linked trigger with that exile event. Losing the granted keyword after leaving hand or
after the turn ends does not erase an already generated trigger. Other Madness instances are not
substituted for the selected instance; ordinary trigger suppression and multiplication still apply.

`AILogic$ GrantMadness` is the conservative heuristic for Eyra's initial reduction of 2; it is not
a general planner for arbitrary grant scripts. It supports an immediate use with an available free activated
discard outlet and an affordable improved Madness cast, reserving the grant spell's mana cost.
It does not plan future discard spells or multi-action combinations. Madness instance selection and
discard previews evaluate existing Play permissions, framework variants, post rules and resources.

The existing simulation limitations for reconstructing an already queued stack ability still apply;
this extension does not change GameCopier or GameSnapshot. Active end-of-turn grants use the
existing `CopyForSimulation$ True` effect support.

For normal mana costs you can just write the shards directly like printed.

Examples:
- `C` - 1 colorless mana
- `B R` - 1 black and 1 red mana
- `WG` - Hybrid White/Green mana
- `S` - Snow mana
- `Mana<2\Creature>` - 2 generic mana produced by a source with type 'Creature'. Note the backslash, it was chosen because hybrid costs can already use slash

# Mill

# PayEnergy

# PayLife
`PayLife<Num>`

# Return
`Return<Num/Type/Description>`

# Reveal

# Sacrifice

# Sub(tract) Counter
`SubCounter<Num/CounterName>`

- `SubCounter<1/CHARGE>`

Remember the countertype should appear all in caps.

How many counters were actually removed is kept on the paying ability as the `CostCountersRemoved` SVar,
totalled across its counter costs rather than split by type.
Another ability can gate on it with `ValidSA$ ...+CountersRemovedToPayGE2`. Prefer either over the printed
cost when a card cares about the amount, since cost modification can change it (*Carth the Lion* raises
every loyalty cost by [+1]).

# Tap / Untap
`Cost$ T`

`Cost$ Q`

# TapXType

# Unattach
