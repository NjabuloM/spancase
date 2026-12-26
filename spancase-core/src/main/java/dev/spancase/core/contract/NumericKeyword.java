package dev.spancase.core.contract;

import static com.networknt.schema.keyword.KeywordType.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaContext;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.dialect.Dialect;
import com.networknt.schema.dialect.Dialects;
import com.networknt.schema.keyword.Keyword;
import com.networknt.schema.keyword.KeywordType;
import com.networknt.schema.keyword.KeywordValidator;
import com.networknt.schema.keyword.MultipleOfValidator;
import java.math.BigDecimal;
import java.util.EnumSet;

/** Numeric safeguards for networknt 2.0.8, applied only where the dialect sees a schema keyword. */
record NumericKeyword(KeywordType keyword) implements Keyword {
    static final Dialect DIALECT = buildDialect();

    private static Dialect buildDialect() {
        var builder = Dialect.builder(Dialects.getDraft202012());
        for (var type :
                EnumSet.of(
                        MULTIPLE_OF,
                        MIN_LENGTH,
                        MAX_LENGTH,
                        MIN_ITEMS,
                        MAX_ITEMS,
                        MIN_PROPERTIES,
                        MAX_PROPERTIES,
                        MIN_CONTAINS,
                        MAX_CONTAINS)) builder.keyword(new NumericKeyword(type));
        return builder.build();
    }

    @Override
    public String getValue() {
        return keyword.getValue();
    }

    @Override
    public KeywordValidator newValidator(
            SchemaLocation location, JsonNode value, Schema parent, SchemaContext context) {
        if (keyword == MULTIPLE_OF) {
            // The default validator rounds integer nodes through double for both operands.
            // Leave the nodes intact for integer type checks and other keywords.
            return new MultipleOfValidator(location, value, parent, context) {
                @Override
                protected BigDecimal getDivisor(JsonNode node) {
                    return node.decimalValue();
                }

                @Override
                protected BigDecimal getDividend(JsonNode node) {
                    return node.isNumber() ? node.decimalValue() : null;
                }
            };
        }
        // These validators narrow sizes to int. The meta-schema already requires non-negative
        // integers.
        if (!value.canConvertToInt()) throw new IllegalArgumentException("Unsupported schema size");
        return keyword.newValidator(location, value, parent, context);
    }
}
