package com.eyup.kervan.common.config;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.cache.RedisCacheWriter;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FailSafeRedisCacheWriterTest {

    private static final byte[] KEY = {1};
    private static final byte[] VALUE = {2};
    private static final RedisConnectionFailureException DOWN = new RedisConnectionFailureException("down");

    private final RedisCacheWriter redis = mock(RedisCacheWriter.class);
    private final FailSafeRedisCacheWriter writer = new FailSafeRedisCacheWriter(redis);

    @Test
    void failedReadIsACacheMiss() {
        when(redis.get("products", KEY)).thenThrow(DOWN);

        assertThat(writer.get("products", KEY)).isNull();
    }

    @Test
    void failedWritesAndEvictionsAreSwallowed() {
        doThrow(DOWN).when(redis).put("products", KEY, VALUE, Duration.ZERO);
        doThrow(DOWN).when(redis).evict("products", KEY);
        doThrow(DOWN).when(redis).clear("products", KEY);

        assertThatCode(() -> {
            writer.put("products", KEY, VALUE, Duration.ZERO);
            writer.evict("products", KEY);
            writer.clear("products", KEY);
        }).doesNotThrowAnyException();
    }

    @Test
    void workingRedisIsPassedThrough() {
        when(redis.get("products", KEY)).thenReturn(VALUE);

        assertThat(writer.get("products", KEY)).isEqualTo(VALUE);
    }

    @Test
    void programmingErrorsAreNotHidden() {
        when(redis.get("products", KEY)).thenThrow(new IllegalStateException("bug"));

        assertThatThrownBy(() -> writer.get("products", KEY)).isInstanceOf(IllegalStateException.class);
    }
}
