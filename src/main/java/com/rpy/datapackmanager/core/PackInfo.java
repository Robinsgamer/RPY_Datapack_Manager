package com.rpy.datapackmanager.core;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** One entry found in a data pack folder. Invalid entries carry an error and cannot be added. */
public final class PackInfo {
	public final Path path;
	public final String fileName;
	public String description = "";
	public byte[] icon;
	/** SHA-256 of the contents, or null if the pack could not be read. */
	public String hash;
	public String error;
	public boolean compatible = true;
	public String compatibility = "";
	public final List<String> requires = new ArrayList<>();
	public final List<String> features = new ArrayList<>();

	PackInfo(Path path) {
		this.path = path;
		this.fileName = path.getFileName().toString();
	}

	public boolean valid() {
		return error == null;
	}
}
