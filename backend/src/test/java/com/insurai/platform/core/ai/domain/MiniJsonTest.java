package com.insurai.platform.core.ai.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class MiniJsonTest {

    @Test
    @DisplayName("parses objects, arrays, strings, numbers, booleans and null")
    void parsesEverything() {
        Map<String, Object> m = MiniJson.parseObject("{\"a\":[1,2.50,true,null,\"x\"],\"b\":{\"c\":-3e2}}");
        assertEquals(java.util.Arrays.asList(new BigDecimal("1"), new BigDecimal("2.50"), true, null, "x"), m.get("a"));
        assertEquals(new BigDecimal("-3e2"), ((Map<?, ?>) m.get("b")).get("c"));
    }

    @Test
    @DisplayName("decodes escapes and unicode, including surrogate pairs")
    void decodesEscapes() {
        assertEquals("a\"b\\c/\n\t\u20B9\uD83D\uDE00",
                MiniJson.parse("\"a\\\"b\\\\c\\/\\n\\t\\u20b9\\ud83d\\ude00\""));
    }

    @Test
    @DisplayName("a later duplicate key wins, as in most JSON parsers")
    void duplicateKeys() {
        assertEquals(new BigDecimal("2"), MiniJson.parseObject("{\"a\":1,\"a\":2}").get("a"));
    }

    @Test
    @DisplayName("rejects everything that is not strictly valid JSON")
    void rejectsInvalid() {
        for (String bad : new String[] {"", "   ", "{", "[1,]", "{\"a\":1,}", "{'a':1}", "{\"a\":NaN}", "[Infinity]",
                "01", "1.", ".5", "+1", "{\"a\":1}{\"b\":2}", "{\"a\":1} trailing", "\"unterminated", "\"bad\\q\"",
                "\"\\u12\"", "{\"a\" 1}", "{1:2}", "// c\n{}", "{\"a\":tru}", "[1 2]"}) {
            assertThrows(MiniJson.JsonException.class, () -> MiniJson.parse(bad), "should reject: " + bad);
        }
    }

    @Test
    @DisplayName("rejects raw control characters inside strings")
    void rejectsControlCharacters() {
        assertThrows(MiniJson.JsonException.class, () -> MiniJson.parse("\"a\nb\""));
    }

    @Test
    @DisplayName("limits nesting depth and input size so hostile output cannot exhaust the stack or memory")
    void limits() {
        String deep = "[".repeat(MiniJson.MAX_DEPTH + 5) + "]".repeat(MiniJson.MAX_DEPTH + 5);
        assertThrows(MiniJson.JsonException.class, () -> MiniJson.parse(deep));
        assertThrows(MiniJson.JsonException.class, () -> MiniJson.parse("\"" + "a".repeat(MiniJson.MAX_CHARS) + "\""));
    }

    @Test
    @DisplayName("parseObject insists on an object")
    void parseObjectInsistsOnObject() {
        assertThrows(MiniJson.JsonException.class, () -> MiniJson.parseObject("[1]"));
    }

    @Test
    @DisplayName("extracts the JSON object from fenced, chatty or trailing-prose replies")
    void extractsObject() {
        assertEquals("{\"a\":1}", JsonText.firstObject("```json\n{\"a\":1}\n```").get());
        assertEquals("{\"a\":1}", JsonText.firstObject("Sure! Here you go:\n{\"a\":1}\nHope that helps.").get());
        assertEquals("{\"a\":{\"b\":\"}\"}}", JsonText.firstObject("x {\"a\":{\"b\":\"}\"}} y").get());
        assertEquals("{\"a\":\"\\\"}\"}", JsonText.firstObject("{\"a\":\"\\\"}\"}").get());
        assertTrue(JsonText.firstObject("no json here").isEmpty());
        assertTrue(JsonText.firstObject("{\"never\":\"closed\"").isEmpty());
        assertTrue(JsonText.firstObject(null).isEmpty());
    }
}
