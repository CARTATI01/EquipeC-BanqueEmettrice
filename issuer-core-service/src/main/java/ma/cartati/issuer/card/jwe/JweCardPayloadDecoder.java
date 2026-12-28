package ma.cartati.issuer.card.jwe;

import java.time.YearMonth;
import java.util.Arrays;

interface JweCardPayloadDecoder {
    CardData decode(byte[] json);

    record CardData(byte[] pan, byte[] cvv, YearMonth expiration) implements AutoCloseable {
        @Override
        public void close() {
            Arrays.fill(pan, (byte) 0);
            Arrays.fill(cvv, (byte) 0);
        }

        @Override
        public String toString() { return "CardData[redacted]"; }
    }
}
