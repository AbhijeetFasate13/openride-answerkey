package com.openride.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.openride.common.readiness.DatabaseReadiness;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

class ReadinessUnitTest {

  @Test
  void reportsUpWhenDatabaseAnswersOne() {
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    when(jdbc.queryForObject("SELECT 1", Integer.class)).thenReturn(1);
    assertThat(new DatabaseReadiness(jdbc).isUp()).isTrue();
  }

  @Test
  void reportsDownWhenDatabaseThrows() {
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    when(jdbc.queryForObject("SELECT 1", Integer.class))
        .thenThrow(new DataAccessResourceFailureException("connection refused"));
    assertThat(new DatabaseReadiness(jdbc).isUp()).isFalse();
  }

  @Test
  void reportsDownOnNullAnswer() {
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    when(jdbc.queryForObject("SELECT 1", Integer.class)).thenReturn(null);
    assertThat(new DatabaseReadiness(jdbc).isUp()).isFalse();
  }
}
