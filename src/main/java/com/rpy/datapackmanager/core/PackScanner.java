package com.rpy.datapackmanager.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Reads ZIP and folder data packs. Never extracts or modifies anything. */
public final class PackScanner {
	/** Data pack format of Minecraft Java Edition 26.3. */
	public static final int FORMAT_MAJOR = 121;
	public static final int FORMAT_MINOR = 0;

	private static final int MAX_META = 1 << 20;
	private static final int MAX_ICON = 2 << 20;
	private static final int MAX_ENTRIES = 100_000;
	private static final long MAX_BYTES = 2L << 30;

	private PackScanner() {
	}

	/** Lists the packs directly inside a folder. Hidden files and non-pack files are skipped. */
	public static List<PackInfo> scan(Path folder) throws IOException {
		List<PackInfo> result = new ArrayList<>();
		if (!Files.isDirectory(folder)) {
			return result;
		}
		try (DirectoryStream<Path> entries = Files.newDirectoryStream(folder)) {
			for (Path path : entries) {
				String name = path.getFileName().toString();
				if (name.startsWith(".")) {
					continue;
				}
				if (Files.isDirectory(path) || name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
					result.add(read(path));
				}
			}
		}
		result.sort(Comparator.comparing((PackInfo p) -> p.fileName.toLowerCase(Locale.ROOT)));
		return result;
	}

	public static PackInfo read(Path path) {
		PackInfo info = new PackInfo(path);
		try {
			if (Files.isSymbolicLink(path)) {
				throw new IOException("Symbolic links are not allowed");
			}
			if (Files.isDirectory(path)) {
				readFolder(info);
			} else {
				readZip(info);
			}
		} catch (IOException e) {
			info.error = e.getMessage() == null ? "Could not read the file" : e.getMessage();
		} catch (RuntimeException e) {
			info.error = "Damaged pack or metadata: " + e.getMessage();
		}
		return info;
	}

	private static void readZip(PackInfo info) throws IOException {
		try (ZipFile zip = new ZipFile(info.path.toFile())) {
			MessageDigest digest = sha256();
			List<ZipEntry> entries = new ArrayList<>();
			Enumeration<? extends ZipEntry> all = zip.entries();
			while (all.hasMoreElements()) {
				ZipEntry entry = all.nextElement();
				checkEntryName(entry.getName());
				entries.add(entry);
				if (entries.size() > MAX_ENTRIES) {
					throw new IOException("Archive has too many files");
				}
			}
			entries.sort(Comparator.comparing(ZipEntry::getName));
			ZipEntry meta = zip.getEntry("pack.mcmeta");
			if (meta == null) {
				boolean nested = entries.stream().anyMatch(e -> e.getName().endsWith("/pack.mcmeta"));
				throw new IOException(nested
						? "pack.mcmeta is inside a subfolder; zip the pack's contents, not its folder"
						: "Missing pack.mcmeta");
			}
			long total = 0;
			byte[] buffer = new byte[65536];
			for (ZipEntry entry : entries) {
				if (entry.isDirectory()) {
					continue;
				}
				digest.update((entry.getName() + "\0").getBytes(StandardCharsets.UTF_8));
				try (InputStream in = zip.getInputStream(entry)) {
					for (int n; (n = in.read(buffer)) > 0; ) {
						total += n;
						if (total > MAX_BYTES) {
							throw new IOException("Archive expands to more than 2 GB");
						}
						digest.update(buffer, 0, n);
					}
				}
			}
			info.hash = HexFormat.of().formatHex(digest.digest());
			try (InputStream in = zip.getInputStream(meta)) {
				parseMeta(info, limited(in, MAX_META, "pack.mcmeta is too large"));
			}
			ZipEntry icon = zip.getEntry("pack.png");
			if (icon != null) {
				try (InputStream in = zip.getInputStream(icon)) {
					byte[] bytes = in.readNBytes(MAX_ICON + 1);
					info.icon = bytes.length <= MAX_ICON ? bytes : null;
				}
			}
		}
	}

	static void checkEntryName(String name) throws IOException {
		boolean unsafe = name.startsWith("/") || name.contains("\\") || name.indexOf('\0') >= 0
				|| name.matches("^[A-Za-z]:.*");
		for (String part : name.split("/")) {
			unsafe |= part.equals("..");
		}
		if (unsafe) {
			throw new IOException("Unsafe path in archive: " + name);
		}
	}

	private static void readFolder(PackInfo info) throws IOException {
		List<Path> files;
		try (Stream<Path> walk = Files.walk(info.path)) {
			files = walk.limit(MAX_ENTRIES + 2L).toList();
		}
		if (files.size() > MAX_ENTRIES) {
			throw new IOException("Folder has too many files");
		}
		Path meta = info.path.resolve("pack.mcmeta");
		if (!Files.isRegularFile(meta, LinkOption.NOFOLLOW_LINKS)) {
			throw new IOException("Missing pack.mcmeta");
		}
		MessageDigest digest = sha256();
		long total = 0;
		List<String> names = new ArrayList<>();
		for (Path file : files) {
			if (Files.isSymbolicLink(file)) {
				throw new IOException("Pack contains a symbolic link");
			}
			if (Files.isRegularFile(file)) {
				names.add(info.path.relativize(file).toString().replace('\\', '/'));
			}
		}
		Collections.sort(names);
		byte[] buffer = new byte[65536];
		for (String name : names) {
			digest.update((name + "\0").getBytes(StandardCharsets.UTF_8));
			try (InputStream in = Files.newInputStream(info.path.resolve(name))) {
				for (int n; (n = in.read(buffer)) > 0; ) {
					total += n;
					if (total > MAX_BYTES) {
						throw new IOException("Folder is larger than 2 GB");
					}
					digest.update(buffer, 0, n);
				}
			}
		}
		info.hash = HexFormat.of().formatHex(digest.digest());
		try (InputStream in = Files.newInputStream(meta)) {
			parseMeta(info, limited(in, MAX_META, "pack.mcmeta is too large"));
		}
		Path icon = info.path.resolve("pack.png");
		if (Files.isRegularFile(icon) && Files.size(icon) <= MAX_ICON) {
			info.icon = Files.readAllBytes(icon);
		}
	}

