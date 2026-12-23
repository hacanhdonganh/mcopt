package mcopt.metal.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import mcopt.metal.Profile;
import org.jspecify.annotations.Nullable;

/**
 * Reads and edits config/mcopt.properties for the video screen, line by line so the file's comments stay: a key's active line is
 * replaced, or its commented-out line ({@code #key=...}) is switched on, or a new line goes at the end. A null value comments the
 * key's active line out. Profile reads the file at launch, so a change applies after a restart.
 */
final class McoptConfig {
	private McoptConfig() {
	}

	/** The key's value in the file, or null if it isn't set there (absent or commented out). */
	static @Nullable String get(String key) {
		for (String line : lines()) {
			String v = value(line, key);
			if (v != null) return v;
		}
		return null;
	}

	/** Sets key to value (null: commented out) and writes the file; false if it can't be written. */
	static boolean set(String key, @Nullable String value) {
		List<String> lines = lines();
		boolean done = false;
		for (int i = 0; i < lines.size(); i++) {
			String line = lines.get(i);
			if (value(line, key) == null) continue;
			if (done || value == null) {
				lines.set(i, "#" + line.strip());
			} else {
				lines.set(i, key + "=" + value);
				done = true;
			}
		}
		if (!done && value != null) {
			for (int i = 0; i < lines.size(); i++) {
				String t = lines.get(i).strip();
				if (t.startsWith("#") && value(t.substring(1), key) != null) {
					lines.set(i, key + "=" + value);
					done = true;
					break;
				}
			}
		}
		if (!done && value != null) lines.add(key + "=" + value);
		Path file = Profile.configFile();
		try {
			Files.createDirectories(file.getParent());
			Files.write(file, lines, StandardCharsets.UTF_8);
			return true;
		} catch (IOException e) {
			System.out.println("[mcopt] video settings: can't write " + file + ": " + e);
			return false;
		}
	}

	private static List<String> lines() {
		Path file = Profile.configFile();
		try {
			return Files.isRegularFile(file) ? new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8)) : new ArrayList<>();
		} catch (IOException e) {
			return new ArrayList<>();
		}
	}

	/** The value if line is key's active line ({@code key=value} or {@code key: value}), else null. */
	private static @Nullable String value(String line, String key) {
		String t = line.strip();
		if (!t.startsWith(key)) return null;
		String rest = t.substring(key.length()).stripLeading();
		if (rest.isEmpty() || (rest.charAt(0) != '=' && rest.charAt(0) != ':')) return null;
		return rest.substring(1).strip();
	}
}
