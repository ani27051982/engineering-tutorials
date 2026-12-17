package regression.datastructures;

import com.fasterxml.jackson.databind.JsonNode;
import datastructures.string.StringFunctions;
import datastructures.string.TextBuilder;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Replays {@code datastructures/string.json}: the {@code builder} scripts against
 * {@link TextBuilder} and every function key against {@link StringFunctions}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class StringFixturesTest {

    @TestFactory
    Stream<DynamicTest> builderScripts() {
        return DsFixtureScripts.scripts("string", "builder", args -> {
            TextBuilder b = new TextBuilder();
            return Map.of(
                    "append", op -> { b.append(op.get(1).asText()); return null; },
                    "insert", op -> { b.insert(op.get(1).asInt(), op.get(2).asText()); return null; },
                    "delete", op -> { b.delete(op.get(1).asInt(), op.get(2).asInt()); return null; },
                    "char_at", op -> String.valueOf(b.charAt(op.get(1).asInt())),
                    "reverse", op -> { b.reverse(); return null; },
                    "clear", op -> { b.clear(); return null; },
                    "length", op -> b.length(),
                    "capacity", op -> b.capacity(),
                    "to_string", op -> b.toString());
        });
    }

    @TestFactory
    Stream<DynamicTest> reverseWords() {
        return functionCases("reverse_words", c -> StringFunctions.reverseWords(c.get("s").asText()));
    }

    @TestFactory
    Stream<DynamicTest> isAnagram() {
        return functionCases("is_anagram", c -> StringFunctions.isAnagram(c.get("a").asText(), c.get("b").asText()));
    }

    @TestFactory
    Stream<DynamicTest> rleEncode() {
        return functionCases("rle_encode", c -> StringFunctions.rleEncode(c.get("s").asText()));
    }

    @TestFactory
    Stream<DynamicTest> rleDecode() {
        return functionCases("rle_decode", c -> StringFunctions.rleDecode(c.get("s").asText()));
    }

    @TestFactory
    Stream<DynamicTest> longestCommonPrefix() {
        return functionCases("longest_common_prefix",
                c -> StringFunctions.longestCommonPrefix(DsFixtureScripts.strings(c.get("strings"))));
    }

    private static Stream<DynamicTest> functionCases(String key, Function<JsonNode, Object> call) {
        return DsFixtureScripts.cases("string", key).map(c -> DynamicTest.dynamicTest(
                "string." + key + ": " + c,
                () -> Fixtures.assertJsonEquals(c.get("expected"),
                        DsFixtureScripts.outcome(() -> call.apply(c)), key + " " + c)));
    }
}