	private static void parseMeta(PackInfo info, byte[] bytes) throws IOException {
		String text = new String(bytes, StandardCharsets.UTF_8);
		if (text.startsWith("\uFEFF")) {
			text = text.substring(1);
		}
		JsonElement root = JsonParser.parseString(text);
		if (!root.isJsonObject() || !root.getAsJsonObject().has("pack")) {
			throw new IOException("pack.mcmeta has no \"pack\" section");
		}
		JsonObject pack = root.getAsJsonObject().getAsJsonObject("pack");
		if (!pack.has("description")) {
			throw new IOException("pack.mcmeta has no description");
		}
		info.description = plainText(pack.get("description"));
		readCompatibility(info, pack);

		JsonObject json = root.getAsJsonObject();
		if (json.has("features")) {
			json.getAsJsonObject("features").getAsJsonArray("enabled")
					.forEach(f -> info.features.add(f.getAsString()));
		}
		// Optional convention of this mod. Vanilla data packs have no dependency system.
		if (json.has("rpy_datapack_manager")) {
			JsonObject extra = json.getAsJsonObject("rpy_datapack_manager");
			if (extra.has("requires")) {
				extra.getAsJsonArray("requires").forEach(r -> info.requires.add(r.getAsString()));
			}
		}
	}

	private static void readCompatibility(PackInfo info, JsonObject pack) throws IOException {
		int[] min;
		int[] max;
		if (pack.has("min_format") && pack.has("max_format")) {
			min = format(pack.get("min_format"), 0);
			max = format(pack.get("max_format"), Integer.MAX_VALUE);
		} else if (pack.has("supported_formats")) {
			JsonElement range = pack.get("supported_formats");
			int low;
			int high;
			if (range.isJsonArray()) {
				low = range.getAsJsonArray().get(0).getAsInt();
				high = range.getAsJsonArray().get(1).getAsInt();
			} else if (range.isJsonObject()) {
				low = range.getAsJsonObject().get("min_inclusive").getAsInt();
				high = range.getAsJsonObject().get("max_inclusive").getAsInt();
			} else {
				low = high = range.getAsInt();
			}
			min = new int[] {low, 0};
			max = new int[] {high, Integer.MAX_VALUE};
		} else if (pack.has("pack_format")) {
			int only = pack.get("pack_format").getAsInt();
			min = new int[] {only, 0};
			max = new int[] {only, Integer.MAX_VALUE};
		} else {
			throw new IOException("pack.mcmeta declares no pack format");
		}
		if (compare(FORMAT_MAJOR, FORMAT_MINOR, max) > 0) {
			info.compatible = false;
			info.compatibility = "Made for an older version (format up to " + max[0] + ")";
		} else if (compare(FORMAT_MAJOR, FORMAT_MINOR, min) < 0) {
			info.compatible = false;
			info.compatibility = "Made for a newer version (format " + min[0] + "+)";
		} else {
			info.compatibility = "Compatible with 26.3";
		}
	}

	private static int[] format(JsonElement value, int defaultMinor) {
		if (value.isJsonArray()) {
			JsonArray a = value.getAsJsonArray();
			return new int[] {a.get(0).getAsInt(), a.size() > 1 ? a.get(1).getAsInt() : defaultMinor};
		}
		return new int[] {value.getAsInt(), defaultMinor};
	}

	private static int compare(int major, int minor, int[] other) {
		return major != other[0] ? Integer.compare(major, other[0]) : Integer.compare(minor, other[1]);
	}

	private static String plainText(JsonElement e) {
		if (e.isJsonPrimitive()) {
			return e.getAsString().replaceAll("\u00a7.", "");
		}
		StringBuilder out = new StringBuilder();
		if (e.isJsonArray()) {
			e.getAsJsonArray().forEach(part -> out.append(plainText(part)));
		} else if (e.isJsonObject()) {
			JsonObject o = e.getAsJsonObject();
			if (o.has("text")) {
				out.append(plainText(o.get("text")));
			} else if (o.has("translate")) {
				out.append(o.get("translate").getAsString());
			}
			if (o.has("extra")) {
				out.append(plainText(o.get("extra")));
			}
		}
		return out.toString();
	}

	private static byte[] limited(InputStream in, int max, String message) throws IOException {
		byte[] bytes = in.readNBytes(max + 1);
		if (bytes.length > max) {
			throw new IOException(message);
		}
		return bytes;
	}

	private static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
