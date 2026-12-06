package course.text2sql;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;

public final class Json {
    public static final ObjectMapper M = new ObjectMapper().findAndRegisterModules();

    public static String write(Object value) {
        try { return M.writeValueAsString(value); }
        catch (java.io.IOException exception) { throw new IllegalStateException(exception); }
    }

    public static <T> T read(String text, Class<T> type) {
        try { return M.readValue(text, type); }
        catch (java.io.IOException exception) {
            throw new IllegalArgumentException("invalid structured output", exception);
        }
    }

    public static String resource(String name) {
        try (var input = Json.class.getResourceAsStream("/" + name)) {
            if (input == null) throw new IllegalArgumentException("missing resource: " + name);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (java.io.IOException exception) { throw new IllegalStateException(exception); }
    }
}
