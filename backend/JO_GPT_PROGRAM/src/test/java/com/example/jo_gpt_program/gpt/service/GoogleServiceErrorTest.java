package com.example.jo_gpt_program.gpt.service;

import com.example.jo_gpt_program.gpt.repository.jpa.ConnectedAccountsRepository;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/* 예외 원문(내부 URL·키)이 채팅 응답으로 사용자에게 나가지 않는지 */
class GoogleServiceErrorTest {

    private final ChatModel chatModel = mock(ChatModel.class);
    private final GmailService gmailService = mock(GmailService.class);
    private final YouTubeSummaryService youTubeSummaryService = mock(YouTubeSummaryService.class);
    private final GoogleService service = new GoogleService(chatModel, mock(CalendarService.class), gmailService,
            youTubeSummaryService, mock(ConnectedAccountsRepository.class));

    @Test
    void 유튜브_요약_실패시_예외_원문을_돌려주지_않는다() throws Exception {
        when(youTubeSummaryService.summarize(any())).thenThrow(new RuntimeException("GET https://api.example?key=SECRET123 failed"));

        String reply = service.handleGoogleAction("https://youtu.be/abc 요약해줘", 1L, null, null);

        assertThat(reply).isEqualTo("유튜브 요약 중 오류가 발생했어요. 잠시 후 다시 시도해 주세요.").doesNotContain("SECRET123");
        verifyNoInteractions(chatModel); // URL이 있으면 의도 분류 LLM 호출 없이 처리
    }

    @Test
    void 메일_조회_실패시_일반_문구만_돌려준다() throws Exception {
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("MAIL_VIEW")))));
        when(gmailService.getRecentEmails(1L)).thenThrow(new IllegalStateException("500 at https://internal/x?key=SECRET123"));

        String reply = service.handleGoogleAction("최근 메일 보여줘", 1L, null, null);

        assertThat(reply).isEqualTo("메일 조회 중 오류가 발생했어요. 잠시 후 다시 시도해 주세요.");
    }

    @Test
    void 토큰_문제는_기존처럼_연동_필요_신호를_준다() throws Exception {
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("MAIL_VIEW")))));
        when(gmailService.getRecentEmails(1L)).thenThrow(new IllegalStateException("401 Unauthorized"));

        assertThat(service.handleGoogleAction("최근 메일 보여줘", 1L, null, null)).isEqualTo("GOOGLE_NOT_CONNECTED");
    }
}
