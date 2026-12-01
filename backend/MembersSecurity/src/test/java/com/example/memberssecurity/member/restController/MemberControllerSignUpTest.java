package com.example.memberssecurity.member.restController;

import com.example.memberssecurity.member.dto.request.SignUpDto;
import com.example.memberssecurity.member.service.ElectronLoginCodeService;
import com.example.memberssecurity.member.service.LoginAttemptService;
import com.example.memberssecurity.member.service.MemberService;
import com.example.memberssecurity.member.service.RefreshTokenService;
import com.example.memberssecurity.security.config.jwt.JWTUtils;
import com.example.memberssecurity.security.config.jwt.TokenCookies;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

class MemberControllerSignUpTest {

    private final MemberService memberService = mock(MemberService.class);
    private final MemberController controller = new MemberController("http://localhost", memberService,
            mock(JWTUtils.class), mock(RefreshTokenService.class), mock(TokenCookies.class), mock(LoginAttemptService.class),
            mock(ElectronLoginCodeService.class));

    @Test
    void 동시_가입으로_유니크_제약에_걸리면_DB_문구_없이_409() {
        doThrow(new DataIntegrityViolationException("Duplicate entry 'a' for key 'members.uq_members_member_id'"))
                .when(memberService).signUp(any(SignUpDto.class));

        ResponseEntity<String> res = controller.signUp(new SignUpDto());

        assertThat(res.getStatusCode().value()).isEqualTo(409);
        assertThat(res.getBody()).isEqualTo("이미 존재하는 아이디입니다.").doesNotContain("Duplicate");
    }
}
