package com.featurevisor.sdk;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import java.io.IOException;

/**
 * How an evaluation's error is written as JSON: by its message, as the other SDKs write it,
 * rather than as the exception's every property, its stack included, which a log or a client
 * does not need and which an exception of the application's own may fail to write.
 */
final class EvaluationJson {
    private EvaluationJson() {}

    /** Writes an error as its message, or its class name when it has none. */
    public static final class ErrorWriter extends JsonSerializer<Exception> {
        @Override
        public void serialize(Exception error, JsonGenerator out, SerializerProvider provider) throws IOException {
            String message = error.getMessage();
            out.writeString(message != null ? message : error.getClass().getName());
        }
    }

    /** Reads an error back from its message, or from the object an earlier release wrote. */
    public static final class ErrorReader extends JsonDeserializer<Exception> {
        @Override
        public Exception deserialize(JsonParser in, DeserializationContext context) throws IOException {
            if (in.currentToken() == JsonToken.VALUE_STRING) return new Exception(in.getText());
            JsonNode node = in.readValueAsTree();
            JsonNode message = node == null ? null : node.get("message");
            return new Exception(message != null && message.isTextual() ? message.asText() : null);
        }
    }
}
