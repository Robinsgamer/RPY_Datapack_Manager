package com.rpy.datapackmanager.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.WeakHashMap;

public final class RpyDatapackManager implements ClientModInitializer {
	public static final String MOD_ID = "rpy_datapack_manager";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private final Map<Screen, Button> buttons = new WeakHashMap<>();

	/** The shared folder, next to saves/ and mods/ in this instance. */
	public static Path libraryDir() {
		return FabricLoader.getInstance().getGameDir().resolve("Data pack");
	}

	@Override
	public void onInitializeClient() {
		try {
			Files.createDirectories(libraryDir());
		} catch (IOException e) {
			LOGGER.error("Could not create the shared folder {}", libraryDir(), e);
		}
		ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
			if (!(screen instanceof CreateWorldScreen) && !(screen instanceof EditWorldScreen)) {
				return;
			}
			Button button = buttons.computeIfAbsent(screen, key -> {
				// The button must not keep its screen (the map key) reachable.
				return Button.builder(Component.literal("Data Packs"), pressed -> WorldTarget.open(client, client.gui.screen()))
						.size(76, 20)
						.build();
			});
			// Bottom-left when there is room beside the vanilla footer, otherwise top-left.
			button.setPosition(4, width >= 480 ? height - 26 : 4);
			if (!Screens.getWidgets(screen).contains(button)) {
				Screens.getWidgets(screen).add(button);
			}
		});
	}
}
