package com.shiyuan.config;

import org.springframework.boot.jackson.JacksonComponent;

import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ser.std.StdSerializer;

/**
 * Writes {@link java.sql.Date} (season start and end) as "yyyy-MM-dd", as Jackson 2 did. Jackson 3 writes it as a UTC
 * timestamp instead, which puts the date a day early on a server east of UTC.
 */
@JacksonComponent
public class SqlDateJson extends StdSerializer<java.sql.Date> {

    public SqlDateJson() {
        super(java.sql.Date.class);
    }

    @Override
    public void serialize(java.sql.Date value, JsonGenerator gen, SerializationContext ctxt) {
        gen.writeString(value.toString());
    }
}
