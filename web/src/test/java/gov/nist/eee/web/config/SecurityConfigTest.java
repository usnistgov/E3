package gov.nist.eee.web.config;

import gov.nist.eee.web.api.ApiTokenRepository;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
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
                + "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration",
        "spring.security.oauth2.client.registration.google.client-id=test-client-id",
        "spring.security.oauth2.client.registration.google.client-secret=test-client-secret"
})
@AutoConfigureMockMvc
class SecurityConfigTest {
    @MockitoBean
    ApiTokenRepository repository;

    @Autowired
    MockMvc mvc;

    /**
     * A protected page must send the browser to the OAuth2 provider. This is the assertion the original regression
     * failed: the entry point named {@code /login}, which nothing serves anonymously, so this request looped.
     */
    @Test
    void protectedPageRedirectsToOauth2Provider() throws Exception {
        mvc.perform(get("/dashboard"))
                .andExpect(status().is3xxRedirection())
                .andExpect(unauthenticated())
                .andExpect(redirectedUrlPattern("**/oauth2/authorization/*"));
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
