package com.openride.user.infra;

import com.openride.user.domain.User;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {

  private static final RowMapper<User> MAPPER =
      (ResultSet rs, int i) ->
          new User(
              UUID.fromString(rs.getString("id")),
              rs.getString("email"),
              rs.getString("phone"),
              rs.getString("name"),
              rs.getObject("created_at", OffsetDateTime.class));

  private final JdbcTemplate jdbc;

  public UserRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public Optional<User> insert(User user) {
    try {
      jdbc.update(
          "INSERT INTO users (email, phone, name) VALUES (?, ?, ?)",
          user.email(),
          user.phone(),
          user.name());
      return findByEmail(user.email());
    } catch (DuplicateKeyException e) {
      return Optional.empty();
    }
  }

  public Optional<User> findById(UUID id) {
    List<User> rows =
        jdbc.query("SELECT id, email, phone, name, created_at FROM users WHERE id = ?", MAPPER, id);
    return rows.stream().findFirst();
  }

  public boolean existsById(UUID id) {
    Boolean exists =
        jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM users WHERE id = ?)", Boolean.class, id);
    return Boolean.TRUE.equals(exists);
  }

  public Optional<User> findByEmail(String email) {
    List<User> rows =
        jdbc.query(
            "SELECT id, email, phone, name, created_at FROM users WHERE email = ?", MAPPER, email);
    return rows.stream().findFirst();
  }
}
