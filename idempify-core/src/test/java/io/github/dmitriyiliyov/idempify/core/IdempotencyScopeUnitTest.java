package io.github.dmitriyiliyov.idempify.core;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

class IdempotencyScopeUnitTest {

    @AfterEach
    void tearDown() {
        IdempotencyScope.deactivate();
    }

    @Test
    @DisplayName("UT isActive() when the scope was never activated should answer false")
    void isActive_whenScopeWasNeverActivated_shouldAnswerFalse() {
        assertThat(IdempotencyScope.isActive()).isFalse();
    }

    @Test
    @DisplayName("UT deactivate() after activate() should leave the thread outside the scope")
    void deactivate_afterActivate_shouldLeaveThreadOutsideScope() {
        // given
        IdempotencyScope.activate();

        // when
        IdempotencyScope.deactivate();

        // then
        assertThat(IdempotencyScope.isActive()).isFalse();
    }

    @Test
    @DisplayName("UT activate() should not be seen from another thread")
    void activate_shouldNotBeSeenFromAnotherThread() throws InterruptedException {
        // given
        AtomicBoolean seenFromOtherThread = new AtomicBoolean(true);
        Thread other = new Thread(() -> seenFromOtherThread.set(IdempotencyScope.isActive()));

        // when
        IdempotencyScope.activate();
        other.start();
        other.join();

        // then
        assertThat(IdempotencyScope.isActive()).isTrue();
        assertThat(seenFromOtherThread).isFalse();
    }
}
