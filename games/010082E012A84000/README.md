# STORY OF SEASONS: Pioneers of Olive Town

<!-- games table row: sdk=10 | engine=Unity -->

## Status

The Summer 22 autosave hung on load with all 18 DLC installed. After applying the festival fix, I loaded a copy of the save, talked to Nigel on the beach, and watched the Fireworks Display. I could move again on the farm path at 9:05 PM.

I tested the fix as an ExeFS patch while preparing a Direct NSP pack on PC. The rewriter on this branch applied the same three edits from `patches.tsv` without a separate mod.

On the PC, the full shader split for the base game plus update took 134 seconds. The targeted split scanned 82 of 9,112 files in 16 seconds and produced the same four tables byte for byte.

## Tested on

ROG Phone 6 Pro, Snapdragon 8+ Gen 1, 18 GB RAM, Android 14. I built Peanuts Native from the 0.2.2.1 source with this game's profile and used Mr. Purple's Turnip T30 (PurpleVK 26.3.0-devel, commit `62ac221a33`). The launcher reported its default 60 fps cap.

## Builds

Switch US 1.1.0 (`v589824`), title ID `010082E012A84000`, main build ID `bebc5acddb4e124f84b4f846c5ff8a57`.

Following [Yentis's PC fix](https://github.com/Yentis/SoSPioneers-BlackScreenFix), `GetNotOpenFestivalScheduleId` returns zero for character IDs 700 and above. Lower IDs keep the original schedule lookup.

## Open

The profile still needs a phone run with the patch applied by the rewriter. The system driver, other game versions, and other regions are untested.
