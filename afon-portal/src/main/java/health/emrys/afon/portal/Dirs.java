package health.emrys.afon.portal;

import health.emrys.afon.project.FileProjectStackProvider;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The dirs that the deployer may look in: where the launcher that the commands name is, the config, the project stacks and the
 * stacks that were synthesised.  Only the names of what is in
 * them are read, never the contents, as the config holds secrets.
 */
@Component
class Dirs {

    /**
     * @param path    the dir
     * @param target  what it resolves to, if it or the dir it is in is a symlink, as the config of an env that is switched to is, else {@code null}
     * @param exists  whether there is such a dir
     * @param entries the names of what is in it, that of a dir ending in {@code /}
     */
    record Dir(String path, String target, boolean exists, List<String> entries) {
    }

    private final Map<String, Path> dirs;

    Dirs(PortalSettings settings) {
        this.dirs = Map.of("cli", settings.cli().toAbsolutePath().getParent(),
                           "config", settings.home().resolve("config"),
                           "projects", settings.home().resolve(FileProjectStackProvider.PROJECTS_DIR),
                           "stacks", settings.home().resolve("cdktf").resolve("stacks"));
    }

    /**
     * @return the dir with the name, or empty if it is not one of those shown: a name is never a path
     */
    Optional<Dir> find(String name) {
        return Optional.ofNullable(dirs.get(name)).map(Dirs::read);
    }

    private static Dir read(Path dir) {
        if (!Files.isDirectory(dir)) {
            return new Dir(dir.toString(), null, false, List.of());
        }
        try (Stream<Path> files = Files.list(dir)) {
            String target = Files.isSymbolicLink(dir) || Files.isSymbolicLink(dir.getParent()) ? dir.toRealPath().toString() : null;
            List<String> entries = files.map(file -> file.getFileName() + (Files.isDirectory(file) ? "/" : "")).sorted().toList();
            return new Dir(dir.toString(), target, true, entries);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
