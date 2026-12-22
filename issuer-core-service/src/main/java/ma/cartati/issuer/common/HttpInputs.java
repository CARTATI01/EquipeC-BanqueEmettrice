package ma.cartati.issuer.common;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import java.util.regex.Pattern;

public final class HttpInputs {
    public static final String UUID_FORMAT = "[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}";
    private static final Pattern UUID_PATTERN = Pattern.compile(UUID_FORMAT);
    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    private HttpInputs() {
    }

    public static UUID uuid(String value) {
        if (value == null || !UUID_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid UUID");
        }
        return UUID.fromString(value);
    }

    public static String idempotencyKey(HttpServletRequest request, String key) {
        var values = request.getHeaders(IDEMPOTENCY_KEY);
        if (!values.hasMoreElements() || !key.equals(values.nextElement()) || values.hasMoreElements()
                || key.length() < 16 || key.length() > 128) {
            throw new IllegalArgumentException("Invalid Idempotency-Key");
        }
        return key;
    }
}
