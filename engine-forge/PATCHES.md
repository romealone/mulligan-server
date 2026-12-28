# Changes carried against upstream Forge

Forge is used as released (2.0.16). Each change below is a copy of one Forge source file
with a small edit, compiled into our jar and placed ahead of Forge's own jar on the class
path so it takes its place. Re-apply by hand when moving to a new Forge release.

| File | Change | Why |
|------|--------|-----|
| `forge/game/ability/effects/TokenEffectBase.java` | One line in `makeTokenTable`: the number of tokens to create is passed through `dev.mulligan.forge.TokenGate.grant` | The table's object limit. Forge creates one object per token; an effect asking for a billion would exhaust memory. The gate creates what fits and keeps the rest as a number in the token reserve |

| `forge/game/mulligan/MulliganService.java` | In `initializeMulligans`: the first mulligan is also free in Commander, and the mulligan object is our `DownToOneMulligan` (London, stops at a one-card hand) or, when the table setting `ForgeTable.freeMulligans` is on, our `FreeMulligan` (always a fresh full hand, no limit). The two classes are new files in the same package | The owner's mulligan rules. Forge frees the first mulligan only with three or more players (so not in two-player Commander) and lets London mulligans go to an empty hand |
| `forge/game/GameActionUtil.java` | In `getAlternativeCosts`: the "pretend this card is on the stack and run every static ability, twice" step is only done when `dev.mulligan.forge.StackStatics.mayReach` says a stack-affecting ability could reach the card | With Zinnia, Valley's Voice (or any "spells you cast have ..." permanent) out, the AI did that for every card in every hand, graveyard and exile each time it acted; turns took minutes and the game looked frozen. 84% of AI time in a sampled game. The pre-check only rules a card out on words it understands (main card types, YouCtrl/YouOwn/wasCastByYou) and otherwise lets Forge do the full work. Checked with `MULLIGAN_VERIFY_STACK=1` in the lab: 85,486 cards skipped, none wrongly; time per turn 3.7 s to 1.6 s on the same decks |
| `forge/game/zone/MagicStack.java` | One constant: `MAX_TRIGGER_REPEATS` 50 to 2000 | Forge ends the game in a draw when one mandatory, untargeted trigger goes on the stack more than this many times before the stack empties or a player acts (its guard against endless loops). A token deck passes 50 honestly: the owner's game ended as a draw in the middle of a chain of Hare Apparent tokens with Haliya, Guided by Light out (12 of her triggers still on the stack). The stack-size guard (more than 999 items) is unchanged. Not reproduced in a check: the diagnosis is from reading the code and the owner's screenshot |

The patched file keeps Forge's licence (GPL-3.0) and lives in `src/patched/java`.

Checked with `dev.mulligan.forge.TokenLimitCheck` (in `src/check/java`): an effect asking for
1,000,000,000 tokens created 119 in about 0.4 s with the rest in reserve; removing ten
tokens brought replacements in from the reserve; removing all at once emptied the reserve.

## `forge.gamemodes.match.input.InputSelectEntitiesFromList` (forge-gui)

One line, `hasAllTargets()`. Forge ends a pick-several question by itself the moment the last
possible thing is clicked, which leaves no way to take a pick back (proliferate with two
permanents: click both and it is over). Now only a plain "pick exactly one" ends at the click;
everything else waits for the player to accept ("Select these 2"). Covered by `SelectSeveralCheck`.

## `forge/gamemodes/match/input/InputSelectCardsForConvokeOrImprovise`

The step that asks which creatures or artifacts to tap for convoke, improvise or waterbend did
not report which cards it accepts (it has no `getSelection()`); Forge's own windows let you click
any card and then check it. This table only offers what a step reports, so the step showed a lone
"OK" button and those keywords could never pay for anything. Added: `getSelection()` listing the
untapped cards it was given and the ones already picked. Nothing else is changed.
Checked by `ImproviseCheck`.
