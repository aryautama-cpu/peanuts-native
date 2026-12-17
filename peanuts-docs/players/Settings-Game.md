# Settings: Game

The **Game** tab of a game's page holds the options that belong to that game: its own switches, game language, cheats, and for some games time of day. The speed and picture settings are on the Performance tab ([Settings: Performance](Settings-Performance.md)); controller settings are in [Settings: Controls](Settings-Controls.md). These rows apply at the next start unless a row says otherwise.

<!-- TODO screenshot: a game page, Game tab, Game options and Controls sections -->

Rows appear only when the game's profile has them. If this app has no profile for a game at all, its page shows only **Saves** and **Storage**, with a line saying the game is not in this build (Settings > About lists the games this build includes).

## Game options

### Game language
- **What it does:** the language the game starts in. **Phone's language · …** (the default) follows the phone when the game offers that language, else English (US); or pick one of the game's own languages. The list is the game's own.
- **When to toggle:** if the game shows the wrong language, or you want it in another one.
- **Default:** the phone's language, or the **Console language** when one is set: Settings > Console > **Console language** picks the language every game starts in, and a game's own Game language still wins over it.

### Time of day
- **What it does:** for a game whose day and night cycle follows its clock, **Pick a date and time…** gives the game that time at its next start, or **The phone's clock** (default). The phone's own clock is never changed. It is one setting for the app, in Settings > System as well as on the game's page.

## Controls on this tab

Rumble, Button mapping, Motion sensitivity and Xbox button labels are described in [Settings: Controls](Settings-Controls.md).

**On-screen controller** opens the on-screen controller page for this game only. Its row says what the game has of its own: **As for all games**, **Its own settings**, **Its own layout** or both. See [Settings: Controls](Settings-Controls.md).

**Controller layout** shows when the game has a layout of your own or its build kit brought layouts. It picks the touch layout the game uses: **Standard** (the one for all games), **Yours**, or a layout from the kit, named with the kit it came from. A kit never replaces your layout. Editing a kit's layout in the game keeps your change as your own layout; the kit's stays as it came. When the kit is updated, a layout you picked stays if the kit still has it; otherwise the game uses your own layout, or Standard.

## Sources

`GameSettings.java`, `KitLayouts.java`, `GameLanguage.java`, `TimeOfDay.java`, `Profile.java`.
