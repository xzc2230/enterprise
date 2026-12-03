package com.ruoyi.aws.dto;

@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
public record StorageIdentityResult(boolean success,String accountId,String principalArn,String roleName,String errorCode) {}
