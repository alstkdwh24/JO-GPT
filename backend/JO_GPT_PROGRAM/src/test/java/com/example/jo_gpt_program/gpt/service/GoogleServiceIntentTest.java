package com.example.jo_gpt_program.gpt.service;

import com.example.jo_gpt_program.gpt.repository.jpa.ConnectedAccountsRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/* 의도 분류 + 장소 추출을 LLM 1번으로 합친 응답 파싱 */
class GoogleServiceIntentTest {

    private final ChatModel chatModel = mock(ChatModel.class);
    private final GoogleService service = new GoogleService(chatModel, mock(CalendarService.class), mock(GmailService.class),
            mock(YouTubeSummaryService.class), mock(ConnectedAccountsRepository.class));

    private void llmReturns(String text) {
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(text)))));
    }

    @Test
    void 장소_규칙을_주면_한_번의_호출로_의도와_장소를_같이_받는다() {
        llmReturns("NONE\nPLACE=홍대 카페");

        GoogleService.GoogleActionResult result = service.handleGoogleAction("홍대 카페 추천", 1L, null, null, "규칙");

        assertThat(result.reply()).isNull();
        assertThat(result.place()).isEqualTo("홍대 카페");
        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel, times(1)).call(prompt.capture());
        assertThat(prompt.getValue().getContents()).contains("PLACE=").contains("규칙");
    }

    @Test
    void 장소_줄이_없으면_place는_null이라_호출측이_따로_추출한다() {
        llmReturns("NONE");
        assertThat(service.handleGoogleAction("홍대 카페 추천", 1L, null, null, "규칙").place()).isNull();
    }

    @Test
    void 장소_규칙이_없으면_프롬프트에_장소_요청을_넣지_않는다() {
        llmReturns("NONE");

        GoogleService.GoogleActionResult result = service.handleGoogleAction("안녕", 1L, null, null, null);

        assertThat(result.place()).isNull();
        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(prompt.capture());
        assertThat(prompt.getValue().getContents()).doesNotContain("PLACE=");
    }
}
