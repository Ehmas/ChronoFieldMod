package com.chronofield.core;

public enum FieldShape {
    SPHERE("sphere"),
    BOX("box");

    private final String serializedName;

    FieldShape(String serializedName) {
        this.serializedName = serializedName;
    }

    public String getSerializedName() {
        return serializedName;
    }

    public FieldShape next() {
        return this == SPHERE ? BOX : SPHERE;
    }

    public static FieldShape byName(String name) {
        for (FieldShape shape : values()) {
            if (shape.serializedName.equalsIgnoreCase(name)) {
                return shape;
            }
        }
        return SPHERE;
    }
}
