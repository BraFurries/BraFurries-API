package com.Brafurries.API.auth.social;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SocialFrontendOriginPolicyTest {

    private final SocialFrontendOriginPolicy policy =
        new SocialFrontendOriginPolicy("https://brafurries.com.br");

    @Test
    void acceptsProductionOrigins() {
        assertEquals("https://brafurries.com.br", policy.resolve("https://brafurries.com.br"));
        assertEquals("https://www.brafurries.com.br", policy.resolve("https://www.brafurries.com.br"));
    }

    @Test
    void acceptsFirebasePreviewOrigin() {
        assertEquals(
            "https://brafurries--pr94-feature-community-se-c4u6j0t1.web.app",
            policy.resolve("https://brafurries--pr94-feature-community-se-c4u6j0t1.web.app")
        );
    }

    @Test
    void acceptsLocalDevelopmentOrigin() {
        assertEquals("http://localhost:4200", policy.resolve("http://localhost:4200"));
    }

    @Test
    void rejectsForeignHostsAndLookalikes() {
        assertEquals("https://brafurries.com.br", policy.resolve("https://evil.example"));
        assertEquals("https://brafurries.com.br", policy.resolve("https://brafurries--pr94.web.app.evil.example"));
        assertEquals("https://brafurries.com.br", policy.resolve("https://other-project--pr94.web.app"));
    }

    @Test
    void rejectsPathsQueriesFragmentsAndPreviewPorts() {
        assertEquals("https://brafurries.com.br", policy.resolve("https://brafurries--pr94.web.app/steal"));
        assertEquals("https://brafurries.com.br", policy.resolve("https://brafurries--pr94.web.app?next=x"));
        assertEquals("https://brafurries.com.br", policy.resolve("https://brafurries--pr94.web.app#x"));
        assertEquals("https://brafurries.com.br", policy.resolve("https://brafurries--pr94.web.app:8443"));
    }

    @Test
    void normalizesAllowedOriginCaseAndTrailingSlash() {
        assertEquals(
            "https://brafurries--pr94.web.app",
            policy.resolve("HTTPS://BRAFURRIES--PR94.WEB.APP/")
        );
    }

    @Test
    void acceptsCoddySiteOrigins() {
        assertEquals("https://coddy.brafurries.com.br", policy.resolve("https://coddy.brafurries.com.br"));
        assertEquals("http://localhost:4300", policy.resolve("http://localhost:4300"));
        assertEquals(
            "https://brafurries-coddy--pr3-abc123.web.app",
            policy.resolve("https://brafurries-coddy--pr3-abc123.web.app")
        );
    }

    @Test
    void acceptsCreatorsSiteOnTheSameTerms() {
        for (String origin : new String[]{
            "https://creators.brafurries.com.br",
            "http://localhost:4400",
            "https://brafurries-creators--pr3-abc123.web.app"
        }) {
            assertEquals(origin, policy.resolve(origin));
            org.junit.jupiter.api.Assertions.assertTrue(policy.isSessionHandoffTarget(origin), origin);
        }
        for (String origin : new String[]{
            "https://creators.brafurries.com.br/",
            "http://creators.brafurries.com.br",
            "https://creators.brafurries.com.br.evil.example",
            "https://brafurries-creators--pr3.web.app:8443",
            "https://brafurries-other--pr3.web.app"
        }) {
            org.junit.jupiter.api.Assertions.assertFalse(policy.isSessionHandoffTarget(origin), origin);
        }
    }

    @Test
    void sessionHandoffTargetsAreOnlyExactCoddyOrigins() {
        org.junit.jupiter.api.Assertions.assertTrue(policy.isSessionHandoffTarget("https://coddy.brafurries.com.br"));
        org.junit.jupiter.api.Assertions.assertTrue(policy.isSessionHandoffTarget("https://brafurries-coddy--pr3.web.app"));
        org.junit.jupiter.api.Assertions.assertFalse(policy.isSessionHandoffTarget("https://brafurries.com.br"));
        org.junit.jupiter.api.Assertions.assertFalse(policy.isSessionHandoffTarget("https://coddy.brafurries.com.br/"));
        org.junit.jupiter.api.Assertions.assertFalse(policy.isSessionHandoffTarget("https://coddy.brafurries.com.br.evil.example"));
        org.junit.jupiter.api.Assertions.assertFalse(policy.isSessionHandoffTarget("https://brafurries-coddy--pr3.web.app:8443"));
        org.junit.jupiter.api.Assertions.assertFalse(policy.isSessionHandoffTarget(null));
    }
}
