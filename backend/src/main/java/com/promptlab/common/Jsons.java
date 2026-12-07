package com.promptlab.common;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.postgresql.util.PGobject;

import java.sql.SQLException;

/** Small helpers for moving JSON between Jackson and PostgreSQL jsonb columns. */
public final class Jsons {
    public static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    private Jsons() {}

    public static PGobject json(Object value) { PGobject o = jsonb(value); if (o != null) o.setType("json"); return o; }

    public static PGobject jsonb(Object value) {
        if (value == null) return null;
        try {
            PGobject o = new PGobject();
            o.setType("jsonb");
            o.setValue(value instanceof String s ? s : MAPPER.writeValueAsString(value));
            return o;
        } catch (JsonProcessingException | SQLException e) {
            throw new IllegalArgumentException("Cannot serialise JSON", e);
        }
    }

    public static JsonNode read(String json) {
        if (json == null) return null;
        try {
            return MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Stored JSON is invalid", e);
        }
    }

    public static String write(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }
}
