package net.notesync;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.FormatStyle;
import java.time.format.ResolverStyle;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class RecordingDates {
    private static final Pattern EMBEDDED = Pattern.compile("(?<!\\d)(\\d{14})(?!\\d)");
    private static final DateTimeFormatter STORED =
            DateTimeFormatter.ofPattern("uuuuMMddHHmmss", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);

    static String display(String originalName, Locale locale) {
        if (originalName == null) return "";
        Matcher timestamp = EMBEDDED.matcher(originalName);
        while (timestamp.find()) {
            try {
                LocalDateTime date = LocalDateTime.parse(timestamp.group(1), STORED);
                if (date.getYear() < 2000 || date.getYear() > 2100) continue;
                return date.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                        .withLocale(locale));
            } catch (DateTimeParseException ignored) { }
        }
        return "";
    }
}
