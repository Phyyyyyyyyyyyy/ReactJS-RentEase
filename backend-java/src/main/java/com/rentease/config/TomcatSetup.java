package com.rentease.config;

import org.springframework.boot.tomcat.TomcatConnectorCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Tomcat settings that make URLs behave as they did on the Node backend. */
@Configuration
public class TomcatSetup {
    /**
     * Tomcat answers a bare 400 for any URL with an encoded slash ("%2F"). Node let the route
     * decide, so "/media/a%2F..%2Fsecret.png" was a 404. Passing it through does the same: the
     * routes check every path they are given (image names, numeric ids), so nothing new is reachable.
     */
    @Bean
    public TomcatConnectorCustomizer encodedSlashes() {
        return connector -> connector.setEncodedSolidusHandling("passthrough");
    }
}
