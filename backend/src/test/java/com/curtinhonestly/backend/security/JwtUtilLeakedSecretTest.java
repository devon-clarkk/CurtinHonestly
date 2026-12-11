package com.curtinhonestly.backend.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtUtilLeakedSecretTest {

    // The value that was committed to the public git history. Only this test names it;
    // JwtUtil itself keeps a SHA-256 of it.
    private static final String LEAKED = "tG4Mz8q7Rs2Lp9FnXKp7dWsYmYeTb4H3";

    @Test
    void recognisesTheLeakedSecretByItsHash() {
        assertThat(JwtUtil.isLeakedSecret(LEAKED)).isTrue();
        assertThat(JwtUtil.isLeakedSecret("test-secret-that-is-long-enough-for-hs256-keys")).isFalse();
        assertThat(JwtUtil.isLeakedSecret(null)).isFalse();
    }

    @Test
    void prodProfileRefusesToStartWithTheLeakedSecret() {
        assertThatThrownBy(() -> new JwtUtil(LEAKED, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("public git history");
    }

    @Test
    void otherProfilesOnlyWarnSoLocalSetupsKeepWorking() {
        JwtUtil util = new JwtUtil(LEAKED, false);
        assertThat(util.extractUsername(util.generateToken("a@b.c"))).isEqualTo("a@b.c");
    }

    @Test
    void prodProfileStartsWithAFreshSecret() {
        JwtUtil util = new JwtUtil("a-fresh-secret-that-is-long-enough-for-hs256", true);
        assertThat(util.extractUsername(util.generateToken("a@b.c"))).isEqualTo("a@b.c");
    }
}
