mcopt @VERSION@

A Minecraft performance mod for Apple Silicon Macs. No Sodium needed. VERY MUCH ALPHA: expect bugs, and back up your
worlds.

You need
- An Apple Silicon Mac (M1 or newer) on macOS 26 or later
- Java 25 (the official launcher and Prism download it for 26.4.x; nothing to install)
- Minecraft: Java Edition 26.4.x
- Fabric Loader 0.20.1 or newer for 26.4.x

Install
1. Install Fabric for Minecraft 26.4.x: https://fabricmc.net/use/installer/
   (or in Prism Launcher: new instance, version 26.4 or 26.4.1, loader Fabric)
2. Put mcopt-@VERSION@.jar in your mods folder.
   Official launcher: ~/Library/Application Support/minecraft/mods
   (in Finder: Go > Go to Folder, paste that path; create the mods folder if it's missing)
   In Prism: Edit the instance > Mods > Add file.
3. Start Minecraft with the Fabric profile.

No Sodium needed: mcopt won't start alongside it (Fabric says so), so take Sodium out of the mods folder.
Fabric API isn't required; keep it if your other mods need it.
Mods that require Sodium (for example Better Block Entities or Iris) can't be used with this build.

Double-clicking the mod jar displays installation instructions.

For the most fps: Options > Video Settings, VSync off and Max Framerate Unlimited.

On a computer the mod can't run on (not an Apple Silicon Mac, or macOS older than 26), the game stops at launch
and says what's missing; remove the mcopt jar from the mods folder to play there.
To check it's working: press F3 (fn + F3 on a Mac keyboard); the bottom right says Apple Metal 3.

The first launch writes config/mcopt.properties in your game folder (in Prism, the instance's minecraft/config
folder); profile=none there turns the perf profile off.
The log has only problems in it; for a bug report add mcopt.log=true to that file, start again and send the new log.
To switch mcopt's renderer off, add mcopt.metal=false to that file (or launch with -Dmcopt.metal=false).

Licences: Apache-2.0 for upstream mcopt (LICENSE, NOTICE) and WTFPL v2 for eligible modifications (LICENSE.WTFPL).
