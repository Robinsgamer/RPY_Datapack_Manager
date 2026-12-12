package com.rpy.datapackmanager.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.BooleanSupplier;

/**
 * The file side of one world's selection. "Managed" packs are copies this mod made; they are
 * listed in a manifest inside the world's datapacks folder. Nothing is ever deleted except this
 * mod's own unfinished staging copies: removed or replaced copies are moved to a backup folder.
 */
public final class WorldPacks {
	public static final String MANIFEST = ".rpy_datapacks.properties";

	private final Path datapacks;
	private final Path backups;

	public WorldPacks(Path datapacks, Path backups) {
		this.datapacks = datapacks;
		this.backups = backups;
	}

	/** File name to the content hash the pack had when this mod copied it. */
	public Map<String, String> manifest() throws IOException {
		Map<String, String> result = new LinkedHashMap<>();
		Path file = datapacks.resolve(MANIFEST);
		if (Files.isRegularFile(file)) {
			Properties properties = new Properties();
			try (InputStream in = Files.newInputStream(file)) {
				properties.load(in);
			}
			properties.stringPropertyNames().forEach(k -> result.put(k, properties.getProperty(k)));
		}
		return result;
	}

	/**
	 * Copies the packs in {@code add}, replaces those in {@code update} and moves the managed
	 * packs in {@code remove} to the backup folder. Either everything happens or nothing does.
	 * Names in {@code remove} that this mod did not copy are left where they are.
	 */
	public void apply(List<PackInfo> add, List<PackInfo> update, List<String> remove, BooleanSupplier cancelled)
			throws IOException {
		Files.createDirectories(datapacks);
		Map<String, String> manifest = manifest();
		List<PackInfo> incoming = new ArrayList<>(add);
		incoming.addAll(update);
		for (PackInfo pack : incoming) {
			if (!pack.valid()) {
				throw new IOException(pack.fileName + ": " + pack.error);
			}
			checkName(pack.fileName);
		}
		for (PackInfo pack : add) {
			if (Files.exists(datapacks.resolve(pack.fileName), LinkOption.NOFOLLOW_LINKS)) {
				throw new FileAlreadyExistsException(pack.fileName + " already exists in this world");
			}
		}
		for (PackInfo pack : update) {
			if (!manifest.containsKey(pack.fileName)) {
				throw new IOException(pack.fileName + " was not installed by this mod, so it will not be replaced");
			}
		}

		Path staging = Files.createTempDirectory(datapacks, ".rpy_staging_");
		List<Path[]> moves = new ArrayList<>();
		try {
			for (PackInfo pack : incoming) {
				checkCancelled(cancelled);
				Path copy = staging.resolve(pack.fileName);
				copyTree(pack.path, copy, cancelled);
				PackInfo check = PackScanner.read(copy);
				if (!check.valid() || !check.hash.equals(pack.hash)) {
					throw new IOException(pack.fileName + " changed while it was being copied; press Refresh");
				}
			}
			checkCancelled(cancelled);

			Path backup = backups.resolve(Long.toString(System.currentTimeMillis()));
			List<String> outgoing = new ArrayList<>(remove);
			update.forEach(p -> outgoing.add(p.fileName));
			for (String name : outgoing) {
				checkName(name);
				Path current = datapacks.resolve(name);
				if (manifest.containsKey(name) && Files.exists(current)) {
					Files.createDirectories(backup);
					move(current, backup.resolve(name), moves);
				}
			}
			for (PackInfo pack : incoming) {
				move(staging.resolve(pack.fileName), datapacks.resolve(pack.fileName), moves);
			}
			remove.forEach(manifest::remove);
			incoming.forEach(p -> manifest.put(p.fileName, p.hash));
			save(manifest);
		} catch (IOException e) {
			for (int i = moves.size() - 1; i >= 0; i--) {
				try {
					relocate(moves.get(i)[1], moves.get(i)[0]);
				} catch (IOException rollback) {
					e.addSuppressed(rollback);
				}
			}
			throw e;
		} finally {
			deleteStaging(staging);
		}
	}

	private void move(Path from, Path to, List<Path[]> done) throws IOException {
		relocate(from, to);
		done.add(new Path[] {from, to});
	}

	/** Files.move cannot move a folder across drives, so fall back to copying. */
	private static void relocate(Path from, Path to) throws IOException {
		if (Files.exists(to, LinkOption.NOFOLLOW_LINKS)) {
			throw new FileAlreadyExistsException(to.toString());
		}
		try {
			Files.move(from, to);
		} catch (java.nio.file.DirectoryNotEmptyException e) {
			copyTree(from, to, () -> false);
			deleteTree(from);
		}
	}

	private void save(Map<String, String> manifest) throws IOException {
		Properties properties = new Properties();
		properties.putAll(manifest);
		Path temp = datapacks.resolve(MANIFEST + ".tmp");
		try (OutputStream out = Files.newOutputStream(temp)) {
			properties.store(out, "Data packs copied by RPY Datapack Manager");
		}
		Files.move(temp, datapacks.resolve(MANIFEST), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
	}

	private static void checkName(String name) throws IOException {
		if (name.isEmpty() || name.startsWith(".") || name.contains("/") || name.contains("\\")) {
			throw new IOException("Unsafe pack file name: " + name);
		}
	}

	private static void checkCancelled(BooleanSupplier cancelled) throws IOException {
		if (cancelled.getAsBoolean()) {
			throw new IOException("Cancelled; nothing was changed");
		}
	}

	private static void copyTree(Path from, Path to, BooleanSupplier cancelled) throws IOException {
		Files.walkFileTree(from, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
				Files.createDirectory(to.resolve(from.relativize(dir).toString()));
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				checkCancelled(cancelled);
				if (attrs.isSymbolicLink()) {
					throw new IOException("Pack contains a symbolic link");
				}
				Path target = file.equals(from) ? to : to.resolve(from.relativize(file).toString());
				Files.copy(file, target);
				return FileVisitResult.CONTINUE;
			}
		});
	}

	private static void deleteStaging(Path staging) {
		try {
			deleteTree(staging);
		} catch (IOException ignored) {
			// A leftover staging folder starts with a dot and holds only copies.
		}
	}

	private static void deleteTree(Path root) throws IOException {
		Files.walkFileTree(root, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				Files.delete(file);
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
				Files.delete(dir);
				return FileVisitResult.CONTINUE;
			}
		});
	}
}
