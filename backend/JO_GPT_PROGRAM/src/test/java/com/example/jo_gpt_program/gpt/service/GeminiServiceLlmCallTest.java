package com.example.jo_gpt_program.gpt.service;

import com.example.jo_gpt_program.gpt.dto.MyChatDTO;
import com.example.jo_gpt_program.gpt.dto.SaveResultResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.vectorstore.VectorStore;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/* 메시지 1건당 LLM 호출 수와, 알림·벡터 저장 실패가 응답을 막지 않는지 */
class GeminiServiceLlmCallTest {

    private final ChatClient chatClient = mock(ChatClient.class, RETURNS_DEEP_STUBS);
    private final ChatModel chatModel = mock(ChatModel.class); // 장소 단독 추출용 (호출되면 LLM 1회 추가)
    private final ChatMemory chatMemory = mock(ChatMemory.class);
    private final RagService ragService = mock(RagService.class);
    private final ChatResultService chatResultService = mock(ChatResultService.class);
    private final ScholarSearchService scholarSearchService = mock(ScholarSearchService.class);
    private final KakaoMapService kakaoMapService = mock(KakaoMapService.class);
    private final GoogleService googleService = mock(GoogleService.class);
    private final AlertService alertService = mock(AlertService.class);
    private GeminiService service;

    @BeforeEach
    void setUp() {
        service = new GeminiService(chatClient, chatModel, chatMemory, ragService, chatResultService,
                scholarSearchService, mock(VectorStore.class), kakaoMapService, googleService, alertService);
        when(scholarSearchService.searchWithTavily(any())).thenReturn("");
        when(ragService.findDocument(any(), any())).thenReturn("");
        when(chatMemory.get("3")).thenReturn(List.of());
        when(chatClient.prompt().system(anyString()).messages(anyList()).options(any()).call().content()).thenReturn("답변");
        when(chatResultService.save(any(), any(), any())).thenAnswer(inv -> new SaveResultResponse(inv.getArgument(2), 77L));
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    private MyChatDTO dto(String text) {
        return MyChatDTO.builder().showChatKey(3L).myChatContents(text).build();
    }

    @Test
    void 장소와_무관한_알려줘_질문은_장소_추출_LLM을_부르지_않는다() {
        when(googleService.handleGoogleAction(anyString(), anyLong(), any(), any(), isNull()))
                .thenReturn(new GoogleService.GoogleActionResult(null, null));

        String response = service.sendGeminiAI(dto("파이썬 리스트 정렬 방법 알려줘"), "gemini-2.5-flash", null, 1L);

        assertThat(response).isEqualTo("답변");
        verify(googleService).handleGoogleAction(anyString(), eq(1L), any(), any(), isNull()); // 장소 규칙 없이 분류만
        verifyNoInteractions(chatModel, kakaoMapService);
    }

    @Test
    void 지도_질문은_의도_분류에서_받은_장소를_써서_추출_호출을_생략한다() {
        when(googleService.handleGoogleAction(anyString(), anyLong(), any(), any(), notNull()))
                .thenReturn(new GoogleService.GoogleActionResult(null, "홍대 카페"));
        when(kakaoMapService.findMap("홍대 카페")).thenReturn("37.5,126.9");

        String response = service.sendGeminiAI(dto("홍대 카페 추천해줘"), "gemini-2.5-flash", null, 1L);

        assertThat(response).contains("[[MAP_START:37.5,126.9:MAP_END]]");
        verifyNoInteractions(chatModel);
    }

    @Test
    void 분류_결과에_장소가_없으면_기존처럼_따로_추출한다() {
        when(googleService.handleGoogleAction(anyString(), anyLong(), any(), any(), notNull()))
                .thenReturn(new GoogleService.GoogleActionResult(null, null));
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("NONE")))));

        service.sendGeminiAI(dto("홍대 카페 추천해줘"), "gemini-2.5-flash", null, 1L);

        verify(chatModel, times(1)).call(any(Prompt.class));
    }

    @Test
    void 알림_실패해도_응답은_정상이고_벡터_저장은_따로_실행된다() throws Exception {
        when(googleService.handleGoogleAction(anyString(), anyLong(), any(), any(), any()))
                .thenReturn(new GoogleService.GoogleActionResult(null, null));
        doThrow(new IOException("sse closed")).when(alertService).sendAlert(any(), any());

        String response = service.sendGeminiAI(dto("안녕"), "gemini-2.5-flash", null, 1L);

        assertThat(response).isEqualTo("답변");
        verify(ragService, timeout(2000)).saveDocument(eq("답변"), eq("chat"), eq("대화"), eq(77L), eq(1L), any());
    }
}
