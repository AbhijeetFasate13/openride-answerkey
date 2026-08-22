package com.openride.common.problems;

import org.springframework.http.HttpStatus;

public class BadRequestException extends RuntimeException {
  public BadRequestException(String message) {
    super(message, null, false, false);
  }

  public HttpStatus status() {
    return HttpStatus.BAD_REQUEST;
  }
}
