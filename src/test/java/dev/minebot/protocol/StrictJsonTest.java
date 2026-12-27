package dev.minebot.protocol;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.StringReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StrictJsonTest {
    @ParameterizedTest
    @ValueSource(strings = {"\\ud800", "\\uDC00", "\\ud800x\\udc00", "\\uDC00\\uD800"})
    void rejectsUnpairedSurrogatesInNestedNamesAndValues(String malformed) {
        assertAll(
                () -> assertThrows(IOException.class, () -> StrictJson.readObject(
                        new StringReader("{\"rows\":[{\"bad" + malformed + "\":0}]}"))),
                () -> assertThrows(IOException.class, () -> StrictJson.readObject(
                        new StringReader("{\"rows\":[\"bad" + malformed + "\"]}"))));
    }

    @Test void preservesSupplementaryCharactersAndLiteralBackslashEscapes() throws IOException {
        var document = StrictJson.readObject(new StringReader("""
                {"\\uD83D\\uDE80":"🚀", "🚀2":"\\ud83d\\ude80", "\\\\ud800":"\\\\udc00"}
                """));
        assertEquals("🚀", document.get("🚀").getAsString());
        assertEquals("🚀", document.get("🚀2").getAsString());
        assertEquals("\\udc00", document.get("\\ud800").getAsString());
    }
}
