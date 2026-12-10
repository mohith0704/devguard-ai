package dev.devguard.scan;

import java.util.List;
import java.util.regex.Pattern;

final class SecretSignatures {
    record Signature(String rule, Pattern pattern) {
        Signature(String rule, String regex) {
            this(rule, Pattern.compile(regex));
        }

        boolean matches(CharSequence text) {
            return pattern.matcher(text).find();
        }
    }

    static final List<Signature> SUPPORTED = List.of(
            new Signature("GITHUB_TOKEN", "(?:gh[pousr]_[a-zA-Z0-9]{36,255}|github_pat_[a-zA-Z0-9_]{22,255})"),
            new Signature("AWS_ACCESS_KEY_ID", "(?:AKIA|ASIA)[A-Z0-9]{16}"),
            new Signature("PRIVATE_KEY_MARKER", "-----BEGIN (?:[A-Z0-9]{1,20} ){0,3}PRIVATE KEY-----"));

    private SecretSignatures() {}

    static boolean containsSignature(String text) {
        return SUPPORTED.stream().anyMatch(signature -> signature.matches(text));
    }

    static String safePath(String path) {
        // Publish only conventional, reasonably short paths. Locations outside this set retain counts and line numbers.
        if (path.length() > 256 || !path.matches("[a-zA-Z0-9._/-]+")
                || path.startsWith("/") || path.endsWith("/") || path.contains("//")
                || containsSignature(path)) {
            return null;
        }
        for (String part : path.split("/")) {
            if (part.equals(".") || part.equals("..") || part.length() > 48
                    || part.matches("[A-Za-z0-9_-]{32,}(?:\\..*)?")) {
                return null;
            }
        }
        return path;
    }
}
