package com.ruoyi.aws.dto;

import com.fasterxml.jackson.annotation.JacksonAnnotationsInside;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.io.IOException;
import java.lang.annotation.*;

@Target({ElementType.RECORD_COMPONENT, ElementType.PARAMETER, ElementType.FIELD, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@JacksonAnnotationsInside
@JsonDeserialize(using = MetadataId.Reader.class)
public @interface MetadataId {
    class Reader extends JsonDeserializer<Long> {
        @Override
        public Long deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Long.class,"Expected a positive integer ID");
            }
            long id = parser.getLongValue();
            if (id < 1) return context.reportInputMismatch(Long.class,"Expected a positive integer ID");
            return id;
        }

        @Override
        public Long getNullValue(DeserializationContext context) throws JsonMappingException {
            return context.reportInputMismatch(Long.class,"Expected a positive integer ID");
        }

        @Override
        public Long getAbsentValue(DeserializationContext context) { return null; }
    }
}
