package com.openride.user.api;


public record CreateUserRequest(
    String email, String phone, String name) {}
