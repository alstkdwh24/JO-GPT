package com.example.jo_gpt_program.gpt.restController;

import com.example.jo_gpt_program.gpt.config.LlmModelPolicy;
import com.example.jo_gpt_program.gpt.dto.MyChatDTO;
import com.example.jo_gpt_program.gpt.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/* 학술 검색에 showChatKey가 없으면 NPE(500) 대신 LLM 호출 전에 400 */
class ContentsControllerScholarTest {

    private final ScholarSearchService scholarSearchService = mock(ScholarSearchService.class);
    private final ContentsController controller = new ContentsController("k",
            mock(ShowChatService.class), mock(MyAuthService.class), mock(GeminiService.class),
            mock(GoogleApiService.class), mock(RagService.class), scholarSearchService,
            mock(ChatMysqlService.class), mock(LlmModelPolicy.class));

    @Test
    void showChatKey_없으면_400() {
        MyChatDTO dto = MyChatDTO.builder().myChatContents("질문").build();

        assertThatThrownBy(() -> controller.postMethodName(dto, null))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> org.assertj.core.api.Assertions.assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> controller.getGptRagScholarContents(dto, null))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(scholarSearchService);
    }
}
