package com.rpy.datapackmanager.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Reads and rewrites only the Data.DataPacks lists of level.dat. Every other tag is
 * written back unchanged. Call only while the world is not running.
 */
public final class LevelDat {
	public record DataPacks(List<String> enabled, List<String> disabled) {
	}

	record ListTag(byte type, List<Object> values) {
	}

	private LevelDat() {
	}

	public static DataPacks read(Path levelDat) throws IOException {
		Map<String, Object> data = child(load(levelDat), "Data", false);
		Map<String, Object> packs = child(data, "DataPacks", true);
		List<String> enabled = strings(packs.get("Enabled"));
		if (enabled.isEmpty()) {
			enabled.add("vanilla");
		}
		return new DataPacks(enabled, strings(packs.get("Disabled")));
	}

	public static void write(Path levelDat, DataPacks value) throws IOException {
		Map<String, Object> root = load(levelDat);
		Map<String, Object> data = child(root, "Data", false);
		Map<String, Object> packs = child(data, "DataPacks", true);
		packs.put("Enabled", new ListTag((byte) 8, new ArrayList<>(value.enabled())));
		packs.put("Disabled", new ListTag((byte) 8, new ArrayList<>(value.disabled())));
		data.put("DataPacks", packs);

		Path temp = levelDat.resolveSibling(levelDat.getFileName() + ".rpy_tmp");
		save(temp, root);
		Files.copy(levelDat, levelDat.resolveSibling(levelDat.getFileName() + ".rpy_backup"),
				StandardCopyOption.REPLACE_EXISTING);
		try {
			Files.move(temp, levelDat, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(temp, levelDat, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> child(Map<String, Object> parent, String key, boolean optional) throws IOException {
		Object value = parent.get(key);
		if (value instanceof Map<?, ?>) {
			return (Map<String, Object>) value;
		}
		if (value == null && optional) {
			return new LinkedHashMap<>();
		}
		throw new IOException("level.dat has no readable \"" + key + "\" section");
	}

	private static List<String> strings(Object tag) {
		List<String> out = new ArrayList<>();
		if (tag instanceof ListTag list) {
			list.values().forEach(v -> out.add(String.valueOf(v)));
		}
		return out;
	}

	@SuppressWarnings("unchecked")
	static Map<String, Object> load(Path file) throws IOException {
		try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(file))))) {
			if (in.readByte() != 10) {
				throw new IOException("level.dat is not an NBT compound");
			}
			in.readUTF();
			return (Map<String, Object>) readTag(in, (byte) 10, 0);
		}
	}

	static void save(Path file, Map<String, Object> root) throws IOException {
		try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(file))))) {
			out.writeByte(10);
			out.writeUTF("");
			writeTag(out, root);
		}
	}

	private static Object readTag(DataInputStream in, byte type, int depth) throws IOException {
		if (depth > 512) {
			throw new IOException("NBT is nested too deeply");
		}
		switch (type) {
			case 1:
				return in.readByte();
			case 2:
				return in.readShort();
			case 3:
				return in.readInt();
			case 4:
				return in.readLong();
			case 5:
				return in.readFloat();
			case 6:
				return in.readDouble();
			case 7: {
				byte[] a = new byte[length(in)];
				in.readFully(a);
				return a;
			}
			case 8:
				return in.readUTF();
			case 9: {
				byte elementType = in.readByte();
				int n = length(in);
				List<Object> values = new ArrayList<>();
				for (int i = 0; i < n; i++) {
					values.add(readTag(in, elementType, depth + 1));
				}
				return new ListTag(elementType, values);
			}
			case 10: {
				Map<String, Object> map = new LinkedHashMap<>();
				for (byte t; (t = in.readByte()) != 0; ) {
					String name = in.readUTF();
					map.put(name, readTag(in, t, depth + 1));
				}
				return map;
			}
			case 11: {
				int[] a = new int[length(in)];
				for (int i = 0; i < a.length; i++) {
					a[i] = in.readInt();
				}
				return a;
			}
			case 12: {
				long[] a = new long[length(in)];
				for (int i = 0; i < a.length; i++) {
					a[i] = in.readLong();
				}
				return a;
			}
			default:
				throw new IOException("Unknown NBT tag type " + type);
		}
	}

	private static int length(DataInputStream in) throws IOException {
		int n = in.readInt();
		if (n < 0 || n > 1 << 26) {
			throw new IOException("Invalid NBT length " + n);
		}
		return n;
	}

	private static byte typeOf(Object value) {
		return switch (value) {
			case Byte b -> 1;
			case Short s -> 2;
			case Integer i -> 3;
			case Long l -> 4;
			case Float f -> 5;
			case Double d -> 6;
			case byte[] a -> 7;
			case String s -> 8;
			case ListTag l -> 9;
			case Map<?, ?> m -> 10;
			case int[] a -> 11;
			case long[] a -> 12;
			default -> throw new IllegalArgumentException("Not an NBT value: " + value);
		};
	}

	private static void writeTag(DataOutputStream out, Object value) throws IOException {
		switch (value) {
			case Byte b -> out.writeByte(b);
			case Short s -> out.writeShort(s);
			case Integer i -> out.writeInt(i);
			case Long l -> out.writeLong(l);
			case Float f -> out.writeFloat(f);
			case Double d -> out.writeDouble(d);
			case byte[] a -> {
				out.writeInt(a.length);
				out.write(a);
			}
			case String s -> out.writeUTF(s);
			case ListTag list -> {
				out.writeByte(list.values().isEmpty() ? list.type() : typeOf(list.values().get(0)));
				out.writeInt(list.values().size());
				for (Object v : list.values()) {
					writeTag(out, v);
				}
			}
			case Map<?, ?> map -> {
				for (Map.Entry<?, ?> e : map.entrySet()) {
					out.writeByte(typeOf(e.getValue()));
					out.writeUTF((String) e.getKey());
					writeTag(out, e.getValue());
				}
				out.writeByte(0);
			}
			case int[] a -> {
				out.writeInt(a.length);
				for (int v : a) {
					out.writeInt(v);
				}
			}
			case long[] a -> {
				out.writeInt(a.length);
				for (long v : a) {
					out.writeLong(v);
				}
			}
			default -> throw new IllegalArgumentException("Not an NBT value: " + value);
		}
	}
}
