package com.santhula.rms.printing.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.ArrayList;
import java.util.List;

/**
 * The structured receipt the print agent renders to ESC/POS (contract ReceiptDocument, m1.3-scope.md section 3.9). The
 * server decides the layout; the agent only draws it in the printer's text mode. {@code width} is the number of
 * characters per line (48 for 80 mm paper, font A).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ReceiptDocument(int version, int width, List<Element> elements) {

    public static final int WIDTH_80MM = 48;

    /** One element; which fields are used depends on {@code type} (TEXT, COLUMNS, RULE, FEED, CUT, DRAWER_KICK). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Element(String type, String text, String left, String right, String align, Boolean bold, Boolean large,
                          @JsonProperty("char") String ruleChar, Integer lines) {
    }

    public static Builder builder(int width) {
        return new Builder(width);
    }

    /** Builds a document element by element. */
    public static final class Builder {
        private final int width;
        private final List<Element> elements = new ArrayList<>();

        private Builder(int width) {
            this.width = width;
        }

        public Builder text(String text) {
            return text(text, "LEFT", false, false);
        }

        public Builder center(String text) {
            return text(text, "CENTER", false, false);
        }

        public Builder text(String text, String align, boolean bold, boolean large) {
            elements.add(new Element("TEXT", text == null ? "" : text, null, null, align, bold ? Boolean.TRUE : null,
                    large ? Boolean.TRUE : null, null, null));
            return this;
        }

        public Builder columns(String left, String right) {
            return columns(left, right, false);
        }

        public Builder columns(String left, String right, boolean bold) {
            elements.add(new Element("COLUMNS", null, left == null ? "" : left, right == null ? "" : right, null,
                    bold ? Boolean.TRUE : null, null, null, null));
            return this;
        }

        public Builder rule() {
            return rule("-");
        }

        public Builder rule(String ch) {
            elements.add(new Element("RULE", null, null, null, null, null, null, ch, null));
            return this;
        }

        public Builder feed(int lines) {
            elements.add(new Element("FEED", null, null, null, null, null, null, null, lines));
            return this;
        }

        public Builder cut() {
            elements.add(new Element("CUT", null, null, null, null, null, null, null, null));
            return this;
        }

        public Builder drawerKick() {
            elements.add(new Element("DRAWER_KICK", null, null, null, null, null, null, null, null));
            return this;
        }

        public ReceiptDocument build() {
            return new ReceiptDocument(1, width, List.copyOf(elements));
        }
    }
}
