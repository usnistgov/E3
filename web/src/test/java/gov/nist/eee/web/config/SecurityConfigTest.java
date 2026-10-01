package gov.nist.eee.web.config;

import gov.nist.eee.web.api.ApiTokenRepository;
import gov.nist.eee.web.api.ApiToken;
import java.util.List;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import java.time.LocalDateTime;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.when;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Tests the split between the two entry points on the security filter chain.
 *
 * <p>Declaring an entry point on the chain replaces the one {@code oauth2Login} installs for itself, so the browser case
 * has to be re-declared alongside it. Getting that wrong fails silently: an authenticated-only page as the entry point
 * target looks like it works and only breaks in a browser, because the redirect target rejects the very anonymous
 * request that produced the redirect and sends it back to the same entry point, forever.
 */
@SpringBootTest(properties = {
        // The production datasource points at a local Postgres and the OAuth2 credentials are not in the repository.
        // Neither is reached here: every request asserted below is rejected before it gets that far.
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
        "spring.security.oauth2.client.registration.google.client-id=test-client-id",
        "spring.security.oauth2.client.registration.google.client-secret=test-client-secret"
})
@AutoConfigureMockMvc
class SecurityConfigTest {
    @MockitoBean
    ApiTokenRepository repository;

    @Autowired
    MockMvc mvc;

    @Autowired
    SecurityConfig security;

    @Autowired
    JsonMapper mapper;

