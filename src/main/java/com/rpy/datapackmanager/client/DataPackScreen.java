package com.rpy.datapackmanager.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.rpy.datapackmanager.core.LevelDat;
import com.rpy.datapackmanager.core.PackInfo;
import com.rpy.datapackmanager.core.Selection;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSelectionList;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class DataPackScreen extends Screen {
	private static final int WHITE = 0xFFFFFFFF;
	private static final int GRAY = 0xFFA0A0A0;
	private static final int YELLOW = 0xFFFFFF55;
	private static final int RED = 0xFFFF5555;
	private static final int GREEN = 0xFF55FF55;

	/**
	 * One thread, so two file operations can never overlap. It is not a daemon, so quitting
	 * cannot cut a copy short, and it ends after one idle second so it cannot keep the game open.
	 */
	private static final ExecutorService IO = fileThread();

	private static ExecutorService fileThread() {
		ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 1, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
				task -> new Thread(task, "RPY data pack files"));
		executor.allowCoreThreadTimeOut(true);
		return executor;
	}

	private final Screen parent;
	private final WorldTarget target;
	private final Selection selection;
	private final Map<String, Identifier> icons = new HashMap<>();
	private final AtomicBoolean cancelled = new AtomicBoolean();

	private PackList availableList;
	private PackList selectedList;
	private Button add;
	private Button remove;
	private Button up;
	private Button down;
	private Button update;
	private Button refresh;
	private Button clear;
	private Button done;
	private String search = "";
	private String message = "";
	/** Highlighted row: a file name, and which list it is in. */
	private String current;
	private boolean currentSelected;
	private boolean started;
	private boolean loaded;
	private boolean busy;

	DataPackScreen(Screen parent, WorldTarget target) {
		super(Component.literal("Select Data Packs"));
		this.parent = parent;
		this.target = target;
		this.selection = new Selection(target.packs(), target.state.enabled(), target.state.disabled());
	}

	@Override
	protected void init() {
		int listWidth = Math.min(220, (width - 24) / 2);
		int listHeight = Math.max(36, height - 130);
		availableList = addRenderableWidget(new PackList(minecraft, listWidth, listHeight, 46, false));
		availableList.setX(width / 2 - listWidth - 4);
		selectedList = addRenderableWidget(new PackList(minecraft, listWidth, listHeight, 46, true));
		selectedList.setX(width / 2 + 4);

		EditBox searchBox = new EditBox(font, width / 2 - 100, 17, 200, 16, Component.literal("Search"));
		searchBox.setValue(search);
		searchBox.setHint(Component.literal("Search"));
		searchBox.setResponder(value -> {
			search = value;
			fill();
		});
		addRenderableWidget(searchBox);

		int total = Math.min(440, width - 8);
		int step = total / 5;
		int left = width / 2 - step * 5 / 2;
		int w = step - 4;
		int y = height - 46;
		add = button("Add", left, y, w, () -> {
			String problem = selection.add(current);
			message = problem == null ? "" : problem;
			if (problem == null) {
				currentSelected = true;
			}
			fill();
		});
		remove = button("Remove", left + step, y, w, () -> {
			selection.remove(current);
			currentSelected = false;
			fill();
		});
		// The top of the Selected list has the highest priority, as in Resource Packs.
		up = button("Move Up", left + step * 2, y, w, () -> {
			selection.move(current, 1);
			fill();
		});
		down = button("Move Down", left + step * 3, y, w, () -> {
			selection.move(current, -1);
			fill();
		});
		update = button("Update", left + step * 4, y, w, () -> {
			message = selection.toggleUpdate(current)
					? "This world's copy of " + current + " will be replaced when you press Done"
					: "Update not queued";
		});
		y = height - 23;
		refresh = button("Refresh", left, y, w, this::rescan);
		clear = button("Clear selection", left + step, y, w * 2 + 4, () -> {
			selection.clear();
			currentSelected = false;
			fill();
		});
		done = button("Done", left + step * 3, y, w, this::confirm);
		button("Cancel", left + step * 4, y, w, this::onClose);

		if (!started) {
			started = true;
			rescan();
		} else {
			fill();
		}
	}

	private Button button(String label, int x, int y, int w, Runnable action) {
		return addRenderableWidget(Button.builder(Component.literal(label), pressed -> action.run())
				.pos(x, y).size(w, 20).build());
	}

	private void rescan() {
		busy = true;
		message = "Scanning...";
		updateButtons();
		CompletableFuture.supplyAsync(() -> {
			try {
				java.nio.file.Files.createDirectories(RpyDatapackManager.libraryDir());
				return Selection.scan(RpyDatapackManager.libraryDir(), target.datapacks, target.packs());
			} catch (IOException e) {
				throw new java.io.UncheckedIOException(e);
			}
		}, IO).whenComplete((scan, failure) -> minecraft.execute(() -> {
			busy = false;
			if (failure != null) {
				message = "Cannot read the data pack folders: " + failure.getCause().getMessage();
				RpyDatapackManager.LOGGER.error("Scan failed", failure);
			} else {
				selection.load(scan, !loaded);
				loaded = true;
				message = scan.library().isEmpty() ? "Put .zip or folder data packs in the \"Data pack\" folder" : "";
				releaseIcons();
				if (minecraft.gui.screen() == this) {
					fill();
				}
			}
			updateButtons();
		}));
	}

	private void fill() {
		List<PackList.Row> available = new ArrayList<>();
		for (String name : selection.available()) {
			if (matches(name)) {
				available.add(availableList.new Row(name, null));
			}
		}
		List<PackList.Row> chosen = new ArrayList<>();
		List<String> order = new ArrayList<>(selection.selected);
		Collections.reverse(order);
		for (String name : order) {
			if (matches(name)) {
				chosen.add(selectedList.new Row(name, null));
			}
		}
		for (String id : target.state.enabled()) {
			if (!id.startsWith(Selection.PREFIX)) {
				chosen.add(selectedList.new Row(null, id));
			}
		}
		availableList.show(available);
		selectedList.show(chosen);
		updateButtons();
	}

	private boolean matches(String name) {
		String query = search.toLowerCase(Locale.ROOT);
		return query.isEmpty() || name.toLowerCase(Locale.ROOT).contains(query)
				|| selection.pack(name).description.toLowerCase(Locale.ROOT).contains(query);
	}

	private void updateButtons() {
		if (add == null) {
			return;
		}
		boolean ready = loaded && !busy;
		PackInfo pack = current == null ? null : selection.pack(current);
		boolean inSelected = ready && pack != null && currentSelected && selection.selected.contains(current);
		add.active = ready && pack != null && !currentSelected && pack.valid()
				&& (target.creating() || pack.features.isEmpty());
		remove.active = inSelected;
		up.active = inSelected && selection.selected.indexOf(current) < selection.selected.size() - 1;
		down.active = inSelected && selection.selected.indexOf(current) > 0;
		update.active = inSelected && selection.updateAvailable(current);
		refresh.active = !busy;
		clear.active = ready && !selection.selected.isEmpty();
		done.active = ready;
	}

	/** Asks before installing packs that have warnings. */
	private void confirm() {
		List<String> problems = new ArrayList<>();
		for (String name : selection.selected) {
			for (String warning : selection.warnings(name)) {
				if (warning.startsWith("Made for") || warning.startsWith("Missing") || warning.startsWith("Invalid")) {
					problems.add(name + ": " + warning);
				}
			}
		}
		if (problems.isEmpty()) {
			apply();
			return;
		}
		minecraft.gui.setScreen(new ConfirmScreen(yes -> {
			minecraft.gui.setScreen(this);
			if (yes) {
				apply();
			}
		}, Component.literal("Use these data packs anyway?"),
				Component.literal(String.join("\n", problems.subList(0, Math.min(8, problems.size()))))));
	}

	private void apply() {
		busy = true;
		cancelled.set(false);
		message = "Copying... press Cancel to stop";
		updateButtons();
		List<String> added = selection.selected.stream().filter(n -> !selection.installed.containsKey(n)).toList();
		CompletableFuture.supplyAsync(() -> {
			try {
				LevelDat.DataPacks result = selection.commit(cancelled::get);
				target.persist(result);
				return result;
			} catch (IOException e) {
				throw new java.io.UncheckedIOException(e);
			}
		}, IO).whenComplete((result, failure) -> minecraft.execute(() -> {
			busy = false;
			if (failure != null) {
				Throwable cause = failure.getCause() == null ? failure : failure.getCause();
				if (cause instanceof java.io.UncheckedIOException unchecked) {
					cause = unchecked.getCause();
				}
				WorldTarget.error(minecraft, this, "Data packs were not saved", cause);
				message = "Press Refresh, then check the list";
				updateButtons();
				return;
			}
			try {
				target.finish(minecraft, parent, result, added);
			} catch (Exception e) {
				WorldTarget.error(minecraft, parent, "Minecraft could not load the selected data packs", e);
			}
		}));
	}

	/** Cancel and Escape. While copying, the first press only asks the copy to stop. */
	@Override
	public void onClose() {
		if (busy && loaded) {
			cancelled.set(true);
			message = "Cancelling...";
		} else {
			minecraft.gui.setScreen(parent);
		}
	}

	@Override
	public void removed() {
		releaseIcons();
	}

	private void releaseIcons() {
		icons.values().forEach(id -> {
			if (id != null) {
				minecraft.getTextureManager().release(id);
			}
		});
		icons.clear();
	}

	private Identifier icon(PackInfo pack) {
		String key = pack.path.toString();
		if (!icons.containsKey(key)) {
			Identifier id = null;
			if (pack.icon != null) {
				try {
					NativeImage image = NativeImage.read(new ByteArrayInputStream(pack.icon));
					id = Identifier.fromNamespaceAndPath(RpyDatapackManager.MOD_ID,
							"icon/" + Integer.toHexString(key.hashCode()));
					minecraft.getTextureManager().register(id, new DynamicTexture(() -> key, image));
				} catch (IOException e) {
					RpyDatapackManager.LOGGER.warn("Bad pack.png in {}", pack.fileName, e);
					id = null;
				}
			}
			icons.put(key, id);
		}
		return icons.get(key);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		super.extractRenderState(graphics, mouseX, mouseY, delta);
		graphics.centeredText(font, title, width / 2, 5, WHITE);
		graphics.text(font, "Available", availableList.getX() + 4, 36, WHITE);
		graphics.text(font, "Selected", selectedList.getX() + 4, 36, WHITE);

		int y = height - 80;
		if (current != null && selection.pack(current) != null) {
			PackInfo pack = selection.pack(current);
			line(graphics, current + (pack.description.isEmpty() ? "" : " - " + pack.description.replace('\n', ' ')), y, GRAY);
			List<String> warnings = selection.warnings(current);
			if (!target.creating() && !pack.features.isEmpty()) {
				warnings.add(0, "Experimental packs can only be added while creating a world");
			}
			if (!warnings.isEmpty()) {
				line(graphics, String.join("; ", warnings), y + 11, YELLOW);
			}
		}
		line(graphics, message, y + 22, WHITE);
	}

	private void line(GuiGraphicsExtractor graphics, String text, int y, int color) {
		graphics.centeredText(font, font.plainSubstrByWidth(text, width - 12), width / 2, y, color);
	}

	private final class PackList extends AbstractSelectionList<PackList.Row> {
		private final boolean selectedSide;

		PackList(Minecraft client, int width, int height, int top, boolean selectedSide) {
			super(client, width, height, top, 36);
			this.selectedSide = selectedSide;
		}

		@Override
		public int getRowWidth() {
			return width - 14;
		}

		void show(List<Row> rows) {
			double scroll = scrollAmount();
			clearEntries();
			for (Row row : rows) {
				addEntry(row);
				if (row.name != null && row.name.equals(current) && selectedSide == currentSelected) {
					setSelected(row);
				}
			}
			setScrollAmount(scroll);
		}

		@Override
		public void updateWidgetNarration(NarrationElementOutput output) {
		}

		final class Row extends AbstractSelectionList.Entry<Row> {
			private final String name;
			private final String builtIn;

			Row(String name, String builtIn) {
				this.name = name;
				this.builtIn = builtIn;
			}

			@Override
			public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
				if (name == null || busy) {
					return false;
				}
				current = name;
				currentSelected = selectedSide;
				availableList.setSelected(currentSelected ? null : this);
				selectedList.setSelected(currentSelected ? this : null);
				DataPackScreen.this.message = "";
				updateButtons();
				return true;
			}

			@Override
			public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float a) {
				int x = getContentX();
				int y = getContentY();
				int room = getRowWidth() - 44;
				if (name == null) {
					graphics.text(font, font.plainSubstrByWidth(builtIn, room), x + 36, y + 4, GRAY);
					graphics.text(font, "Built in (kept)", x + 36, y + 16, GRAY);
					return;
				}
				PackInfo pack = selection.pack(name);
				if (pack == null) {
					return;
				}
				Identifier icon = icon(pack);
				if (icon != null) {
					graphics.blit(RenderPipelines.GUI_TEXTURED, icon, x, y, 0.0F, 0.0F, 32, 32, 32, 32);
				} else {
					graphics.fill(x, y, x + 32, y + 32, selectedSide ? 0xFF2E5C2E : 0xFF404040);
				}
				List<String> warnings = selection.warnings(name);
				graphics.text(font, font.plainSubstrByWidth(name, room), x + 36, y + 1, pack.valid() ? WHITE : RED);
				graphics.text(font, font.plainSubstrByWidth(pack.description.replace('\n', ' '), room), x + 36, y + 12, GRAY);
				String status = !warnings.isEmpty() ? warnings.get(0)
						: selectedSide ? "Selected. " + pack.compatibility : pack.compatibility;
				graphics.text(font, font.plainSubstrByWidth(status, room), x + 36, y + 23,
						!pack.valid() ? RED : warnings.isEmpty() ? GREEN : YELLOW);
			}
		}
	}
}
