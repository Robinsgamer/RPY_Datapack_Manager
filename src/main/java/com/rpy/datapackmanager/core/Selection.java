package com.rpy.datapackmanager.core;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** The selection being edited for one world. Nothing touches the disk until commit. */
public final class Selection {
	public static final String PREFIX = "file/";

	private final WorldPacks world;
	private final List<String> enabledIds;
	private final List<String> disabledIds;

	public final Map<String, PackInfo> library = new LinkedHashMap<>();
	public final Map<String, PackInfo> installed = new LinkedHashMap<>();
	private Map<String, String> managed = Map.of();
	/** Selected file names, lowest priority first. */
	public final List<String> selected = new ArrayList<>();
	private final Set<String> updates = new LinkedHashSet<>();

	public Selection(WorldPacks world, List<String> enabledIds, List<String> disabledIds) {
		this.world = world;
		this.enabledIds = List.copyOf(enabledIds);
		this.disabledIds = List.copyOf(disabledIds);
	}

	/** Reads both folders. The first call also loads the world's current selection. */
	public static Scan scan(Path libraryDir, Path datapacks, WorldPacks world) throws IOException {
		return new Scan(PackScanner.scan(libraryDir), PackScanner.scan(datapacks), world.manifest());
	}

	public record Scan(List<PackInfo> library, List<PackInfo> installed, Map<String, String> managed) {
	}

	public void load(Scan scan, boolean first) {
		library.clear();
		installed.clear();
		scan.library().forEach(p -> library.put(p.fileName, p));
		scan.installed().forEach(p -> installed.put(p.fileName, p));
		managed = scan.managed();
		if (first) {
			for (String id : enabledIds) {
				if (id.startsWith(PREFIX) && installed.containsKey(id.substring(PREFIX.length()))) {
					selected.add(id.substring(PREFIX.length()));
				}
			}
			// Minecraft enables a new file in datapacks on the next load unless it is listed as disabled.
			for (String name : installed.keySet()) {
				if (!selected.contains(name) && !disabledIds.contains(PREFIX + name)) {
					selected.add(name);
				}
			}
		}
		selected.removeIf(name -> pack(name) == null);
		updates.removeIf(name -> !selected.contains(name));
	}

	/** The pack shown for a name: this world's copy if it has one, else the shared one. */
	public PackInfo pack(String name) {
		PackInfo own = installed.get(name);
		return own != null ? own : library.get(name);
	}

	public List<String> available() {
		Set<String> names = new LinkedHashSet<>(library.keySet());
		names.addAll(installed.keySet());
		names.removeAll(selected);
		return new ArrayList<>(names);
	}

	/** Returns why the pack cannot be added, or null if it was added. */
	public String add(String name) {
		PackInfo pack = pack(name);
		if (pack == null) {
			return "That pack no longer exists. Press Refresh.";
		}
		if (!pack.valid()) {
			return pack.error;
		}
		for (String other : selected) {
			if (pack.hash.equals(pack(other).hash)) {
				return "Duplicate: same contents as " + other;
			}
		}
		if (!installed.containsKey(name)) {
			for (PackInfo own : installed.values()) {
				if (pack.hash.equals(own.hash)) {
					return "Duplicate: this world already has it as " + own.fileName;
				}
			}
		}
		selected.add(name);
		return null;
	}

	public void remove(String name) {
		selected.remove(name);
		updates.remove(name);
	}

	public void clear() {
		selected.clear();
		updates.clear();
	}

	public void move(String name, int step) {
		int from = selected.indexOf(name);
		int to = from + step;
		if (from >= 0 && to >= 0 && to < selected.size()) {
			selected.remove(from);
			selected.add(to, name);
		}
	}

	public boolean updateAvailable(String name) {
		PackInfo shared = library.get(name);
		return managed.containsKey(name) && installed.containsKey(name) && shared != null && shared.valid()
				&& !shared.hash.equals(managed.get(name));
	}

	public boolean toggleUpdate(String name) {
		if (updateAvailable(name) && selected.contains(name) && !updates.remove(name)) {
			updates.add(name);
		}
		return updates.contains(name);
	}

	/** Warnings for one pack, in the order they should be shown. */
	public List<String> warnings(String name) {
		List<String> out = new ArrayList<>();
		PackInfo pack = pack(name);
		if (pack == null) {
			return out;
		}
		if (!pack.valid()) {
			out.add("Invalid: " + pack.error);
			return out;
		}
		if (!pack.compatible) {
			out.add(pack.compatibility);
		}
		for (String required : pack.requires) {
			if (!selected.contains(required)) {
				out.add("Missing dependency: " + required);
			}
		}
		Set<String> names = new LinkedHashSet<>(library.keySet());
		names.addAll(installed.keySet());
		for (String other : names) {
			if (!other.equals(name) && pack.hash.equals(pack(other).hash)) {
				out.add("Duplicate of " + other);
			}
		}
		PackInfo shared = library.get(name);
		if (installed.containsKey(name) && shared != null && shared.valid() && !shared.hash.equals(pack.hash)) {
			out.add(managed.containsKey(name)
					? "The shared copy differs from this world's copy"
					: "A different file with this name is in the shared folder");
		}
		if (!pack.features.isEmpty()) {
			out.add("Experimental features: " + String.join(", ", pack.features));
		}
		return out;
	}

	/**
	 * Applies the file changes and returns the new enabled and disabled id lists. Built-in and
	 * mod packs keep their positions; only file packs are changed.
	 */
	public LevelDat.DataPacks commit(BooleanSupplier cancelled) throws IOException {
		List<PackInfo> add = new ArrayList<>();
		List<PackInfo> update = new ArrayList<>();
		List<String> remove = new ArrayList<>();
		for (String name : selected) {
			if (!installed.containsKey(name)) {
				add.add(library.get(name));
			} else if (updates.contains(name)) {
				update.add(library.get(name));
			}
		}
		for (String name : installed.keySet()) {
			if (!selected.contains(name) && managed.containsKey(name)) {
				remove.add(name);
			}
		}
		world.apply(add, update, remove, cancelled);

		List<String> enabled = new ArrayList<>();
		int insertAt = -1;
		for (String id : enabledIds) {
			if (!id.startsWith(PREFIX)) {
				enabled.add(id);
			} else if (insertAt < 0) {
				insertAt = enabled.size();
			}
		}
		if (insertAt < 0) {
			insertAt = enabled.size();
		}
		enabled.addAll(insertAt, selected.stream().map(n -> PREFIX + n).toList());

		Set<String> disabled = new LinkedHashSet<>(disabledIds);
		selected.forEach(n -> disabled.remove(PREFIX + n));
		for (String name : installed.keySet()) {
			if (!selected.contains(name)) {
				if (remove.contains(name)) {
					disabled.remove(PREFIX + name);
				} else {
					disabled.add(PREFIX + name);
				}
			}
		}
		return new LevelDat.DataPacks(enabled, new ArrayList<>(disabled));
	}
}
