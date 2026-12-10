package dev.devguard.scan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RepositorySlugTest {
    @ParameterizedTest
    @ValueSource(strings = {"Owner/Repo", "https://GitHub.com/Owner/Repo", "https://github.com/Owner/Repo/"})
    void normalizesSupportedIdentifiers(String input) {
        assertThat(RepositorySlug.normalize(input)).isEqualTo("owner/repo");
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://github.com/a/b", "https://github.com.evil.test/a/b",
        "https://github.com@evil.test/a/b", "https://evil.test@github.com/a/b",
        "https://github.com:443/a/b", "a/..", "a/%2e%2e", "a/b/c", "a/b?x", "a/b#x",
        "https://github.com/a%2Fb/c", "https://github.com//a/b", "a/b\n", "a\\b"})
    void rejectsAmbiguousAndUnsupportedIdentifiers(String input) {
        assertThatThrownBy(() -> RepositorySlug.normalize(input))
                .isInstanceOfSatisfying(ApiError.class, error -> assertThat(error.code).isEqualTo("INVALID_REPOSITORY"));
    }
}
