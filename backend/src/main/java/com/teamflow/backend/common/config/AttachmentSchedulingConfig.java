package com.teamflow.backend.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@Profile("recruitment")
@EnableScheduling
public class AttachmentSchedulingConfig {
}
