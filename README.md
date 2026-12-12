# RPY Datapack Manager 26.3

Keep data packs in one shared folder and choose them separately for each single-player world.

**Status:** builds for Minecraft 26.3. The build runs 28 file-logic checks and an in-game test
that creates two worlds, picks different packs, edits one and reopens it. Not yet covered:
mouse and keyboard use by a person, restarting the game, Windows and macOS.

## Get the JAR

Option A, on GitHub (nothing to install):
1. Create a repository and upload this whole folder, including `.github`.
2. Open the Actions tab and wait for "build".
3. Download the `RPY_Datapack_Manager` artifact. It holds `RPY_Datapack_Manager-26.3.jar`.

Option B, on your computer (JDK 25 and internet access):

    ./gradlew build          (Windows: gradlew.bat build)

The JAR is in `build/libs/`.

## Install
1. Install Fabric Loader for Minecraft 26.3.
2. Put Fabric API and `RPY_Datapack_Manager-26.3.jar` in `mods/`.
3. Start the game. The folder `Data pack` appears next to `saves/`.

## Use
Put `.zip` or folder data packs in `Data pack`. Press **Data Packs** (lower left, or upper left
in a narrow window) on the Create World or Edit World screen. Select a row, then Add or Remove.
The top of Selected has the highest priority. Changes apply on **Done**.

The Create World screen also has vanilla's own "Data Packs" button, which is unchanged.

## Safety
- The shared folder is never modified.
- A world copy is never overwritten unless you press Update.
- Removed or replaced copies go to `config/rpy_datapack_manager/removed/<world>/`.
- Packs you installed by hand are only disabled, never moved.
- `level.dat` is backed up to `level.dat.rpy_backup` before it is changed.
- The mod records its copies in `datapacks/.rpy_datapacks.properties`.

## Limits
- Vanilla data packs cannot declare dependencies. This mod reads an optional entry in
  `pack.mcmeta`: `"rpy_datapack_manager": {"requires": ["other_pack.zip"]}`
- For existing worlds, Minecraft fully validates packs when the world is opened.
- Packs that enable experimental features can only be added while creating a world.

## Compatibility
Minecraft 26.3, Fabric Loader 0.19.3+, Fabric API for 26.3, Java 25. Client only.

## To check by hand
1. The screen looks right and works with the mouse at your window size.
2. Restart the game; each world's selection is still there.
3. A broken ZIP shows an error in the list.
