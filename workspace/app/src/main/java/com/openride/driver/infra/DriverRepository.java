package com.openride.driver.infra;

import com.openride.common.problems.ConflictException;
import com.openride.driver.api.DriverDetailResponse;
import com.openride.driver.api.VehicleResponse;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DriverRepository {

  private final JdbcTemplate jdbc;

  public DriverRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public void insertDriver(UUID userId, String licenseNumber) {
    try {
      jdbc.update(
          "INSERT INTO drivers (id, license_number) VALUES (?, ?)", userId, licenseNumber);
    } catch (DuplicateKeyException e) {
      throw new ConflictException("license number already registered");
    }
  }

  public boolean existsById(UUID id) {
    Boolean exists =
        jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM drivers WHERE id = ?)", Boolean.class, id);
    return Boolean.TRUE.equals(exists);
  }

  public Optional<VehicleResponse> insertVehicle(UUID driverId, VehicleResponse vehicle) {
    try {
      UUID id = UUID.randomUUID();
      jdbc.update(
          "INSERT INTO vehicles (id, driver_id, make, model, plate, type) VALUES (?, ?, ?, ?, ?, ?)",
          id,
          driverId,
          vehicle.make(),
          vehicle.model(),
          vehicle.plate(),
          vehicle.type());
      return Optional.of(
          new VehicleResponse(id, vehicle.make(), vehicle.model(), vehicle.plate(), vehicle.type()));
    } catch (DuplicateKeyException e) {
      return Optional.empty();
    }
  }

  public Optional<DriverDetailResponse> findByIdWithVehicles(UUID driverId) {
    List<Object[]> rows =
        jdbc.query(
            """
            SELECT d.id, d.license_number, d.rating, d.status,
                   v.id AS vehicle_id, v.make, v.model, v.plate, v.type AS vehicle_type
              FROM drivers d
              LEFT JOIN vehicles v ON v.driver_id = d.id
             WHERE d.id = ?
            """,
            (rs, i) ->
                new Object[] {
                  UUID.fromString(rs.getString("id")),
                  rs.getString("license_number"),
                  rs.getBigDecimal("rating").doubleValue(),
                  rs.getString("status"),
                  rs.getString("vehicle_id") == null ? null : UUID.fromString(rs.getString("vehicle_id")),
                  rs.getString("make"),
                  rs.getString("model"),
                  rs.getString("plate"),
                  rs.getString("vehicle_type")
                },
            driverId);

    if (rows.isEmpty()) {
      return Optional.empty();
    }

    Object[] head = rows.get(0);
    List<VehicleResponse> vehicles =
        rows.stream()
            .filter(r -> r[4] != null)
            .map(
                r ->
                    new VehicleResponse(
                        (UUID) r[4], (String) r[5], (String) r[6], (String) r[7], (String) r[8]))
            .toList();

    return Optional.of(
        new DriverDetailResponse(
            (UUID) head[0], (String) head[1], (Double) head[2], (String) head[3], vehicles));
  }
}
