package com.rpy.datapackmanager.test;

import com.rpy.datapackmanager.client.DataPackScreen;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractSelectionList;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.storage.LevelStorageSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Drives the real game: both world screens, two worlds, and a check of what Minecraft loaded. */
public final class InGameTest implements FabricClientGameTest {
	private static final int LONG = 20 * 300;
	private static final String SAM = "sam.zip";
	private static final String FOLDER = "folder_pack";

	@Override
	public void runTest(ClientGameTestContext context) {
		Path library = FabricLoader.getInstance().getGameDir().resolve("Data pack");
		check(Files.isDirectory(library), "Data pack folder created on launch");
		writePacks(library);

		String worldA = createWorld(context, "rpy_a", SAM);
		check(loaded(context, "sam", "a"), "world A loaded the ZIP pack");
		check(!loaded(context, "folder", "b"), "world A did not load the other pack");
		quit(context);

		createWorld(context, "rpy_b", FOLDER);
		check(loaded(context, "folder", "b"), "world B loaded the folder pack");
		check(!loaded(context, "sam", "a"), "world B did not load world A's pack");
		quit(context);

		LevelStorageSource.LevelStorageAccess access = context.computeOnClient(client -> {
			try {
				LevelStorageSource.LevelStorageAccess opened = client.getLevelSource().createAccess(worldA);
				client.gui.setScreen(EditWorldScreen.create(client, opened, changed -> {
				}));
				return opened;
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
		context.waitForScreen(EditWorldScreen.class);
		openManager(context);
		check(rows(context, "selectedList").contains(SAM), "Edit World shows world A's saved selection");
		check(rows(context, "availableList").contains(FOLDER), "world A can still add the other pack");
		context.takeScreenshot("edit_world_data_packs");
		pick(context, "selectedList", SAM);
		context.clickScreenButton("Remove");
		pick(context, "availableList", FOLDER);
		context.clickScreenButton("Add");
		context.clickScreenButton("Done");
		context.waitForScreen(EditWorldScreen.class);
		context.runOnClient(client -> {
			access.safeClose();
			client.gui.setScreen(new TitleScreen());
		});

		context.runOnClient(client -> client.createWorldOpenFlows().openWorld(worldA, () -> {
		}));
		waitForWorld(context);
		check(loaded(context, "folder", "b"), "edited world A loaded the newly added pack");
		check(!loaded(context, "sam", "a"), "edited world A no longer loads the removed pack");
		quit(context);
		check(Files.exists(library.resolve(SAM)), "shared pack still in the library");
	}

	private static String createWorld(ClientGameTestContext context, String name, String pack) {
		context.runOnClient(client -> CreateWorldScreen.openFresh(client, () -> client.gui.setScreen(new TitleScreen())));
		context.waitForScreen(CreateWorldScreen.class);
		openManager(context);
		check(rows(context, "availableList").containsAll(List.of(SAM, FOLDER, "broken.zip")), name + " sees the whole library");
		context.takeScreenshot(name + "_data_packs");
		pick(context, "availableList", pack);
		context.clickScreenButton("Add");
		context.clickScreenButton("Done");
		context.waitFor(client -> client.gui.screen() instanceof CreateWorldScreen screen
				&& screen.getUiState().getSettings().dataConfiguration().dataPacks().getEnabled().contains("file/" + pack), LONG);
		String folder = context.computeOnClient(client -> {
			CreateWorldScreen screen = (CreateWorldScreen) client.gui.screen();
			screen.getUiState().setName(name);
			return screen.getUiState().getTargetFolder();
		});
		context.clickScreenButton("selectWorld.create");
		waitForWorld(context);
		return folder;
	}

	private static void openManager(ClientGameTestContext context) {
		context.clickScreenButton("Data Packs");
		context.waitForScreen(DataPackScreen.class);
		context.waitFor(client -> (Boolean) field(client.gui.screen(), "loaded")
				&& !(Boolean) field(client.gui.screen(), "busy"), LONG);
	}

	private static List<String> rows(ClientGameTestContext context, String list) {
		return context.computeOnClient(client -> ((AbstractSelectionList<?>) field(client.gui.screen(), list)).children()
				.stream().map(row -> String.valueOf(field(row, "name"))).toList());
	}

	private static void pick(ClientGameTestContext context, String list, String name) {
		context.runOnClient(client -> {
			for (Object row : ((AbstractSelectionList<?>) field(client.gui.screen(), list)).children()) {
				if (name.equals(field(row, "name"))) {
					((net.minecraft.client.gui.components.events.GuiEventListener) row).mouseClicked(null, false);
					return;
				}
			}
			throw new AssertionError(name + " is not in " + list);
		});
	}

	private static Object field(Object owner, String name) {
		try {
			Field field = owner.getClass().getDeclaredField(name);
			field.setAccessible(true);
			return field.get(owner);
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	private static void waitForWorld(ClientGameTestContext context) {
		context.waitFor(client -> client.level != null && client.player != null && client.gui.screen() == null, LONG);
	}

	/** Whether Minecraft itself has the pack's function loaded. */
	private static boolean loaded(ClientGameTestContext context, String namespace, String path) {
		return context.computeOnClient(client -> client.getSingleplayerServer().getFunctions()
				.get(Identifier.fromNamespaceAndPath(namespace, path)).isPresent());
	}

	/** Leaves the world the way Fabric's own test helper does. */
	private static void quit(ClientGameTestContext context) {
		context.runOnClient((Minecraft client) -> {
			client.level.disconnect(Component.translatable("menu.savingLevel"));
			client.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")), false);
		});
		context.waitFor(client -> client.getSingleplayerServer() == null && client.level == null, LONG);
		context.waitTicks(20);
		context.runOnClient(client -> client.gui.setScreen(new TitleScreen()));
		context.waitForScreen(TitleScreen.class);
	}

	private static void writePacks(Path library) {
		try {
			try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(library.resolve(SAM)))) {
				entry(zip, "pack.mcmeta", meta("Sam"));
				entry(zip, "data/sam/function/a.mcfunction", "say sam\n");
			}
			Path folder = library.resolve(FOLDER);
			Files.createDirectories(folder.resolve("data/folder/function"));
			Files.writeString(folder.resolve("pack.mcmeta"), meta("Folder"));
			Files.writeString(folder.resolve("data/folder/function/b.mcfunction"), "say folder\n");
			Files.writeString(library.resolve("broken.zip"), "not a zip");
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static String meta(String description) {
		return "{\"pack\":{\"description\":\"" + description + "\",\"min_format\":[121,0],\"max_format\":121}}";
	}

	private static void entry(ZipOutputStream zip, String name, String text) throws IOException {
		zip.putNextEntry(new ZipEntry(name));
		zip.write(text.getBytes());
		zip.closeEntry();
	}

	private static void check(boolean ok, String what) {
		if (!ok) {
			throw new AssertionError("RPY-TEST FAIL " + what);
		}
		System.out.println("RPY-TEST PASS " + what);
	}
}
