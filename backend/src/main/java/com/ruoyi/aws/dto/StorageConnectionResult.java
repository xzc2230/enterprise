package com.ruoyi.aws.dto;

import java.time.Instant;

public record StorageConnectionResult(boolean success, Instant testedAt, String message) {}
