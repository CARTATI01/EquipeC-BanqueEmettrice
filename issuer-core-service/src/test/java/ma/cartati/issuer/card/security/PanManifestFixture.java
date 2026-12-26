package ma.cartati.issuer.card.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

public final class PanManifestFixture {

    private PanManifestFixture() {}

    public static KeyPair signer() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (GeneralSecurityException failure) {
            throw new AssertionError(failure);
        }
    }

    public static String trust(KeyPair signer) {
        return Base64.getEncoder().encodeToString(signer.getPublic().getEncoded());
    }

    public static byte[] material(byte discriminator) {
        byte[] value = new byte[32];
        value[0] = discriminator;
        return value;
    }

    public static byte[] control(String environment, String usage, UUID id, byte discriminator) {
        return ManifestPanKeys.control(material(discriminator), environment, usage, id);
    }

    public static String line(String environment, String usage, UUID id, byte discriminator) {
        return usage + " " + id + " " + HexFormat.of().formatHex(control(environment, usage, id, discriminator)) + "\n";
    }

    public static void key(Path directory, String usage, UUID id, byte discriminator) throws IOException {
        Path path = Files.write(directory.resolve(usage + "-" + id + ".key"), material(discriminator));
        if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        }
    }

    public static void manifest(Path directory, KeyPair signer, String environment, UUID generation, String entries)
            throws IOException {
        try {
            byte[] bytes = ("CARTATI PAN KEYS 1\nenvironment " + environment + "\ngeneration " + generation
                    + "\n" + entries).getBytes(StandardCharsets.US_ASCII);
            var signature = Signature.getInstance("Ed25519");
            signature.initSign(signer.getPrivate());
            signature.update(bytes);
            Files.write(directory.resolve("manifest.txt"), bytes);
            Files.write(directory.resolve("manifest.sig"), signature.sign());
        } catch (GeneralSecurityException failure) {
            throw new AssertionError(failure);
        }
    }
}
