package ma.cartati.issuer.card.security;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Arrays;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;

/** Reads files from an operator-managed, read-only secret mount. */
final class PanKeyFiles {

    private final Path directory;

    PanKeyFiles(Path directory) {
        this.directory = directory;
    }

    byte[] read(UUID id, String usage) {
        Path file = directory.resolve(usage + "-" + id + ".key");
        try {
            if (!Files.isRegularFile(file)) {
                throw unavailable();
            }
            if (Files.getFileStore(file).supportsFileAttributeView("posix")
                    && Files.getPosixFilePermissions(file).stream().anyMatch(PanKeyFiles::isShared)) {
                throw unavailable();
            }
            try (var input = Files.newInputStream(file)) {
                byte[] bytes = input.readNBytes(33);
                if (bytes.length != 32) {
                    Arrays.fill(bytes, (byte) 0);
                    throw unavailable();
                }
                return bytes;
            }
        } catch (IOException | SecurityException failure) {
            throw unavailable();
        }
    }

    private static boolean isShared(PosixFilePermission permission) {
        return permission.name().startsWith("GROUP_") || permission.name().startsWith("OTHERS_");
    }

    static SecretKeySpec key(byte[] bytes, String algorithm) {
        return new SecretKeySpec(bytes, algorithm);
    }

    private static IllegalStateException unavailable() {
        return new IllegalStateException("Card key material unavailable");
    }
}