    @Test
    void missingPrefixIncorrectSecretAndExpiredTokenAreUnauthorized() throws Exception {
        mvc.perform(post("/api/v2/analysis").header("authorization", "Api-Key: missing.secret")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("API key is invalid"));
        validToken();
        mvc.perform(post("/api/v2/analysis").header("authorization", "Api-Key: dummy.incorrect")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Prefix exists, but token is incorrect"));
        when(repository.getByPrefix("dummy")).thenReturn(new ApiToken(
                new BCryptPasswordEncoder().encode("secret"), "user", "dummy", "test", LocalDateTime.now(),
                LocalDateTime.now().minusDays(1), false));
        mvc.perform(post("/api/v2/analysis").header("authorization", "Api-Key: dummy.secret")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("API key is expired"));
    }

    private void validToken() {
        when(repository.getByPrefix("dummy")).thenReturn(new ApiToken(
                new BCryptPasswordEncoder().encode("secret"), "user", "dummy", "test", LocalDateTime.now(), null, false));
    }

    @Test
    void malformedAndSchemaInvalidBodiesAreClientErrors() throws Exception {
        validToken();
        mvc.perform(post("/api/v2/analysis").header("authorization", "Api-Key: dummy.secret")
                        .contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("PARSE_ERROR"));
        mvc.perform(post("/api/v2/analysis").header("authorization", "Api-Key: dummy.secret")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("VALIDATION_ERROR"));
    }

    @Test
    void authenticatedAnalysisPreservesCalculationAndResponsePayload() throws Exception {
        validToken();
        String payload = sampleRequest();
        mvc.perform(post("/api/v2/analysis").header("authorization", "Api-Key: dummy.secret")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(result -> {
                    var response = mapper.readTree(result.getResponse().getContentAsString());
                    Assertions.assertEquals(Set.of("optional", "required", "measure"), Set.copyOf(response.propertyNames()));
                    Assertions.assertEquals(3, response.get("required").size());
                    Assertions.assertEquals(3, response.get("measure").size());
                    double[][] costs = {{0, 2046, 2093.06}, {1000, 1227.6, 1255.83}, {3000, 1023, 1046.53}};
                    double[][] benefits = {{0, 2557.5, 2616.32}, {0, 2557.5, 2616.32}, {0, 3069, 3139.59}};
                    for (int id = 0; id < 3; id++) {
                        var required = response.get("required").get(id);
                        Assertions.assertEquals(id, required.get("altId").intValue());
                        Assertions.assertEquals(25, required.size());
                        for (var name : required.propertyNames()) {
                            if (!name.equals("altId")) {
                                Assertions.assertTrue(required.get(name).isArray(), name);
                                Assertions.assertEquals(3, required.get(name).size(), name);
                            }
                        }
                        for (int year = 0; year < 3; year++) {
                            Assertions.assertEquals(costs[id][year], required.get("totalCostsNonDiscounted").get(year).doubleValue());
                            Assertions.assertEquals(benefits[id][year], required.get("totalBenefitsNonDiscounted").get(year).doubleValue());
                        }
                    }
                });
    }

    private String sampleRequest() throws Exception {
        try (var stream = getClass().getResourceAsStream("/sample-request.json")) {
            Assertions.assertNotNull(stream);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void nullPrimitivesAreRejectedByRequestSchema() throws Exception {
        validToken();
        for (var field : List.of("studyPeriod", "outputReal")) {
            var request = mapper.readTree(sampleRequest());
            ((ObjectNode) request.get("analysisObject")).putNull(field);
            mvc.perform(post("/api/v2/analysis").header("authorization", "Api-Key: dummy.secret")
                            .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.type").value("VALIDATION_ERROR"))
                    .andExpect(content().string(containsString(field)));
        }
    }

    @Test
    void unknownEnumsAreRejectedByRequestSchema() throws Exception {
        validToken();
        for (var field : List.of("type", "timestepComp")) {
            var request = mapper.readTree(sampleRequest());
            ((ObjectNode) request.get("analysisObject")).put(field, "UNKNOWN");
            mvc.perform(post("/api/v2/analysis").header("authorization", "Api-Key: dummy.secret")
                            .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.type").value("VALIDATION_ERROR"))
                    .andExpect(content().string(containsString(field)));
        }
    }

    @Test
    void anonymousTemplateHidesAuthenticatedControls() throws Exception {
        mvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Sign In")))
                .andExpect(content().string(not(containsString("Go To Dashboard"))))
                .andExpect(result -> {
                    var csp = result.getResponse().getHeader("Content-Security-Policy");
                    Assertions.assertNotNull(csp);
                    Assertions.assertFalse(csp.contains("{nonce}"));
                    Assertions.assertTrue(csp.contains("'nonce-"));
                });
    }

    @Test
    void authenticatedTemplateHidesAnonymousControls() throws Exception {
        mvc.perform(get("/").with(oauth2Login()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Go To Dashboard")))
                .andExpect(content().string(not(containsString("Sign In"))));
    }

    @Test
    void apiEntryPointAndDeniedHandlerWriteJsonWithoutRedirects() throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/v2/analysis");
        request.setServletPath("/api/v2/analysis");
        var unauthorized = new MockHttpServletResponse();
        var entryPoint = (AuthenticationEntryPoint) ReflectionTestUtils.invokeMethod(security, "apiEntryPoint");
        entryPoint.commence(request, unauthorized, new InsufficientAuthenticationException("dummy"));
        Assertions.assertEquals(401, unauthorized.getStatus());
        Assertions.assertNull(unauthorized.getHeader("Location"));
        Assertions.assertEquals("UNAUTHORIZED_ERROR", mapper.readTree(unauthorized.getContentAsString()).get("type").asString());
        var forbidden = new MockHttpServletResponse();
        var handler = (AccessDeniedHandler) ReflectionTestUtils.invokeMethod(security, "apiAccessDeniedHandler");
        handler.handle(request, forbidden, new AccessDeniedException("dummy"));
        Assertions.assertEquals(403, forbidden.getStatus());
        Assertions.assertNull(forbidden.getHeader("Location"));
        Assertions.assertEquals("FORBIDDEN_ERROR", mapper.readTree(forbidden.getContentAsString()).get("type").asString());
    }

    @Test
    void invalidAndRevokedTokensKeepApiErrorContractWithoutCsrf() throws Exception {
        mvc.perform(post("/api/v2/analysis").header("authorization", "invalid").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.type").value("API_TOKEN_ERROR"));
        when(repository.getByPrefix("dummy")).thenReturn(new ApiToken(
                new BCryptPasswordEncoder().encode("secret"), "user", "dummy", "test", LocalDateTime.now(), null, true));
        mvc.perform(post("/api/v2/analysis").header("authorization", "Api-Key: dummy.secret").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.type").value("API_TOKEN_ERROR"))
                .andExpect(jsonPath("$.message").value("API key has been revoked"));
    }

    /**
     * A protected page must send the browser to the OAuth2 provider. This is the assertion the original regression
     * failed: the entry point named {@code /login}, which nothing serves anonymously, so this request looped.
     */
    @Test
    void protectedPageRedirectsToOauth2Provider() throws Exception {
        mvc.perform(get("/dashboard"))
                .andExpect(status().is3xxRedirection())
                .andExpect(unauthenticated())
                .andExpect(redirectedUrl("/oauth2/authorization/google"));
    }

    /**
     * States the same requirement as a property rather than a pattern, so a future entry point that loops is reported
     * with the offending URL instead of just a pattern mismatch.
     */
    @Test
    void protectedPageRedirectTargetIsAnonymouslyReachable() throws Exception {
        mvc.perform(get("/dashboard"))
                .andExpect(result -> {
                    var location = result.getResponse().getHeader("Location");
                    Assertions.assertNotNull(location, "Expected a redirect");
                    Assertions.assertFalse(location.contains("/login"),
                            "Entry point must not target a path under /login, which is not reachable "
                                    + "anonymously and would loop: " + location);
                });
    }

    /**
     * The API is not a browser surface, so an unauthenticated API request is a 401 with a JSON body rather than a
     * redirect to a login page an API client cannot use.
     *
     * <p>Note that {@code /api/**} is {@code permitAll}, so the security chain lets the request through and the
     * rejection comes from the missing API key, not from the entry point. The entry point's API branch is the backstop
     * for the day that path stops being permitted, which is why it is kept.
     */
    @Test
    void unauthenticatedApiRequestGetsJson401() throws Exception {
        mvc.perform(post("/api/v2/analysis")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(unauthenticated())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.type").value("UNAUTHORIZED_ERROR"))
                .andExpect(result -> Assertions.assertNull(result.getResponse().getHeader("Location"),
                        "An API request must not be redirected to a login page"));
    }

    /**
     * The callback has to be reachable while the user is still anonymous, which is the state the entry point creates
     * them in. If it is not, no login can ever complete, whatever the entry point points at.
     */
    @Test
    void oauth2CallbackIsNotSentBackToTheEntryPoint() throws Exception {
        mvc.perform(get("/login/oauth2/code/google")
                        .param("code", "test-code")
                        .param("state", "test-state"))
                .andExpect(result -> {
                    var location = result.getResponse().getHeader("Location");
                    Assertions.assertFalse(location != null && location.endsWith("/oauth2/authorization/"),
                            "The callback was rejected by the entry point, so no login can complete");
                });
    }

    /**
     * An authenticated user must be able to sign out and land back on the public home page. The security context is
     * cleared by the logout itself, so the request is made authenticated and the response is expected anonymous.
     */
    @Test
    void logoutReturnsToHomePage() throws Exception {
        mvc.perform(get("/logout").with(oauth2Login()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/"));
    }
}
