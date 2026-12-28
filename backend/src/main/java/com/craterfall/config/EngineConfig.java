package com.craterfall.config;

import com.craterfall.engine.CraterfallRoomEngine;
import com.craterfall.model.GameModels;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class EngineConfig {
    @Bean
    public CraterfallRoomEngine craterfallRoomEngine(ObjectMapper objectMapper) {
        ObjectMapper effective = objectMapper != null ? objectMapper : GameModels.createObjectMapper();
        return new CraterfallRoomEngine(effective);
    }
}
