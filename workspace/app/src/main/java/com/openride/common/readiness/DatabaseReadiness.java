package com.openride.common.readiness;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class DatabaseReadiness {

  private final JdbcTemplate jdbc;

  public DatabaseReadiness(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public boolean isUp() {
    try {
      Integer one = jdbc.queryForObject("SELECT 1", Integer.class);
      return one != null && one == 1;
    } catch (RuntimeException e) {
      return false;
    }
  }
}
