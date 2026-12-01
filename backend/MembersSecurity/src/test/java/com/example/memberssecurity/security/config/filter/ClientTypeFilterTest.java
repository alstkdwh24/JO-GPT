package com.example.memberssecurity.security.config.filter;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ClientTypeFilterTest {

    private static final String CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";
    private final ClientTypeFilter filter = new ClientTypeFilter();

    @Test
    void Electron_로그인은_S256_challenge가_없으면_400으로_막는다() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/oauth2/authorization/google");
        req.setParameter("client", "electron");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(req, res, chain);

        assertThat(res.getStatus()).isEqualTo(400);
        verifyNoInteractions(chain);
    }

    @Test
    void Electron_로그인은_challenge를_세션에_저장하고_진행한다() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/oauth2/authorization/google");
        req.setParameter("client", "electron");
        req.setParameter("code_challenge", CHALLENGE);
        req.setParameter("code_challenge_method", "S256");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(req, res, chain);

        verify(chain).doFilter(req, res);
        assertThat(req.getSession().getAttribute(ClientTypeFilter.ATTR_CLIENT)).isEqualTo("electron");
        assertThat(req.getSession().getAttribute(ClientTypeFilter.ATTR_CODE_CHALLENGE)).isEqualTo(CHALLENGE);
    }

    @Test
    void 웹_로그인을_시작하면_이전_Electron_표시를_지운다() throws Exception {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(ClientTypeFilter.ATTR_CLIENT, "electron");
        session.setAttribute(ClientTypeFilter.ATTR_CODE_CHALLENGE, CHALLENGE);
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/oauth2/authorization/google");
        req.setSession(session);

        filter.doFilter(req, new MockHttpServletResponse(), mock(FilterChain.class));

        assertThat(session.getAttribute(ClientTypeFilter.ATTR_CLIENT)).isNull();
        assertThat(session.getAttribute(ClientTypeFilter.ATTR_CODE_CHALLENGE)).isNull();
    }
}
