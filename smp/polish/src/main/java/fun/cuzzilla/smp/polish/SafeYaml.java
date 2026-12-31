package fun.cuzzilla.smp.polish;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.function.UnaryOperator;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Plugin data files (vaults, graves, warps, data.yml) that can't be silently lost.
 * <ul>
 * <li>{@link #load}: a file that doesn't parse is copied to {@code <name>.corrupt-<millis>} and reported as broken (an
 *   empty config is returned). Callers then stop saving over it: Bukkit's loadConfiguration would have returned an empty
 *   config and the next save would have wiped every entry.</li>
 * <li>{@link #save}: written to a temp file, fsynced, then atomically moved over the old one (a crash or a full disk
 *   leaves the previous version, never a half-written file).</li>
 * </ul>
 */
final class SafeYaml {
    record Loaded(YamlConfiguration yaml, boolean broken, String note) {}

    private SafeYaml() {}

    static Loaded load(File file, Logger log) {
        YamlConfiguration y = new YamlConfiguration();
        if (!file.isFile()) return new Loaded(y, false, null);
        try {
            y.load(file);
            return new Loaded(y, false, null);
        } catch (IOException | InvalidConfigurationException | RuntimeException e) {
            File copy = new File(file.getParentFile(), file.getName() + ".corrupt-" + System.currentTimeMillis());
            try {
                Files.copy(file.toPath(), copy.toPath());
            } catch (IOException ignored) {
                // the original stays where it is anyway: nothing saves over a broken file
            }
            String note = file.getName() + " can't be read (copy: " + copy.getName() + "); it won't be saved over until"
                    + " it's fixed and the server restarted";
            log.log(Level.SEVERE, note, e);
            return new Loaded(new YamlConfiguration(), true, note);
        }
    }

    static void save(YamlConfiguration y, File file) throws IOException {
        save(y, file, ch -> ch);
    }

    /** {@code disk}: a test puts a disk in between that takes only a part, or nothing. */
    static void save(YamlConfiguration y, File file, UnaryOperator<WritableByteChannel> disk) throws IOException {
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        byte[] data = y.saveToString().getBytes(StandardCharsets.UTF_8);
        try (FileChannel ch = FileChannel.open(tmp.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            // a nearly full disk may take only a part without an error; moved over the good file, that was half a vaults.yml
            WritableByteChannel to = disk.apply(ch);
            ByteBuffer b = ByteBuffer.wrap(data);
            while (b.hasRemaining()) if (to.write(b) <= 0) throw new IOException(file.getName() + ": the disk takes nothing more");
            ch.force(true);
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
