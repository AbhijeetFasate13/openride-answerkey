package com.openride.common.config;

import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration
public class InstrumentationConfig {

  public static final AtomicLong DB_QUERIES = new AtomicLong();

  @Bean
  @Primary
  public JdbcTemplate countingJdbcTemplate(DataSource dataSource) {
    return new JdbcTemplate(dataSource) {
      private void count() {
        DB_QUERIES.incrementAndGet();
      }

      @Override
      public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
        count();
        return super.queryForObject(sql, requiredType, args);
      }

      @Override
      public <T> java.util.List<T> query(String sql, org.springframework.jdbc.core.RowMapper<T> rowMapper, Object... args) {
        count();
        return super.query(sql, rowMapper, args);
      }

      @Override
      public int update(String sql, Object... args) {
        count();
        return super.update(sql, args);
      }

      @Override
      public int[] batchUpdate(String sql, java.util.List<Object[]> batchArgs) {
        count();
        return super.batchUpdate(sql, batchArgs);
      }
    };
  }

  @Bean
  public StringRedisTemplate stringRedisTemplate(RedisConnectionFactory factory) {
    return new StringRedisTemplate(factory);
  }
}
