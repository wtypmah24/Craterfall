package com.craterfall.config;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class SpaFallbackController {
    @GetMapping({"/{path:^(?!api|ws|assets|craterfall)[^\\.]*$}"})
    public String forwardSpa() {
        return "forward:/index.html";
    }
}
