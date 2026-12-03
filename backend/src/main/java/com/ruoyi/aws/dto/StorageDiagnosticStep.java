package com.ruoyi.aws.dto;

import java.util.List;

public record StorageDiagnosticStep(String name,String operation,List<String> requiredActions,String resource,
                                    String status,String errorCode,String awsRequestId,String guidance,long elapsedMs) {}
