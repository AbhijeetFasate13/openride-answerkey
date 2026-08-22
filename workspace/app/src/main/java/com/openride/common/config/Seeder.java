package com.openride.common.config;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class Seeder implements ApplicationRunner {

  private final JdbcTemplate jdbc;
  private final boolean enabled;

  public Seeder(JdbcTemplate jdbc, @Value("${seed:false}") boolean enabled) {
    this.jdbc = jdbc;
    this.enabled = enabled;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (!enabled) {
      return;
    }
    long t0 = System.currentTimeMillis();

    List<Object[]> users = new ArrayList<>(10_000);
    for (int i = 0; i < 10_000; i++) {
      users.add(
          new Object[] {
            "rider" + i + "@seed.openride",
            "+9170" + String.format("%08d", i),
            "Rider " + i
          });
    }
    jdbc.batchUpdate("INSERT INTO users (email, phone, name) VALUES (?, ?, ?)", users);

    List<Object[]> drivers = new ArrayList<>(2_000);
    List<UUID> driverIds = new ArrayList<>(2_000);
    for (int i = 0; i < 2_000; i++) {
      UUID uid =
          jdbc.queryForObject(
              "SELECT id FROM users WHERE email = ?", UUID.class,
              "rider" + i + "@seed.openride");
      driverIds.add(uid);
      drivers.add(new Object[] {uid, "SEED-LIC-" + i});
    }
    jdbc.batchUpdate("INSERT INTO drivers (id, license_number) VALUES (?, ?)", drivers);

    List<Object[]> vehicles = new ArrayList<>(3_000);
    String[] types = {"BIKE", "AUTO", "CAR"};
    for (int i = 0; i < 3_000; i++) {
      vehicles.add(
          new Object[] {
            driverIds.get(i % 2_000),
            "Make" + (i % 20),
            "Model" + (i % 50),
            "SD-" + String.format("%08d", i),
            types[i % 3]
          });
    }
    jdbc.batchUpdate(
        "INSERT INTO vehicles (driver_id, make, model, plate, type) VALUES (?, ?, ?, ?, ?)",
        vehicles);

    List<Object[]> trips = new ArrayList<>(50_000);
    for (int i = 0; i < 50_000; i++) {
      UUID rider = driverIds.get(i % 2_000);
      String status = (i % 10 == 9) ? "CANCELLED" : "REQUESTED";
      trips.add(
          new Object[] {
            UUID.randomUUID(),
            rider,
            12.0 + (i % 100) * 0.001,
            77.0 + (i % 80) * 0.001,
            12.5 + (i % 90) * 0.001,
            77.5 + (i % 70) * 0.001,
            status
          });
    }
    jdbc.batchUpdate(
        "INSERT INTO trip_requests"
            + " (id, rider_id, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng, status)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?)",
        trips);

    System.out.printf("[seed] done in %d ms%n", System.currentTimeMillis() - t0);
    System.exit(0);
  }
}
