package com.businessos.cash;

public final class CashEnums {

    private CashEnums() {
    }

    public enum CashAccountType {
        CASH_DRAWER,
        SAFE,
        BANK
    }

    public enum CashMovementType {
        OPENING_BALANCE,
        INFLOW,
        OUTFLOW,
        TRANSFER_IN,
        TRANSFER_OUT,
        RECONCILIATION_SURPLUS,
        RECONCILIATION_SHORTAGE
    }

    public enum PaymentDirection {
        INBOUND,
        OUTBOUND
    }

    public enum PaymentPartyType {
        CUSTOMER,
        SUPPLIER,
        WALK_IN
    }

    public enum PaymentMethod {
        CASH,
        CARD,
        BANK_TRANSFER,
        INSTAPAY,
        WALLET
    }

    public enum PaymentStatus {
        POSTED,
        REVERSED
    }

    public enum AllocationTargetType {
        SALE,
        PURCHASE
    }
}
