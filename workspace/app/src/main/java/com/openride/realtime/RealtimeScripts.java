package com.openride.realtime;

public final class RealtimeScripts {

  private RealtimeScripts() {}

  /**
   * Atomic monotonic-ts location write.
   * KEYS[1] = pos hash key (pos:&lt;driverId&gt;)
   * ARGV[1]=ts(ms) ARGV[2]=lat ARGV[3]=lng
   * ARGV[4]=vehicle type ('' = leave unchanged) ARGV[5]=availability flag ('' =
   * leave unchanged) ARGV[6]=ttl seconds
   * Returns 1 if accepted, 0 if ts is not newer than the stored one.
   */
  public static final String LOCATION_WRITE = """
      local cur = redis.call('HGET', KEYS[1], 'ts')
      if cur and tonumber(ARGV[1]) <= tonumber(cur) then return 0 end
      redis.call('HSET', KEYS[1], 'ts', ARGV[1], 'lat', ARGV[2], 'lng', ARGV[3])
      if ARGV[4] ~= '' then redis.call('HSET', KEYS[1], 'type', ARGV[4]) end
      if ARGV[5] ~= '' then redis.call('HSET', KEYS[1], 'avail', ARGV[5]) end
      redis.call('GEOADD', 'drivers:geo', tonumber(ARGV[3]), tonumber(ARGV[2]), ARGV[7])
      redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[6]))
      return 1
      """;
}
