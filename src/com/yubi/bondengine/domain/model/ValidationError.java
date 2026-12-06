package com.yubi.bondengine.domain.model;

/** Structured validation diagnostic identifying the offending row, field, code, and reason. */
public record ValidationError(Integer row, String field, ErrorCode code, String message) {}
