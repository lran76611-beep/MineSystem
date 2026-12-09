package com.minesystem.client.ui;

import com.minesystem.persona.Persona;

import java.util.Comparator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Display-only projection; authored examples and saved relationship evidence remain untouched. */
public final class PublicPersonaText {
    private PublicPersonaText() { }

    public static String name(Persona persona) {
        if (persona == null) return "";
        if (persona.codename != null && !persona.codename.isBlank()) return persona.codename;
        return persona.name == null || persona.name.isBlank() ? "" : persona.name;
    }

    /** Both private spellings must be withheld, including overlapping and regex-shaped names. */
    public static String redact(String text, Persona persona) {
        if (text == null) return "";
        if (persona == null) return "";
        String alternatives = Stream.of(persona.realName, persona.realNameKana)
                .filter(value -> value != null && !value.isBlank()).distinct()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .map(Pattern::quote).collect(java.util.stream.Collectors.joining("|"));
        if (alternatives.isEmpty()) return text;
        return Pattern.compile(alternatives, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                .matcher(text).replaceAll(Matcher.quoteReplacement("[private name]"));
    }

    public static String example(String text, Persona persona) {
        return redact(ExpressionTagStream.expressionOf(text) == null ? text
                : ExpressionTagStream.stripLeadingTag(text), persona);
    }
}
