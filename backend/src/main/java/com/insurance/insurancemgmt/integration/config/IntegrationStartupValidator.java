package com.insurance.insurancemgmt.integration.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Spring lifecycle hook for M12 configuration validation. Created only while
 * {@code app.integration.enabled=true}; failure aborts application startup
 * before any partner or request is served.
 */
public class IntegrationStartupValidator implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(IntegrationStartupValidator.class);

    private final IntegrationProperties properties;

    public IntegrationStartupValidator(IntegrationProperties properties) {
        this.properties = properties;
    }

    @Override
    public void afterPropertiesSet() {
        IntegrationConfigurationValidator.validate(properties);
        List<String> partnerSummary = properties.partners().stream()
                .map(definition -> definition.code().trim().toUpperCase(Locale.ROOT)
                        + (definition.enabled() ? "(enabled)" : "(disabled)"))
                .collect(Collectors.toList());
        log.info("Integration configuration validated: partners={} maxRequestBytes={} "
                        + "lambdaKeyId={}",
                partnerSummary, properties.maxRequestBytes(), properties.lambda().keyId());
    }
}
