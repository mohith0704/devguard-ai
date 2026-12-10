package dev.devguard.scan;

import java.util.Locale;
import java.util.regex.Pattern;

final class RepositorySlug {
    private static final Pattern INPUT = Pattern.compile(
            "(?:https://github\\.com/)?([a-z0-9](?:[a-z0-9-]{0,37}[a-z0-9])?)/"
                    + "([a-z0-9_.-]{1,100})/?", Pattern.CASE_INSENSITIVE);

    private RepositorySlug() {}

    static String normalize(String input) {
        var match = INPUT.matcher(input == null ? "" : input);
        if (!match.matches() || SecretSignatures.containsSignature(input)
                || match.group(2).equals(".") || match.group(2).equals("..")) {
            throw new ApiError(400, "INVALID_REPOSITORY", "Enter a GitHub repository URL or owner/repo.");
        }
        return (match.group(1) + "/" + match.group(2)).toLowerCase(Locale.ROOT);
    }
}
