package ma.cartati.issuer.card.jwe;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadFeature;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.util.Arrays;
import ma.cartati.issuer.card.service.PanLuhn;

/** A v1.5.0 payload with the proposed integer year, pending confirmation. */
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
        int month = 0;
        int year = 0;
        try (var reader = new InputStreamReader(new ByteArrayInputStream(json), StandardCharsets.UTF_8.newDecoder());
                var parser = JSON.createParser(reader)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new JweRejectedException();
            }
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String field = parser.currentName();
                parser.nextToken();
                switch (field) {
                    case "pan" -> {
                        digits(parser, pan);
                        panPresent = true;
                    }
                    case "cvv" -> {
                        digits(parser, cvv);
                        cvvPresent = true;
                    }
                    case "expiryMonth" -> month = integer(parser, 1, 12);
                    case "expiryYear" -> year = integer(parser, 1000, 9999);
                    default -> throw new JweRejectedException();
                }
            }
            if (parser.currentToken() != JsonToken.END_OBJECT || parser.nextToken() != null
                    || !panPresent || !cvvPresent || month == 0 || year == 0 || !PanLuhn.isValidAscii(pan)) {
                throw new JweRejectedException();
            }
            success = true;
            return new CardData(pan, cvv, YearMonth.of(year, month));
        } catch (IOException failure) {
            throw new JweRejectedException();
        } finally {
            if (!success) {
                Arrays.fill(pan, (byte) 0);
                Arrays.fill(cvv, (byte) 0);
            }
        }
    }

    private static int integer(JsonParser parser, int min, int max) throws IOException {
        if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT) {
            throw new JweRejectedException();
        }
        int value = parser.getIntValue();
        if (value < min || value > max) {
            throw new JweRejectedException();
        }
        return value;
    }

    private static void digits(JsonParser parser, byte[] result) throws IOException {
        if (parser.currentToken() != JsonToken.VALUE_STRING || parser.getTextLength() != result.length) {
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
