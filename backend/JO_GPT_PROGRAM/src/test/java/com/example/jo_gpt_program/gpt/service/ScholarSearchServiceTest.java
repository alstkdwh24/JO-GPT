package com.example.jo_gpt_program.gpt.service;

import com.example.jo_gpt_program.gpt.dto.MyChatDTO;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.web.client.RestTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/* 학술 검색 두 경로가 AI 응답을 UserMessage로 넣던 문제 회귀 방지: 질문=User, 답=저장 경로로 */
class ScholarSearchServiceTest {

    private final ChatClient chatClient = mock(ChatClient.class, RETURNS_DEEP_STUBS);
    private final ChatResultService chatResultService = mock(ChatResultService.class);
    private final VectorStore vectorStore = mock(VectorStore.class);
    // 검색 API는 mock이 null을 돌려줘 내부에서 실패 처리("") 되게 둔다
    private final ScholarSearchService service =
            new ScholarSearchService(mock(RestTemplate.class), chatClient, vectorStore, chatResultService);

    private MyChatDTO dto() {
        return MyChatDTO.builder().showChatKey(5L).myChatContents("트랜스포머 논문 알려줘").build();
    }

    @Test
    void sendWithScholar는_질문과_답을_공통_저장_경로로_넘긴다() {
        when(chatClient.prompt().system(anyString()).user(anyString()).options(any()).call().content()).thenReturn("AI 답");

        String response = service.sendWithScholar(dto(), "gemini-2.5-flash", null);

        assertThat(response).isEqualTo("AI 답");
        ArgumentCaptor<UserMessage> q = ArgumentCaptor.forClass(UserMessage.class);
        verify(chatResultService).save(eq(5L), q.capture(), eq("AI 답"));
        assertThat(q.getValue().getText()).isEqualTo("트랜스포머 논문 알려줘");
    }

    @Test
    void sendWithRagAndScholar도_같은_저장_경로를_쓴다() {
        when(chatClient.prompt().system(anyString()).user(anyString()).options(any()).call().content()).thenReturn("RAG 답");
        when(vectorStore.similaritySearch(any(org.springframework.ai.vectorstore.SearchRequest.class))).thenReturn(List.of());

        service.sendWithRagAndScholar(dto(), "gemini-2.5-flash", null, 1L);

        ArgumentCaptor<UserMessage> q = ArgumentCaptor.forClass(UserMessage.class);
        verify(chatResultService).save(eq(5L), q.capture(), eq("RAG 답"));
        assertThat(q.getValue().getText()).isEqualTo("트랜스포머 논문 알려줘");
    }
}
