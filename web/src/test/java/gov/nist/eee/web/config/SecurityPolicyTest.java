package gov.nist.eee.web.config;

import gov.nist.eee.web.frontend.IndexController;
import gov.nist.eee.web.ExpandedDoubleSerializerConfig;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = SecurityPolicyTest.Application.class, properties = {
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
        "spring.security.oauth2.client.registration.google.client-id=dummy",
        "spring.security.oauth2.client.registration.google.client-secret=dummy"
})
@AutoConfigureMockMvc
@ActiveProfiles("security-policy-test")
class SecurityPolicyTest {
    @Configuration
    @Profile("security-policy-test")
    @EnableAutoConfiguration
    @Import({SecurityConfig.class, IndexController.class, ExpandedDoubleSerializerConfig.class, DoubleController.class})
    static class Application {}

    @RestController
    static class DoubleController {
        record Values(double primitive, Double boxed) {}

        @GetMapping("/api/test/doubles")
        Values values() {
            return new Values(1e20, 1e-7);
        }
    }

    @Test
    void httpMapperUsesExpandedDoubleSerializer() throws Exception {
        mvc.perform(get("/api/test/doubles"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"primitive\":100000000000000000000,\"boxed\":0.0000001}"))
                .andExpect(result -> assertFalse(result.getResponse().getContentAsString().matches(".*[0-9][eE][+-]?[0-9].*")));
    }

    @Autowired
    SecurityConfig security;
    @Autowired
    JsonMapper mapper;
    @Autowired
    MockMvc mvc;

    @Test
    void anonymousAndAuthenticatedSecurityDialectRendering() throws Exception {
        mvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Sign In")))
                .andExpect(content().string(not(containsString("Go To Dashboard"))));
        mvc.perform(get("/").with(oauth2Login()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Go To Dashboard")))
                .andExpect(content().string(not(containsString("Sign In"))));
    }

    @Test
    void browserEntryPointAndCsrfPolicyArePreserved() throws Exception {
        mvc.perform(get("/dashboard"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/oauth2/authorization/google"));
        mvc.perform(post("/logout").with(oauth2Login()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/"));
    }

    @Test
    void cspNonceIsExpandedAndFreshForEveryResponse() throws Exception {
        var first = mvc.perform(get("/")).andReturn().getResponse().getHeader("Content-Security-Policy");
        var second = mvc.perform(get("/")).andReturn().getResponse().getHeader("Content-Security-Policy");
        assertNotNull(first);
        assertNotNull(second);
        assertFalse(first.contains("{nonce}"));
        assertTrue(first.contains("'nonce-"));
        assertNotEquals(first, second);
    }

    @Test
    void apiAuthenticationAndAuthorizationHandlersPreserveJsonErrors() throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/v2/analysis");
        request.setServletPath("/api/v2/analysis");
        var entryPoint = (AuthenticationEntryPoint) ReflectionTestUtils.invokeMethod(security, "apiEntryPoint");
        var response = new MockHttpServletResponse();
        entryPoint.commence(request, response, new InsufficientAuthenticationException("dummy"));
        assertEquals(401, response.getStatus());
        assertNull(response.getHeader("Location"));
        assertEquals("application/json", response.getContentType());
        var body = mapper.readTree(response.getContentAsString());
        assertEquals("UNAUTHORIZED_ERROR", body.get("type").asString());
        assertEquals("UNAUTHORIZED", body.get("status").asString());
        assertTrue(body.get("timestamp").isString());
        var handler = (AccessDeniedHandler) ReflectionTestUtils.invokeMethod(security, "apiAccessDeniedHandler");
        var forbidden = new MockHttpServletResponse();
        handler.handle(request, forbidden, new AccessDeniedException("dummy"));
        assertEquals(403, forbidden.getStatus());
        assertNull(forbidden.getHeader("Location"));
        assertEquals("FORBIDDEN_ERROR", mapper.readTree(forbidden.getContentAsString()).get("type").asString());
    }

    private ClientRegistration registration(String id) {
        return ClientRegistration.withRegistrationId(id).clientId("dummy").clientSecret("dummy")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri("https://example.invalid/authorize")
                .tokenUri("https://example.invalid/token").build();
    }

    @Test
    void multipleRegistrationsFailRatherThanGuessingAProvider() {
        var registrations = new InMemoryClientRegistrationRepository(
                List.of(registration("first"), registration("second")));
        var error = assertThrows(IllegalStateException.class, () -> new SecurityConfig(mapper, registrations));
        assertTrue(error.getMessage().contains("Expected exactly one"));
    }
}
