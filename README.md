# RPY Datapack Manager 26.3

Keep data packs in one shared folder and choose them separately for each single-player world.

**Status:** the file logic is tested (28 checks). The mod has **not** been compiled against
Minecraft or run in game. Do the first build and test on a copy of your worlds.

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

## Test checklist (not yet run)
1. The `Data pack` folder is created on launch.
2. A ZIP pack and a folder pack are listed; a broken ZIP shows an error.
3. Both world screens show the button; the screen opens and resizes correctly.
4. Add a pack to World A; World B still lists it under Available.
5. Open World A and run `/datapack list`.
6. Create a new world with a pack selected and check `/datapack list`.
7. Restart the game; selections are still there.
