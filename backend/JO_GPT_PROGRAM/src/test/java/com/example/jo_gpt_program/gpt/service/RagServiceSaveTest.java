package com.example.jo_gpt_program.gpt.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/* 비동기 벡터 저장이 채팅방 삭제보다 늦게 끝나도 지운 대화가 RAG에 남지 않게 */
class RagServiceSaveTest {

    private final VectorStore vectorStore = mock(VectorStore.class);
    private final ChatClient chatClient = mock(ChatClient.class, RETURNS_DEEP_STUBS);
    private final RagService ragService = new RagService(vectorStore, chatClient);

    @Test
    void 이미_지워진_키면_요약도_벡터_저장도_하지_않는다() {
        ragService.saveDocument("답", "chat", "대화", 55L, 1L, () -> false);

        verify(vectorStore, never()).add(anyList());
        verifyNoInteractions(chatClient);
    }

    @Test
    void 요약하는_사이에_지워졌으면_벡터_저장을_건너뛴다() {
        when(chatClient.prompt().user(anyString()).call().content()).thenReturn("요약");
        AtomicInteger checks = new AtomicInteger();

        ragService.saveDocument("답", "chat", "대화", 55L, 1L, () -> checks.incrementAndGet() == 1);

        verify(vectorStore, never()).add(anyList());
    }

    @Test
    void 남아_있으면_저장한다() {
        when(chatClient.prompt().user(anyString()).call().content()).thenReturn("요약");

        ragService.saveDocument("답", "chat", "대화", 55L, 1L, () -> true);

        verify(vectorStore).add(anyList());
    }

    @Test
    @SuppressWarnings("unchecked")
    void 저장한_문서에_검색_필터와_같은_memberKey가_들어간다() {
        when(chatClient.prompt().user(anyString()).call().content()).thenReturn("요약");
        ArgumentCaptor<List<Document>> saved = ArgumentCaptor.forClass(List.class);

        ragService.saveDocument("답", "chat", "대화", 55L, 7L, () -> true);

        verify(vectorStore).add(saved.capture());
        Document doc = saved.getValue().get(0);
        assertEquals("7", doc.getMetadata().get("memberKey"));

        // 검색 필터가 보는 키·값과 똑같아야 한다
        Filter.Expression filter = RagService.memberFilter(7L);
        Filter.Key key = (Filter.Key) filter.left();
        Filter.Value value = (Filter.Value) filter.right();
        assertEquals(doc.getMetadata().get(key.key()), value.value());
    }
}
