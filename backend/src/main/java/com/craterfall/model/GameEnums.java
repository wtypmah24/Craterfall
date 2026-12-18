package com.craterfall.model;

public final class GameEnums {
    private GameEnums() {}

    public enum RoomVisibility {
        PUBLIC, PRIVATE
    }

    public enum GameMode {
        DUEL_1V1, TEAM_2V2, FFA, SOLO_VS_AI
    }

    public enum MapPreset {
        ALPINE_RIDGE, CANYON_ARCH, TWIN_PEAKS, SUNKEN_FORTRESS
    }

    public enum AIDifficulty {
        EASY, MEDIUM, HARD
    }

    public enum TeamId {
        RED, BLUE, NONE
    }

    public enum RoomStatus {
        LOBBY, PLAYING, ENDED
    }

    public enum WeaponId {
        SHELL, MORTAR, CLUSTER, DRILL
    }

    public enum MatchPhase {
        AIMING, PROJECTILE_FLIGHT, SETTLING, ENDED
    }
}
