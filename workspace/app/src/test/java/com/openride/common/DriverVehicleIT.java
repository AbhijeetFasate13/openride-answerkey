package com.openride.common;

import static com.openride.common.UserFlowIT.Json.read;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class DriverVehicleIT extends AbstractIntegrationTest {

  private String registerDriver() {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    String body =
        "{\"email\":\"driver-" + suffix + "@example.com\",\"phone\":\"+918" + suffix
            .replaceAll("\\D", "0") + "000000\",\"name\":\"Driver "
            + suffix + "\",\"licenseNumber\":\"LIC-" + suffix + "\"}";
    ResponseEntity<String> res =
        rest.postForEntity("/api/v1/drivers", jsonEntity(body), String.class);
    assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    return res.getHeaders().getLocation().toString();
  }

  @Test
  void registerAddVehicleGetNestedDuplicatePlateConflict() {
    String location = registerDriver();
    UUID driverId = UUID.fromString(location.substring(location.lastIndexOf('/') + 1));

    ResponseEntity<String> vehicleRes =
        rest.postForEntity(
            "/api/v1/drivers/" + driverId + "/vehicles",
            jsonEntity(
                "{\"make\":\"Honda\",\"model\":\"Activa\",\"plate\":\"KA-01-"
                    + UUID.randomUUID().toString().substring(0, 4).toUpperCase()
                    + "\",\"type\":\"BIKE\"}"),
            String.class);
    assertThat(vehicleRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);

    ResponseEntity<String> detail = rest.getForEntity(location, String.class);
    assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat((java.util.List<?>) read(detail.getBody(), "$.vehicles")).hasSize(1);

    ResponseEntity<String> badType =
        rest.postForEntity(
            "/api/v1/drivers/" + driverId + "/vehicles",
            jsonEntity(
                "{\"make\":\"X\",\"model\":\"Y\",\"plate\":\"XX-" + UUID.randomUUID()
                    + "\",\"type\":\"JETPACK\"}"),
            String.class);
    assertThat(badType.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
  }

  @Test
  void duplicatePlateConflictsAcrossDrivers() {
    String plate = "DUP-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    UUID d1 = UUID.fromString(registerDriver().substring(registerDriver().lastIndexOf('/') + 1));
    UUID d2 = UUID.fromString(registerDriver().substring(registerDriver().lastIndexOf('/') + 1));

    ResponseEntity<String> first =
        rest.postForEntity(
            "/api/v1/drivers/" + d1 + "/vehicles",
            jsonEntity("{\"make\":\"A\",\"model\":\"B\",\"plate\":\"" + plate
                + "\",\"type\":\"CAR\"}"),
            String.class);
    assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);

    ResponseEntity<String> second =
        rest.postForEntity(
            "/api/v1/drivers/" + d2 + "/vehicles",
            jsonEntity("{\"make\":\"C\",\"model\":\"D\",\"plate\":\"" + plate
                + "\",\"type\":\"CAR\"}"),
            String.class);
    assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

    ResponseEntity<String> missing =
        rest.getForEntity("/api/v1/drivers/" + UUID.randomUUID(), String.class);
    assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
  }
}
