package com.businessos.catalog;

public enum UnitOfMeasure {
    PIECE(false),
    KG(true),
    GRAM(true),
    LITER(true),
    ML(true),
    PACK(false),
    CARTON(false),
    BOX(false),
    METER(true);

    private final boolean decimalByDefault;

    UnitOfMeasure(boolean decimalByDefault) {
        this.decimalByDefault = decimalByDefault;
    }

    public boolean isDecimalByDefault() {
        return decimalByDefault;
    }
}
