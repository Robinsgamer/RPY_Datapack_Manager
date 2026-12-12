package com.rpy.datapackmanager.client;

import com.mojang.datafixers.util.Pair;
import com.rpy.datapackmanager.core.LevelDat;
import com.rpy.datapackmanager.core.WorldPacks;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * The world being edited: an existing save, or the world the Create World screen is about to
 * make. Vanilla's private members are found by their types; if a game update changes them,
 * the player gets an error message instead of a crash at startup.
 */
abstract class WorldTarget {
	Path datapacks;
	Path backups;
	LevelDat.DataPacks state;

	final boolean creating() {
		return this instanceof Creating;
	}

	WorldPacks packs() {
		return new WorldPacks(datapacks, backups);
	}

	/** Called on the render thread after the files were changed. */
	abstract void finish(Minecraft minecraft, Screen parent, LevelDat.DataPacks result, List<String> added) throws Exception;

	/** Called on the background thread after the files were changed. */
	void persist(LevelDat.DataPacks result) throws IOException {
	}

	static void open(Minecraft minecraft, Screen parent) {
		try {
			WorldTarget target = parent instanceof CreateWorldScreen create
					? new Creating(create)
					: new Existing((EditWorldScreen) parent);
			minecraft.gui.setScreen(new DataPackScreen(parent, target));
		} catch (Exception e) {
			error(minecraft, parent, "Could not open the data pack list", e);
		}
	}

	static void error(Minecraft minecraft, Screen back, String title, Throwable e) {
		Throwable cause = e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e;
		RpyDatapackManager.LOGGER.error(title, cause);
		minecraft.gui.setScreen(new AlertScreen(() -> minecraft.gui.setScreen(back),
				Component.literal(title), Component.literal(String.valueOf(cause.getMessage()))));
	}

	private static Path backupDir(String world) {
		return FabricLoader.getInstance().getConfigDir().resolve(RpyDatapackManager.MOD_ID).resolve("removed").resolve(world);
	}

	private static final class Existing extends WorldTarget {
		private final Path levelDat;

		Existing(EditWorldScreen screen) throws Exception {
			LevelStorageSource.LevelStorageAccess access = null;
			for (Field field : EditWorldScreen.class.getDeclaredFields()) {
				if (field.getType() == LevelStorageSource.LevelStorageAccess.class) {
					field.setAccessible(true);
					access = (LevelStorageSource.LevelStorageAccess) field.get(screen);
				}
			}
			if (access == null) {
				throw new IllegalStateException("The Edit World screen has no world access field");
			}
			datapacks = access.getLevelPath(LevelResource.DATAPACK_DIR);
			levelDat = access.getLevelPath(LevelResource.LEVEL_DATA_FILE);
			backups = backupDir(access.getLevelId());
			state = LevelDat.read(levelDat);
		}

		@Override
		void persist(LevelDat.DataPacks result) throws IOException {
			LevelDat.write(levelDat, result);
		}

		@Override
		void finish(Minecraft minecraft, Screen parent, LevelDat.DataPacks result, List<String> added) {
			minecraft.gui.setScreen(parent);
		}
	}

	private static final class Creating extends WorldTarget {
		private final CreateWorldScreen screen;

		Creating(CreateWorldScreen screen) throws Exception {
			this.screen = screen;
			Pair<?, ?> settings = selectionSettings();
			Object dir = settings.getFirst();
			datapacks = dir instanceof File file ? file.toPath() : (Path) dir;
			backups = backupDir("new-world");
			DataPackConfig config = screen.getUiState().getSettings().dataConfiguration().dataPacks();
			state = new LevelDat.DataPacks(new ArrayList<>(config.getEnabled()), new ArrayList<>(config.getDisabled()));
		}

		private static Method find(Class<?> returns, Class<?>... parameters) {
			for (Method method : CreateWorldScreen.class.getDeclaredMethods()) {
				if ((returns == null || method.getReturnType() == returns)
						&& Arrays.equals(method.getParameterTypes(), parameters)) {
					method.setAccessible(true);
					return method;
				}
			}
			throw new IllegalStateException("The Create World screen has changed; this mod version cannot use it");
		}

		private Pair<?, ?> selectionSettings() throws Exception {
			Object pair = find(Pair.class, WorldDataConfiguration.class)
					.invoke(screen, screen.getUiState().getSettings().dataConfiguration());
			if (pair == null) {
				throw new IOException("Minecraft could not create its temporary data pack folder");
			}
			return (Pair<?, ?>) pair;
		}

		/** Hands the selection to vanilla, which validates it and reloads world generation data. */
		@Override
		void finish(Minecraft minecraft, Screen parent, LevelDat.DataPacks result, List<String> added) throws Exception {
			Method apply = find(null, PackRepository.class, boolean.class, Consumer.class);
			PackRepository repository = (PackRepository) selectionSettings().getSecond();
			repository.reload();
			repository.setSelected(result.enabled());
			Consumer<WorldDataConfiguration> rejected = previous -> {
				try {
					// Take the new copies out again, or Minecraft would enable them anyway.
					packs().apply(List.of(), List.of(), added, () -> false);
					minecraft.gui.setScreen(parent);
				} catch (IOException e) {
					error(minecraft, parent, "Could not undo the rejected data packs", e);
				}
			};
			minecraft.gui.setScreen(parent);
			apply.invoke(screen, repository, true, rejected);
		}
	}
}
