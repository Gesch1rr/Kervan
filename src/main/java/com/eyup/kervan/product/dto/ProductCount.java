package com.eyup.kervan.product.dto;

// Cached as a record, not a bare Long: the JSON cache serializer stores the type next to a record,
// while a small bare number could come back from Redis as an Integer.
public record ProductCount(long total) {
}
