package ma.cartati.issuer.card.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.crypto.SecretKey;
import ma.cartati.issuer.card.security.PanCryptography.KeyMaterial;
import org.springframework.jdbc.core.JdbcTemplate;

final class ManifestPanKeys implements KeyMaterial, VerifiedPanHmacKeys {

    private static final Pattern ENVIRONMENT = Pattern.compile("[a-z][a-z0-9-]{0,31}");
    private static final Pattern ENTRY = Pattern.compile("(aes|hmac|cvv) [0-9a-f-]{36} [0-9a-f]{64}");
    private static final int MAX_MANIFEST_BYTES = 65536;

    private final JdbcTemplate jdbc;
    private final PanKeyFiles files;
    private final String environment;
    private final Map<UUID, Binding> bindings;

    ManifestPanKeys(JdbcTemplate jdbc, Path directory, String trustKey, String environment, UUID generation) {
        this.jdbc = jdbc;
        this.files = new PanKeyFiles(directory);
        this.environment = environment;
        try {
            if (!ENVIRONMENT.matcher(environment).matches()) {
                throw unavailable();
            }
            byte[] manifest = readBounded(directory.resolve("manifest.txt"), MAX_MANIFEST_BYTES);
            byte[] signature = readBounded(directory.resolve("manifest.sig"), 64);
            if (signature.length != 64 || trustKey.length() > 128) {
                throw unavailable();
            }
            var publicKey = KeyFactory.getInstance("Ed25519").generatePublic(
                    new X509EncodedKeySpec(Base64.getDecoder().decode(trustKey)));
            var verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(publicKey);
            verifier.update(manifest);
            if (!verifier.verify(signature)) {
                throw unavailable();
            }
            bindings = parse(manifest, environment, generation);
        } catch (IOException | GeneralSecurityException | IllegalArgumentException | SecurityException failure) {
            throw unavailable();
        }
    }

    private static byte[] readBounded(Path path, int limit) throws IOException {
        if (!Files.isRegularFile(path)) {
            throw unavailable();
        }
        try (var input = Files.newInputStream(path)) {
            byte[] content = input.readNBytes(limit + 1);
            if (content.length > limit) {
                throw unavailable();
            }
            return content;
        }
    }

    private static Map<UUID, Binding> parse(byte[] manifest, String environment, UUID generation) {
        String[] lines = new String(manifest, StandardCharsets.US_ASCII).split("\\n", -1);
        if (lines.length < 5 || !"CARTATI PAN KEYS 1".equals(lines[0])
                || !("environment " + environment).equals(lines[1])
                || !("generation " + generation).equals(lines[2]) || !lines[lines.length - 1].isEmpty()) {
            throw unavailable();
        }
        var entries = new HashMap<UUID, Binding>();
        for (int index = 3; index < lines.length - 1; index++) {
            if (!ENTRY.matcher(lines[index]).matches()) {
                throw unavailable();
            }
            String[] fields = lines[index].split(" ");
            UUID uuid = UUID.fromString(fields[1]);
            if (!uuid.toString().equals(fields[1]) || entries.putIfAbsent(uuid,
                    new Binding(fields[0], HexFormat.of().parseHex(fields[2]))) != null) {
                throw unavailable();
            }
        }
        return Map.copyOf(entries);
    }

    @Override
    public byte[] read(UUID version, String usage) {
        byte[] material = null;
        try {
            var binding = bindings.get(version);
            if (binding == null || !binding.usage().equals(usage)) {
                throw unavailable();
            }
            material = files.read(version, usage);
            if (!MessageDigest.isEqual(binding.control(), control(material, environment, usage, version))
                    || !Boolean.TRUE.equals(jdbc.queryForObject(
                            "SELECT public.matches_pan_key_binding(?, ?, ?, ?)", Boolean.class,
                            version, environment, usage, binding.control()))) {
                throw unavailable();
            }
            if ("cvv".equals(usage)) {
                for (var entry : bindings.entrySet()) {
                    var other = entry.getValue();
                    if (!entry.getKey().equals(version) && MessageDigest.isEqual(other.control(),
                            control(material, environment, other.usage(), entry.getKey()))) {
                        throw unavailable();
                    }
                }
            }
            byte[] verified = material;
            material = null;
            return verified;
        } catch (RuntimeException failure) {
            throw unavailable();
        } finally {
            if (material != null) {
                Arrays.fill(material, (byte) 0);
            }
        }
    }

    @Override
    public Optional<SecretKey> findVerified(UUID version) {
        byte[] material = read(version, "hmac");
        try {
            return Optional.of(PanKeyFiles.key(material, "HmacSHA256"));
        } finally {
            Arrays.fill(material, (byte) 0);
        }
    }

    void verifyAes(UUID version) {
        Arrays.fill(read(version, "aes"), (byte) 0);
    }

    static byte[] control(byte[] material, String environment, String usage, UUID version) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            String context = "CARTATI/PAN/KEY-BINDING/1\n" + environment + "\n" + usage + "\n" + version + "\n";
            digest.update(context.getBytes(StandardCharsets.US_ASCII));
            return digest.digest(material);
        } catch (GeneralSecurityException failure) {
            throw unavailable();
        }
    }

    private static IllegalStateException unavailable() {
        return new IllegalStateException("Card key verification unavailable");
    }

    private record Binding(String usage, byte[] control) {}
}
