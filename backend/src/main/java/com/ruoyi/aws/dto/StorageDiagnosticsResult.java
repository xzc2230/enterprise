package com.ruoyi.aws.dto;

import java.time.Instant;
import java.util.List;

public record StorageDiagnosticsResult(boolean success,Instant testedAt,String message,
                                       List<StorageDiagnosticStep> steps,boolean cleanupPending,boolean readOnly) {}
