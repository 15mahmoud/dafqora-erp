package com.businessos.tenant;

public enum TenantStatus {
    ACTIVE,
    SUSPENDED,
    TRIAL,
    ARCHIVED;

    public boolean isOperational() {
        return this == ACTIVE || this == TRIAL;
    }
}
