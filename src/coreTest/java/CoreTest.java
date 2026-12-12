import com.rpy.datapackmanager.core.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

public class CoreTest {
	static int passed;

	static void check(boolean ok, String what) {
		if (!ok) {
			throw new AssertionError(what);
		}
		passed++;
		System.out.println("PASS " + what);
	}

	static String meta(String description) {
		return "{\"pack\":{\"description\":\"" + description + "\",\"min_format\":[121,0],\"max_format\":121}}";
	}

	static void zip(Path file, String... nameAndText) throws IOException {
		try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file))) {
			for (int i = 0; i < nameAndText.length; i += 2) {
				out.putNextEntry(new ZipEntry(nameAndText[i]));
				out.write(nameAndText[i + 1].getBytes());
				out.closeEntry();
			}
		}
	}

	/** A minimal level.dat: {Data:{LevelName:"w", RandomSeed:42L, DataPacks:{...}}} */
	static void levelDat(Path file) throws IOException {
		try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(file)))) {
			out.writeByte(10); out.writeUTF("");
			out.writeByte(10); out.writeUTF("Data");
			out.writeByte(8); out.writeUTF("LevelName"); out.writeUTF("w");
			out.writeByte(4); out.writeUTF("RandomSeed"); out.writeLong(42);
			out.writeByte(10); out.writeUTF("DataPacks");
			out.writeByte(9); out.writeUTF("Enabled"); out.writeByte(8); out.writeInt(1); out.writeUTF("vanilla");
			out.writeByte(0);
			out.writeByte(0);
			out.writeByte(0);
		}
	}

	static Selection open(Path library, Path world, LevelDat.DataPacks state) throws IOException {
		Path datapacks = world.resolve("datapacks");
		WorldPacks packs = new WorldPacks(datapacks, world.resolve("removed"));
		Selection selection = new Selection(packs, state.enabled(), state.disabled());
		selection.load(Selection.scan(library, datapacks, packs), true);
		return selection;
	}

	static LevelDat.DataPacks save(Path world, Selection selection) throws IOException {
		LevelDat.write(world.resolve("level.dat"), selection.commit(() -> false));
		return LevelDat.read(world.resolve("level.dat"));
	}

	public static void main(String[] args) throws IOException {
		Path root = Files.createTempDirectory("rpy_test");
		Path library = Files.createDirectory(root.resolve("Data pack"));
		zip(library.resolve("sam.zip"), "pack.mcmeta", meta("Sam"), "data/sam/function/a.mcfunction", "say sam");
		zip(library.resolve("lucky_blocks.zip"), "pack.mcmeta", meta("Lucky"));
		Path folder = Files.createDirectories(library.resolve("folder_pack/data/x"));
		Files.writeString(library.resolve("folder_pack/pack.mcmeta"), meta("Folder"));
		Files.writeString(folder.resolve("f.txt"), "x");
		zip(library.resolve("slip.zip"), "pack.mcmeta", meta("Bad"), "../evil.txt", "x");
		zip(library.resolve("nometa.zip"), "readme.txt", "x");
		zip(library.resolve("nested.zip"), "inner/pack.mcmeta", meta("n"));
		zip(library.resolve("badjson.zip"), "pack.mcmeta", "{oops");
		zip(library.resolve("old.zip"), "pack.mcmeta", "{\"pack\":{\"description\":\"o\",\"pack_format\":48}}");
		zip(library.resolve("needs.zip"), "pack.mcmeta", "{\"pack\":{\"description\":\"n\",\"min_format\":121,\"max_format\":121},"
				+ "\"rpy_datapack_manager\":{\"requires\":[\"sam.zip\"]}}");
		Files.writeString(library.resolve("broken.zip"), "not a zip");

		Map<String, PackInfo> found = new HashMap<>();
		PackScanner.scan(library).forEach(p -> found.put(p.fileName, p));
		check(found.get("sam.zip").valid() && found.get("sam.zip").compatible, "ZIP pack detected");
		check(found.get("folder_pack").valid(), "folder pack detected");
		for (String bad : List.of("slip.zip", "nometa.zip", "nested.zip", "badjson.zip", "broken.zip")) {
			check(!found.get(bad).valid(), bad + " rejected: " + found.get(bad).error);
		}
		check(found.get("old.zip").valid() && !found.get("old.zip").compatible, "old format flagged incompatible");

		Path a = Files.createDirectory(root.resolve("A"));
		Path b = Files.createDirectory(root.resolve("B"));
		levelDat(a.resolve("level.dat"));
		levelDat(b.resolve("level.dat"));

		Selection sa = open(library, a, LevelDat.read(a.resolve("level.dat")));
		check(sa.add("sam.zip") == null && sa.add("folder_pack") == null, "add ZIP and folder to world A");
		check(sa.add("nometa.zip") != null, "invalid pack cannot be added");
		LevelDat.DataPacks stateA = save(a, sa);
		check(stateA.enabled().equals(List.of("vanilla", "file/sam.zip", "file/folder_pack")), "level.dat order for A");
		check(Files.exists(a.resolve("datapacks/sam.zip")) && Files.exists(a.resolve("datapacks/folder_pack/data/x/f.txt")), "files copied to A");
		Map<?, ?> data = dataSection(a.resolve("level.dat"));
		check(data.get("RandomSeed").equals(42L) && data.get("LevelName").equals("w"), "other level.dat tags preserved");

		Selection sb = open(library, b, LevelDat.read(b.resolve("level.dat")));
		check(sb.selected.isEmpty() && sb.available().contains("sam.zip"), "world B still sees sam as available");
		sb.add("lucky_blocks.zip");
		save(b, sb);
		check(LevelDat.read(a.resolve("level.dat")).equals(stateA) && !Files.exists(a.resolve("datapacks/lucky_blocks.zip")), "B does not change A");

		sa = open(library, a, stateA);
		check(sa.selected.equals(List.of("sam.zip", "folder_pack")), "selection reloads from disk");
		sa.move("folder_pack", -1);
		stateA = save(a, sa);
		check(stateA.enabled().indexOf("file/folder_pack") == 1, "reorder saved");

		zip(library.resolve("sam.zip"), "pack.mcmeta", meta("Sam v2"));
		sa = open(library, a, stateA);
		check(sa.updateAvailable("sam.zip"), "update offered");
		check(PackScanner.read(a.resolve("datapacks/sam.zip")).description.equals("Sam"), "world copy not changed silently");
		sa.toggleUpdate("sam.zip");
		stateA = save(a, sa);
		check(PackScanner.read(a.resolve("datapacks/sam.zip")).description.equals("Sam v2"), "explicit update applied");

		// A pack the player installed by hand is never moved or overwritten.
		zip(a.resolve("datapacks/manual.zip"), "pack.mcmeta", meta("Manual"));
		zip(a.resolve("datapacks/old.zip"), "pack.mcmeta", meta("World's own old.zip"));
		sa = open(library, a, stateA);
		sa.clear();
		stateA = save(a, sa);
		check(Files.exists(a.resolve("datapacks/manual.zip")) && stateA.disabled().contains("file/manual.zip"), "manual pack only disabled");
		check(!Files.exists(a.resolve("datapacks/sam.zip")) && Files.exists(library.resolve("sam.zip")), "removed from A, still shared");
		try (var walk = Files.walk(a.resolve("removed"))) {
			check(walk.anyMatch(p -> p.getFileName().toString().equals("sam.zip")), "removed copy kept in backup");
		}

		Files.delete(library.resolve("lucky_blocks.zip"));
		sb = open(library, b, LevelDat.read(b.resolve("level.dat")));
		check(sb.selected.equals(List.of("lucky_blocks.zip")), "world keeps pack deleted from library");

		WorldPacks packs = new WorldPacks(b.resolve("datapacks"), b.resolve("removed"));
		try {
			packs.apply(List.of(PackScanner.read(library.resolve("sam.zip"))), List.of(), List.of(), () -> true);
			check(false, "cancel");
		} catch (IOException e) {
			check(!Files.exists(b.resolve("datapacks/sam.zip")), "cancel leaves world unchanged");
		}
		try {
			packs.apply(List.of(found.get("old.zip"), found.get("old.zip")), List.of(), List.of(), () -> false);
			check(false, "rollback");
		} catch (IOException e) {
			check(!Files.exists(b.resolve("datapacks/old.zip")), "failed install rolls back");
		}
		sb.add("needs.zip");
		check(sb.warnings("needs.zip").contains("Missing dependency: sam.zip"), "missing dependency warning");
		Files.copy(library.resolve("needs.zip"), library.resolve("needs_copy.zip"));
		sb = open(library, b, LevelDat.read(b.resolve("level.dat")));
		sb.add("needs.zip");
		check(sb.add("needs_copy.zip") != null, "duplicate contents refused");

		System.out.println(passed + " checks passed");
	}

	static Map<?, ?> dataSection(Path levelDat) throws IOException {
		try {
			var load = LevelDat.class.getDeclaredMethod("load", Path.class);
			load.setAccessible(true);
			return (Map<?, ?>) ((Map<?, ?>) load.invoke(null, levelDat)).get("Data");
		} catch (ReflectiveOperationException e) {
			throw new IOException(e);
		}
	}
}
