package ma.cartati.issuer.card.jwe;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadFeature;
import java.io.IOException;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import ma.cartati.issuer.card.service.PanLuhn;

/** Local interoperability fixture. Replace the wire mapping once A and B validate it. */
final class DraftJweCardPayloadDecoder implements JweCardPayloadDecoder {
    private static final JsonFactory JSON = JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
            .build();

    @Override
    public CardData decode(byte[] json) {
        byte[] pan = new byte[16];
        byte[] cvv = new byte[3];
        boolean success = false;
        boolean panPresent = false;
        boolean cvvPresent = false;
        YearMonth expiration = null;
        try (var parser = JSON.createParser(json)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new JweRejectedException();
            }
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String field = parser.currentName();
                if (parser.nextToken() != JsonToken.VALUE_STRING) {
                    throw new JweRejectedException();
                }
                switch (field) {
                    case "pan" -> {
                        digits(parser, pan);
                        panPresent = true;
                    }
                    case "cvv" -> {
                        digits(parser, cvv);
                        cvvPresent = true;
                    }
                    case "expiration" -> {
                        String value = parser.getText();
                        if (!value.matches("[0-9]{4}-[0-9]{2}")) {
                            throw new JweRejectedException();
                        }
                        expiration = YearMonth.parse(value);
                    }
                    default -> throw new JweRejectedException();
                }
            }
            if (parser.currentToken() != JsonToken.END_OBJECT || parser.nextToken() != null
                    || !panPresent || !cvvPresent || expiration == null || !PanLuhn.isValidAscii(pan)) {
                throw new JweRejectedException();
            }
            success = true;
            return new CardData(pan, cvv, expiration);
        } catch (IOException | DateTimeParseException failure) {
            throw new JweRejectedException();
        } finally {
            if (!success) {
                Arrays.fill(pan, (byte) 0);
                Arrays.fill(cvv, (byte) 0);
            }
        }
    }

    private static void digits(JsonParser parser, byte[] result) throws IOException {
        if (parser.getTextLength() != result.length) {
            throw new JweRejectedException();
        }
        char[] chars = parser.getTextCharacters();
        int offset = parser.getTextOffset();
        try {
            for (int i = 0; i < result.length; i++) {
                char digit = chars[offset + i];
                if (digit < '0' || digit > '9') {
                    throw new JweRejectedException();
                }
                result[i] = (byte) digit;
            }
        } finally {
            Arrays.fill(chars, offset, offset + result.length, '\0');
        }
    }
}
