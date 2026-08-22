package com.openride.common.pagination;

import java.util.List;

public record PageResponse<T>(List<T> items, String nextCursor) {}
