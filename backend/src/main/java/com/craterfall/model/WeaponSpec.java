package com.craterfall.model;

import com.craterfall.model.GameEnums.WeaponId;
import java.util.EnumMap;
import java.util.Map;

public record WeaponSpec(
        WeaponId id,
        String name,
        String shortDesc,
        int damage,
        int blastRadius,
        double speedMultiplier,
        int initialAmmo,
        int clusterCount,
        int drillDepth
) {
    public static final int WORLD_WIDTH = 640;
    public static final int WORLD_HEIGHT = 360;
    public static final int MAX_FUEL_PER_TURN = 90;
    public static final double GRAVITY = 155.0;
    public static final int UNIT_RADIUS = 8;

    public static final Map<WeaponId, WeaponSpec> SPECS = new EnumMap<>(WeaponId.class);

    static {
        SPECS.put(WeaponId.SHELL, new WeaponSpec(
                WeaponId.SHELL, "Standard Shell", "Balanced blast, unlimited", 32, 22, 1.0, -1, 1, 0));
        SPECS.put(WeaponId.MORTAR, new WeaponSpec(
                WeaponId.MORTAR, "Heavy Mortar", "Wide crater & high damage", 48, 36, 0.88, 2, 1, 0));
        SPECS.put(WeaponId.CLUSTER, new WeaponSpec(
                WeaponId.CLUSTER, "Cluster Bomb", "Splits into 3 airburst shells", 20, 16, 0.96, 2, 3, 0));
        SPECS.put(WeaponId.DRILL, new WeaponSpec(
                WeaponId.DRILL, "Bunker Buster", "Burrows through cover", 40, 24, 1.04, 2, 1, 11));
    }

    public static WeaponSpec of(WeaponId id) {
        return SPECS.getOrDefault(id, SPECS.get(WeaponId.SHELL));
    }
}
