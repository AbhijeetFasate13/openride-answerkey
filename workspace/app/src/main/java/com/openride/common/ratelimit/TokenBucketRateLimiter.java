package com.openride.common.ratelimit;

import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

@Component
public class TokenBucketRateLimiter {

  public record Decision(boolean allowed, long remaining, long resetSeconds) {}

  private static final String LUA = """
      local key = KEYS[1]
      local capacity = tonumber(ARGV[1])
      local refill = tonumber(ARGV[2])
      local now_ms = tonumber(ARGV[3])
      local state = redis.call('HMGET', key, 'tokens', 'ts')
      local tokens = tonumber(state[1])
      local ts = tonumber(state[2])
      if tokens == nil or ts == nil then
        tokens = capacity
        ts = now_ms
      end
      if tokens < capacity then
        tokens = math.min(capacity, tokens + ((now_ms - ts) / 1000.0) * refill)
      end
      local allowed = 0
      if tokens >= 1 then
        tokens = tokens - 1
        allowed = 1
      end
      redis.call('HSET', key, 'tokens', tostring(tokens), 'ts', tostring(now_ms))
      local ttl_ms = math.max(math.ceil((capacity / refill) * 2 * 1000), 60000)
      redis.call('PEXPIRE', key, ttl_ms)
      local reset_s = 0
      if allowed == 0 then
        reset_s = math.ceil((1 - tokens) / refill)
      else
        reset_s = math.ceil((capacity - tokens) / refill)
      end
      return {tostring(allowed), tostring(math.floor(tokens)), tostring(reset_s)}
      """;

  private final StringRedisTemplate redis;
  private final RedisScript<List> script =
      RedisScript.of(LUA, List.class);
  private final long capacity;
  private final long refillPerSecond;

  public TokenBucketRateLimiter(
      StringRedisTemplate redis,
      @Value("${ratelimit.capacity:50}") long capacity,
      @Value("${ratelimit.refill-per-second:25}") long refillPerSecond) {
    this.redis = redis;
    this.capacity = capacity;
    this.refillPerSecond = refillPerSecond;
  }

  @SuppressWarnings("unchecked")
  public long capacity() {
    return capacity;
  }

  public Decision consume(String clientId) {
    try {
      List<String> result =
          redis.execute(
              script, List.of("ratelimit:" + clientId),
              String.valueOf(capacity), String.valueOf(refillPerSecond),
              String.valueOf(Instant.now().toEpochMilli()));
      return new Decision(
          "1".equals(result.get(0)),
          Long.parseLong(result.get(1)),
          Long.parseLong(result.get(2)));
    } catch (RuntimeException e) {
      org.slf4j.LoggerFactory.getLogger(TokenBucketRateLimiter.class)
          .warn("rate limiter failing open: {}", e.toString());
      return new Decision(true, capacity, 0);
    }
  }
}
